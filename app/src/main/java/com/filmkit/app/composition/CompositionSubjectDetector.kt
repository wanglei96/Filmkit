// Copyright 2020-2023 The MediaPipe Authors.
// Licensed under the Apache License, Version 2.0.
// See tools/ai-composition/subject-detector/LICENSE.
// FilmKit adapts the CPU image conversion, SSD decoding and default IoU NMS
// from MediaPipe into Kotlin for direct TFLite Interpreter execution.

package com.filmkit.app.composition

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/** Bounds in [0, 1] relative to the entire supplied, already oriented Bitmap. */
data class CompositionSubject(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
    val classIndex: Int,
    val label: String,
)

/**
 * Official MediaPipe EfficientDet Lite0 FP32 version 1, using only TFLite Interpreter.
 *
 * Call on a background worker. detect/close serialize access to reusable buffers.
 * RGB preprocessing follows MediaPipe's OpenCV CPU ImageToTensor converter for
 * a full, unrotated image: stretch, INTER_LINEAR/BORDER_REPLICATE, then normalize.
 * Anchors, decoding options, normalization and labels come from the model itself.
 * NMS follows MediaPipe's default class-agnostic IoU algorithm at 0.3. All surviving
 * objects at or above scoreThreshold are returned, ordered by decreasing confidence.
 * Input Bitmap orientation/mirroring is the caller's responsibility.
 *
 * This implementation pins the supported artifact by SHA-256 so a different export
 * cannot silently change preprocessing, tensor order, class indexing or decoding.
 * See tools/ai-composition/subject-detector for Apache-2.0 attribution and provenance.
 */
class CompositionSubjectDetector(
    model: ByteBuffer,
    cpuThreads: Int = 2,
    private val scoreThreshold: Float = 0.5f,
) : AutoCloseable {
    constructor(context: Context) : this(loadAsset(context))

    private var modelBuffer: ByteBuffer? = validateModel(model)
    private var metadata: SubjectDetectorMetadata? = SubjectDetectorMetadata.read(requireNotNull(modelBuffer))
    private var input = buffer(320 * 320 * 3 * 4)
    private var scores = buffer(19206 * 90 * 4)
    private var boxes = buffer(19206 * 4 * 4)
    private var pixels = IntArray(0)
    private var interpreter: Interpreter? = null

    init {
        require(cpuThreads > 0)
        require(scoreThreshold.isFinite() && scoreThreshold in 0f..1f)
        val engine = Interpreter(requireNotNull(modelBuffer), Interpreter.Options().apply {
            setNumThreads(cpuThreads)
            setUseXNNPACK(true)
        })
        try {
            engine.allocateTensors()
            require(engine.inputTensorCount == 1 && engine.outputTensorCount == 2)
            require(engine.getInputTensor(0).shape().contentEquals(intArrayOf(1, 320, 320, 3)))
            require(engine.getOutputTensor(0).shape().contentEquals(intArrayOf(1, 19206, 90)))
            require(engine.getOutputTensor(1).shape().contentEquals(intArrayOf(1, 19206, 4)))
            require(engine.getInputTensor(0).dataType() == DataType.FLOAT32)
            require((0..1).all { engine.getOutputTensor(it).dataType() == DataType.FLOAT32 })
            interpreter = engine
        } catch (error: Throwable) {
            engine.close()
            throw error
        }
    }

    @Synchronized
    fun detect(bitmap: Bitmap): List<CompositionSubject> {
        val engine = checkNotNull(interpreter) { "Subject detector is closed" }
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0)
        val config = requireNotNull(metadata)
        val count = Math.multiplyExact(bitmap.width, bitmap.height)
        if (pixels.size != count) pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        input.clear()
        SubjectDetectorMath.prepareRgb(pixels, bitmap.width, bitmap.height, input.asFloatBuffer(), config.mean, config.std)
        scores.clear()
        boxes.clear()
        engine.runForMultipleInputsOutputs(arrayOf(input), mapOf(0 to scores, 1 to boxes))
        scores.rewind()
        boxes.rewind()
        return SubjectDetectorMath.decode(scores.asFloatBuffer(), boxes.asFloatBuffer(), config, scoreThreshold)
    }

    @Synchronized
    override fun close() {
        val engine = interpreter ?: return
        interpreter = null
        try {
            engine.close()
        } finally {
            modelBuffer = null
            metadata = null
            pixels = IntArray(0)
            input = buffer(0)
            scores = buffer(0)
            boxes = buffer(0)
        }
    }

    companion object {
        const val MODEL_FILENAME = "efficientdet_lite0.tflite"
        const val MODEL_SHA256 = "40338edf5ec70d43e318b0a716a84d4564cd1802759a7a07170c7e43796dbf58"

        private fun buffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

        private fun validateModel(model: ByteBuffer): ByteBuffer {
            require(model.isDirect) { "Model must be a direct or memory-mapped ByteBuffer" }
            val view = model.slice().order(ByteOrder.LITTLE_ENDIAN)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(view.asReadOnlyBuffer())
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            require(sha == MODEL_SHA256) { "Expected official EfficientDet Lite0 FP32 v1, SHA-256=$sha" }
            return view
        }

        private fun loadAsset(context: Context): ByteBuffer {
            val bytes = context.assets.open("composition/$MODEL_FILENAME").use { it.readBytes() }
            return buffer(bytes.size).apply { put(bytes); rewind() }
        }

        internal fun fromDirectory(directory: File, cpuThreads: Int = 2): CompositionSubjectDetector =
            fromFile(File(directory, MODEL_FILENAME), cpuThreads)

        fun fromFile(file: File, cpuThreads: Int = 2, scoreThreshold: Float = 0.5f): CompositionSubjectDetector {
            val bytes = file.readBytes()
            return CompositionSubjectDetector(buffer(bytes.size).apply { put(bytes); rewind() }, cpuThreads, scoreThreshold)
        }
    }
}

/** The pinned model's metadata, parsed without a metadata-support dependency. */
internal data class SubjectDetectorMetadata(
    val anchors: FloatArray,
    val labels: List<String>,
    val mean: Float,
    val std: Float,
) {
    companion object {
        fun read(model: ByteBuffer): SubjectDetectorMetadata {
            // Field indices follow the retained official TFLite and MediaPipe schemas.
            val root = SubjectFlatTable.root(model)
            val buffers = root.tables(4)
            val entry = root.tables(6).single { it.string(0) == "TFLITE_METADATA" }
            val metadata = SubjectFlatTable.root(buffers[entry.int(1)].bytes(0))
            val graph = metadata.tables(3).single()
            val inputs = graph.tables(2)
            val normalization = inputs.single().tables(4).single { it.byte(0) == 1 }.table(1)
            val mean = normalization.floats(0).single()
            val std = normalization.floats(1).single()
            require(mean == 127.5f && std == 127.5f)
            require(graph.tables(3).map { it.string(0) } == listOf("score", "location"))
            val custom = graph.tables(9).single { it.string(0) == "DETECTOR_METADATA" }
            val detector = SubjectFlatTable.root(custom.bytes(1))
            val options = detector.table(2)
            require(options.int(0) == 90 && options.int(1) == 19206 && options.int(2) == 4)
            require(options.int(4) == 0)
            require((6..9).all { options.float(it) == 1f })
            require(options.byte(10) == 1 && options.byte(11) == 0)
            val fixed = detector.table(1).table(0).tables(0)
            require(fixed.size == 19206)
            val anchors = FloatArray(fixed.size * 4)
            for ((index, anchor) in fixed.withIndex()) {
                for (field in 0..3) anchors[index * 4 + field] = anchor.float(field)
            }
            val labels = embeddedLabels(model)
            require(labels.size == 90)
            return SubjectDetectorMetadata(anchors, labels, mean, std)
        }

        private fun embeddedLabels(model: ByteBuffer): List<String> {
            // Associated files are a ZIP appended to this SHA-validated TFLite file.
            val start = (model.limit() - 4 downTo 0).first { model.getInt(it) == 0x04034b50 }
            val archive = model.duplicate().apply { position(start) }.slice()
            ZipInputStream(object : InputStream() {
                override fun read(): Int = if (archive.hasRemaining()) archive.get().toInt() and 255 else -1
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    if (!archive.hasRemaining()) return -1
                    val count = min(length, archive.remaining())
                    archive.get(bytes, offset, count)
                    return count
                }
            }).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == "labels.txt") return zip.readBytes().toString(Charsets.UTF_8).trimEnd('\n', '\r').lines()
                }
            }
            error("The model's embedded labels.txt is missing")
        }
    }
}

/** Only used after the entire model passes its pinned SHA-256 check. */
private class SubjectFlatTable(private val data: ByteBuffer, private val position: Int) {
    private fun field(index: Int): Int {
        val vtable = position - data.getInt(position)
        val slot = 4 + index * 2
        if (slot >= (data.getShort(vtable).toInt() and 65535)) return 0
        val offset = data.getShort(vtable + slot).toInt() and 65535
        return if (offset == 0) 0 else position + offset
    }
    private fun target(index: Int): Int = field(index).let { if (it == 0) 0 else it + data.getInt(it) }
    fun int(index: Int): Int = field(index).let { if (it == 0) 0 else data.getInt(it) }
    fun byte(index: Int): Int = field(index).let { if (it == 0) 0 else data.get(it).toInt() and 255 }
    fun float(index: Int): Float = field(index).let { if (it == 0) 0f else data.getFloat(it) }
    fun table(index: Int): SubjectFlatTable = SubjectFlatTable(data, target(index))
    fun tables(index: Int): List<SubjectFlatTable> {
        val vector = target(index)
        if (vector == 0) return emptyList()
        return List(data.getInt(vector)) { i ->
            val offset = vector + 4 + i * 4
            SubjectFlatTable(data, offset + data.getInt(offset))
        }
    }
    fun bytes(index: Int): ByteBuffer {
        val vector = target(index)
        return data.duplicate().apply { position(vector + 4); limit(vector + 4 + data.getInt(vector)) }
            .slice().order(ByteOrder.LITTLE_ENDIAN)
    }
    fun floats(index: Int): FloatArray {
        val vector = target(index)
        return FloatArray(data.getInt(vector)) { data.getFloat(vector + 4 + it * 4) }
    }
    fun string(index: Int): String {
        val bytes = bytes(index)
        return ByteArray(bytes.remaining()).also { bytes.get(it) }.toString(Charsets.UTF_8)
    }
    companion object {
        fun root(data: ByteBuffer): SubjectFlatTable = SubjectFlatTable(data, data.getInt(0))
    }
}

internal object SubjectDetectorMath {
    /** MediaPipe/OpenCV full-image warpPerspective uses x*width/320, without a half-pixel shift. */
    fun prepareRgb(pixels: IntArray, width: Int, height: Int, output: FloatBuffer, mean: Float, std: Float) {
        require(width > 0 && height > 0 && pixels.size == Math.multiplyExact(width, height))
        // Invert the full-image perspective transform in double precision, as
        // OpenCV does. Its 64-column tiles affect ties at 1/32-pixel boundaries.
        val forwardX = 320.0 / width
        val forwardY = 320.0 / height
        val determinant = forwardX * forwardY
        val inverseDeterminant = 1.0 / determinant
        val inverseX = forwardY * inverseDeterminant
        val inverseY = forwardX * inverseDeterminant
        val coordinateScale = 32.0 / (determinant * inverseDeterminant)
        val xFixed = IntArray(320) { x ->
            val block = x / 64 * 64
            round(Math.fma(inverseX, (x - block).toDouble(), inverseX * block) * coordinateScale).toInt()
        }
        val scale = 1f / std
        val offset = -mean * scale
        for (y in 0 until 320) {
            val fixedY = round(inverseY * y * coordinateScale).toInt()
            val y0 = (fixedY shr 5).coerceIn(0, height - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = fixedY and 31
            for (x in 0 until 320) {
                val x0 = (xFixed[x] shr 5).coerceIn(0, width - 1)
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = xFixed[x] and 31
                val a = pixels[y0 * width + x0]
                val b = pixels[y0 * width + x1]
                val c = pixels[y1 * width + x0]
                val d = pixels[y1 * width + x1]
                for (channel in 0..2) {
                    val shift = 16 - channel * 8
                    val top = ((a ushr shift) and 255) * (32 - fx) + ((b ushr shift) and 255) * fx
                    val bottom = ((c ushr shift) and 255) * (32 - fx) + ((d ushr shift) and 255) * fx
                    val value = (top * (32 - fy) + bottom * fy + 512) shr 10
                    output.put(value * scale + offset)
                }
            }
        }
    }

    fun decode(scores: FloatBuffer, boxes: FloatBuffer, metadata: SubjectDetectorMetadata, threshold: Float): List<CompositionSubject> {
        val candidates = ArrayList<CompositionSubject>()
        for (index in 0 until metadata.anchors.size / 4) {
            var classIndex = 0
            var score = -Float.MAX_VALUE
            for (category in metadata.labels.indices) {
                val value = scores.get(index * metadata.labels.size + category)
                check(value.isFinite()) { "Non-finite subject confidence" }
                if (value > score) {
                    score = value
                    classIndex = category
                }
            }
            if (score < threshold) continue
            val anchor = index * 4
            val centerX = boxes.get(anchor + 1) * metadata.anchors[anchor + 2] + metadata.anchors[anchor]
            val centerY = boxes.get(anchor) * metadata.anchors[anchor + 3] + metadata.anchors[anchor + 1]
            val height = exp(boxes.get(anchor + 2)) * metadata.anchors[anchor + 3]
            val width = exp(boxes.get(anchor + 3)) * metadata.anchors[anchor + 2]
            check(centerX.isFinite() && centerY.isFinite() && width.isFinite() && height.isFinite())
            candidates.add(CompositionSubject(centerX - width / 2f, centerY - height / 2f,
                centerX + width / 2f, centerY + height / 2f, score, classIndex, metadata.labels[classIndex]))
        }
        val retained = ArrayList<CompositionSubject>()
        // Match MediaPipe default NMS on the un-clipped boxes. Stable ties use anchor order.
        for (candidate in candidates.sortedByDescending { it.score }) {
            if (retained.none { intersectionOverUnion(candidate, it) > 0.3f }) retained.add(candidate)
        }
        return retained.map { it.copy(left = it.left.coerceIn(0f, 1f), top = it.top.coerceIn(0f, 1f),
            right = it.right.coerceIn(0f, 1f), bottom = it.bottom.coerceIn(0f, 1f)) }
            .filter { it.right > it.left && it.bottom > it.top }
    }

    private fun intersectionOverUnion(a: CompositionSubject, b: CompositionSubject): Float {
        val width = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val height = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val intersection = width * height
        val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - intersection
        return if (union > 0f) intersection / union else 0f
    }
}
