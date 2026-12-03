package com.filmkit.app.ui

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.filmkit.app.camera.BuiltinPresets
import com.filmkit.app.camera.GalleryPresetList
import com.filmkit.app.camera.isPresetLibraryChange

@Composable
internal fun rememberGalleryPresets(prefs: SharedPreferences): GalleryPresetList {
    val context = LocalContext.current
    var library by remember(context, prefs) { mutableStateOf(BuiltinPresets.forGallery(context, prefs)) }
    DisposableEffect(context, prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (isPresetLibraryChange(key)) library = BuiltinPresets.forGallery(context, prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        library = BuiltinPresets.forGallery(context, prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return library
}
