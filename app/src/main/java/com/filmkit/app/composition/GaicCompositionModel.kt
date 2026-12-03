package com.filmkit.app.composition

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import java.util.concurrent.CancellationException
import org.tensorflow.lite.Interpreter

data class CompositionCrop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
)

/** baselineScore uses the same assessment path as every returned candidate. */
data class CompositionScores(val crops: List<CompositionCrop>, val baselineScore: Float)

/**
 * GAIC journal multi-scale MobileNetV2. Call analyze on one background worker.
 * Scores retain the learned MOS-normalized scale, with larger values preferred.
 * Coordinates refer to the entire visible input Bitmap, before any suggestion.
 * See assets/composition/manifest.json and LICENSE for provenance.
 */
class GaicCompositionModel internal constructor(
    featureModel: ByteBuffer,
    scoreModel: ByteBuffer,
    cpuThreads: Int = 2,
) : AutoCloseable {
    constructor(context: Context) : this(
        loadAsset(context, "gaic_features.tflite"),
        loadAsset(context, "gaic_scores.tflite"),
    )

    private val features = Interpreter(featureModel, options(cpuThreads))
    private val scorer = try {
        Interpreter(scoreModel, options(cpuThreads))
    } catch (error: Throwable) {
        features.close()
        throw error
    }
    private var closed = false
    private var inputWidth = 0
    private var inputHeight = 0
    private var pixels = IntArray(0)
    private var imageInput = buffer(0)
    private var featureOutput = buffer(0)
    private var featureValues = FloatArray(0)
    private val boxes = GaicMath.candidates()
    private val alignInput = buffer(boxes.size * 9 * 9 * 16 * 4)
    private val scoreOutput = buffer(boxes.size * 4)
    private val regionAlignInput = buffer(9 * 9 * 16 * 4)
    private val regionScoreOutput = buffer(4)
    private var scoreBatch = boxes.size

    init {
        try {
            scorer.resizeInput(0, intArrayOf(boxes.size, 9, 9, 16), true)
            scorer.allocateTensors()
        } catch (error: Throwable) {
            scorer.close()
            features.close()
            throw error
        }
    }

    @Synchronized
    fun analyze(bitmap: Bitmap): CompositionScores {
        encode(bitmap)
        resizeScorer(boxes.size)
        alignInput.rewind()
        GaicMath.align(featureValues, inputWidth / 16, inputHeight / 16,
            inputWidth, inputHeight, boxes, alignInput.asFloatBuffer())
        scoreOutput.rewind()
        scorer.run(alignInput, scoreOutput)
        scoreOutput.rewind()
        val scores = FloatArray(boxes.size)
        scoreOutput.asFloatBuffer().get(scores)
        check(scores.all { it.isFinite() }) { "Non-finite GAIC score" }
        return CompositionScores(
            crops = boxes.indices.map { index -> boxes[index].copy(score = scores[index]) }
                .sortedByDescending { it.score },
            baselineScore = scores[0],
        )
    }

    /** Assess the actual picture each zoom would produce through the same anchor.
     * Each candidate gets its own complete backbone encoding. The fixed inner
     * anchor preserves GAIC's discarded-region input for every image, including
     * the unzoomed reference. Scores are never mixed with shared-feature ROI scores.
     */
    @Synchronized
    internal fun scoreRegions(
        bitmap: Bitmap,
        regions: List<CompositionCrop>,
        shouldContinue: () -> Boolean = { true },
    ): CompositionScores {
        check(!closed) { "GAIC model is closed" }
        require(regions.isNotEmpty() && regions.first() == CompositionCrop(0f, 0f, 1f, 1f, 0f))
        resizeScorer(1)
        val scored = ArrayList<CompositionCrop>(regions.size)
        val seen = HashSet<List<Int>>()
        for (region in regions) {
            if (!shouldContinue()) throw CancellationException("Composition view changed")
            require(region.left >= 0f && region.top >= 0f && region.right <= 1f && region.bottom <= 1f &&
                region.right > region.left && region.bottom > region.top)
            val left = (region.left * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
            val top = (region.top * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
            val right = (region.right * bitmap.width).roundToInt().coerceIn(left + 1, bitmap.width)
            val bottom = (region.bottom * bitmap.height).roundToInt().coerceIn(top + 1, bitmap.height)
            // Distinct subject hypotheses can produce the same pixel rectangle.
            if (!seen.add(listOf(left, top, right, bottom))) continue
            val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
            try {
                encode(crop)
                regionAlignInput.rewind()
                GaicMath.align(featureValues, inputWidth / 16, inputHeight / 16,
                    inputWidth, inputHeight, listOf(boxes.first()), regionAlignInput.asFloatBuffer())
                regionScoreOutput.rewind()
                scorer.run(regionAlignInput, regionScoreOutput)
                regionScoreOutput.rewind()
                val score = regionScoreOutput.float
                check(score.isFinite()) { "Non-finite composition region score" }
                scored.add(CompositionCrop(left.toFloat() / bitmap.width, top.toFloat() / bitmap.height,
                    right.toFloat() / bitmap.width, bottom.toFloat() / bitmap.height, score))
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        }
        return CompositionScores(scored.sortedByDescending { it.score }, scored.first().score)
    }

    private fun resizeScorer(batch: Int) {
        if (scoreBatch == batch) return
        scorer.resizeInput(0, intArrayOf(batch, 9, 9, 16), true)
        scorer.allocateTensors()
        scoreBatch = batch
    }

    private fun encode(bitmap: Bitmap) {
        check(!closed) { "GAIC model is closed" }
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0)
        val (width, height) = GaicMath.inputSize(bitmap.width, bitmap.height)
        if (width != inputWidth || height != inputHeight) {
            features.resizeInput(0, intArrayOf(1, height, width, 3), true)
            // Let run() allocate and refresh dynamic output shapes after invoke.
            // TFLite 2.14 otherwise caches the previous aspect's output shape.
            imageInput = buffer(width * height * 3 * 4)
            // Dynamic resize nodes resolve the output shape on first invocation.
            featureOutput = buffer((width / 16) * (height / 16) * 8 * 4)
            featureValues = FloatArray(featureOutput.capacity() / 4)
            inputWidth = width
            inputHeight = height
        }
        val pixelCount = bitmap.width * bitmap.height
        if (pixels.size != pixelCount) pixels = IntArray(pixelCount)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        imageInput.rewind()
        GaicMath.prepareRgb(pixels, bitmap.width, bitmap.height, width, height, imageInput.asFloatBuffer())
        featureOutput.rewind()
        features.run(imageInput, featureOutput)
        featureOutput.rewind()
        featureOutput.asFloatBuffer().get(featureValues)
        val shape = features.getOutputTensor(0).shape()
        check(shape.contentEquals(intArrayOf(1, height / 16, width / 16, 8))) {
            "GAIC output ${shape.contentToString()} for input ${width}x$height"
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            scorer.close()
        } finally {
            features.close()
        }
        pixels = IntArray(0)
        featureValues = FloatArray(0)
        imageInput = buffer(0)
        featureOutput = buffer(0)
    }

    companion object {
        private fun options(cpuThreads: Int) = Interpreter.Options().apply {
            require(cpuThreads > 0)
            setNumThreads(cpuThreads)
            setUseXNNPACK(true)
        }

        private fun buffer(size: Int): ByteBuffer =
            ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

        // Stream loading also works when Android packaging compresses an asset.
        private fun loadAsset(context: Context, name: String): ByteBuffer {
            val bytes = context.assets.open("composition/$name").use { it.readBytes() }
            return buffer(bytes.size).apply { put(bytes); rewind() }
        }

        internal fun fromDirectory(directory: File, cpuThreads: Int = 2): GaicCompositionModel {
            fun load(name: String): ByteBuffer {
                val bytes = File(directory, name).readBytes()
                return buffer(bytes.size).apply { put(bytes); rewind() }
            }
            return GaicCompositionModel(load("gaic_features.tflite"), load("gaic_scores.tflite"), cpuThreads)
        }
    }
}

/** CPU equivalent of the author's ROIAlignAvg and RoDAlignAvg forward passes. */
internal object GaicMath {
    fun inputSize(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val scale = 256.0 / min(width, height)
        // Python round() uses ties-to-even. Keep its multiples-of-32 contract.
        return max(32, round(width * scale / 32.0).toInt() * 32) to
            max(32, round(height * scale / 32.0).toInt() * 32)
    }

    /** Same-aspect subset of upstream croppingDataset.generate_bboxes' 12-bin grid.
     * The >.4999 area test admits sides 9/12, 10/12 and 11/12. Their 9+4+1
     * placements total 14. Keep the centered 11/12 reference first for scoring.
     * Upstream also provides separate fixed-ratio, pixel-step samplers.
     */
    fun candidates(): List<CompositionCrop> = buildList {
        for (side in 11 downTo 9) {
            for (y in 0 until 12 - side) for (x in 0 until 12 - side) {
                add(CompositionCrop(
                    (x + 0.5f) / 12f, (y + 0.5f) / 12f,
                    (x + side + 0.5f) / 12f, (y + side + 0.5f) / 12f, 0f,
                ))
            }
        }
    }

    /** OpenCV 4.10 INTER_LINEAR uint8 arithmetic, followed by GAIC normalization.
     * The 11-bit coefficients and the vertical intermediate shifts match
     * modules/imgproc/src/resize.cpp, VResizeLinear<uchar,...>.
     */
    fun prepareRgb(
        pixels: IntArray, sourceWidth: Int, sourceHeight: Int,
        width: Int, height: Int, output: FloatBuffer,
    ) {
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val xOffsets = IntArray(width)
        val a0 = IntArray(width)
        val a1 = IntArray(width)
        for (x in 0 until width) {
            val sourceX = ((x + 0.5) * sourceWidth / width - 0.5).toFloat()
            val ix = floor(sourceX).toInt()
            val fraction = if (ix < 0 || ix >= sourceWidth - 1) 0f else sourceX - ix
            xOffsets[x] = ix.coerceIn(0, sourceWidth - 1)
            a0[x] = round((1f - fraction) * 2048f).toInt()
            a1[x] = round(fraction * 2048f).toInt()
        }
        for (y in 0 until height) {
            val sourceY = ((y + 0.5) * sourceHeight / height - 0.5).toFloat()
            val iy = floor(sourceY).toInt()
            val fraction = sourceY - iy
            val y0 = iy.coerceIn(0, sourceHeight - 1)
            val y1 = (iy + 1).coerceIn(0, sourceHeight - 1)
            val b0 = round((1f - fraction) * 2048f).toInt()
            val b1 = round(fraction * 2048f).toInt()
            for (x in 0 until width) {
                val x0 = xOffsets[x]
                val x1 = min(x0 + 1, sourceWidth - 1)
                val p00 = pixels[y0 * sourceWidth + x0]
                val p01 = pixels[y0 * sourceWidth + x1]
                val p10 = pixels[y1 * sourceWidth + x0]
                val p11 = pixels[y1 * sourceWidth + x1]
                for (channel in 0..2) {
                    val shift = 16 - channel * 8
                    val top = ((p00 ushr shift) and 255) * a0[x] + ((p01 ushr shift) and 255) * a1[x]
                    val bottom = ((p10 ushr shift) and 255) * a0[x] + ((p11 ushr shift) and 255) * a1[x]
                    val value = (((b0 * (top shr 4)) shr 16) + ((b1 * (bottom shr 4)) shr 16) + 2) shr 2
                    output.put((value / 256f - mean[channel]) / std[channel])
                }
            }
        }
    }

    fun align(
        feature: FloatArray, width: Int, height: Int, imageWidth: Int, imageHeight: Int,
        boxes: List<CompositionCrop>, output: FloatBuffer,
    ) {
        require(width >= 2 && height >= 2 && feature.size == width * height * 8)
        val roi = FloatArray(10 * 10 * 8)
        val rod = FloatArray(10 * 10 * 8)
        for (box in boxes) {
            val left = box.left * imageWidth / 16f
            val top = box.top * imageHeight / 16f
            val right = box.right * imageWidth / 16f
            val bottom = box.bottom * imageHeight / 16f
            val stepX = max(right - left + 1f, 0f) / 9f
            val stepY = max(bottom - top + 1f, 0f) / 9f
            // Preserve the upstream 1.001, inclusive mask and +1 ROI extent.
            val rodStepX = (width - 1.001).toFloat() / 9f
            val rodStepY = (height - 1.001).toFloat() / 9f
            for (y in 0..9) for (x in 0..9) {
                val offset = (y * 10 + x) * 8
                sample(feature, width, height, x * stepX + left, y * stepY + top, roi, offset)
                val rx = x * rodStepX
                val ry = y * rodStepY
                if (rx >= left && rx <= right && ry >= top && ry <= bottom) {
                    rod.fill(0f, offset, offset + 8)
                } else {
                    sample(feature, width, height, rx, ry, rod, offset)
                }
            }
            for (y in 0..8) for (x in 0..8) {
                val offset = (y * 10 + x) * 8
                for (channel in 0..7) output.put(average(roi, offset + channel))
                for (channel in 0..7) output.put(average(rod, offset + channel))
            }
        }
    }

    private fun average(values: FloatArray, offset: Int): Float =
        (values[offset] + values[offset + 8] + values[offset + 80] + values[offset + 88]) * 0.25f

    private fun sample(
        values: FloatArray, width: Int, height: Int,
        x: Float, y: Float, output: FloatArray, offset: Int,
    ) {
        if (x < 0f || x >= width || y < 0f || y >= height) {
            output.fill(0f, offset, offset + 8)
            return
        }
        // The final pixel uses the penultimate sample and extrapolates. Clamping
        // to width-1 changes the upstream trained operator at the image border.
        val x0 = min(floor(x).toInt(), width - 2)
        val y0 = min(floor(y).toInt(), height - 2)
        val fx = x - x0
        val fy = y - y0
        val top = (y0 * width + x0) * 8
        val bottom = top + width * 8
        for (channel in 0..7) {
            output[offset + channel] =
                values[top + channel] * (1f - fy) * (1f - fx) +
                values[top + 8 + channel] * (1f - fy) * fx +
                values[bottom + channel] * fy * (1f - fx) +
                values[bottom + 8 + channel] * fy * fx
        }
    }
}
