package com.filmkit.app.composition

import org.junit.Assert.*
import org.junit.Test

class CompositionCaptureGuideTest {
    private fun target(left: Float = 0.1f, top: Float = 0.1f, size: Float = 0.8f) =
        CompositionTracking(CompositionCrop(left, top, left + size, top + size, 3f).corners(), 25, 30, 0.3f)

    private fun frame(guide: CompositionCaptureGuide, time: Long, tracking: CompositionTracking? = target(),
        zoom: Float = 24f, settled: Boolean = true, still: Boolean = true,
        clamp: (Float) -> Float = { it }, age: Long = 20L) =
        guide.step(tracking, time - age, time, zoom, settled, still, clamp)

    @Test fun guidesOffCenterTargetBeforeZooming() {
        val guide = CompositionCaptureGuide()
        val action = frame(guide, 1000, target(0.3f, 0.1f, 0.6f))
        assertEquals("向右上移动手机，拼成完整圆", action.guidance.message)
        assertFalse(action.guidance.aligned)
        assertNull(action.zoomTo)
        assertFalse(action.capture)
    }

    @Test fun reticleAlignmentUsesCaptureToleranceOnBothAxes() {
        assertTrue(compositionTargetCentered(0.5f, 0.5f))
        assertTrue(compositionTargetCentered(0.549f, 0.451f))
        assertFalse(compositionTargetCentered(0.551f, 0.5f))
        assertFalse(compositionTargetCentered(0.5f, 0.449f))
        assertFalse(compositionTargetCentered(Float.NaN, 0.5f))
    }

    @Test fun centeredCropZoomsThenVerifiesFreshFramesBeforeSingleShot() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..1400L step 100) assertNull(frame(guide, time).zoomTo)
        val zoom = frame(guide, 1500)
        assertEquals(30f, zoom.zoomTo!!, 0.001f)
        assertFalse(zoom.capture)
        assertEquals(CompositionStage.ZOOMING, frame(guide, 1600, zoom = 24f).guidance.stage)
        val full = target(0f, 0f, 1f)
        for (time in 1800L..3000L step 100) {
            assertFalse(frame(guide, time, full, 30f).capture)
        }
        assertTrue(frame(guide, 3100, full, 30f).capture)
        repeat(5) { assertFalse(frame(guide, 3200L + it * 100, full, 30f).capture) }
    }

    @Test fun fullFrameBestCanCaptureWithoutZoom() {
        val guide = CompositionCaptureGuide()
        val suggestion = CompositionGuideFilter().accept(CompositionScores(emptyList(), 3f),
            900, 1000, 0f, null)!!
        assertEquals(0f, suggestion.scoreGain, 0f)
        val full = CompositionTracking(suggestion.crop.corners(), 25, 30, .3f)
        var captures = 0
        for (time in 1000L..2600L step 100) {
            val action = frame(guide, time, full)
            assertNull(action.zoomTo)
            if (action.capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test fun twoAndThreeTimesZoomedTargetsCaptureOnceWhenTheyFillTheView() {
        for (magnification in listOf(2f, 3f)) {
            val guide = CompositionCaptureGuide()
            val size = 1f / magnification
            val inset = (1f - size) / 2f
            val initial = target(inset, inset, size)
            for (time in 1000L..1400L step 100) assertNull(frame(guide, time, initial).zoomTo)
            val zoom = frame(guide, 1500, initial)
            assertEquals(24f * magnification, zoom.zoomTo!!, .001f)
            assertFalse(zoom.capture)
            var captures = 0
            for (time in 1800L..4000L step 100) {
                val action = frame(guide, time, target(0f, 0f, 1f), 24f * magnification)
                assertNull(action.zoomTo)
                if (action.capture) captures++
            }
            assertEquals(1, captures)
        }
    }

    @Test fun cameraMovementRestartsCountdown() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..2000L step 100) assertFalse(frame(guide, time, full).capture)
        assertFalse(frame(guide, 2100, full, still = false).capture)
        for (time in 2200L..3300L step 100) assertFalse(frame(guide, time, full).capture)
        assertTrue(frame(guide, 3400, full).capture)
    }

    @Test fun shortFocusFluctuationPausesCountdownAndRequiresSettledShutter() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..2000L step 100) frame(guide, time, full)
        val waiting = frame(guide, 2100, full, settled = false)
        assertFalse(waiting.capture)
        assertTrue(waiting.guidance.progress > .5f)
        assertFalse(frame(guide, 2200, full).capture)
        assertFalse(frame(guide, 2300, full, settled = false).capture)
        assertFalse(frame(guide, 2400, full).capture)
        assertFalse(frame(guide, 2500, full).capture)
        assertTrue(frame(guide, 2600, full).capture)
    }

    @Test fun extendedFocusFluctuationRestartsCountdown() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..2000L step 100) frame(guide, time, full)
        for (time in 2100L..2600L step 100) assertFalse(frame(guide, time, full, settled = false).capture)
        for (time in 2700L..3800L step 100) assertFalse(frame(guide, time, full).capture)
        assertTrue(frame(guide, 3900, full).capture)
    }

    @Test fun staleFramesCannotTriggerShutter() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..4000L step 100) {
            assertFalse(frame(guide, time, target(0f, 0f, 1f), age = 501).capture)
        }
    }

    @Test fun repeatedFrameDoesNotAdvanceCountdown() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..1200L step 100) assertFalse(frame(guide, time, full, age = time - 900L).capture)
        assertFalse(frame(guide, 1300, full).capture)
    }

    @Test fun trackingGapRestartsCountdownAndLossFails() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..1800L step 100) frame(guide, time, full)
        assertFalse(frame(guide, 2400, full).capture)
        assertFalse(frame(guide, 2600, null).capture)
        val failed = frame(guide, 5200, null)
        assertEquals(CompositionStage.FAILED, failed.guidance.stage)
        assertFalse(frame(guide, 5400, full).capture)
    }

    @Test fun unavailableZoomGuidesMovementWithoutTakingWrongCrop() {
        val guide = CompositionCaptureGuide()
        val action = frame(guide, 1000, clamp = { 24f })
        assertEquals("已到变焦上限，请靠近目标", action.guidance.message)
        assertNull(action.zoomTo)
        assertFalse(action.capture)
    }

    @Test fun zoomSessionRebuildGetsItsFullTimeout() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..1400L step 100) frame(guide, time)
        assertNotNull(frame(guide, 1500).zoomTo)
        assertEquals(CompositionStage.ZOOMING, guide.missing(2200).guidance.stage)
        assertEquals(CompositionStage.ZOOMING, guide.missing(5200).guidance.stage)
        assertEquals(CompositionStage.FAILED, guide.missing(6600).guidance.stage)
    }

    @Test fun missingFirstFrameAfterZoomGetsFreshReacquisitionWindow() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..1400L step 100) frame(guide, time)
        assertNotNull(frame(guide, 1500).zoomTo)
        guide.missing(2200)
        assertEquals(CompositionStage.ZOOMING, frame(guide, 5400, null, 30f).guidance.stage)
        assertEquals(CompositionStage.SETTLING,
            frame(guide, 5500, target(0f, 0f, 1f), 30f).guidance.stage)
        assertEquals(CompositionStage.COUNTDOWN,
            frame(guide, 5600, target(0f, 0f, 1f), 30f).guidance.stage)
    }

    @Test fun skewedTargetAndInvalidGeometryCannotCapture() {
        val guide = CompositionCaptureGuide()
        val skewed = CompositionTracking(listOf(0f to 0f, 1f to 0.2f, 1f to 1f, 0f to 0.8f), 25, 30, 0.2f)
        for (time in 1000L..4000L step 100) assertFalse(frame(guide, time, skewed).capture)
        assertEquals("请摆正手机，对齐目标框", frame(guide, 4200, skewed).guidance.message)
        assertFalse(frame(guide, 4250, skewed).guidance.aligned)
        assertFalse(frame(guide, 4300, skewed.copy(corners = listOf(Float.NaN to 1f))).capture)
    }

    @Test fun onlyLockedReachableAlignedTargetShowsCompletion() {
        assertFalse(CompositionGuidance(corners = target().corners, canStart = true).aligned)
        assertFalse(CompositionGuidance(CompositionStage.LOCKING, target().corners).aligned)
        val guide = CompositionCaptureGuide()
        assertTrue(frame(guide, 1000).guidance.aligned)
        assertTrue(guide.missing(1100).guidance.aligned)
        assertFalse(guide.missing(1500).guidance.aligned)
        assertFalse(frame(CompositionCaptureGuide(), 1000, clamp = { 24f }).guidance.aligned)
    }

    @Test fun acceptedAlignmentHasHysteresisAndRecoversAfterLargeDrift() {
        val guide = CompositionCaptureGuide()
        assertFalse(frame(guide, 1000, target(.17f, .1f)).guidance.aligned)
        assertTrue(frame(guide, 1100, target(.14f, .1f)).guidance.aligned)
        assertTrue(frame(guide, 1200, target(.17f, .1f)).guidance.aligned)
        assertFalse(frame(guide, 1300, target(.19f, .1f)).guidance.aligned)
        assertFalse(frame(guide, 1400, target(.17f, .1f)).guidance.aligned)
    }

    @Test fun zoomPreservesAcceptedAimAndDoesNotCorrectSmallResidualScaleAgain() {
        for (magnification in listOf(1.25f, 2f, 3f)) {
            val guide = CompositionCaptureGuide()
            val size = 1f / magnification
            val initial = target((1f - size) / 2f + .04f, (1f - size) / 2f, size)
            var requested = 0f
            for (time in 1000L..1500L step 100) {
                val action = frame(guide, time, initial)
                action.zoomTo?.let { requested = it }
            }
            assertEquals(24f * magnification, requested, .001f)
            assertEquals(CompositionStage.ZOOMING, frame(guide, 1800, null, requested).guidance.stage)
            var captures = 0
            for (time in 1900L..3800L step 100) {
                val jitter = if (time % 200L == 0L) .006f else -.006f
                val postZoom = target(.04f * magnification + .04f + jitter, .04f, .92f)
                val action = frame(guide, time, postZoom, requested)
                assertNull(action.zoomTo)
                assertTrue(action.guidance.aligned)
                assertNotEquals(CompositionStage.ALIGNING, action.guidance.stage)
                if (action.capture) captures++
            }
            assertEquals(1, captures)
        }
    }

    @Test fun substantialTargetDistanceChangeStillCompletesAutomaticFraming() {
        val guide = CompositionCaptureGuide()
        var zoom = 24f
        for (time in 1000L..1500L step 100) frame(guide, time).zoomTo?.let { zoom = it }
        assertEquals(30f, zoom, .001f)
        var correction: Float? = null
        for (time in 1800L..2300L step 100) {
            frame(guide, time, target(.15f, .15f, .7f), zoom).zoomTo?.let { correction = it }
        }
        assertNotNull(correction)
        assertEquals(30f / .7f, correction!!, .001f)
        var captures = 0
        for (time in 2600L..4400L step 100) {
            val action = frame(guide, time, target(0f, 0f, 1f), correction!!)
            assertNull(action.zoomTo)
            if (action.capture) captures++
        }
        assertEquals(1, captures)
    }

    @Test fun shortTrackingDropoutKeepsReticleAndPausesProgress() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..2000L step 100) frame(guide, time, full)
        val missing = frame(guide, 2100, null)
        assertTrue(missing.guidance.aligned)
        assertFalse(missing.capture)
        assertFalse(frame(guide, 2200, null).capture)
        assertFalse(frame(guide, 2300, full).capture)
        assertTrue(frame(guide, 2500, full).capture)
    }

    @Test fun slowPanWithinEntryToleranceCannotAccumulateStableTime() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..4000L step 100) {
            val drift = ((time - 1000L) / 100L % 12) * .006f
            assertFalse(frame(guide, time, target(drift, 0f, 1f)).capture)
        }
    }

    @Test fun repeatedFocusPulsesCannotCaptureOnOneSettledFrame() {
        val guide = CompositionCaptureGuide()
        val full = target(0f, 0f, 1f)
        for (time in 1000L..5000L step 100) {
            assertFalse(frame(guide, time, full, settled = time % 200L == 0L).capture)
        }
        assertFalse(frame(guide, 5100, full).capture)
        assertTrue(frame(guide, 5200, full).capture)
    }

    @Test fun unstableCameraCannotTriggerPendingZoom() {
        val guide = CompositionCaptureGuide()
        for (time in 1000L..1400L step 100) frame(guide, time)
        val waiting = frame(guide, 1500, settled = false)
        assertNull(waiting.zoomTo)
        assertFalse(waiting.capture)
    }

    @Test fun rejectedCaptureDisarmsGuide() {
        val guide = CompositionCaptureGuide()
        assertEquals(CompositionStage.FAILED, guide.captureRejected().guidance.stage)
        for (time in 1000L..3000L step 100) assertFalse(frame(guide, time).capture)
    }
}
