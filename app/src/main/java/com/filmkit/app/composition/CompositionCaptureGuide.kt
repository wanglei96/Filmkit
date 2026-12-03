package com.filmkit.app.composition

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal enum class CompositionStage { SEARCHING, LOCKING, ALIGNING, ZOOMING, SETTLING, COUNTDOWN, CAPTURED, FAILED }

internal data class CompositionGuidance(
    val stage: CompositionStage = CompositionStage.SEARCHING,
    val corners: List<Pair<Float, Float>> = emptyList(),
    val message: String = "正在寻找构图",
    val progress: Float = 0f,
    val zoomEquiv: Float = 0f,
    val canStart: Boolean = false,
    val aligned: Boolean = false,
    val proposalId: Long = 0L,
)

internal data class CompositionGuideAction(
    val guidance: CompositionGuidance,
    val zoomTo: Float? = null,
    val capture: Boolean = false,
)

/** A locked scene target survives our own zoom. Every shutter decision needs fresh visual evidence. */
internal class CompositionCaptureGuide {
    private var stage = CompositionStage.ALIGNING
    private var stableSince = 0L
    private var stableRunSince = 0L
    private var interruptedAt = 0L
    private var stableCorners: List<Pair<Float, Float>>? = null
    private var targetAligned = false
    private var centerReleaseX = 0.08f
    private var centerReleaseY = 0.08f
    private var levelRelease = 0.09f
    private var lostSince = 0L
    private var zoomAt = 0L
    private var requestedZoom = 0f
    private var zoomCompleted = false
    private var zoomAttempts = 0
    private var previousCorners: List<Pair<Float, Float>>? = null
    private var previousFrameAt = 0L
    private var last = CompositionGuidance(CompositionStage.ALIGNING, message = "正在锁定目标")

    fun step(
        tracking: CompositionTracking?,
        frameAtMs: Long,
        nowMs: Long,
        zoomEquiv: Float,
        cameraSettled: Boolean,
        motionStable: Boolean,
        clampZoom: (Float) -> Float,
    ): CompositionGuideAction {
        if (stage == CompositionStage.CAPTURED || stage == CompositionStage.FAILED) {
            return CompositionGuideAction(last)
        }
        if (stage == CompositionStage.ZOOMING) {
            if (nowMs - zoomAt > 5000L) return fail("变焦未就绪，请重新构图")
            if (abs(zoomEquiv / requestedZoom - 1f) > 0.025f || nowMs - zoomAt < 300L ||
                frameAtMs <= zoomAt || tracking == null
            ) return CompositionGuideAction(last)
            stage = CompositionStage.SETTLING
            zoomCompleted = true
            previousCorners = null
            resetStability()
            lostSince = 0L
        }
        val corners = tracking?.corners
        if (nowMs - frameAtMs !in 0L..500L || frameAtMs <= previousFrameAt || corners == null || corners.size != 4 ||
            corners.any { !it.first.isFinite() || !it.second.isFinite() } ||
            !zoomEquiv.isFinite() || zoomEquiv <= 0f
        ) return missing(nowMs)
        if (previousFrameAt != 0L && frameAtMs - previousFrameAt > 500L) resetStability()
        previousFrameAt = frameAtMs
        lostSince = 0L
        val centerX = corners.sumOf { it.first.toDouble() }.toFloat() / 4f
        val centerY = corners.sumOf { it.second.toDouble() }.toFloat() / 4f
        val width = ((corners[1].first - corners[0].first) + (corners[2].first - corners[3].first)) / 2f
        val height = ((corners[3].second - corners[0].second) + (corners[2].second - corners[1].second)) / 2f
        if (width <= 0f || height <= 0f) return missing(nowMs)
        val geometryStable = previousCorners?.zip(corners)?.all { (a, b) ->
            abs(a.first - b.first) <= 0.025f && abs(a.second - b.second) <= 0.025f
        } ?: false
        previousCorners = corners
        val centered = abs(centerX - 0.5f) <= (if (targetAligned) centerReleaseX else 0.05f) &&
            abs(centerY - 0.5f) <= (if (targetAligned) centerReleaseY else 0.05f)
        val skew = max(max(abs(corners[0].second - corners[1].second),
            abs(corners[3].second - corners[2].second)),
            max(abs(corners[0].first - corners[3].first),
                abs(corners[1].first - corners[2].first)))
        val level = skew <= if (targetAligned) levelRelease else 0.06f
        targetAligned = centered && level
        val scale = sqrt(width * height)
        val desiredZoom = zoomEquiv / scale
        val allowedZoom = clampZoom(desiredZoom)
        if (!allowedZoom.isFinite() || allowedZoom <= 0f) return fail("当前镜头无法完成变焦")
        val frameTolerance = if (zoomCompleted) 0.10f else 0.06f
        val framed = abs(width - 1f) <= frameTolerance && abs(height - 1f) <= frameTolerance
        val reachable = framed || abs(allowedZoom / desiredZoom - 1f) <= 0.025f
        val anchorStable = stableCorners?.zip(corners)?.all { (a, b) ->
            abs(a.first - b.first) <= 0.04f && abs(a.second - b.second) <= 0.04f
        } ?: true
        if (interruptedAt != 0L && nowMs - interruptedAt > 350L) resetStability()
        val stable = targetAligned && motionStable && geometryStable && anchorStable
        if (!targetAligned || !motionStable || !anchorStable) resetStability()
        if (!stable || !cameraSettled) pauseStability(nowMs)
        else {
            if (interruptedAt != 0L && stableSince != 0L) stableSince += nowMs - interruptedAt
            interruptedAt = 0L
            if (stableRunSince == 0L) stableRunSince = nowMs
            if (stableSince == 0L) {
                stableSince = nowMs
                stableCorners = corners
            }
        }

        if (!centered || !level || !reachable) {
            stage = CompositionStage.ALIGNING
            resetStability()
            val instruction = when {
                !centered -> moveInstruction(centerX - 0.5f, centerY - 0.5f)
                !level -> "请摆正手机，对齐目标框"
                desiredZoom > allowedZoom -> "已到变焦上限，请靠近目标"
                else -> "请后退，让目标完整入框"
            }
            return show(stage, corners, instruction, zoomEquiv)
        }
        if (!framed) {
            if (stable && cameraSettled && stableSince != 0L && nowMs - stableSince >= 350L &&
                nowMs - stableRunSince >= 200L
            ) {
                if (zoomAttempts >= 3) return fail("目标仍有偏差，请重新构图")
                zoomAttempts++
                // Preserve the accepted aim through magnification. Minor residual scale
                // errors do not start another zoom or ask the user to align again.
                val magnification = allowedZoom / zoomEquiv
                centerReleaseX = max(0.08f, abs(centerX - 0.5f) * magnification + 0.03f)
                centerReleaseY = max(0.08f, abs(centerY - 0.5f) * magnification + 0.03f)
                levelRelease = max(0.09f, skew * magnification + 0.03f)
                requestedZoom = allowedZoom
                zoomAt = nowMs
                stage = CompositionStage.ZOOMING
                resetStability()
                last = CompositionGuidance(stage, message = "已对准，正在自动变焦", zoomEquiv = allowedZoom,
                    aligned = true)
                return CompositionGuideAction(last, zoomTo = allowedZoom)
            }
            return show(CompositionStage.ALIGNING, corners,
                if (cameraSettled) "已对准，保持稳定以自动变焦" else "已对准，等待对焦与曝光稳定",
                zoomEquiv, aligned = true)
        }
        if (!stable || !cameraSettled) {
            stage = if (zoomCompleted) CompositionStage.SETTLING else CompositionStage.ALIGNING
            return show(stage, corners, if (cameraSettled) "已对准，请保持稳定" else "已对准，等待对焦与曝光稳定",
                zoomEquiv, if (stableSince == 0L) 0f else last.progress, aligned = true)
        }
        stage = CompositionStage.COUNTDOWN
        val progress = ((nowMs - stableSince) / 1200f).coerceIn(0f, 1f)
        if (progress < 1f || nowMs - stableRunSince < 200L) return show(stage, corners, "保持稳定，即将拍摄", zoomEquiv, progress, aligned = true)
        stage = CompositionStage.CAPTURED
        last = CompositionGuidance(stage, corners, "已拍摄", 1f, zoomEquiv, aligned = true)
        return CompositionGuideAction(last, capture = true)
    }

    fun missing(nowMs: Long): CompositionGuideAction {
        if (stage == CompositionStage.CAPTURED || stage == CompositionStage.FAILED) {
            return CompositionGuideAction(last)
        }
        pauseStability(nowMs)
        if (lostSince == 0L) lostSince = nowMs
        if (stage == CompositionStage.ZOOMING && nowMs - zoomAt > 5000L) {
            return fail("变焦未就绪，请重新构图")
        }
        if (stage == CompositionStage.ZOOMING) return CompositionGuideAction(last)
        if (nowMs - lostSince > 2500L) return fail("目标丢失，请重新选择构图")
        if (nowMs - lostSince > 350L) {
            stage = if (zoomCompleted) CompositionStage.SETTLING else CompositionStage.ALIGNING
            last = last.copy(stage = stage, corners = emptyList(), message = "保持稳定，等待目标跟踪恢复",
                progress = 0f, aligned = false)
        }
        return CompositionGuideAction(last)
    }

    private fun resetStability() {
        stableSince = 0L
        stableRunSince = 0L
        interruptedAt = 0L
        stableCorners = null
    }

    private fun pauseStability(nowMs: Long) {
        stableRunSince = 0L
        if (interruptedAt == 0L) interruptedAt = nowMs
        if (nowMs - interruptedAt > 350L) resetStability()
    }

    fun captureRejected(): CompositionGuideAction = fail("拍摄未开始，请重试")

    private fun fail(message: String): CompositionGuideAction {
        stage = CompositionStage.FAILED
        last = CompositionGuidance(stage, message = message)
        return CompositionGuideAction(last)
    }

    private fun show(stage: CompositionStage, corners: List<Pair<Float, Float>>, message: String,
        zoom: Float, progress: Float = 0f, aligned: Boolean = false): CompositionGuideAction {
        this.stage = stage
        last = CompositionGuidance(stage, corners, message, progress, zoom, aligned = aligned)
        return CompositionGuideAction(last)
    }

    private fun moveInstruction(x: Float, y: Float): String {
        val horizontal = if (abs(x) <= 0.05f) "" else if (x > 0f) "右" else "左"
        val vertical = if (abs(y) <= 0.05f) "" else if (y > 0f) "下" else "上"
        return "向${horizontal}${vertical}移动手机，拼成完整圆"
    }
}

internal fun compositionTargetCentered(x: Float, y: Float): Boolean =
    abs(x - 0.5f) <= 0.05f && abs(y - 0.5f) <= 0.05f

internal fun CompositionCrop.corners(): List<Pair<Float, Float>> =
    listOf(left to top, right to top, right to bottom, left to bottom)
