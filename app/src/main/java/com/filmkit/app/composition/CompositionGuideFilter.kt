package com.filmkit.app.composition

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class CompositionSuggestion(
    val crop: CompositionCrop,
    val sampledAtMs: Long,
    val scoreGain: Float,
) {
    val canReframe: Boolean
        get() = scoreGain > 0f && (crop.left > 0f || crop.top > 0f || crop.right < 1f || crop.bottom < 1f)
}

/** Policy thresholds are in GAIC's rating units, not calibrated probabilities. */
internal class CompositionGuideFilter {
    private var previous: CompositionCrop? = null
    private var consecutive = 0
    var awaitingConfirmation = false
        private set

    fun reset() {
        previous = null
        consecutive = 0
        awaitingConfirmation = false
    }

    fun accept(
        scores: CompositionScores,
        sampledAtMs: Long,
        nowMs: Long,
        sceneChange: Float,
        subject: Pair<Float, Float>?,
    ): CompositionSuggestion? {
        if (nowMs - sampledAtMs !in 0..MAX_AGE_MS || !sceneChange.isFinite() || sceneChange > 0.10f ||
            !scores.baselineScore.isFinite()
        ) {
            reset()
            return null
        }
        val bestCrop = scores.crops.filter { crop ->
            val width = crop.right - crop.left
            val height = crop.bottom - crop.top
            crop.score.isFinite() && crop.left >= 0f && crop.top >= 0f &&
                crop.right <= 1f && crop.bottom <= 1f &&
                width in 0.24f..1f && height in 0.24f..1f &&
                abs(width - height) < 0.02f &&
                (subject == null || containsSubject(crop, subject))
        }.maxByOrNull { it.score }
        val best = bestCrop?.takeIf {
            it.score - scores.baselineScore >= MINIMUM_SCORE_GAIN
        }
            ?: CompositionCrop(0f, 0f, 1f, 1f, scores.baselineScore)
        val last = previous
        consecutive = if (last != null && overlap(last, best) >= 0.75f) consecutive + 1 else 1
        // Keep the selected model crop intact. Averaging differently scored boxes can
        // invent a crop the model has never evaluated.
        previous = best
        // Show the first complete search promptly. Large changes to an already
        // assessed scene need one independent confirmation to avoid flicker.
        awaitingConfirmation = last != null && overlap(last, best) < 0.75f && consecutive < 2
        return if (!awaitingConfirmation) {
            CompositionSuggestion(best, sampledAtMs, best.score - scores.baselineScore)
        } else null
    }

    private fun containsSubject(crop: CompositionCrop, subject: Pair<Float, Float>): Boolean {
        val marginX = (crop.right - crop.left) * 0.04f
        val marginY = (crop.bottom - crop.top) * 0.04f
        return subject.first in (crop.left + marginX)..(crop.right - marginX) &&
            subject.second in (crop.top + marginY)..(crop.bottom - marginY)
    }

    private fun overlap(a: CompositionCrop, b: CompositionCrop): Float {
        val intersection = max(0f, min(a.right, b.right) - max(a.left, b.left)) *
            max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val area = (a.right - a.left) * (a.bottom - a.top) +
            (b.right - b.left) * (b.bottom - b.top) - intersection
        return if (area > 0f) intersection / area else 0f
    }

    companion object {
        // Allows a full multi-subject search and a short confirmation window.
        // Capture still requires new tracked frames through the guide's 500 ms limit.
        const val MAX_AGE_MS = 5000L
        const val MINIMUM_SCORE_GAIN = .35f
    }
}
