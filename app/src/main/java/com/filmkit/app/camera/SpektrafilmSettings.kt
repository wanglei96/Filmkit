package com.filmkit.app.camera

import android.content.SharedPreferences
import com.filmkit.app.jsonEscape

internal const val SPEKTRAFILM_VULKAN_PREF = "spektra_vulkan"

data class SpektrafilmSettings(
    val film: String = "kodak_portra_400",
    val paper: String = "kodak_portra_endura",
    val grain: Boolean = false,
    val grainArea: Double = 0.45,
    val grainBlur: Double = 0.8,
    val halation: Double = 0.5,
    val scatter: Double = 0.5,
    val dir: Double = 1.0,
    val printEv: Double = 0.0,
    val scanBlur: Double = 0.0,
    val unsharpRadius: Double = 0.7,
    val unsharpAmount: Double = 0.7,
    val formatMm: Double = 35.0,
) {
    fun nativeOptions() = doubleArrayOf(1.0, if (grain) 1.0 else 0.0, grainArea,
        grainBlur, halation, scatter, dir, printEv, scanBlur, unsharpRadius, unsharpAmount, formatMm)

    fun save(prefs: SharedPreferences) {
        prefs.edit().putString("spektra_film", film).putString("spektra_paper", paper)
            .putBoolean("spektra_grain", grain).apply {
                val values = nativeOptions()
                for (i in 2 until values.size) putFloat("spektra_option_$i", values[i].toFloat())
            }.apply()
    }

    companion object {
        private val optionNames = listOf("grainArea", "grainBlur", "halation", "scatter", "dir",
            "printEv", "scanBlur", "unsharpRadius", "unsharpAmount", "formatMm")
        private val ranges = listOf(0.1..4.0, 0.0..3.0, 0.0..3.0, 0.0..3.0, 0.0..2.0,
            -3.0..3.0, 0.0..3.0, 0.0..3.0, 0.0..2.0, 10.0..100.0)

        fun read(prefs: SharedPreferences): SpektrafilmSettings {
            val defaults = SpektrafilmSettings()
            return fromOptions(
                prefs.getString("spektra_film", defaults.film).orEmpty(),
                prefs.getString("spektra_paper", defaults.paper).orEmpty(),
                prefs.getBoolean("spektra_grain", defaults.grain),
            ) { i, default -> prefs.getFloat("spektra_option_$i", default.toFloat()).toDouble() }
        }

        internal fun fromPreset(raw: Map<*, *>): SpektrafilmSettings? {
            val film = (raw["film"] as? String)?.takeIf { it.isNotBlank() } ?: return null
            val paper = raw["paper"] as? String ?: return null
            return fromOptions(film, paper, raw["grain"] as? Boolean ?: false) { i, default ->
                raw[optionNames[i - 2]] as? Double ?: default
            }
        }

        private fun fromOptions(
            film: String, paper: String, grain: Boolean,
            read: (Int, Double) -> Double,
        ): SpektrafilmSettings {
            val defaults = SpektrafilmSettings().nativeOptions()
            fun value(i: Int): Double = read(i, defaults[i]).takeIf { it.isFinite() }
                ?.coerceIn(ranges[i - 2]) ?: defaults[i]
            return SpektrafilmSettings(film, paper, grain, value(2), value(3), value(4), value(5),
                value(6), value(7), value(8), value(9), value(10), value(11))
        }
    }

    internal fun toPresetJson(): String = buildString {
        append("{\"film\":\"").append(jsonEscape(film)).append("\"")
        append(",\"paper\":\"").append(jsonEscape(paper)).append("\"")
        append(",\"grain\":").append(grain)
        val values = nativeOptions()
        optionNames.forEachIndexed { i, name ->
            append(",\"").append(name).append("\":").append(values[i + 2])
        }
        append('}')
    }
}

data class SpektrafilmRecipe(
    val id: String, val film: String, val filmName: String, val positive: Boolean,
    val paper: String, val paperName: String, val asset: String, val sha256: String,
    val response: String, val responseSha256: String,
    val scanName: String = "",
) {
    val title: String get() = when {
        scanName.isNotEmpty() -> filmName
        positive -> "$filmName · 正片直扫"
        else -> "$filmName / $paperName"
    }
}

// Internal byte arrays are never mutated; captures retain their own recipe and options.
class SpektrafilmCapture(
    val recipe: SpektrafilmRecipe, val settings: SpektrafilmSettings,
    profile: ByteArray, response: ByteArray,
    useVulkan: Boolean = false,
) : CameraRenderCapture(
    EngineScope.SPEKTRAFILM_SLOT, recipe.id, recipe.title, recipe.sha256, recipe.responseSha256,
    profile, response, settings.nativeOptions() + if (useVulkan) 1.0 else 0.0,
    spectralSettings = settings,
)
