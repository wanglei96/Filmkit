package com.filmkit.app.camera

import android.content.SharedPreferences

/** Missing fields follow the camera settings. Each saved value belongs to the preset. */
internal data class CameraPresetCapture(
    val spectral: SpektrafilmSettings? = null,
    val mfnr: Int? = null,
    val hdr: Boolean? = null,
    val digital: DigitalCameraSettings? = null,
) {
    val isEmpty: Boolean get() = spectral == null && mfnr == null && hdr == null && digital == null

    fun spectralOf(prefs: SharedPreferences): SpektrafilmSettings = spectral ?: SpektrafilmSettings.read(prefs)
    fun digitalOf(prefs: SharedPreferences): DigitalCameraSettings = digital ?: DigitalCameraSettings.read(prefs)
    fun mfnrOf(prefs: SharedPreferences): Int = mfnr ?: prefs.getInt("mfnr", 1).coerceIn(0, 2)
    fun hdrOf(prefs: SharedPreferences): Boolean = hdr ?: prefs.getBoolean("hdr_gainmap", false)

    fun toJson(): String = buildList {
        spectral?.let { add("\"spektrafilm\":${it.toPresetJson()}") }
        digital?.let { add("\"digital\":${it.toPresetJson()}") }
        mfnr?.let { add("\"mfnr\":$it") }
        hdr?.let { add("\"hdr\":$it") }
    }.joinToString(",", "{", "}")

    companion object {
        fun fromJson(raw: Map<*, *>): CameraPresetCapture = CameraPresetCapture(
            spectral = (raw["spektrafilm"] as? Map<*, *>)?.let(SpektrafilmSettings::fromPreset),
            mfnr = (raw["mfnr"] as? Double)?.takeIf { it == 0.0 || it == 1.0 || it == 2.0 }?.toInt(),
            hdr = raw["hdr"] as? Boolean,
            digital = (raw["digital"] as? Map<*, *>)?.let(DigitalCameraSettings::fromPreset),
        )
    }
}
