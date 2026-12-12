package com.ccmra.adblockpro.data

/** State of the native `AdBlockPro DNS` core, read from `/api/v1/status`. */
data class CoreStatus(
    val displayName: String,
    val version: String,
    val rules: Int,
    val cacheEntries: Int,
    val rssBytes: Long,
    val filteringEnabled: Boolean?,
    val queriesTotal: Long,
    val queriesBlocked: Long,
    val avgDurationMs: Double,
) {
    val blockRate: Double
        get() = if (queriesTotal <= 0L) 0.0 else queriesBlocked.toDouble() / queriesTotal.toDouble()

    val rssMegabytes: Double
        get() = rssBytes / (1024.0 * 1024.0)
}

/** Subset of `bindhosts.sh --status` the companion app shows and toggles. */
data class ModuleStatus(
    val moduleVersion: String = "",
    val coreVersion: String = "",
    val state: String = "",
    val takeover: String = "",
    val vpnCompat: String = "",
    val vpnCompatState: String = "",
    val privateDnsMode: String = "",
    val ipv6DnsEnabled: Boolean = false,
) {
    val takeoverOn: Boolean get() = takeover == "on"

    /** A system Private DNS specifier sends queries past the module. */
    val privateDnsConflict: Boolean
        get() = privateDnsMode.isNotEmpty() && privateDnsMode != "off" && privateDnsMode != "unknown"

    val stateLabel: String
        get() = when (state) {
            "active" -> "运行中"
            "paused" -> "已停止"
            "bypassed" -> "未接管"
            "degraded" -> "状态异常"
            else -> "未知"
        }

    val vpnLabel: String
        get() = when (vpnCompatState) {
            "vpn" -> "VPN 已连接，模块避让"
            "netproxy_tun" -> "TUN 代理已连接，模块避让"
            "netproxy_ebpf" -> "eBPF 代理已连接，模块避让"
            "resume_wait" -> "等待代理恢复后重新接管"
            "unknown" -> "代理状态未知"
            "error" -> "代理避让异常"
            else -> if (vpnCompat == "on") "VPN 兼容已启用，当前无代理" else "未检测到 VPN"
        }

    val ipv6Label: String
        get() = if (ipv6DnsEnabled) "IPv6 DNS 接管已启用" else "仅接管 IPv4 DNS，IPv6 未接管"
}

/** One read of everything the overview needs. Nulls mean "not readable now". */
data class Snapshot(
    val core: CoreStatus?,
    val module: ModuleStatus?,
    val error: String?,
)

/** One compact read for the home-screen widget and the quiet status card. */
data class WidgetStatus(
    val takeover: Boolean? = null,
    val core: CoreStatus? = null,
)

/** Outcome of one control action, already reduced to a user-facing message. */
data class ActionResult(val ok: Boolean, val message: String)
