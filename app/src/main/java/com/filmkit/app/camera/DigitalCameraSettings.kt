package com.filmkit.app.camera

import android.content.SharedPreferences
import com.filmkit.app.jsonEscape

/** Sharpening radius is measured at a 4000-pixel long edge. Native scales it to the output. */
data class DigitalCameraSettings(
    val id: String = "leica_m9",
    val sharpRadius: Double = 0.7,
    val sharpAmount: Double = 0.35,
    val saturation: Int = 2,
    val contrast: Int = 2,
    val m9Sharpening: Boolean = false,
    val m9SharpeningLevel: Int = 2,
    val m9WhiteBalance: Boolean = false,
    val m9ExposureNormalization: Boolean = false,
    val m9HighlightClipping: Boolean = false,
) {
    fun nativeOptions(): DoubleArray = doubleArrayOf(1.0, sharpRadius, sharpAmount)

    internal val m9Flags: Int
        get() = (if (m9Sharpening) 1 else 0) or (if (m9WhiteBalance) 2 else 0) or
            (if (m9ExposureNormalization) 4 else 0) or (if (m9HighlightClipping) 8 else 0)

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString("digital_profile", id)
            .putFloat("digital_sharp_radius", sharpRadius.toFloat())
            .putFloat("digital_sharp_amount", sharpAmount.toFloat())
            .putInt("digital_saturation", saturation)
            .putInt("digital_contrast", contrast)
            .putBoolean("digital_m9_sharpening", m9Sharpening)
            .putInt("digital_m9_sharpening_level", m9SharpeningLevel)
            .putBoolean("digital_m9_white_balance", m9WhiteBalance)
            .putBoolean("digital_m9_exposure_normalization", m9ExposureNormalization)
            .putBoolean("digital_m9_highlight_clipping", m9HighlightClipping).apply()
    }

    internal fun toPresetJson(): String =
        "{\"id\":\"${jsonEscape(id)}\",\"sharpRadius\":$sharpRadius,\"sharpAmount\":$sharpAmount,\"saturation\":$saturation,\"contrast\":$contrast," +
            "\"m9Sharpening\":$m9Sharpening,\"m9SharpeningLevel\":$m9SharpeningLevel," +
            "\"m9WhiteBalance\":$m9WhiteBalance,\"m9ExposureNormalization\":$m9ExposureNormalization," +
            "\"m9HighlightClipping\":$m9HighlightClipping}"

    companion object {
        fun read(prefs: SharedPreferences): DigitalCameraSettings = fromPreset(mapOf(
            "id" to prefs.getString("digital_profile", "leica_m9"),
            "sharpRadius" to prefs.getFloat("digital_sharp_radius", 0.7f).toDouble(),
            "sharpAmount" to prefs.getFloat("digital_sharp_amount", 0.35f).toDouble(),
            "saturation" to prefs.getInt("digital_saturation", 2),
            "contrast" to prefs.getInt("digital_contrast", 2),
            "m9Sharpening" to prefs.getBoolean("digital_m9_sharpening", false),
            "m9SharpeningLevel" to prefs.getInt("digital_m9_sharpening_level", 2),
            "m9WhiteBalance" to prefs.getBoolean("digital_m9_white_balance", false),
            "m9ExposureNormalization" to prefs.getBoolean("digital_m9_exposure_normalization", false),
            "m9HighlightClipping" to prefs.getBoolean("digital_m9_highlight_clipping", false),
        ))

        internal fun fromPreset(raw: Map<*, *>): DigitalCameraSettings {
            val defaults = DigitalCameraSettings()
            fun value(key: String, fallback: Double, range: ClosedFloatingPointRange<Double>) =
                (raw[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }?.coerceIn(range) ?: fallback
            return DigitalCameraSettings(
                (raw["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.id,
                value("sharpRadius", defaults.sharpRadius, 0.0..3.0),
                value("sharpAmount", defaults.sharpAmount, 0.0..2.0),
                value("saturation", defaults.saturation.toDouble(), 0.0..4.0).toInt(),
                value("contrast", defaults.contrast.toDouble(), 0.0..4.0).toInt(),
                raw["m9Sharpening"] == true,
                value("m9SharpeningLevel", 2.0, 0.0..4.0).toInt(),
                raw["m9WhiteBalance"] == true,
                raw["m9ExposureNormalization"] == true,
                raw["m9HighlightClipping"] == true,
            )
        }
    }
}
