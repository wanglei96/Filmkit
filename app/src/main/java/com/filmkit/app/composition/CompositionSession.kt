package com.filmkit.app.composition

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import com.filmkit.app.EngineBridge
import com.filmkit.app.camera.CompositionCameraState
import com.filmkit.app.kv
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Main owns scheduling. One worker owns inference and the frozen scene tracker. */
internal class CompositionSession(
    context: Context,
    private val view: () -> SurfaceView?,
    private val frameKey: () -> String?,
    private val frameTime: () -> Long,
    private val subject: () -> Pair<Float, Float>?,
    private val allowed: () -> Boolean,
    private val cancelGeneration: () -> Long,
    private val camera: () -> CompositionCameraState,
    private val clampZoom: (Float) -> Float,
    private val zoomTo: (Float) -> Unit,
    private val capture: () -> Boolean,
    private val onGuidance: (CompositionGuidance) -> Unit,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("CompositionInfer", android.os.Process.THREAD_PRIORITY_BACKGROUND)
        .apply { start() }
    private val worker = Handler(thread.looper)
    private val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val filter = CompositionGuideFilter()
    @Volatile private var active = false
    @Volatile private var closed = false
    @Volatile private var epoch = 0L
    private var inFlight = false
    private var locking = false
    private var key: String? = null
    private var bitmap: Bitmap? = null
    private var proposalBitmap: Bitmap? = null
    private var proposal: CompositionSuggestion? = null
    private var proposalKey: String? = null
    private var proposalId = 0L
    private var lastRequest = 0L
    private var lastTrackingAt = 0L
    private var motionUntil = 0L
    private var holdUntil = 0L
    private var failures = 0
    private var completed = 0
    private var guide: CompositionCaptureGuide? = null
    private var lockedConfiguration = ""
    private var lockedZoomEquiv = 1f
    private var expectedGeneration = 0L
    private var lockedCancelGeneration = 0L
    private var loggedStage: CompositionStage? = null
    // Worker-owned resources.
    private var model: GaicCompositionModel? = null
    private var subjectDetector: CompositionSubjectDetector? = null
    private var tracker: CompositionTargetTracker? = null
    private var previousSignature: FloatArray? = null
    private var signatureKey: String? = null
    private var signatureEpoch = -1L

    private val motion = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            if (sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) > 0.35f) {
                val now = SystemClock.elapsedRealtime()
                if (guide == null && !locking && now >= motionUntil) {
                    epoch++
                    clearProposal()
                }
                motionUntil = now + 300L
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active || closed) return
            if (!allowed()) {
                cancel()
                main.postDelayed(this, 40L)
                return
            }
            val now = SystemClock.elapsedRealtime()
            val state = camera()
            val nextKey = frameKey()
            if (guide != null || locking) {
                if (state.configurationKey != lockedConfiguration || state.viewGeneration != expectedGeneration ||
                    cancelGeneration() != lockedCancelGeneration) {
                    cancel("构图已取消")
                } else if (guide != null && now - lastTrackingAt > 650L) {
                    applyAction(guide!!.missing(now))
                }
            } else {
                if (key != nextKey) {
                    key = nextKey
                    clearProposal()
                    lastRequest = 0L
                    failures = 0
                }
                if (proposal != null && now - proposal!!.sampledAtMs > CompositionGuideFilter.MAX_AGE_MS) {
                    clearProposal()
                }
            }
            val interval = if (guide == null) 333L else 120L
            val canAnalyze = guide != null || now >= motionUntil
            if (nextKey != null && state.ready && canAnalyze && !locking && !inFlight &&
                now >= holdUntil && now - lastRequest >= interval
            ) copyFrame(nextKey, now)
            main.postDelayed(this, 40L)
        }
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        cancel()
        main.removeCallbacks(tick)
        sensors.unregisterListener(motion)
        if (value) {
            failures = 0
            sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
                sensors.registerListener(motion, it, SensorManager.SENSOR_DELAY_GAME, main)
            }
            main.post(tick)
        }
    }

    /** One explicit start arms exactly one photograph. A new scene requires another start. */
    fun startGuidedCapture(displayedProposalId: Long) {
        val selected = proposal
        val reference = proposalBitmap
        val now = SystemClock.elapsedRealtime()
        val state = camera()
        val rejection = when {
            !active || !allowed() || closed -> "inactive"
            guide != null || locking -> "busy"
            selected == null || reference == null -> "no_proposal"
            displayedProposalId != proposalId -> "proposal_changed"
            !state.ready -> "camera_not_ready"
            now < motionUntil -> "moving"
            proposalKey != frameKey() -> "view_changed"
            now - selected.sampledAtMs !in 0..CompositionGuideFilter.MAX_AGE_MS -> "stale"
            else -> null
        }
        EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.start",
            kv("accepted" to (rejection == null), "reason" to rejection,
                "generation" to state.viewGeneration, "proposalId" to proposalId,
                "displayedProposalId" to displayedProposalId, "crop" to selected?.crop?.toString(),
                "ageMs" to selected?.let { now - it.sampledAtMs }))
        if (rejection != null) {
            if (active && !closed && guide == null && !locking) {
                onGuidance(CompositionGuidance(corners = selected?.crop?.corners().orEmpty(),
                    message = "请保持手机稳定，建议就绪后再开始", canStart = selected != null,
                    proposalId = proposalId))
            }
            return
        }
        checkNotNull(selected)
        checkNotNull(reference)
        proposalBitmap = null
        proposal = null
        proposalKey = null
        epoch++
        val requestEpoch = epoch
        locking = true
        lockedConfiguration = state.configurationKey
        lockedZoomEquiv = state.zoomEquiv
        expectedGeneration = state.viewGeneration
        lockedCancelGeneration = cancelGeneration()
        holdUntil = 0L
        onGuidance(CompositionGuidance(CompositionStage.LOCKING, selected.crop.corners(), "正在锁定目标"))
        worker.post {
            var locked = false
            var failure: String? = null
            try {
                if (!closed && active && epoch == requestEpoch) {
                    val targetTracker = tracker ?: CompositionTargetTracker().also { tracker = it }
                    locked = targetTracker.lock(reference, selected.crop)
                }
            } catch (error: Exception) {
                failure = error.toString()
            } catch (error: LinkageError) {
                failure = error.toString()
            } finally {
                reference.recycle()
            }
            main.post {
                if (closed || epoch != requestEpoch) return@post
                if (!active || !allowed()) {
                    cancel()
                    return@post
                }
                locking = false
                if (locked) {
                    guide = CompositionCaptureGuide()
                    loggedStage = null
                    lastTrackingAt = SystemClock.elapsedRealtime()
                    EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.lock",
                        kv("crop" to selected.crop.toString(), "zoomEquiv" to state.zoomEquiv))
                } else {
                    cancel("目标细节不足，请换个取景区域")
                    EngineBridge.nativeAppendLog(EngineBridge.LEVEL_WARN, "app", "composition.lock_failed",
                        kv("error" to failure))
                }
            }
        }
    }

    fun cancel(message: String? = null) {
        if (guide != null || locking) {
            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.cancel",
                kv("reason" to (message ?: "interaction_or_visibility"), "stage" to loggedStage?.name,
                    "epoch" to epoch, "generation" to expectedGeneration))
        }
        epoch++
        guide = null
        locking = false
        lastRequest = 0L
        holdUntil = if (message == null) 0L else SystemClock.elapsedRealtime() + 1500L
        clearProposal()
        worker.post {
            tracker?.reset()
            previousSignature = null
            signatureKey = null
        }
        if (message != null) onGuidance(CompositionGuidance(CompositionStage.FAILED, message = message))
    }

    private fun clearProposal() {
        filter.reset()
        proposal = null
        proposalKey = null
        proposalBitmap?.recycle()
        proposalBitmap = null
        if (guide == null && !locking && SystemClock.elapsedRealtime() >= holdUntil) {
            onGuidance(CompositionGuidance())
        }
    }

    private fun applyAction(action: CompositionGuideAction) {
        onGuidance(action.guidance)
        if (loggedStage != action.guidance.stage) {
            loggedStage = action.guidance.stage
            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.stage",
                kv("stage" to action.guidance.stage.name, "message" to action.guidance.message,
                    "zoomEquiv" to action.guidance.zoomEquiv, "corners" to action.guidance.corners.toString()))
        }
        action.zoomTo?.let { target ->
            zoomTo(target)
            expectedGeneration = camera().viewGeneration
            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.zoom",
                kv("equiv" to target, "generation" to expectedGeneration))
        }
        if (action.capture) {
            // Disarm before entering the ordinary shutter path, even if it rejects the request.
            val currentGuide = guide
            guide = null
            epoch++
            val accepted = allowed() && cancelGeneration() == lockedCancelGeneration && capture()
            holdUntil = SystemClock.elapsedRealtime() + 2000L
            onGuidance(if (accepted) action.guidance else currentGuide!!.captureRejected().guidance)
            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.capture",
                kv("accepted" to accepted))
            worker.post { tracker?.reset() }
        } else if (action.guidance.stage == CompositionStage.FAILED) {
            cancel(action.guidance.message)
        }
    }

    private fun copyFrame(sourceKey: String, requestedAt: Long) {
        val surfaceView = view() ?: return
        if (!surfaceView.holder.surface.isValid || surfaceView.width <= 0 || surfaceView.height <= 0) return
        val scale = minOf(1f, 512f / maxOf(surfaceView.width, surfaceView.height))
        val width = (surfaceView.width * scale).roundToInt().coerceAtLeast(1)
        val height = (surfaceView.height * scale).roundToInt().coerceAtLeast(1)
        var target = bitmap
        if (target == null || target.width != width || target.height != height) {
            target?.recycle()
            target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap = target
        }
        val frame = target
        val requestEpoch = epoch
        val presentedAt = frameTime()
        val selectedSubject = subject()
        val tracking = guide != null
        val cameraState = camera()
        val trackingScale = if (tracking) cameraState.zoomEquiv / lockedZoomEquiv else 1f
        val minimumSide = (cameraState.zoomEquiv / clampZoom(cameraState.zoomEquiv * 4f)).coerceIn(.25f, 1f)
        lastRequest = requestedAt
        inFlight = true
        try {
            PixelCopy.request(surfaceView, frame, { result ->
                val copiedAt = SystemClock.elapsedRealtime()
                if (!valid(requestEpoch, sourceKey)) {
                    finishFrame()
                } else if (result != PixelCopy.SUCCESS) {
                    fail("copy", "PixelCopy=$result")
                    finishFrame()
                } else {
                    worker.post {
                        try {
                            if (!valid(requestEpoch, sourceKey)) {
                                main.post { finishFrame() }
                                return@post
                            }
                            val startedAt = SystemClock.elapsedRealtime()
                            if (tracking) {
                                val found = tracker?.track(frame, trackingScale)
                                val endedAt = SystemClock.elapsedRealtime()
                                main.post {
                                    if (valid(requestEpoch, sourceKey)) {
                                        val state = camera()
                                        val now = SystemClock.elapsedRealtime()
                                        lastTrackingAt = now
                                        guide?.let { current ->
                                            applyAction(current.step(found, presentedAt, now, state.zoomEquiv,
                                                state.ready && state.settled, now >= motionUntil, clampZoom))
                                        }
                                        if (++completed % 10 == 0) {
                                            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.track",
                                                kv("copyMs" to copiedAt - requestedAt, "trackMs" to endedAt - startedAt,
                                                    "ageMs" to now - requestedAt, "inliers" to found?.inliers,
                                                    "error" to found?.reprojectionError, "matches" to found?.matches,
                                                    "method" to found?.method, "scale" to trackingScale, "queueDepth" to 1,
                                                    "stage" to loggedStage?.name, "settled" to state.settled,
                                                    "presentAgeMs" to now - presentedAt))
                                        }
                                        failures = 0
                                    }
                                    finishFrame()
                                }
                            } else {
                                val signature = signature(frame)
                                val previous = previousSignature.takeIf {
                                    signatureKey == sourceKey && signatureEpoch == requestEpoch
                                }
                                val change = if (previous == null) 0f else
                                    signature.indices.sumOf { abs(signature[it] - previous[it]).toDouble() }
                                        .toFloat() / signature.size
                                previousSignature = signature
                                signatureKey = sourceKey
                                signatureEpoch = requestEpoch
                                val engine = model ?: GaicCompositionModel(appContext).also { model = it }
                                if (!valid(requestEpoch, sourceKey)) {
                                    main.post { finishFrame() }
                                    return@post
                                }
                                val detector = subjectDetector ?: CompositionSubjectDetector(appContext)
                                    .also { subjectDetector = it }
                                val subjects = detector.detect(frame)
                                val regions = CompositionRegionCandidates.generate(minimumSide, subjects, selectedSubject)
                                val scores = engine.scoreRegions(frame, regions) { valid(requestEpoch, sourceKey) }
                                val endedAt = SystemClock.elapsedRealtime()
                                val reference = frame.copy(Bitmap.Config.ARGB_8888, false)
                                main.post {
                                    if (valid(requestEpoch, sourceKey)) {
                                        val now = SystemClock.elapsedRealtime()
                                        val suggested = if (now >= motionUntil) {
                                            filter.accept(scores, presentedAt, now, change, selectedSubject)
                                        } else {
                                            filter.reset()
                                            null
                                        }
                                        if (suggested == null && filter.awaitingConfirmation) {
                                            // Keep the displayed snapshot until its age limit while
                                            // a different crop awaits confirmation on a new frame.
                                            reference.recycle()
                                        } else {
                                            if (proposal?.crop?.copy(score = 0f) != suggested?.crop?.copy(score = 0f)) {
                                                proposalId++
                                            }
                                            proposalBitmap?.recycle()
                                            proposalBitmap = if (suggested != null) reference else null
                                            proposal = suggested
                                            proposalKey = if (suggested == null) null else sourceKey
                                            if (suggested == null) reference.recycle()
                                            onGuidance(if (suggested == null) CompositionGuidance() else
                                                CompositionGuidance(corners = suggested.crop.corners(),
                                                    message = if (suggested.canReframe) "使用此构图后，跟随拼圆引导"
                                                        else "使用当前构图，保持稳定后自动拍摄", canStart = true,
                                                    proposalId = proposalId))
                                        }
                                        failures = 0
                                        if (++completed <= 30 || completed % 10 == 0) {
                                            EngineBridge.nativeAppendLog(EngineBridge.LEVEL_INFO, "app", "composition.frame",
                                                kv("copyMs" to copiedAt - requestedAt, "inferMs" to endedAt - startedAt,
                                                    "ageMs" to now - requestedAt, "width" to frame.width,
                                                    "presentAgeMs" to now - presentedAt, "height" to frame.height,
                                                    "queueDepth" to 1, "sceneChange" to change,
                                                    "crops" to scores.crops.size, "guide" to (suggested != null),
                                                    "subjects" to subjects.toString(), "minimumSide" to minimumSide,
                                                    "crop" to suggested?.crop?.toString(),
                                                    "bestCrop" to scores.crops.maxByOrNull { it.score }?.toString(),
                                                    "canReframe" to suggested?.canReframe, "proposalId" to proposalId,
                                                    "awaitingConfirmation" to filter.awaitingConfirmation,
                                                    "displayedCrop" to proposal?.crop?.toString(),
                                                    "displayedCanReframe" to proposal?.canReframe,
                                                    "baseline" to scores.baselineScore, "scoreGain" to suggested?.scoreGain))
                                        }
                                    } else reference.recycle()
                                    finishFrame()
                                }
                            }
                        } catch (_: CancellationException) {
                            // A new scene cancels obsolete inference without an error backoff.
                            main.post { finishFrame() }
                        } catch (error: Exception) {
                            main.post {
                                if (!closed && requestEpoch == epoch) fail("inference", error.toString())
                                finishFrame()
                            }
                        } catch (error: LinkageError) {
                            main.post {
                                if (!closed && requestEpoch == epoch) fail("tracking", error.toString())
                                finishFrame()
                            }
                        }
                    }
                }
            }, main)
        } catch (error: IllegalArgumentException) {
            fail("surface", error.toString())
            finishFrame()
        }
    }

    private fun valid(requestEpoch: Long, sourceKey: String): Boolean =
        !closed && active && allowed() && requestEpoch == epoch && frameKey() == sourceKey &&
            (guide == null || cancelGeneration() == lockedCancelGeneration)

    private fun signature(frame: Bitmap): FloatArray = FloatArray(16 * 16) { index ->
        val x = ((index % 16 + 0.5f) * frame.width / 16).toInt().coerceAtMost(frame.width - 1)
        val y = ((index / 16 + 0.5f) * frame.height / 16).toInt().coerceAtMost(frame.height - 1)
        val rgb = frame.getPixel(x, y)
        (0.2126f * ((rgb ushr 16) and 255) + 0.7152f * ((rgb ushr 8) and 255) +
            0.0722f * (rgb and 255)) / 255f
    }

    private fun fail(stage: String, error: String) {
        failures = (failures + 1).coerceAtMost(3)
        lastRequest = SystemClock.elapsedRealtime() + failures * 667L
        if (guide != null || locking) cancel("构图暂时不可用，请重新取景") else clearProposal()
        EngineBridge.nativeAppendLog(EngineBridge.LEVEL_WARN, "app", "composition.failed",
            kv("stage" to stage, "error" to error, "attempt" to failures))
    }

    private fun finishFrame() {
        inFlight = false
        if (closed) {
            bitmap?.recycle()
            bitmap = null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        active = false
        main.removeCallbacks(tick)
        sensors.unregisterListener(motion)
        cancel()
        if (!inFlight) {
            bitmap?.recycle()
            bitmap = null
        }
        worker.post {
            try {
                model?.close()
                subjectDetector?.close()
                tracker?.close()
                model = null
                subjectDetector = null
                tracker = null
            } finally {
                thread.quitSafely()
            }
        }
    }
}
