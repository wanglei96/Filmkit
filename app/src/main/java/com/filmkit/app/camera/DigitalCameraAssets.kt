package com.filmkit.app.camera

import android.content.Context
import java.security.MessageDigest

internal data class DigitalCameraProfile(val id: String, val name: String, val asset: String, val sha256: String)

internal object DigitalCameraAssets {
    private var profiles: List<DigitalCameraProfile>? = null
    private val cache = mutableMapOf<String, ByteArray>()
    private var m9Controls: ByteArray? = null
    private var m9Native: ByteArray? = null

    internal fun parseCatalog(json: String): List<DigitalCameraProfile> {
        val root = MiniJson.parse(json) as? Map<*, *> ?: error("Invalid digital catalog")
        check((root["schema"] as? Number)?.toDouble() == 1.0) { "Unknown digital catalog schema" }
        val entries = root["profiles"] as? List<*> ?: error("Missing digital profiles")
        val result = entries.map { entry ->
            val p = entry as? Map<*, *> ?: error("Invalid digital profile")
            fun text(key: String) = (p[key] as? String)?.takeIf { it.isNotBlank() }
                ?: error("Missing digital profile $key")
            DigitalCameraProfile(text("id"), text("name"), text("asset"), text("sha256").lowercase()).also {
                check(it.asset.matches(Regex("[A-Za-z0-9_-]+\\.fkd"))) { "Invalid digital asset path" }
                check(it.sha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid digital checksum" }
            }
        }
        check(result.isNotEmpty() && result.map { it.id }.distinct().size == result.size)
        return result
    }

    @Synchronized fun catalog(context: Context): List<DigitalCameraProfile> = profiles ?: parseCatalog(
        context.assets.open("digital/catalog.json").bufferedReader().use { it.readText() },
    ).also { profiles = it }

    @Synchronized fun prepare(context: Context, settings: DigitalCameraSettings): CameraRenderCapture {
        val profile = catalog(context).firstOrNull { it.id == settings.id }
            ?: error("Unknown digital profile: ${settings.id}")
        val bytes = cache[profile.sha256] ?: context.assets.open("digital/${profile.asset}").use { it.readBytes() }
            .also { verifyProfile(it, profile.sha256); cache[profile.sha256] = it }
        val selected = if (M9ColorTransform.isFirmware(bytes)) {
            val tables = m9Controls ?: context.assets.open("digital/leica-m9-controls.bin").use { it.readBytes() }
                .also {
                    verifyProfile(it, "901db438e569e4a5d9e52ba98726d76560fef0334ec7a66e1870ea5d87b69fd1")
                    m9Controls = it
                }
            val color = selectM9Tables(bytes, tables, settings)
            if (settings.m9Sharpening) {
                val native = m9Native ?: context.assets.open("digital/leica-m9-native.bin").use { it.readBytes() }
                    .also {
                        verifyProfile(it, "73701ae2cd743a9607b3ba9bacec478cb6c68a8e096eb86bc36226be337599ae")
                        m9Native = it
                    }
                color + native
            } else color
        } else bytes
        return CameraRenderCapture(EngineScope.DIGITAL_SLOT, profile.id, profile.name, checksum(selected),
            "", selected, byteArrayOf(), settings.nativeOptions(), digitalSettings = settings)
    }

    /** Preserve FKM1's legacy sRGB layout tag and calibration. Only the exact DSP
     * payload changes; CPU, GPU and HDR all consume this same frozen byte array. */
    internal fun selectM9Tables(base: ByteArray, tables: ByteArray, settings: DigitalCameraSettings): ByteArray {
        require(M9ColorTransform.isFirmware(base) && base.size == 2148 && tables.size == 10420)
        require(settings.saturation in 0..4 && settings.contrast in 0..4)
        return base.copyOf().also {
            tables.copyInto(it, 24, settings.saturation * 36, (settings.saturation + 1) * 36)
            tables.copyInto(it, 100, 180 + settings.contrast * 2048, 180 + (settings.contrast + 1) * 2048)
        }
    }

    private fun checksum(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    internal fun verifyProfile(bytes: ByteArray, expected: String) {
        val actual = checksum(bytes)
        check(actual == expected) { "Digital profile checksum mismatch" }
    }
}
