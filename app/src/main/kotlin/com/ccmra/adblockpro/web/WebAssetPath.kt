package com.ccmra.adblockpro.web

/**
 * Maps a WebView request URL to a path inside the module's `webroot/`.
 *
 * Only the virtual origin `https://adblockpro.local` is served, and the
 * relative path may contain `[A-Za-z0-9._/-]` only. Traversal (`..`), empty or
 * directory segments and percent-encoded bytes are rejected before anything
 * reaches the root shell; a query string or fragment is ignored.
 */
object WebAssetPath {

    const val ORIGIN = "https://adblockpro.local"
    const val INDEX = "index.html"

    private val ALLOWED_PATH = Regex("[A-Za-z0-9._/-]+")

    private val MIME_TYPES = mapOf(
        "html" to "text/html; charset=utf-8",
        "js" to "application/javascript; charset=utf-8",
        "css" to "text/css; charset=utf-8",
        "svg" to "image/svg+xml",
        "png" to "image/png",
        "json" to "application/json",
    )

    /** Relative webroot path for [url], or null when the request must be refused. */
    fun normalize(url: String): String? {
        if (!url.startsWith("$ORIGIN/")) return null
        val path = url.removePrefix(ORIGIN).substringBefore('?').substringBefore('#')
        val relative = path.removePrefix("/")
        if (relative.isEmpty()) return INDEX
        if (relative.endsWith("/")) return null
        if (!ALLOWED_PATH.matches(relative)) return null
        if (relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return relative
    }

    fun mimeType(path: String): String =
        MIME_TYPES[path.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
}
