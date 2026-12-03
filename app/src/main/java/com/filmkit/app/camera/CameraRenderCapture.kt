package com.filmkit.app.camera

import android.content.Context
import android.content.SharedPreferences

/** One immutable selection per shutter/preview request, retained by every retry. */
open class CameraRenderCapture(
    val engineSlot: Int,
    val profileId: String,
    val profileTitle: String,
    val profileSha256: String,
    val responseSha256: String,
    profile: ByteArray,
    response: ByteArray,
    options: DoubleArray,
    val spectralSettings: SpektrafilmSettings? = null,
    val digitalSettings: DigitalCameraSettings? = null,
) {
    val profile = profile.copyOf()
    val response = response.copyOf()
    val options = options.copyOf()

    /** Bound once for a still (including retries), separately for each preview frame. */
    internal fun withFrame(meta: RenderClient.RawFrameMeta): CameraRenderCapture =
        if (usesDirectM9Input) {
            require(meta.neutral.size == 3 && meta.neutral.all { it.isFinite() && it > 0f }) {
                "Direct M9 input requires same-frame white balance"
            }
            val settings = digitalSettings
            val frameOptions = if (settings == null || settings.m9Flags == 0) {
                doubleArrayOf(2.0, options[1], options[2]) + identityColorMatrix
            } else {
                doubleArrayOf(3.0, options[1], options[2]) + identityColorMatrix +
                    doubleArrayOf(settings.m9Flags.toDouble(), settings.m9SharpeningLevel.toDouble(),
                        meta.sensorIso.toDouble())
            }
            CameraRenderCapture(engineSlot, profileId, profileTitle, profileSha256, responseSha256,
                profile, response, frameOptions,
                spectralSettings, digitalSettings)
        } else this

    private val usesDirectM9Input: Boolean
        get() = engineSlot == EngineScope.DIGITAL_SLOT && M9ColorTransform.isFirmware(profile)

    /** RAW reconstruction already applies WB. Preserve camera RGB up to the M9 DSP.
     * Both the source CCM and target inverse must be identity, including every retry.
     * This is PC's direct-camera boundary without PC's optional shared PGTM.
     */
    internal fun inputColorMatrix(source: FloatArray): FloatArray =
        if (usesDirectM9Input) identityColorMatrix.map { it.toFloat() }.toFloatArray() else source

    private companion object {
        val identityColorMatrix = doubleArrayOf(1.0,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
    }
}

internal object CameraRenderAssets {
    fun prepare(
        context: Context, slot: Int, capture: CameraPresetCapture,
        prefs: SharedPreferences, useVulkan: Boolean = false,
    ): CameraRenderCapture? = when (slot) {
        EngineScope.SPEKTRAFILM_SLOT -> SpektrafilmAssets.prepare(context, capture.spectralOf(prefs), useVulkan)
        EngineScope.DIGITAL_SLOT -> DigitalCameraAssets.prepare(context, capture.digitalOf(prefs))
        else -> null
    }

    fun matches(cached: CameraRenderCapture, slot: Int, capture: CameraPresetCapture, prefs: SharedPreferences): Boolean =
        cached.engineSlot == slot && when (slot) {
            EngineScope.SPEKTRAFILM_SLOT -> cached.spectralSettings == capture.spectralOf(prefs)
            EngineScope.DIGITAL_SLOT -> cached.digitalSettings == capture.digitalOf(prefs)
            else -> false
        }
}
