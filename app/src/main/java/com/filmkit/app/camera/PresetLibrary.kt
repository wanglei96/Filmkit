package com.filmkit.app.camera

import android.content.SharedPreferences
import com.filmkit.app.jsonEscape
import com.filmkit.app.ui.ENGINE_SLOT

internal object PresetOrder {
    const val KEY = "preset_order_v1"

    fun load(prefs: SharedPreferences): List<String> =
        runCatching { MiniJson.parse(prefs.getString(KEY, null) ?: "[]") as? List<*> }
            .getOrNull()?.filterIsInstance<String>().orEmpty()

    fun save(prefs: SharedPreferences, ids: List<String>) {
        val json = ids.distinct().joinToString(",", "[", "]") { "\"${jsonEscape(it)}\"" }
        prefs.edit().putString(KEY, json).apply()
    }
}

internal fun isPresetLibraryChange(key: String?): Boolean =
    key == null || key == PRESET_KEY || key == BuiltinOverrides.KEY || key == PresetOrder.KEY

/** Remember the user's order by ID. New entries follow the existing order. */
internal fun orderPresets(presets: List<EditorPreset>, order: List<String>): List<EditorPreset> {
    val remaining = presets.distinctBy { it.id }.associateBy { it.id }.toMutableMap()
    return order.mapNotNull { remaining.remove(it) } + remaining.values
}

internal fun movePreset(ids: List<String>, from: Int, to: Int): List<String> =
    ids.toMutableList().apply { if (from in indices && to in indices) add(to, removeAt(from)) }

internal enum class GalleryPresetMode(val notice: String) {
    DISPLAY_VERSION("相册版 · 使用 LUT，拍照的 RAW 配方仅在拍摄时生效"),
    STYLE_ONLY("相册仅套用可用的风格参数，RAW 配方仅在拍摄时生效"),
    CAMERA_ONLY("仅拍摄可用 · 需要 RAW"),
}

internal data class GalleryPresetList(
    val presets: List<EditorPreset>,
    private val modes: Map<String, GalleryPresetMode>,
) {
    fun canApply(preset: EditorPreset): Boolean = modes[preset.id] != GalleryPresetMode.CAMERA_ONLY
    fun notice(preset: EditorPreset): String? =
        modes[preset.id]?.notice ?: presetScopeNotice(preset, PresetScene.EDITOR)
}

/** The camera owns preset identity; the gallery can only apply styles to already rendered RGB. */
internal fun galleryPresetList(camera: List<EditorPreset>, displayFactory: List<EditorPreset>): GalleryPresetList {
    val displayById = displayFactory.associateBy { it.id }
    val modes = mutableMapOf<String, GalleryPresetMode>()
    val gallery = camera.map { preset ->
        val engine = preset.slots[ENGINE_SLOT]?.toInt() ?: 1
        if (!EngineScope.usesRawProfile(engine)) return@map preset
        val display = displayById[preset.id]?.takeUnless { presetDeletable(preset) }
        // These slots belong to the shared display style pass. RAW exposure/WB, profile levels,
        // and spectral parameters have no equivalent operation on an already rendered photo.
        val sharedSlots = if (engine == EngineScope.DIGITAL_SLOT) EngineScope.DIGITAL_STYLE_SLOTS else emptySet()
        val style = preset.slots.filterKeys { it in sharedSlots }
        // A missing shared slot means it is at its default in the saved digital recipe.
        // Do not resurrect the old LUT recipe's grain, vignette or other shared controls.
        val displaySlots = display?.slots.orEmpty().filterKeys {
            it !in sharedSlots && PresetScene.EDITOR in presetSlotScenes(it)
        }
        modes[preset.id] = when {
            display != null -> GalleryPresetMode.DISPLAY_VERSION
            style.isNotEmpty() -> GalleryPresetMode.STYLE_ONLY
            else -> GalleryPresetMode.CAMERA_ONLY
        }
        preset.copy(
            slots = displaySlots + style,
            lutId = display?.lutId,
            lutStrength = display?.lutStrength ?: 1.0,
            capture = CameraPresetCapture(),
        )
    }
    return GalleryPresetList(gallery, modes)
}
