package com.filmkit.app.composition

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.DMatch
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.TermCriteria
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect2d
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video

internal data class CompositionTracking(
    val corners: List<Pair<Float, Float>>,
    val inliers: Int,
    val matches: Int,
    /** RMS reprojection error in analysis pixels (long edge at most 768). */
    val reprojectionError: Float,
    val method: String = "orb",
)

/**
 * Adjacent-frame forward/backward LK tracking with original-reference ORB reacquisition.
 * Every tracked feature retains its coordinate in the locked scene. Geometry is fitted
 * back to that scene, never composed by multiplying successive homographies.
 * OpenCV reference: samples/python/lk_homography.py and samples/python/plane_tracker.py
 * (4.12.0). All native resources belong to the composition worker.
 */
internal class CompositionTargetTracker : AutoCloseable {
    private val orb: ORB
    private val matcher: BFMatcher
    private var reference: Reference? = null
    private var closed = false
    private var flow: FlowFrame? = null
    private var trackedFrames = 0

    private data class FlowFrame(
        val gray: Mat,
        val original: List<Point>,
        val current: List<Point>,
        val scale: Float,
    )

    private data class Estimate(
        val tracking: CompositionTracking,
        val original: List<Point>,
        val current: List<Point>,
        val transform: DoubleArray,
    )

    init {
        check(OpenCVLoader.initLocal()) { "OpenCV initialization failed" }
        orb = ORB.create(1800, 1.2f, 8, 31, 0, 2, ORB.HARRIS_SCORE, 31, 12)
        matcher = BFMatcher.create(Core.NORM_HAMMING, false)
    }

    private data class Reference(
        val gray: Mat,
        val descriptors: Mat,
        val points: List<Point>,
        val width: Int,
        val height: Int,
        val crop: Rect2d,
    )

    fun lock(bitmap: Bitmap, crop: CompositionCrop): Boolean {
        check(!closed) { "Composition tracker is closed" }
        reset()
        if (!usable(bitmap) || !validCrop(crop)) return false
        val gray = grayscale(bitmap)
        val mask = Mat.zeros(gray.size(), CvType.CV_8UC1)
        val keypoints = MatOfKeyPoint()
        val descriptors = Mat()
        var retained = false
        try {
            val target = Rect2d(
                crop.left * gray.cols().toDouble(), crop.top * gray.rows().toDouble(),
                (crop.right - crop.left).toDouble() * gray.cols(), (crop.bottom - crop.top).toDouble() * gray.rows(),
            )
            val padX = target.width * 0.06
            val padY = target.height * 0.06
            Imgproc.rectangle(
                mask, Point(max(0.0, target.x - padX), max(0.0, target.y - padY)),
                Point(min(gray.cols() - 1.0, target.x + target.width + padX),
                    min(gray.rows() - 1.0, target.y + target.height + padY)),
                Scalar(255.0), Imgproc.FILLED,
            )
            orb.detectAndCompute(gray, mask, keypoints, descriptors)
            val points = keypoints.toArray().map { it.pt }
            if (descriptors.rows() < 28 || !coversTarget(points, target, 20)) return false
            reference = Reference(gray.clone(), descriptors, points, gray.cols(), gray.rows(), target)
            flow = FlowFrame(gray.clone(), points, points, 1f)
            retained = true
            return true
        } catch (_: CvException) {
            reset()
            return false
        } finally {
            gray.release()
            mask.release()
            keypoints.release()
            if (!retained) descriptors.release()
        }
    }

    fun track(bitmap: Bitmap, expectedScale: Float = 1f): CompositionTracking? {
        check(!closed) { "Composition tracker is closed" }
        val anchor = reference ?: return null
        if (!usable(bitmap) || !expectedScale.isFinite() || expectedScale <= 0f) return null
        val gray = grayscale(bitmap)
        try {
            // Periodically return to the original descriptors to bound long-term drift.
            val anchorDue = trackedFrames % 6 == 0
            val anchored = if (anchorDue) matchReference(anchor, gray, expectedScale) else null
            val result = anchored ?: flow?.let { trace(anchor, it, gray, expectedScale) }
                ?: if (anchorDue) null else matchReference(anchor, gray, expectedScale)
            if (result != null) {
                val next = FlowFrame(gray.clone(), result.original, result.current, expectedScale)
                flow?.gray?.release()
                flow = next
                trackedFrames++
            } else {
                // A gap invalidates adjacent-frame tracking. Only a descriptor match
                // against the locked scene can resume it, preventing drift after occlusion.
                flow?.gray?.release()
                flow = null
            }
            return result?.tracking
        } catch (_: CvException) {
            flow?.gray?.release()
            flow = null
            return null
        } finally {
            gray.release()
        }
    }

    private fun matchReference(anchor: Reference, gray: Mat, expectedScale: Float): Estimate? {
        val keypoints = MatOfKeyPoint()
        val descriptors = Mat()
        val mask = Mat()
        val normalized = Mat()
        val transform = Mat(2, 3, CvType.CV_64FC1)
        val forward = ArrayList<MatOfDMatch>()
        val backward = ArrayList<MatOfDMatch>()
        try {
            // Match at the locked image's sampling scale. ORB alone loses the
            // fine-scale descriptors when a small target expands across the view.
            val scale = expectedScale.toDouble().coerceAtLeast(1.0)
            transform.put(0, 0, 1.0 / scale, 0.0, gray.cols() * (1.0 - 1.0 / scale) / 2,
                0.0, 1.0 / scale, gray.rows() * (1.0 - 1.0 / scale) / 2)
            Imgproc.warpAffine(gray, normalized, transform, gray.size(), Imgproc.INTER_AREA)
            orb.detectAndCompute(normalized, mask, keypoints, descriptors)
            if (descriptors.rows() < 2) return null
            matcher.knnMatch(anchor.descriptors, descriptors, forward, 2)
            matcher.knnMatch(descriptors, anchor.descriptors, backward, 2)
            val reverse = ratioMatches(backward, descriptors.rows())
            val mutual = ratioMatches(forward, anchor.descriptors.rows()).filterNotNull().filter {
                reverse[it.trainIdx]?.trainIdx == it.queryIdx
            }
            if (mutual.size < 16) return null
            val currentPoints = keypoints.toArray()
            val source = mutual.map { anchor.points[it.queryIdx] }
            val destination = mutual.map {
                val p = currentPoints[it.trainIdx].pt
                Point((p.x - gray.cols() / 2.0) * scale + gray.cols() / 2.0,
                    (p.y - gray.rows() / 2.0) * scale + gray.rows() / 2.0)
            }
            val coarse = estimate(anchor, source, destination, gray.cols(), gray.rows(), expectedScale, "orb")
                ?: return null
            // Descriptor coordinates are quantized at the locked sampling scale.
            // Refine their matches in the displayed frame before expanding the quad.
            return trace(anchor, FlowFrame(anchor.gray, anchor.points, anchor.points, 1f),
                gray, expectedScale, coarse.transform)?.let {
                it.copy(tracking = it.tracking.copy(method = "orb+${it.tracking.method}"))
            } ?: coarse
        } finally {
            forward.forEach { it.release() }
            backward.forEach { it.release() }
            transform.release()
            normalized.release()
            mask.release()
            descriptors.release()
            keypoints.release()
        }
    }

    private fun trace(
        anchor: Reference, previous: FlowFrame, gray: Mat, expectedScale: Float,
        prediction: DoubleArray? = null,
    ): Estimate? {
        if (previous.gray.size() != gray.size() || previous.current.size < 16) return null
        val scaled = Mat()
        val transform = Mat(3, 3, CvType.CV_64FC1)
        val ratio = expectedScale.toDouble() / previous.scale
        val src = MatOfPoint2f(*previous.current.toTypedArray())
        val dst = MatOfPoint2f()
        val back = MatOfPoint2f()
        val status = MatOfByte()
        val backStatus = MatOfByte()
        val error = MatOfFloat()
        val backError = MatOfFloat()
        try {
            val matrix = prediction ?: doubleArrayOf(ratio, 0.0, gray.cols() * (1.0 - ratio) / 2,
                0.0, ratio, gray.rows() * (1.0 - ratio) / 2, 0.0, 0.0, 1.0)
            transform.put(0, 0, *matrix)
            Core.perspectiveTransform(src, src, transform)
            val oldPoints = src.toArray()
            Imgproc.warpPerspective(previous.gray, scaled, transform, gray.size(), Imgproc.INTER_LINEAR)
            val criteria = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 30, 0.01)
            Video.calcOpticalFlowPyrLK(scaled, gray, src, dst, status, error, Size(21.0, 21.0), 3, criteria)
            Video.calcOpticalFlowPyrLK(gray, scaled, dst, back, backStatus, backError, Size(21.0, 21.0), 3, criteria)
            val next = dst.toArray()
            val returned = back.toArray()
            val good = status.toArray()
            val reverseGood = backStatus.toArray()
            val errors = error.toArray()
            val indices = oldPoints.indices.filter { i ->
                good[i].toInt() != 0 && reverseGood[i].toInt() != 0 && errors[i] <= 25f &&
                    next[i].x in 0.0..(gray.cols() - 1.0) && next[i].y in 0.0..(gray.rows() - 1.0) &&
                    max(abs(oldPoints[i].x - returned[i].x), abs(oldPoints[i].y - returned[i].y)) < 1.0
            }
            if (indices.size < 16) return null
            return estimate(anchor, indices.map { previous.original[it] }, indices.map { next[it] },
                gray.cols(), gray.rows(), expectedScale, "flow")
        } finally {
            scaled.release()
            transform.release()
            src.release()
            dst.release()
            back.release()
            status.release()
            backStatus.release()
            error.release()
            backError.release()
        }
    }

    private fun estimate(
        anchor: Reference, source: List<Point>, destination: List<Point>, width: Int, height: Int,
        expectedScale: Float, method: String,
    ): Estimate? {
        val src = MatOfPoint2f(*source.toTypedArray())
        val dst = MatOfPoint2f(*destination.toTypedArray())
        val inlierMask = Mat()
        val inverse = Mat()
        val projected = MatOfPoint2f()
        val reverseProjected = MatOfPoint2f()
        val corners = MatOfPoint2f(*rectangleCorners(anchor.crop).toTypedArray())
        val transformedCorners = MatOfPoint2f()
        var homography: Mat? = null
        var affine: Mat? = null
        val similarity = Mat.eye(3, 3, CvType.CV_64FC1)
        val similarityMask = Mat()
        val similarityProjected = MatOfPoint2f()
        try {
            var h = Calib3d.findHomography(src, dst, Calib3d.USAC_MAGSAC, 2.5, inlierMask, 2000, 0.995)
            homography = h
            if (h.empty()) return null
            val accepted = ByteArray(source.size)
            inlierMask.get(0, 0, accepted)
            var indices = source.indices.filter { accepted[it].toInt() != 0 }
            if (indices.size < 14 || indices.size < source.size * 0.55) return null
            Core.perspectiveTransform(src, projected, h)
            val fittedAffine = Calib3d.estimateAffinePartial2D(src, dst, similarityMask,
                Calib3d.RANSAC, 2.5, 2000, 0.995, 10)
            affine = fittedAffine
            var geometry = "projective"
            if (!fittedAffine.empty()) {
                val values = DoubleArray(6)
                fittedAffine.get(0, 0, values)
                similarity.put(0, 0, *values)
                Core.perspectiveTransform(src, similarityProjected, similarity)
                val similarityError = rmsError(similarityProjected.toArray(), destination, indices)
                // Translation/rotation/zoom should not make a rectangle breathe.
                // Prefer the four-DOF model when it explains the projective
                // consensus under the same 2px RMS limit and retains >=90% of
                // its support. Extra perspective freedom must be supported by
                // the observations, otherwise parallax makes corners breathe.
                if (similarityError <= 2.0) {
                    similarityMask.get(0, 0, accepted)
                    val support = source.indices.filter { accepted[it].toInt() != 0 }
                    if (support.size >= indices.size * 0.9) {
                        h = similarity
                        indices = support
                        Core.perspectiveTransform(src, projected, h)
                        geometry = "similarity"
                    }
                }
            }
            if (indices.size < 14 || indices.size < source.size * 0.55 ||
                !coversTarget(indices.map { source[it] }, anchor.crop, 12)) return null
            val values = DoubleArray(9)
            h.get(0, 0, values)
            if (values.any { !it.isFinite() }) return null
            val denominators = rectangleCorners(anchor.crop).map { values[6] * it.x + values[7] * it.y + values[8] }
            if (denominators.any { abs(it) < 1e-6 || it * denominators.first() <= 0.0 }) return null
            if (Core.invert(h, inverse, Core.DECOMP_LU) == 0.0) return null
            Core.perspectiveTransform(dst, reverseProjected, inverse)
            val error = rmsError(projected.toArray(), destination, indices)
            val reverseError = rmsError(reverseProjected.toArray(), source, indices)
            if (!error.isFinite() || error > 2.0 || !reverseError.isFinite() || reverseError > 2.5) return null
            Core.perspectiveTransform(corners, transformedCorners, h)
            val points = transformedCorners.toArray().toList()
            if (!plausibleQuad(points, anchor, width, height, expectedScale)) return null
            return Estimate(
                CompositionTracking(points.map { (it.x / width).toFloat() to (it.y / height).toFloat() },
                    indices.size, source.size, error.toFloat(), "$method/$geometry"),
                indices.map { source[it] }, indices.map { destination[it] }, values,
            )
        } finally {
            similarityProjected.release()
            similarityMask.release()
            similarity.release()
            affine?.release()
            homography?.release()
            transformedCorners.release()
            corners.release()
            reverseProjected.release()
            projected.release()
            inverse.release()
            inlierMask.release()
            dst.release()
            src.release()
        }
    }

    private fun ratioMatches(rows: List<MatOfDMatch>, count: Int): Array<DMatch?> {
        val accepted = arrayOfNulls<DMatch>(count)
        for (row in rows) {
            val pair = row.toArray()
            if (pair.size == 2 && pair[0].distance <= 64f && pair[0].distance < 0.75f * pair[1].distance) {
                accepted[pair[0].queryIdx] = pair[0]
            }
        }
        return accepted
    }

    private fun coversTarget(points: List<Point>, crop: Rect2d, minimum: Int): Boolean {
        val inside = points.filter {
            it.x >= crop.x && it.x <= crop.x + crop.width && it.y >= crop.y && it.y <= crop.y + crop.height
        }
        if (inside.size < minimum) return false
        val cells = inside.map {
            min(2, ((it.x - crop.x) * 3 / crop.width).toInt()) +
                3 * min(2, ((it.y - crop.y) * 3 / crop.height).toInt())
        }.toSet()
        if (cells.size < 5) return false
        val spanX = (inside.maxOf { it.x } - inside.minOf { it.x }) / crop.width
        val spanY = (inside.maxOf { it.y } - inside.minOf { it.y }) / crop.height
        if (spanX < 0.4 || spanY < 0.4) return false
        val integerPoints = MatOfPoint(*inside.toTypedArray())
        val hull = MatOfInt()
        try {
            Imgproc.convexHull(integerPoints, hull)
            val outline = hull.toArray().map { inside[it] }
            return signedArea(outline) / (crop.width * crop.height) >= 0.12
        } finally {
            hull.release()
            integerPoints.release()
        }
    }

    private fun plausibleQuad(
        points: List<Point>, anchor: Reference, width: Int, height: Int, expectedScale: Float,
    ): Boolean {
        if (points.size != 4 || points.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        val area = signedArea(points)
        val relativeArea = area / (anchor.crop.width * anchor.crop.height) *
            (anchor.width.toDouble() * anchor.height) / (width.toDouble() * height)
        // Compare geometric scale with the camera zoom relative to the locked frame.
        // A legitimate 3x zoom expands area ninefold before this normalization.
        val residualArea = relativeArea / (expectedScale.toDouble() * expectedScale)
        if (residualArea < 0.3 || residualArea > 5.5) return false
        val centerX = points.sumOf { it.x } / (4 * width)
        val centerY = points.sumOf { it.y } / (4 * height)
        if (centerX !in -0.25..1.25 || centerY !in -0.25..1.25) return false
        val edges = DoubleArray(4)
        for (i in 0..3) {
            val a = points[i]
            val b = points[(i + 1) % 4]
            val c = points[(i + 2) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val nextX = c.x - b.x
            val nextY = c.y - b.y
            edges[i] = hypot(dx, dy)
            val cross = dx * nextY - dy * nextX
            if (edges[i] < 12 || cross <= 0 || cross / (edges[i] * hypot(nextX, nextY)) < 0.12) return false
        }
        return max(edges[0], edges[2]) / min(edges[0], edges[2]) <= 2.5 &&
            max(edges[1], edges[3]) / min(edges[1], edges[3]) <= 2.5
    }

    private fun rmsError(projected: Array<Point>, observed: List<Point>, indices: List<Int>): Double =
        sqrt(indices.sumOf {
            val dx = projected[it].x - observed[it].x
            val dy = projected[it].y - observed[it].y
            dx * dx + dy * dy
        } / indices.size)

    private fun rectangleCorners(rect: Rect2d): List<Point> = listOf(
        Point(rect.x, rect.y), Point(rect.x + rect.width, rect.y),
        Point(rect.x + rect.width, rect.y + rect.height), Point(rect.x, rect.y + rect.height),
    )

    private fun signedArea(points: List<Point>): Double = points.indices.sumOf {
        val next = points[(it + 1) % points.size]
        points[it].x * next.y - next.x * points[it].y
    } * 0.5

    private fun grayscale(bitmap: Bitmap): Mat {
        val rgba = Mat()
        val gray = Mat()
        var copy: Bitmap? = null
        try {
            val input = if (bitmap.config == Bitmap.Config.ARGB_8888 || bitmap.config == Bitmap.Config.RGB_565) {
                bitmap
            } else {
                requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)).also { copy = it }
            }
            Utils.bitmapToMat(input, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val scale = min(1.0, 768.0 / max(gray.cols(), gray.rows()))
            if (scale < 1.0) {
                Imgproc.resize(gray, gray, Size((gray.cols() * scale).roundToInt().toDouble(),
                    (gray.rows() * scale).roundToInt().toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            }
            return gray
        } catch (error: Throwable) {
            gray.release()
            throw error
        } finally {
            rgba.release()
            copy?.recycle()
        }
    }

    private fun usable(bitmap: Bitmap): Boolean = !bitmap.isRecycled && bitmap.width >= 64 && bitmap.height >= 64

    private fun validCrop(crop: CompositionCrop): Boolean =
        listOf(crop.left, crop.top, crop.right, crop.bottom).all { it.isFinite() && it in 0f..1f } &&
            crop.right > crop.left && crop.bottom > crop.top

    fun reset() {
        reference?.gray?.release()
        reference?.descriptors?.release()
        reference = null
        flow?.gray?.release()
        flow = null
        trackedFrames = 0
    }

    override fun close() {
        if (closed) return
        reset()
        orb.clear()
        matcher.clear()
        closed = true
    }
}
