package com.ccmra.adblockpro.ui.screens

import android.content.Context
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.InstalledAppInfo

internal const val MAX_TRACKED_DOMAIN_ORIGINS = 512
internal const val MAX_APPS_PER_DOMAIN_ORIGIN = 3

/**
 * Lightweight client-side provenance record associating a personal blacklist/whitelist
 * domain with the app(s) where the user observed or added it.
 *
 * Stored separately in SharedPreferences so `blacklist.txt` / `whitelist.txt` remain pure
 * domain lists compatible with Shell scripts, `abp-dns`, WebUI, and AdAway import/export.
 */
data class DomainOrigin(
    val packageName: String,
    val label: String,
)

internal fun recordDomainOrigins(
    current: Map<String, List<DomainOrigin>>,
    domains: Collection<String>,
    app: InstalledAppInfo?,
    maxDomains: Int = MAX_TRACKED_DOMAIN_ORIGINS,
    maxAppsPerDomain: Int = MAX_APPS_PER_DOMAIN_ORIGIN,
): Map<String, List<DomainOrigin>> {
    if (app == null || maxDomains <= 0 || maxAppsPerDomain <= 0) return current
    val pkg = app.packageName.trim()
    if (pkg.isEmpty()) return current
    val label = app.label.trim().ifEmpty { pkg }
    val normalizedDomains = domains.mapNotNull { raw ->
        AppDataParsers.normalizeDomain(raw).takeIf { it.isNotEmpty() }
    }.distinct()
    if (normalizedDomains.isEmpty()) return current

    val updated = LinkedHashMap<String, List<DomainOrigin>>(current.size + normalizedDomains.size)
    updated.putAll(current)
    val entry = DomainOrigin(packageName = pkg, label = label)
    for (domain in normalizedDomains) {
        val existing = updated.remove(domain).orEmpty()
        val merged = buildList(minOf(existing.size + 1, maxAppsPerDomain)) {
            add(entry)
            for (item in existing) {
                if (size >= maxAppsPerDomain) break
                if (item.packageName != pkg) add(item)
            }
        }
        updated[domain] = merged
    }
    while (updated.size > maxDomains) {
        val oldestKey = updated.keys.firstOrNull() ?: break
        updated.remove(oldestKey)
    }
    return updated
}

internal fun removeDomainOrigin(
    current: Map<String, List<DomainOrigin>>,
    domain: String,
): Map<String, List<DomainOrigin>> {
    val normalized = AppDataParsers.normalizeDomain(domain)
    if (normalized.isEmpty() || normalized !in current) return current
    val updated = LinkedHashMap<String, List<DomainOrigin>>(current.size)
    for ((k, v) in current) {
        if (k != normalized) updated[k] = v
    }
    return updated
}

internal fun matchesPersonalDomainSearch(
    domain: String,
    origins: List<DomainOrigin>,
    query: String,
): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    if (domain.lowercase().contains(q)) return true
    return origins.any { origin ->
        origin.label.lowercase().contains(q) || origin.packageName.lowercase().contains(q)
    }
}

internal fun formatDomainOriginsSummary(origins: List<DomainOrigin>): String? {
    if (origins.isEmpty()) return null
    val joined = origins.joinToString(" · ") { it.label.ifBlank { it.packageName } }
    return "来源：$joined"
}

internal fun extractDistinctOriginApps(
    domains: Collection<String>,
    domainOrigins: Map<String, List<DomainOrigin>>,
    maxApps: Int = 12,
): List<DomainOrigin> {
    if (domains.isEmpty() || domainOrigins.isEmpty() || maxApps <= 0) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<DomainOrigin>()
    for (raw in domains) {
        val list = domainOrigins[AppDataParsers.normalizeDomain(raw)].orEmpty()
        for (origin in list) {
            if (seen.add(origin.packageName)) {
                out.add(origin)
                if (out.size >= maxApps) return out
            }
        }
    }
    return out
}

internal fun encodeDomainOrigins(origins: Map<String, List<DomainOrigin>>): String {
    if (origins.isEmpty()) return ""
    val sb = StringBuilder()
    for ((rawDomain, list) in origins) {
        val domain = AppDataParsers.normalizeDomain(rawDomain)
        if (domain.isEmpty() || list.isEmpty()) continue
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(domain).append('\t')
        list.forEachIndexed { idx, origin ->
            if (idx > 0) sb.append('|')
            sb.append(escapeOriginField(origin.packageName))
            sb.append('=')
            sb.append(escapeOriginField(origin.label))
        }
    }
    return sb.toString()
}

internal fun decodeDomainOrigins(
    raw: String?,
    maxDomains: Int = MAX_TRACKED_DOMAIN_ORIGINS,
    maxAppsPerDomain: Int = MAX_APPS_PER_DOMAIN_ORIGIN,
): Map<String, List<DomainOrigin>> {
    if (raw.isNullOrBlank() || maxDomains <= 0 || maxAppsPerDomain <= 0) return emptyMap()
    val result = LinkedHashMap<String, List<DomainOrigin>>()
    for (line in raw.lineSequence()) {
        val tab = line.indexOf('\t')
        if (tab <= 0 || tab >= line.lastIndex) continue
        val domain = AppDataParsers.normalizeDomain(line.substring(0, tab))
        if (domain.isEmpty()) continue
        val payload = line.substring(tab + 1)
        val origins = ArrayList<DomainOrigin>()
        val seenPkgs = HashSet<String>()
        for (part in payload.split('|')) {
            if (origins.size >= maxAppsPerDomain) break
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val pkg = unescapeOriginField(part.substring(0, eq)).trim()
            if (pkg.isEmpty() || !seenPkgs.add(pkg)) continue
            val label = unescapeOriginField(part.substring(eq + 1)).trim().ifEmpty { pkg }
            origins.add(DomainOrigin(packageName = pkg, label = label))
        }
        if (origins.isNotEmpty()) {
            result.remove(domain)
            result[domain] = origins
        }
    }
    while (result.size > maxDomains) {
        val oldestKey = result.keys.firstOrNull() ?: break
        result.remove(oldestKey)
    }
    return result
}

private fun escapeOriginField(value: String): String {
    val sb = StringBuilder(value.length)
    for (ch in value) {
        when (ch) {
            '%' -> sb.append("%25")
            '\t' -> sb.append("%09")
            '\n' -> sb.append("%0A")
            '\r' -> sb.append("%0D")
            '|' -> sb.append("%7C")
            '=' -> sb.append("%3D")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private fun unescapeOriginField(value: String): String {
    if ('%' !in value) return value
    val sb = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        if (value[i] == '%' && i + 2 < value.length) {
            val code = value.substring(i + 1, i + 3).uppercase()
            val decoded = when (code) {
                "25" -> '%'
                "09" -> '\t'
                "0A" -> '\n'
                "0D" -> '\r'
                "7C" -> '|'
                "3D" -> '='
                else -> null
            }
            if (decoded != null) {
                sb.append(decoded)
                i += 3
                continue
            }
        }
        sb.append(value[i])
        i++
    }
    return sb.toString()
}

internal object DomainOriginPrefs {
    private const val PREFS_NAME = "abp_domain_origins"
    private const val KEY_ENTRIES = "entries_v1"

    fun load(context: Context): Map<String, List<DomainOrigin>> =
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            decodeDomainOrigins(prefs.getString(KEY_ENTRIES, null))
        }.getOrDefault(emptyMap())

    fun save(context: Context, origins: Map<String, List<DomainOrigin>>) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_ENTRIES, encodeDomainOrigins(origins)).apply()
        }
    }
}
