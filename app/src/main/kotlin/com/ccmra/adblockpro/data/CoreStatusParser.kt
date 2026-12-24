package com.ccmra.adblockpro.data

/**
 * Parses the flat payload of the core's `GET /api/v1/status`.
 *
 * shortcut: regex field extraction instead of a JSON parser, because the payload
 * is ours and stays flat; move to a JSON parser once the shape grows sub-objects
 * beyond `queries`.
 */
object CoreStatusParser {

    private val STRING_VALUE = "\"((?:[^\"\\\\]|\\\\.)*)\""
    private val NUMBER_VALUE = "(-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+))"
    private val INTEGER_VALUE = "(-?[0-9]+)"
    private val BOOLEAN_VALUE = "(true|false)"

    fun parse(body: String): CoreStatus? {
        if (body.isBlank()) return null
        val displayName = string(body, "display_name") ?: return null
        val queries = objectBody(body, "queries").orEmpty()
        return CoreStatus(
            displayName = displayName,
            version = string(body, "version").orEmpty(),
            rules = integer(body, "rules")?.toInt() ?: 0,
            cacheEntries = integer(body, "cache_entries")?.toInt() ?: 0,
            rssBytes = integer(body, "rss_bytes") ?: 0L,
            filteringEnabled = boolean(body, "filtering_enabled"),
            queriesTotal = integer(queries, "total") ?: 0L,
            queriesBlocked = integer(queries, "blocked") ?: 0L,
            avgDurationMs = number(queries, "avg_duration_ms") ?: 0.0,
            queryLogEnabled = boolean(body, "querylog_enabled"),
            apiVersion = integer(body, "api_version")?.toInt(),
            duplicateRules = integer(body, "duplicate_rules")?.toInt()?.coerceAtLeast(0) ?: 0,
            capabilities = stringArray(body, "capabilities"),
            upstreamHealth = parseUpstreamHealth(body),
        )
    }

    private fun parseUpstreamHealth(body: String): List<UpstreamEndpointHealth> =
        AppDataParsers.extractArrayObjects(body, "upstream_health").mapNotNull { obj ->
            val server = string(obj, "server")?.trim().orEmpty()
            if (server.isEmpty()) return@mapNotNull null
            UpstreamEndpointHealth(
                server = server,
                avgMs = (integer(obj, "avg_ms") ?: 0L).coerceAtLeast(0L),
                successes = (integer(obj, "successes") ?: 0L).coerceAtLeast(0L),
                failures = (integer(obj, "failures") ?: 0L).coerceAtLeast(0L),
                penalized = boolean(obj, "penalized") ?: false,
            )
        }

    private fun field(body: String, key: String, value: String): String? =
        Regex("\"${Regex.escape(key)}\"\\s*:\\s*$value").find(body)?.groupValues?.get(1)

    private fun string(body: String, key: String): String? =
        field(body, key, STRING_VALUE)?.replace("\\\"", "\"")?.replace("\\\\", "\\")

    private fun number(body: String, key: String): Double? =
        field(body, key, NUMBER_VALUE)?.toDoubleOrNull()

    private fun integer(body: String, key: String): Long? =
        field(body, key, INTEGER_VALUE)?.toLongOrNull()

    private fun boolean(body: String, key: String): Boolean? =
        field(body, key, BOOLEAN_VALUE)?.toBoolean()

    private fun stringArray(body: String, key: String): Set<String> {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\[([^\\]]*)\\]").find(body) ?: return emptySet()
        val inner = m.groupValues[1]
        if (inner.isBlank()) return emptySet()
        return Regex(STRING_VALUE)
            .findAll(inner)
            .map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /** Flat sub-object: brace matching is enough because it never nests. */
    private fun objectBody(body: String, key: String): String? {
        val keyIndex = body.indexOf("\"$key\"")
        if (keyIndex < 0) return null
        val start = body.indexOf('{', keyIndex)
        if (start < 0) return null
        val end = body.indexOf('}', start)
        if (end < 0) return null
        return body.substring(start + 1, end)
    }
}
