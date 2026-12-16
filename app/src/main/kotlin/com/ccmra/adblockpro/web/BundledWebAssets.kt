package com.ccmra.adblockpro.web

import android.content.res.AssetManager
import java.io.IOException

/**
 * Reads the WebUI bundled in the companion APK's `assets/`.
 *
 * `app/build.gradle.kts` points the main source set's assets directory at the
 * repository `../webroot`, so the APK carries the module's webroot files
 * without a generated copy. Each request still goes through the same
 * [WebAssetPath] whitelist as the virtual `https://adblockpro.local` origin:
 * traversal, empty segments, absolute paths and percent-encoded bytes are
 * rejected before [AssetManager] is touched, and nothing is read through `su`.
 */
class BundledWebAssets(assets: AssetManager) {

    private val reader = WebAssetReader { relativePath ->
        try {
            assets.open(relativePath).use { it.readBytes() }
        } catch (_: IOException) {
            null
        }
    }

    fun read(relativePath: String): ByteArray? = reader.read(relativePath)
}

/**
 * Pure validation wrapper around an asset opener, kept separate from
 * [AssetManager] so the path rules are unit-testable on the JVM.
 */
internal class WebAssetReader(private val open: (String) -> ByteArray?) {

    fun read(relativePath: String): ByteArray? {
        if (WebAssetPath.normalize("${WebAssetPath.ORIGIN}/$relativePath") != relativePath) return null
        return open(relativePath)?.takeIf { it.isNotEmpty() }
    }
}
