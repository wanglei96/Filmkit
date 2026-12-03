package com.filmkit.app.camera

import com.filmkit.app.ui.ENGINE_SLOT
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetLibraryTest {
    private val display = BuiltinPresets.parse(File("src/main/assets/presets/builtin.json").readText())
    private val camera = BuiltinPresets.parse(File("src/main/assets/presets/camera.json").readText())
    private val m9 = camera.first { it.id == "builtin_leica_m9" }

    @Test
    fun galleryUsesCurrentM9NameGroupAndDisplayAdjustments() {
        val saved = m9.copy(name = "我的 M9", group = "常用", slots = m9.slots + (66 to -0.8))
        val library = galleryPresetList(applyBuiltinOverrides(camera, mapOf(m9.id to saved)), display)
        val p = library.presets.first { it.id == m9.id }

        assertEquals("我的 M9", p.name)
        assertEquals("常用", p.group)
        assertEquals(-0.8, p.slots.getValue(66), 0.0)
        assertEquals("leica_m9_ccd", p.lutId)
        assertFalse(p.slots.containsKey(ENGINE_SLOT))
        assertTrue(display.first { it.id == m9.id }.slots.containsKey(26))
        assertFalse(p.slots.containsKey(26))
        assertTrue(p.slots[0] != m9.slots[0])
        assertNull(p.capture.digital)
        assertTrue(library.canApply(p))
        assertTrue(library.notice(p)!!.startsWith("相册版"))
    }

    @Test
    fun rawOnlyRecipesStayVisibleWithoutAFalseApplyAction() {
        val gold = camera.first { it.id == "builtin_kodak_g200" }
        val dngOnly = m9.copy(id = "custom_digital", source = PRESET_SOURCE_USER)
        val digitalWithStyle = dngOnly.copy(id = "custom_vignette", slots = dngOnly.slots + (66 to -0.4))
        val library = galleryPresetList(listOf(gold, dngOnly, digitalWithStyle), display)
        val (goldRow, dngRow, styledRow) = library.presets

        assertEquals(gold.id, goldRow.id)
        assertFalse(library.canApply(goldRow))
        assertFalse(library.canApply(dngRow))
        assertEquals(emptyMap<Int, Double>(), dngRow.slots)
        assertTrue(library.canApply(styledRow))
        assertEquals(mapOf(66 to -0.4), styledRow.slots)
    }

    @Test
    fun savedOrderSurvivesRenameRestoreAndDeletionInBothLists() {
        val gold = camera.first { it.id == "builtin_kodak_g200" }
        val custom = EditorPreset(id = "p_custom", name = "自定义")
        val original = listOf(CAMERA_STANDARD_PRESET, custom, m9, gold)
        assertEquals(original, orderPresets(original, emptyList()))

        val saved = movePreset(original.map { it.id }, from = 3, to = 0)
        val renamed = m9.copy(name = "已改名")
        val edited = orderPresets(listOf(custom, CAMERA_STANDARD_PRESET, renamed, gold), saved)
        assertEquals(saved, edited.map { it.id })
        assertEquals(saved, galleryPresetList(edited, display).presets.map { it.id })
        val restored = orderPresets(listOf(CAMERA_STANDARD_PRESET, custom, m9, gold), saved)
        assertEquals(saved, restored.map { it.id })
        assertEquals(m9.name, galleryPresetList(restored, display).presets.first { it.id == m9.id }.name)

        val newPreset = EditorPreset(id = "p_new", name = "新增")
        val afterDeletion = orderPresets(
            listOf(newPreset, CAMERA_STANDARD_PRESET, m9, gold, gold),
            saved + gold.id,
        )
        assertEquals(listOf(gold.id, CAMERA_STANDARD_PRESET.id, m9.id, newPreset.id), afterDeletion.map { it.id })
        assertEquals(afterDeletion.map { it.id }, galleryPresetList(afterDeletion, display).presets.map { it.id })
    }
}
