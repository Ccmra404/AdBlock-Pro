package com.ccmra.adblockpro.data

/**
 * Parses `bindhosts.sh --status` plus key `settings.conf` lines (`key=value`),
 * including `dns_filter_json`, `module_source_map`, `dns_stats_json`, and `history`.
 */
object ModuleStatusParser {

    private const val VERSION_SEPARATOR = " / "
    private const val VERSION_PREFIX = "version="
    private val NOTICE_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    internal val ALLOWED_COMPANION_SCRIPTS = setOf(
        "/data/adb/modules/bindhosts_personal/scripts/install-companion.sh",
        "/data/adb/modules_update/bindhosts_personal/scripts/install-companion.sh",
    )

    fun parse(raw: String): ModuleStatus {
        var status = ModuleStatus()
        var rawFilterJson = ""
        var rawSourceMap = ""

        for (line in raw.lineSequence()) {
            val text = line.trim()
            if (text.isEmpty() || text.startsWith("[") || text.startsWith("#")) continue
            when {
                text.startsWith("module=") -> {
                    status = parseVersionLine(status, text.removePrefix("module="))
                }
                text.startsWith("state=") -> {
                    status = text.split(' ').fold(status) { acc, token -> applyToken(acc, token) }
                }
                text.startsWith("dns_filter_json=") -> {
                    rawFilterJson = text.removePrefix("dns_filter_json=").trim()
                }
                text.startsWith("module_source_map=") -> {
                    rawSourceMap = text.removePrefix("module_source_map=").trim()
                }
                text.startsWith("dns_stats_json=") -> {
                    val json = text.removePrefix("dns_stats_json=").trim()
                    status = parseStatsJson(status, json)
                }
                text.startsWith("history=") -> {
                    status = status.copy(history = parseHistory(text.removePrefix("history=").trim()))
                }
                else -> {
                    status = applyToken(status, text)
                }
            }
        }

        if (rawFilterJson.isNotEmpty()) {
            val sourceMap = parseSourceMap(rawSourceMap)
            status = status.copy(
                subscriptions = AppDataParsers.parseActiveSubscriptions(rawFilterJson, sourceMap),
            )
        }
        return status
    }

    private fun parseVersionLine(status: ModuleStatus, value: String): ModuleStatus {
        val versions = value.removePrefix(VERSION_PREFIX).split(VERSION_SEPARATOR)
        return status.copy(
            moduleVersion = versions.getOrNull(0)?.trim().orEmpty(),
            coreVersion = versions.getOrNull(1)?.trim().orEmpty(),
        )
    }

    private fun parseStatsJson(status: ModuleStatus, json: String): ModuleStatus {
        val queries = Regex("\"num_dns_queries\"\\s*:\\s*([0-9]+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
        val blocked = Regex("\"num_blocked_filtering\"\\s*:\\s*([0-9]+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
        val avgSec = Regex("\"avg_processing_time\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
            .find(json)?.groupValues?.get(1)?.toDoubleOrNull()
        return status.copy(
            statsQueriesTotal = queries ?: status.statsQueriesTotal,
            statsQueriesBlocked = blocked ?: status.statsQueriesBlocked,
            statsAvgMs = avgSec?.let { it * 1000.0 } ?: status.statsAvgMs,
        )
    }

    private fun parseHistory(raw: String): List<RuleHistoryEntry> {
        if (raw.isBlank()) return emptyList()
        return raw.split(',').mapNotNull { token ->
            val trimmed = token.trim()
            val idx = trimmed.indexOf(':')
            if (idx <= 0) return@mapNotNull null
            val id = trimmed.substring(0, idx).trim()
            val count = trimmed.substring(idx + 1).trim().toIntOrNull() ?: 0
            if (id.isEmpty()) null else RuleHistoryEntry(id = id, count = count)
        }
    }

    private fun parseSourceMap(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val targetToSource = LinkedHashMap<String, String>()
        for (pair in raw.split('|')) {
            val tab = pair.indexOf('\t')
            if (tab > 0 && tab < pair.lastIndex) {
                val source = pair.substring(0, tab).trim()
                val target = pair.substring(tab + 1).trim()
                if (source.isNotEmpty() && target.isNotEmpty()) {
                    targetToSource[target] = source
                }
            }
        }
        return targetToSource
    }

    private fun applyToken(status: ModuleStatus, token: String): ModuleStatus {
        val key = token.substringBefore('=', "")
        if (key.isEmpty()) return status
        val value = token.substringAfter('=', "").trim().trim('"')
        return when (key) {
            "state" -> status.copy(state = value)
            "blocked" -> status.copy(blockedRules = value.toIntOrNull() ?: status.blockedRules)
            "mode" -> status.copy(blockingMode = value.ifEmpty { status.blockingMode })
            "filtering_enabled" -> status.copy(
                filteringEnabled = when (value) {
                    "true", "on", "1" -> true
                    "false", "off", "0" -> false
                    else -> status.filteringEnabled
                },
            )
            "dns_takeover" -> status.copy(takeover = value)
            "vpn_compat" -> status.copy(vpnCompat = value)
            "vpn_compat_state" -> status.copy(vpnCompatState = value)
            "wifi_pause" -> status.copy(wifiPause = value)
            "private_dns_mode" -> status.copy(privateDnsMode = value)
            "enable_ipv6_dns" -> status.copy(ipv6DnsEnabled = value == "true" || value == "on")
            "block_ipv6_dns" -> status.copy(ipv6DnsBlocked = value == "true" || value == "on")
            "ipv6_dns_mode" -> when (value) {
                "redirect" -> status.copy(ipv6DnsEnabled = true, ipv6DnsBlocked = false)
                "block" -> status.copy(ipv6DnsEnabled = true, ipv6DnsBlocked = true)
                "off" -> status.copy(ipv6DnsEnabled = false, ipv6DnsBlocked = false)
                else -> status
            }
            "auto_update" -> status.copy(autoUpdate = value != "off" && value != "false" && value != "0")
            "autostart" -> status.copy(autostart = value != "off" && value != "false" && value != "0")
            "notice_enabled" -> {
                val lowered = value.trim().trim('"').lowercase()
                status.copy(noticeEnabled = lowered !in setOf("off", "no", "false", "0", "disabled"))
            }
            "notice_dismissed" -> {
                val ids = value.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && NOTICE_ID_REGEX.matches(it) }
                    .take(128)
                    .toSet()
                status.copy(noticeDismissedIds = ids)
            }
            "per_app_tproxy" -> status.copy(perAppTproxy = value == "on" || value == "true")
            "per_app_dns_mode" -> status.copy(perAppDnsMode = value)
            "tproxy_supported" -> status.copy(tproxySupported = value == "1" || value == "true" || value == "on")
            "sni_supported" -> status.copy(sniSupported = value == "1" || value == "true" || value == "on")
            "sni_block" -> status.copy(sniBlockEnabled = value == "on" || value == "true" || value == "1")
            "sni_block_supported" -> status.copy(sniBlockSupported = value == "1" || value == "true" || value == "on")
            "dns_redirect" -> status.copy(
                dnsRedirect = value == "1" || value == "true" || value == "on",
                dnsRedirectRaw = value,
            )
            "dns_core_running" -> status.copy(dnsCoreRunning = value)
            "dns_listener" -> status.copy(dnsListener = value)
            "watchdog_running" -> status.copy(watchdogRunning = value)
            "watchdog_tripped" -> status.copy(watchdogTripped = value == "1" || value == "true")
            "watchdog_fuse_reason" -> status.copy(watchdogFuseReason = value)
            "block_httpdns" -> status.copy(httpdnsBlocked = value == "on" || value == "true" || value == "1")
            "block_dot_853" -> status.copy(dot853Blocked = value == "on" || value == "true" || value == "1")
            "last_update" -> status.copy(lastUpdateEpoch = value.toLongOrNull() ?: status.lastUpdateEpoch)
            "dns_rss_kb" -> status.copy(dnsRssKb = value.toLongOrNull() ?: status.dnsRssKb)
            "dns_pss_kb" -> status.copy(dnsPssKb = value.toLongOrNull() ?: status.dnsPssKb)
            "dns_mem_source" -> status.copy(dnsMemSource = value)
            "dns_mem_sampled_at" -> status.copy(dnsMemSampledAt = value.toLongOrNull() ?: status.dnsMemSampledAt)
            "dns_cache_entries" -> status.copy(dnsCacheEntries = value.toIntOrNull() ?: status.dnsCacheEntries)
            "dns_health" -> status.copy(dnsHealth = value)
            "device_brand" -> status.copy(deviceBrand = value.lowercase())
            "bundled_companion_version" -> status.copy(
                bundledCompanionVersion = value.toLongOrNull()?.takeIf { it > 0L } ?: status.bundledCompanionVersion,
            )
            "bundled_companion_script" -> status.copy(
                bundledCompanionScript = value.takeIf { it in ALLOWED_COMPANION_SCRIPTS } ?: status.bundledCompanionScript,
            )
            else -> status
        }
    }
}
