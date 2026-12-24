package com.ccmra.adblockpro.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Lightweight HTTPS-only fetcher for public read-only module endpoints
 * (online rule catalog and release `update.json`), using only standard
 * [HttpURLConnection] with system proxy support and mirror fallback.
 */
class NativeHttpFetcher(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val transport: (url: String, connectTimeoutMs: Int, readTimeoutMs: Int, maxBytes: Int) -> ByteArray? =
        ::defaultHttpTransport,
) {

    fun fetchRuleCatalogJson(urls: List<String> = RULE_CATALOG_URLS): String? =
        fetchFirstValid(urls) { body -> AppDataParsers.parseRuleCatalog(body) != null }

    fun fetchUpdateJson(urls: List<String> = UPDATE_JSON_URLS): String? =
        fetchFirstValid(urls) { body ->
            body.startsWith("{") && AppDataParsers.parseUpdateCheck("unknown\t0\n$body").ok
        }

    fun fetchNoticeJson(urls: List<String> = NOTICE_JSON_URLS): String? =
        fetchFirstValid(urls) { body -> AppDataParsers.isValidNoticeFeed(body) }

    private fun fetchFirstValid(
        urls: List<String>,
        validator: (String) -> Boolean,
    ): String? {
        if (maxBytes <= 0) return null
        val safeConnectMs = connectTimeoutMs.coerceAtLeast(1)
        val safeReadMs = readTimeoutMs.coerceAtLeast(1)
        for (rawUrl in urls) {
            val url = rawUrl.trim()
            if (!isAllowedHttpsUrl(url)) continue
            val bytes = try {
                transport(url, safeConnectMs, safeReadMs, maxBytes)
            } catch (_: Exception) {
                null
            } ?: continue
            if (bytes.isEmpty() || bytes.size > maxBytes) continue
            val body = String(bytes, Charsets.UTF_8).trim()
            if (body.isEmpty() || !validator(body)) continue
            return body
        }
        return null
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 6_000
        const val DEFAULT_READ_TIMEOUT_MS: Int = 8_000
        const val DEFAULT_MAX_BYTES: Int = 65_536

        /** Exact URL & mirror fallback order from `webui-config.sh` (`rule-catalog`). */
        val RULE_CATALOG_URLS: List<String> = listOf(
            "https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json",
            "https://edgeone.gh-proxy.org/https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json",
            "https://gcore.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/catalog.json",
            "https://cdn.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/rules/catalog.json",
        )

        /** Exact official update URL from `module.prop` and `webui-config.sh` (`check-update`). */
        val UPDATE_JSON_URLS: List<String> = listOf(
            "https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json",
        )

        /** Exact official notice URL & mirror order from `scripts/notice.sh`. */
        val NOTICE_JSON_URLS: List<String> = listOf(
            "https://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/docs/notice.json",
            "https://cdn.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/docs/notice.json",
            "https://gcore.jsdelivr.net/gh/Ccmra404/AdBlock-Pro@main/docs/notice.json",
        )

        val shared: NativeHttpFetcher by lazy { NativeHttpFetcher() }

        fun isAllowedHttpsUrl(raw: String): Boolean {
            val url = raw.trim()
            if (!url.startsWith("https://", ignoreCase = false)) return false
            if (url.length > MAX_URL_LENGTH || url.any { it.isWhitespace() || it.code < 0x20 }) return false
            return try {
                val parsed = URI(url)
                parsed.scheme == "https" && !parsed.host.isNullOrBlank()
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Compares local module version/versionCode against an `update.json` body,
         * delegating directly to [AppDataParsers.parseUpdateCheck] for identical semantics.
         */
        fun compareModuleUpdate(
            currentVersion: String,
            currentCode: Int,
            updateJson: String,
        ): UpdateCheckResult {
            val safeVersion = currentVersion
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace('\t', ' ')
                .trim()
                .ifBlank { "unknown" }
            val safeCode = if (currentCode > 0) currentCode else 0
            return AppDataParsers.parseUpdateCheck("$safeVersion\t$safeCode\n${updateJson.trim()}")
        }

        internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
            if (maxBytes <= 0) return null
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(minOf(8_192, maxBytes))
            var total = 0
            input.use { stream ->
                while (total < maxBytes) {
                    val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                    if (read <= 0) return output.toByteArray()
                    output.write(buffer, 0, read)
                    total += read
                }
                if (stream.read() != -1) return null
            }
            return output.toByteArray()
        }
    }
}

private const val MAX_REDIRECTS: Int = 5
private const val MAX_URL_LENGTH: Int = 2_048
private const val USER_AGENT: String = "AdBlock-Pro-Companion"
private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

private fun defaultHttpTransport(
    url: String,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    maxBytes: Int,
): ByteArray? {
    var currentUrl = url
    for (hop in 0..MAX_REDIRECTS) {
        if (!NativeHttpFetcher.isAllowedHttpsUrl(currentUrl)) return null
        var connection: HttpURLConnection? = null
        try {
            // Follow system proxy settings; enforce HTTPS on every redirect hop.
            val opened = URL(currentUrl).openConnection() as? HttpURLConnection ?: return null
            connection = opened
            opened.requestMethod = "GET"
            opened.connectTimeout = connectTimeoutMs
            opened.readTimeout = readTimeoutMs
            opened.instanceFollowRedirects = false
            opened.useCaches = false
            opened.setRequestProperty("Accept", "application/json")
            opened.setRequestProperty("User-Agent", USER_AGENT)

            val status = opened.responseCode
            if (status in REDIRECT_STATUSES) {
                if (hop == MAX_REDIRECTS) return null
                val location = opened.getHeaderField("Location")?.trim().orEmpty()
                if (location.isEmpty()) return null
                val resolved = try {
                    URL(URL(currentUrl), location).toExternalForm()
                } catch (_: Exception) {
                    return null
                }
                if (!NativeHttpFetcher.isAllowedHttpsUrl(resolved)) return null
                currentUrl = resolved
                continue
            }
            if (status !in 200..299) return null
            val declaredLength = opened.contentLengthLong
            if (declaredLength > maxBytes.toLong()) return null
            val stream = opened.inputStream ?: return null
            return NativeHttpFetcher.readBounded(stream, maxBytes)
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } finally {
            connection?.disconnect()
        }
    }
    return null
}
