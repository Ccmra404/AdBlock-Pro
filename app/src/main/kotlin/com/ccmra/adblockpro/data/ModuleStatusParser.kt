package com.ccmra.adblockpro.data

/**
 * Parses `bindhosts.sh --status`, whose contract is `key=value` lines.
 *
 * The `module=` line carries both versions in one value, the `state=` line packs
 * three fields into one space-separated line, and diagnostic/JSON lines are
 * ignored.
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
        val value = token.substringAfter('=', "").trim()
        return when (key) {
            "state" -> status.copy(state = value)
            "dns_takeover" -> status.copy(takeover = value)
            "vpn_compat" -> status.copy(vpnCompat = value)
            "vpn_compat_state" -> status.copy(vpnCompatState = value)
            "private_dns_mode" -> status.copy(privateDnsMode = value)
            "enable_ipv6_dns" -> status.copy(ipv6DnsEnabled = value == "true")
            else -> status
        }
    }
}
