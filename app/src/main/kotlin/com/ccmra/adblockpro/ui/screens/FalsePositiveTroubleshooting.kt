package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.QueryLogEntry
import java.time.Instant
import java.time.OffsetDateTime

data class BlockedDomainCandidate(
    val domain: String,
    val hitCount: Int,
    val latestTime: String,
    val ruleText: String,
    val filterListId: Long?,
    val sdkHint: String?,
    val alreadyWhitelisted: Boolean,
    val exactWhitelisted: Boolean = false,
)

/**
 * Aggregates blocked query log entries into deduplicated false-positive candidates.
 *
 * Ordering prioritizes likely false positives:
 * 1. Not yet whitelisted before already whitelisted;
 * 2. Non-SDK domains (`sdkHint == null`) before known ad SDK domains;
 * 3. Descending hit count, then lexicographical domain order.
 */
fun aggregateBlockedCandidates(
    entries: List<QueryLogEntry>,
    personalWhitelist: Set<String>,
    sdkMatcher: (String) -> String? = AppDataParsers::matchSdkHint,
): List<BlockedDomainCandidate> {
    if (entries.isEmpty()) return emptyList()
    val normalizedWhitelist = normalizePersonalDomainSet(personalWhitelist)

    class Acc(
        val domain: String,
        var hitCount: Int = 0,
        var latestTime: String = "",
        var ruleText: String = "",
        var filterListId: Long? = null,
    )

    val byDomain = LinkedHashMap<String, Acc>()
    for (entry in entries) {
        if (!entry.blocked) continue
        val domain = AppDataParsers.normalizeDomain(entry.domain)
        if (domain.isEmpty()) continue
        val acc = byDomain.getOrPut(domain) { Acc(domain) }
        acc.hitCount += 1

        val entryTime = entry.time.trim()
        val entryRule = entry.rule.trim()
        val entryFilterId = entry.filterId.takeIf { it > 0L }
        if (isNewerBlockedTimestamp(entryTime, acc.latestTime)) {
            acc.latestTime = entryTime
            if (entryRule.isNotEmpty()) acc.ruleText = entryRule
            if (entryFilterId != null) acc.filterListId = entryFilterId
        } else {
            if (acc.ruleText.isEmpty() && entryRule.isNotEmpty()) acc.ruleText = entryRule
            if (acc.filterListId == null && entryFilterId != null) acc.filterListId = entryFilterId
        }
    }

    return byDomain.values
        .map { acc ->
            BlockedDomainCandidate(
                domain = acc.domain,
                hitCount = acc.hitCount,
                latestTime = acc.latestTime,
                ruleText = acc.ruleText,
                filterListId = acc.filterListId,
                sdkHint = sdkMatcher(acc.domain)?.takeIf { it.isNotBlank() },
                alreadyWhitelisted = domainMatchesPersonalList(acc.domain, normalizedWhitelist),
                exactWhitelisted = acc.domain in normalizedWhitelist,
            )
        }
        .sortedWith(
            compareBy<BlockedDomainCandidate> { it.alreadyWhitelisted }
                .thenBy { it.sdkHint != null }
                .thenByDescending { it.hitCount }
                .thenBy { it.domain },
        )
}

private fun isNewerBlockedTimestamp(candidate: String, current: String): Boolean {
    if (candidate.isEmpty()) return false
    if (current.isEmpty()) return true
    val candMs = parseBlockedIsoMs(candidate)
    val curMs = parseBlockedIsoMs(current)
    return if (candMs != null && curMs != null) {
        candMs > curMs
    } else {
        candidate > current
    }
}

/**
 * Matches a personal whitelist input against installed Android app package names
 * so users who paste an app package name into the domain whitelist can be
 * guided straight to per-app exclusion instead of saving a useless domain rule.
 */
fun findInstalledAppByPackageInput(
    rawInput: String,
    installedApps: List<InstalledAppInfo>,
): InstalledAppInfo? {
    val normalized = AppDataParsers.normalizeDomain(rawInput)
    if (normalized.isEmpty()) return null
    return installedApps.firstOrNull { it.packageName.equals(normalized, ignoreCase = true) }
}

private fun parseBlockedIsoMs(raw: String): Long? = try {
    OffsetDateTime.parse(raw).toInstant().toEpochMilli()
} catch (_: Exception) {
    try {
        Instant.parse(raw).toEpochMilli()
    } catch (_: Exception) {
        null
    }
}
