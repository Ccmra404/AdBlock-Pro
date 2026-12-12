package com.ccmra.adblockpro.web

/**
 * `scripts/diag-export.sh` always writes `adblock-pro-diag-<stamp>[-n].zip|tar.gz`
 * into `Download/AdBlock Pro`. The WebUI may only name such an archive; the
 * bridge rebuilds the path from this fixed folder and re-checks the archive
 * magic before sharing, so a page can never hand an arbitrary file to another
 * app through FileProvider.
 */
internal object DiagnosticShare {

    /** Default export folder of `scripts/diag-export.sh`. */
    const val EXPORT_DIR = "/sdcard/Download/AdBlock Pro"

    private val ARCHIVE = Regex(
        "^adblock-pro-diag-[0-9]{8}-[0-9]{6}(-[0-9]{1,4})?\\.(zip|tar\\.gz)$",
    )

    /** The bare archive file name in [path], or null when it is not ours. */
    fun archiveName(path: String?): String? {
        val name = path?.trim()?.substringAfterLast('/') ?: return null
        return if (ARCHIVE.matches(name)) name else null
    }

    fun mimeType(name: String): String =
        if (name.endsWith(".zip")) "application/zip" else "application/gzip"

    /** Confirms the bytes really are the zip or gzip archive the name promises. */
    fun hasArchiveMagic(name: String, bytes: ByteArray): Boolean = when {
        name.endsWith(".zip") ->
            bytes.size >= 4 &&
                bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
                bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        name.endsWith(".tar.gz") ->
            bytes.size >= 2 &&
                bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()
        else -> false
    }
}
