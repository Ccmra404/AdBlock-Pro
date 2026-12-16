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

/** Subset of `bindhosts.sh --status` + `settings.conf` shown and controlled by the app. */
data class ModuleStatus(
    val moduleVersion: String = "",
    val coreVersion: String = "",
    val state: String = "",
    val takeover: String = "",
    val vpnCompat: String = "",
    val vpnCompatState: String = "",
    val privateDnsMode: String = "",
    val ipv6DnsEnabled: Boolean = false,
    val blockedRules: Int = 0,
    val blockingMode: String = "balanced",
    val filteringEnabled: Boolean? = null,
    val autoUpdate: Boolean = false,
    val autostart: Boolean = false,
    val noticeEnabled: Boolean = true,
    val perAppTproxy: Boolean = false,
    val perAppDnsMode: String = "",
    val tproxySupported: Boolean = false,
    val httpdnsBlocked: Boolean = false,
    val dot853Blocked: Boolean = false,
    val lastUpdateEpoch: Long = 0L,
    val dnsRssKb: Long = 0L,
    val dnsCacheEntries: Int = 0,
    val dnsHealth: String = "",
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

    val takeoverDetailLabel: String
        get() = when {
            !takeoverOn -> "未接管"
            perAppTproxy || perAppDnsMode == "tproxy" -> "分应用 TPROXY"
            else -> "全局 IPv4 重定向"
        }

    val blockingModeLabel: String
        get() = when (blockingMode) {
            "light" -> "轻量"
            "strict" -> "严格"
            else -> "均衡"
        }
}

/** One read of everything the overview needs. Nulls mean "not readable now". */
data class Snapshot(
    val core: CoreStatus?,
    val module: ModuleStatus?,
    val error: String?,
    val loopbackConnected: Boolean = false,
)

/** One compact read for the home-screen widget and the quiet status card. */
data class WidgetStatus(
    val takeover: Boolean? = null,
    val core: CoreStatus? = null,
)

/** Outcome of one control action, already reduced to a user-facing message. */
data class ActionResult(val ok: Boolean, val message: String)

/** One rule subscription source from `webui-config.sh list-sources`. */
data class RuleSource(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val kind: String,
    val removable: Boolean,
    val rulesCount: Int? = null,
) {
    val isCustom: Boolean get() = id == "custom"
    val isShared: Boolean get() = url == "shared" || id == "shared"
}

/** Parsed payload of `webui-config.sh list-sources`. */
data class RuleSourcesSnapshot(
    val mode: String = "balanced",
    val sources: List<RuleSource> = emptyList(),
)

/** One entry from `webui-job.sh recent`. */
data class OperationLogEntry(
    val id: String,
    val status: String,
    val action: String,
    val argument: String,
    val summary: String,
) {
    val isSuccess: Boolean get() = status == "success"
    val isFailure: Boolean get() = status == "failure"
    val isRunning: Boolean get() = status == "running"
}

/** One maintenance notice from `scripts/notice.sh list`. */
data class NoticeItem(
    val id: String,
    val type: String,
    val title: String,
    val body: String,
    val url: String,
    val priority: String,
) {
    val isHighPriority: Boolean get() = priority == "high"
}

/** Result of `webui-config.sh check-update`. */
data class UpdateCheckResult(
    val ok: Boolean,
    val summary: String,
    val raw: String = "",
)

/** Installed Android app info used by the Live Query per-app picker. */
data class InstalledAppInfo(
    val uid: Int,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)
