package com.filmkit.app.camera

import android.content.SharedPreferences
import com.filmkit.app.ui.CameraPresets
import com.filmkit.app.ui.ENGINE_SLOT_CHOICES
import com.filmkit.app.ui.EngineSlotParam
import com.filmkit.app.ui.FullParamTab
import com.filmkit.app.ui.afterEdit
import com.filmkit.app.ui.CameraParamOverrides
import com.filmkit.app.ui.fullParamSections
import com.filmkit.app.ui.slotActiveInEngine
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class DigitalCameraIntegrationTest {
    private fun prefs(values: MutableMap<String, Any> = mutableMapOf()): SharedPreferences =
        Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString", "getFloat", "getBoolean", "getInt" -> values[args!![0]] ?: args[1]
                "edit" -> {
                    val pending = mutableMapOf<String, Any>()
                    Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)) { editor, action, fields ->
                        when (action.name) {
                            "putString", "putBoolean", "putInt", "putFloat" -> {
                                pending[fields!![0] as String] = requireNotNull(fields[1])
                                editor
                            }
                            "apply" -> { values.putAll(pending); null }
                            else -> error("Unexpected preferences edit: ${action.name}")
                        }
                    }
                }
                else -> error("Unexpected preferences access: ${method.name}")
            }
        } as SharedPreferences

    @Test fun presetRoundTripKeepsDigitalAndSpectralIndependent() {
        val capture = CameraPresetCapture(
            spectral = SpektrafilmSettings(film = "fujifilm_velvia_100", paper = ""),
            digital = DigitalCameraSettings("leica_m9", 1.25, 0.45, saturation = 4, contrast = 0), mfnr = 2, hdr = true,
        )
        val original = EditorPreset("custom", "My camera", slots = mapOf(98 to 3.0), capture = capture)
        val result = presetsFromJson(presetsToJson(listOf(original)))
        assertTrue(result.skipped.toString(), result.skipped.isEmpty())
        assertEquals(original, result.presets.single())
        assertEquals(capture, result.presets.single().capture)
        assertFalse(capture.copy(spectral = null).toJson().contains("spektrafilm"))
    }

    @Test fun m9SwitchesSurvivePreferencesAndRecipeRoundTripAndFreezeAtCapture() {
        val legacy = DigitalCameraSettings.fromPreset(mapOf("id" to "leica_m9", "saturation" to 4))
        assertEquals(0, legacy.m9Flags)
        assertEquals(2, legacy.m9SharpeningLevel)
        val settings = legacy.copy(m9Sharpening = true, m9SharpeningLevel = 0,
            m9WhiteBalance = true, m9HighlightClipping = true)
        val preferences = prefs()
        settings.save(preferences)
        assertEquals(settings, DigitalCameraSettings.read(preferences).copy(
            sharpRadius = settings.sharpRadius, sharpAmount = settings.sharpAmount))
        val preset = EditorPreset("m9", "M9", slots = mapOf(98 to 3.0),
            capture = CameraPresetCapture(digital = settings))
        assertEquals(settings, presetsFromJson(presetsToJson(listOf(preset))).presets.single().capture.digital)
        val profile = File("src/main/assets/digital/leica-m9.fkd").readBytes()
        val capture = CameraRenderCapture(3, "leica_m9", "M9", "", "", profile, byteArrayOf(),
            settings.nativeOptions(), digitalSettings = settings)
        val meta = RenderClient.RawFrameMeta(0, FloatArray(4), 1023, floatArrayOf(.5f, 1f, .8f),
            FloatArray(9), sensorIso = 640)
        val frozen = capture.withFrame(meta)
        assertEquals(3.0, frozen.options[0], 0.0)
        assertArrayEquals(doubleArrayOf(11.0, 0.0, 640.0), frozen.options.copyOfRange(12, 15), 0.0)
    }

    @Test fun firmwareControlsPersistAndSelectAllTwentyFiveExactPayloads() {
        val base = File("src/main/assets/digital/leica-m9.fkd").readBytes()
        val tables = File("src/main/assets/digital/leica-m9-controls.bin").readBytes()
        DigitalCameraAssets.verifyProfile(tables, "901db438e569e4a5d9e52ba98726d76560fef0334ec7a66e1870ea5d87b69fd1")
        val preferences = prefs()
        for (saturation in 0..4) for (contrast in 0..4) {
            val settings = DigitalCameraSettings(saturation = saturation, contrast = contrast)
            settings.save(preferences)
            val restored = DigitalCameraSettings.read(preferences)
            assertEquals(settings.saturation, restored.saturation)
            assertEquals(settings.contrast, restored.contrast)
            val selected = DigitalCameraAssets.selectM9Tables(base, tables, restored)
            assertArrayEquals(base.copyOfRange(0, 24), selected.copyOfRange(0, 24))
            assertArrayEquals(base.copyOfRange(60, 100), selected.copyOfRange(60, 100))
            assertArrayEquals(tables.copyOfRange(saturation * 36, (saturation + 1) * 36), selected.copyOfRange(24, 60))
            assertArrayEquals(tables.copyOfRange(180 + contrast * 2048, 180 + (contrast + 1) * 2048), selected.copyOfRange(100, 2148))
            if (saturation == 2 && contrast == 2) assertArrayEquals(base, selected)
        }
        val invalid = DigitalCameraSettings.fromPreset(mapOf("saturation" to 99, "contrast" to -2))
        assertEquals(4, invalid.saturation)
        assertEquals(0, invalid.contrast)
    }

    @Test fun oldPresetsAndPartialDigitalSettingsFollowDefaults() {
        val old = presetsFromJson("""[{"schema":2,"id":"old","name":"Old","params":{"engine_slot":2},
            "capture":{"spektrafilm":{"film":"kodak_portra_400","paper":"kodak_portra_endura"}}}]""")
            .presets.single()
        assertNull(old.capture.digital)
        assertEquals(DigitalCameraSettings().id, old.capture.digitalOf(prefs()).id)
        assertArrayEquals(doubleArrayOf(1.0, 0.7, 0.35), old.capture.digitalOf(prefs()).nativeOptions(), 1e-7)
        val partial = CameraPresetCapture.fromJson(mapOf("digital" to emptyMap<String, Any>()))
        assertEquals(DigitalCameraSettings(), partial.digital)
        val invalid = DigitalCameraSettings.fromPreset(mapOf("id" to "future_camera", "sharpRadius" to Double.NaN,
            "sharpAmount" to 99.0))
        assertEquals("future_camera", invalid.id)
        assertEquals(0.7, invalid.sharpRadius, 0.0)
        assertEquals(2.0, invalid.sharpAmount, 0.0)
    }

    @Test fun digitalDefaultsAndFrozenSelectionIgnoreFilmPreferencesAndLaterEdits() {
        val values = mutableMapOf<String, Any>("digital_profile" to "leica_m9",
            "digital_sharp_radius" to 0.8f, "digital_sharp_amount" to 0.4f, "spektra_film" to "another_film")
        val preferences = prefs(values)
        val settings = CameraPresetCapture().digitalOf(preferences)
        val bytes = byteArrayOf(1, 2, 3)
        val options = settings.nativeOptions()
        val frozen = CameraRenderCapture(3, settings.id, "徕卡 M9", "sha", "", bytes,
            byteArrayOf(), options, digitalSettings = settings)
        values["digital_profile"] = "another_camera"
        values["digital_sharp_radius"] = 2f
        bytes[0] = 99
        options[1] = 3.0
        assertEquals("leica_m9", frozen.profileId)
        assertArrayEquals(byteArrayOf(1, 2, 3), frozen.profile)
        assertArrayEquals(doubleArrayOf(1.0, 0.8, 0.4), frozen.options, 1e-7)
        assertTrue(frozen.response.isEmpty())
        assertFalse(CameraRenderAssets.matches(frozen, 3, CameraPresetCapture(), preferences))
        assertTrue(CameraRenderAssets.matches(frozen, 3, CameraPresetCapture(digital = settings), preferences))
        assertFalse(CameraRenderAssets.matches(frozen, 2, CameraPresetCapture(digital = settings), preferences))
    }

    @Test fun catalogValidatesSchemaIdentityPathsAndChecksums() {
        val hash = "a".repeat(64)
        val json = """{"schema":1,"profiles":[{"id":"leica_m9","name":"徕卡 M9","asset":"leica-m9.fkd","sha256":"$hash"}]}"""
        assertEquals(DigitalCameraProfile("leica_m9", "徕卡 M9", "leica-m9.fkd", hash),
            DigitalCameraAssets.parseCatalog(json).single())
        for (bad in listOf(json.replace("\"schema\":1", "\"schema\":2"),
                json.replace("leica-m9.fkd", "../leica-m9.fkd"), json.replace(hash, "bad"))) {
            assertTrue(runCatching { DigitalCameraAssets.parseCatalog(bad) }.isFailure)
        }
        assertTrue(runCatching { DigitalCameraAssets.verifyProfile(byteArrayOf(1), hash) }.isFailure)
    }

    @Test fun packagedDigitalProfileMatchesCatalog() {
        val directory = File("src/main/assets/digital")
        val profiles = DigitalCameraAssets.parseCatalog(File(directory, "catalog.json").readText())
        val m9 = profiles.single { it.id == "leica_m9" }
        assertEquals("徕卡 M9", m9.name)
        DigitalCameraAssets.verifyProfile(File(directory, m9.asset).readBytes(), m9.sha256)
    }

    @Test fun digitalScopeKeepsRawAndExposesSupportedPostControls() {
        val input = CameraPresets.standard().also { it[98] = 3.0 }
        val sensor = setOf(0, 1, 2, 3, 45, 46, 48, 49, 50, 51, 52, 54, 55, 56, 57, 58, 59, 88, 89, 101, 104)
        for (slot in sensor) input[slot] = slot + 0.25
        val before = input.copyOf()
        val output = engineScoped(input)
        assertArrayEquals(before, input, 0.0)
        for (slot in sensor) {
            assertEquals("RAW slot $slot", input[slot], output[slot], 0.0)
            assertTrue(slotActiveInEngine(slot, 3))
        }
        for (slot in EngineScope.DIGITAL_BYPASS.keys) {
            assertFalse("bypassed style slot $slot", slotActiveInEngine(slot, 3))
        }
        for (slot in EngineScope.DIGITAL_STYLE_SLOTS) {
            val changed = input.copyOf().also { it[slot] = 0.314 }
            assertEquals("post control $slot", 0.314, engineScoped(changed)[slot], 0.0)
            assertTrue(slotActiveInEngine(slot, 3))
        }
        assertEquals(3.0, output[98], 0.0)
        val cells = FullParamTab.entries.flatMap { fullParamSections(it, input.indices.toSet(), 3) }
            .flatMap { it.rows.flatten() }
        assertTrue(cells.none { it.slot in EngineScope.DIGITAL_BYPASS })
    }

    @Test fun digitalPostEditsSurvivePresetSaveReloadAndScope() {
        val preset = presetsFromJson(File("src/main/assets/presets/camera.json").readText())
            .presets.single { it.id == "builtin_leica_m9" }
        val expected = cameraPresetParams(preset)
        var changes: CameraParamOverrides? = null
        val cells = fullParamSections(FullParamTab.ADVANCED, preset.slots.keys, 3)
            .flatMap { it.rows.flatten() }
            .filter { it.slot in EngineScope.DIGITAL_STYLE_SLOTS }
        assertEquals(EngineScope.DIGITAL_STYLE_SLOTS, cells.map { it.slot }.toSet())
        for (cell in cells) {
            val param = requireNotNull(cell.param)
            val value = param.range.start + (param.range.endInclusive - param.range.start) * .65f
            changes = changes.afterEdit(preset, param, value)
            param.write(expected, value)
        }
        val edited = requireNotNull(changes)
        val saved = preset.copy(slots = com.filmkit.app.ui.cameraPresetSlotsFor(preset, edited.values, edited.removed))
        val loaded = presetsFromJson(presetsToJson(listOf(saved))).presets.single()
        val actual = engineScoped(cameraPresetParams(loaded))
        for (slot in EngineScope.DIGITAL_STYLE_SLOTS) assertEquals("slot $slot", expected[slot], actual[slot], 1e-4)
        assertEquals(preset.capture, loaded.capture)
    }

    @Test fun manualEngineChoiceSavesAndSwitchesWithoutLosingEitherRecipe() {
        val capture = CameraPresetCapture(spectral = SpektrafilmSettings(), digital = DigitalCameraSettings())
        val preset = EditorPreset("custom", "Custom", slots = mapOf(98 to 2.0), capture = capture)
        val changes = (null as CameraParamOverrides?).afterEdit(preset, EngineSlotParam, 3f)
        val slots = com.filmkit.app.ui.cameraPresetSlotsFor(preset, changes.values, changes.removed)
        val loaded = presetsFromJson(presetsToJson(listOf(preset.copy(slots = slots)))).presets.single()
        assertEquals(3.0, cameraPresetParams(loaded)[98], 0.0)
        assertEquals(capture, loaded.capture)
        assertEquals(2.0, engineScoped(cameraPresetParams(loaded), 2)[98], 0.0)
        assertEquals(3.0, engineScoped(cameraPresetParams(loaded), 3)[98], 0.0)
        assertTrue(3 in ENGINE_SLOT_CHOICES)
        assertEquals("数码相机", EngineScope.engineName(3))
    }

    @Test fun storedBuiltinUsesCurrentSourceWhileUserCopiesAndExplicitOverridesSurvive() {
        val factory = presetsFromJson(File("src/main/assets/presets/camera.json").readText()).presets
        val m9 = factory.single { it.id == "builtin_leica_m9" }
        val old = m9.copy(slots = mapOf(98 to 2.0, 0 to -0.45),
            capture = CameraPresetCapture(spectral = SpektrafilmSettings(film = "filmkit_leica_m9", paper = "")))
        assertEquals(m9, mergeCameraPresets(listOf(old), factory).single { it.id == m9.id })
        val oldRicoh = factory.single { it.id == "builtin_ricoh_negative" }.copy(name = "Saved Ricoh")
        assertEquals(oldRicoh, mergeCameraPresets(listOf(oldRicoh), factory).single { it.id == oldRicoh.id })
        val custom = old.copy(source = PRESET_SOURCE_USER)
        assertEquals(custom, mergeCameraPresets(listOf(custom), factory).single { it.id == m9.id })
        val customOverride = old.copy(capture = old.capture.copy(
            spectral = old.capture.spectral!!.copy(halation = 0.2)))
        val overridden = applyBuiltinOverrides(factory, mapOf(m9.id to customOverride))
        assertEquals(customOverride, mergeCameraPresets(listOf(old), overridden).single { it.id == m9.id })
    }

    @Test fun digitalM9CompensatesDefaultBaseExposureAndRetainsUserAdjustments() {
        val factory = presetsFromJson(File("src/main/assets/presets/camera.json").readText()).presets
        val offset = presetEvOffset(factory.single { it.id == "builtin_leica_m9" }.slots)
        assertEquals(-0.7, offset, 0.0)
        // The profile is calibrated at total EV 0. CameraController also reads base_ev as Float.
        assertEquals(0.0, effectiveExposureEv(0.7, 0.0, offset), 0.0)
        assertEquals(0.0, effectiveExposureEv(0.7f.toDouble(), 0.0, offset), 1e-7)
        assertEquals(0.3, effectiveExposureEv(0.7, 0.3, offset), 1e-9)
        assertEquals(0.3, effectiveExposureEv(1.0, 0.0, offset), 1e-9)
        assertEquals(0.6, effectiveExposureEv(1.0, 0.3, offset), 1e-9)
    }

    @Test fun selectedBuiltinWithAnUnchangedOldOverrideMigratesBeforeColdStartResolution() {
        val factory = presetsFromJson(File("src/main/assets/presets/camera.json").readText()).presets
        val m9 = factory.single { it.id == "builtin_leica_m9" }
        val saved = m9.copy(name = "My Leica", group = "Favorites", favorite = true,
            slots = mapOf(98 to 2.0, 0 to -0.45),
            capture = CameraPresetCapture(
                spectral = SpektrafilmSettings(film = "filmkit_leica_m9", paper = "", unsharpAmount = 0.35),
                mfnr = 2, hdr = true,
            ))
        val ricoh = factory.single { it.id == "builtin_ricoh_negative" }.copy(name = "My Ricoh")
        val custom = saved.copy(id = "p_saved_m9", source = PRESET_SOURCE_USER)
        val values = mutableMapOf<String, Any>(
            "camera_preset_id" to m9.id,
            BuiltinOverrides.KEY to presetsToJson(listOf(saved, ricoh)),
            PRESET_KEY to presetsToJson(listOf(saved, custom)),
            "spektra_film" to "fujifilm_velvia_100",
            "spektra_option_10" to 0.9f,
        )
        val preferences = prefs(values)
        // Exercise the same persisted load/migrate/overlay/merge/resolve order as cold start.
        val overrides = BuiltinOverrides.loadForCamera(preferences, factory)
        val current = mergeCameraPresets(PresetStore.load(preferences), applyBuiltinOverrides(factory, overrides))
        val selected = resolveCameraPreset(preferences.getString("camera_preset_id", null), current)
        assertEquals(3.0, cameraPresetParams(selected)[98], 0.0)
        assertEquals(3.0, engineScoped(cameraPresetParams(selected), ENGINE_OVERRIDE_FOLLOW_PRESET)[98], 0.0)
        assertEquals(-0.7, presetEvOffset(selected.slots), 0.0)
        assertEquals(0.0, effectiveExposureEv(0.7, 0.0, presetEvOffset(selected.slots)), 0.0)
        assertEquals(m9.slots, selected.slots)
        assertEquals(saved.name, selected.name)
        assertEquals(saved.group, selected.group)
        assertTrue(selected.favorite)
        assertEquals(2, selected.capture.mfnr)
        assertEquals(true, selected.capture.hdr)
        assertNull(selected.capture.spectral)
        assertEquals(DigitalCameraSettings(), selected.capture.digital)
        assertEquals(selected, BuiltinOverrides.load(preferences).getValue(m9.id))
        assertEquals(ricoh, current.single { it.id == ricoh.id })
        assertEquals(custom, current.single { it.id == custom.id })
        assertEquals("fujifilm_velvia_100", values["spektra_film"])
        assertEquals(0.9f, values["spektra_option_10"])
        assertEquals(selected, applyBuiltinOverrides(factory, mapOf(m9.id to selected)).single { it.id == m9.id })
        val oldOverride = presetsFromJson(presetsToJson(listOf(saved))).presets.single()
        val rounded = oldOverride.copy(capture = oldOverride.capture.copy(spectral =
            oldOverride.capture.spectral!!.copy(grainArea = 0.45f.toDouble(), unsharpAmount = 0.35f.toDouble())))
        assertEquals(3.0, cameraPresetParams(migrateUnchangedM9Override(rounded, m9))[98], 0.0)
        // A global forced engine remains an explicit selection.
        assertEquals(2.0, engineScoped(cameraPresetParams(selected), 2)[98], 0.0)
    }

    @Test fun migrationRunsOnceAndPreservesManualOldRecipeSelectedAfterUpgrade() {
        val factory = presetsFromJson(File("src/main/assets/presets/camera.json").readText()).presets
        val m9 = factory.single { it.id == "builtin_leica_m9" }
        val old = m9.copy(slots = mapOf(98 to 2.0, 0 to -0.45),
            capture = CameraPresetCapture(spectral = SpektrafilmSettings(
                film = "filmkit_leica_m9", paper = "", unsharpAmount = 0.35)))
        val values = mutableMapOf<String, Any>(BuiltinOverrides.KEY to presetsToJson(listOf(old)))
        val preferences = prefs(values)
        val upgraded = BuiltinOverrides.loadForCamera(preferences, factory)
        assertEquals(3.0, cameraPresetParams(upgraded.getValue(m9.id))[98], 0.0)
        assertEquals(m9.slots, upgraded.getValue(m9.id).slots)
        assertEquals(true, values[BuiltinOverrides.M9_DIGITAL_MIGRATION_KEY])
        assertEquals(3.0, cameraPresetParams(BuiltinOverrides.load(preferences).getValue(m9.id))[98], 0.0)
        assertEquals(-0.7, presetEvOffset(BuiltinOverrides.load(preferences).getValue(m9.id).slots), 0.0)
        // User deliberately saves the old stock recipe after the migration.
        BuiltinOverrides.save(preferences, old)
        assertEquals(old, BuiltinOverrides.loadForCamera(preferences, factory).getValue(m9.id))
        val firstInstallValues = mutableMapOf<String, Any>()
        val firstInstallPrefs = prefs(firstInstallValues)
        BuiltinOverrides.loadForCamera(firstInstallPrefs, factory)
        assertEquals(true, firstInstallValues[BuiltinOverrides.M9_DIGITAL_MIGRATION_KEY])
    }

    @Test fun explicitOldM9EditsAndCustomCopiesRemainUntouchedOnUpgrade() {
        val factory = presetsFromJson(File("src/main/assets/presets/camera.json").readText()).presets
        val m9 = factory.single { it.id == "builtin_leica_m9" }
        val old = m9.copy(slots = mapOf(98 to 2.0, 0 to -0.45),
            capture = CameraPresetCapture(spectral = SpektrafilmSettings(
                film = "filmkit_leica_m9", paper = "", unsharpAmount = 0.35)))
        for (custom in listOf(
            old.copy(slots = old.slots + (0 to -0.2)),
            old.copy(slots = old.slots + (98 to 0.0)),
            old.copy(lutId = "my_lut", lutStrength = 0.5),
            old.copy(capture = old.capture.copy(spectral = old.capture.spectral!!.copy(unsharpRadius = 0.0))),
        )) {
            val current = applyBuiltinOverrides(factory, mapOf(m9.id to migrateUnchangedM9Override(custom, m9)))
            assertEquals(custom, resolveCameraPreset(m9.id, current))
        }
        val user = old.copy(id = "p_saved_m9", source = PRESET_SOURCE_USER)
        assertEquals(user, migrateUnchangedM9Override(user, m9))
        val sameIdUser = old.copy(source = PRESET_SOURCE_USER)
        assertEquals(sameIdUser, migrateUnchangedM9Override(sameIdUser, m9))
        val current = mergeCameraPresets(listOf(user), factory)
        assertEquals(user, resolveCameraPreset(user.id, current))
        assertEquals(3.0, cameraPresetParams(resolveCameraPreset(m9.id, current))[98], 0.0)
    }

    @Test fun editorExportPreservesDigitalProvenanceAndFreezesArrays() {
        val source = StillSnapshot(CameraPresets.standard().also { it[98] = 3.0 }, "", 0.0,
            engineProfile = "leica_m9", engineProfileSha256 = "profile-sha", engineProfileTitle = "徕卡 M9",
            engineOptions = doubleArrayOf(1.0, 0.7, 0.35), hdrRequested = true)
        val edits = editorOpenParams().also { it[0] = 0.3 }
        val output = editorExportSnapshot(source, edits, "new-lut", 0.5, 123L)
        edits[0] = 2.0
        source.engineOptions[1] = 9.0
        assertEquals("leica_m9", output.engineProfile)
        assertEquals("profile-sha", output.engineProfileSha256)
        assertEquals("徕卡 M9", output.engineProfileTitle)
        assertEquals(0.7, output.engineOptions[1], 0.0)
        assertEquals(0.3, output.params[0], 0.0)
        assertFalse(output.hdrRequested)
        assertTrue(editorExportSnapshot(source, edits, "", 0.0, 123L, passthrough = true).hdrRequested)
        val display = EngineScope.applyEngineScopeForEditor(source.params, 3)
        assertEquals(3.0, display[98], 0.0)
        assertEquals(source.params[21], display[21], 0.0)
    }

    @Test fun rawFallbacksReuseFrozenRotationAndNoiseScale() {
        val controller = File("src/main/java/com/filmkit/app/camera/CameraController.kt").readText()
        val single = controller.substringAfter("private fun processRaw(img:")
            .substringBefore("private fun halCcmOf(")
        val burst = controller.substringAfter("private fun processRawBurst(")
            .substringBefore("private fun submitStillAb(")
        for (path in listOf(single, burst)) {
            val submit = path.substringAfter("val rotation = stillRot")
            assertTrue(path.contains("val rotation = stillRot"))
            assertFalse(submit.contains("stillRot"))
            assertEquals(3, Regex("meta,\\s*rotation").findAll(submit).count())
        }
        val frozenBurst = burst.substringAfter("val refNoiseScale = burstRefNoiseScale")
        assertTrue(burst.contains("val refNoiseScale = burstRefNoiseScale"))
        assertFalse(frozenBurst.contains("burstRefNoiseScale"))
        assertEquals(3, Regex("noiseStrength,\\s*refNoiseScale").findAll(frozenBurst).count())
    }

    @Test fun bothRawSubmittersUseCommonFrozenPayloadForSingleAndBurst() {
        for (name in listOf("RenderClient.kt", "StillRenderClient.kt")) {
            val source = File("src/main/java/com/filmkit/app/camera/$name").readText()
            assertFalse(source.contains("spectral: SpektrafilmCapture?"))
            assertTrue(source.contains("spectral: CameraRenderCapture?"))
            assertTrue(source.contains("spectralProfile = spectral?.profile, spectralResponse = spectral?.response"))
            assertTrue(source.contains("spectralOptions = spectral?.options"))
            assertEquals(if (name == "StillRenderClient.kt") 4 else 2,
                Regex("spectral\\?\\.inputColorMatrix\\(meta\\.ccm\\) \\?: meta\\.ccm").findAll(source).count())
        }
        val controller = File("src/main/java/com/filmkit/app/camera/CameraController.kt").readText()
        assertTrue(controller.contains("CameraRenderAssets.prepare("))
        assertTrue(controller.contains("CameraRenderAssets.matches("))
        assertTrue(controller.contains("EngineScope.usesRawProfile(film[98].toInt())"))
        assertTrue(controller.contains("EngineScope.usesRawProfile(filmStill[98].toInt())"))
        assertTrue(controller.contains("meta.neutral, boundRecipe.inputColorMatrix(meta.ccm)"))
    }
}
