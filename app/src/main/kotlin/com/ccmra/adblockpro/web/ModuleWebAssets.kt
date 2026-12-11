package com.ccmra.adblockpro.web

/**
 * Reads files under the module `webroot/` through `su`.
 *
 * The path must survive the same normalisation as a WebView request, so a
 * direct caller cannot escape the webroot either.
 */
object ModuleWebAssets {

    private const val WEBROOT = "/data/adb/modules/bindhosts_personal/webroot"
    private const val READ_TIMEOUT_MS = 4_000L

    fun read(relativePath: String): ByteArray? {
        if (WebAssetPath.normalize("${WebAssetPath.ORIGIN}/$relativePath") != relativePath) return null
        val result = RootShell.run("cat $WEBROOT/$relativePath", READ_TIMEOUT_MS)
        return result.stdout.takeIf { result.code == 0 && it.isNotEmpty() }
    }
}
