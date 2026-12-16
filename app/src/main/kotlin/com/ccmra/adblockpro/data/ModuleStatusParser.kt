package com.ccmra.adblockpro.data

/**
 * Parses `bindhosts.sh --status` plus key `settings.conf` lines (`key=value`).
 */
object ModuleStatusParser {

    private const val VERSION_SEPARATOR = " / "
    private const val VERSION_PREFIX = "version="

    fun parse(raw: String): ModuleStatus {
        var status = ModuleStatus()
        for (line in raw.lineSequence()) {
            val text = line.trim()
            if (text.isEmpty() || text.startsWith("[") || text.startsWith("#")) continue
            status = if (text.startsWith("module=")) {
                parseVersionLine(status, text.removePrefix("module="))
            } else if (text.startsWith("state=")) {
                text.split(' ').fold(status) { acc, token -> applyToken(acc, token) }
            } else {
                applyToken(status, text)
            }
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
            "private_dns_mode" -> status.copy(privateDnsMode = value)
            "enable_ipv6_dns" -> status.copy(ipv6DnsEnabled = value == "true" || value == "on")
            "auto_update" -> status.copy(autoUpdate = value == "on" || value == "true")
            "autostart" -> status.copy(autostart = value == "on" || value == "true")
            "notice_enabled" -> status.copy(noticeEnabled = value != "off" && value != "false" && value != "0")
            "per_app_tproxy" -> status.copy(perAppTproxy = value == "on" || value == "true")
            "per_app_dns_mode" -> status.copy(perAppDnsMode = value)
            "tproxy_supported" -> status.copy(tproxySupported = value == "1" || value == "true" || value == "on")
            "block_httpdns" -> status.copy(httpdnsBlocked = value == "on" || value == "true" || value == "1")
            "block_dot_853" -> status.copy(dot853Blocked = value == "on" || value == "true" || value == "1")
            "last_update" -> status.copy(lastUpdateEpoch = value.toLongOrNull() ?: status.lastUpdateEpoch)
            "dns_rss_kb" -> status.copy(dnsRssKb = value.toLongOrNull() ?: status.dnsRssKb)
            "dns_cache_entries" -> status.copy(dnsCacheEntries = value.toIntOrNull() ?: status.dnsCacheEntries)
            "dns_health" -> status.copy(dnsHealth = value)
            else -> status
        }
    }
}
