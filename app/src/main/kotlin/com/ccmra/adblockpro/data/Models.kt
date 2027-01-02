package com.ccmra.adblockpro.data

/** Live per-upstream latency and health metrics reported by `/api/v1/status`. */
data class UpstreamEndpointHealth(
    val server: String,
    val avgMs: Long = 0L,
    val successes: Long = 0L,
    val failures: Long = 0L,
    val penalized: Boolean = false,
)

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
    val queryLogEnabled: Boolean? = null,
    val apiVersion: Int? = null,
    val duplicateRules: Int = 0,
    val capabilities: Set<String> = emptySet(),
    val upstreamHealth: List<UpstreamEndpointHealth> = emptyList(),
) {
    fun hasCapability(name: String): Boolean = name in capabilities

    val penalizedUpstreamCount: Int
        get() = upstreamHealth.count { it.penalized }

    val blockRate: Double
        get() = if (queriesTotal <= 0L) 0.0 else queriesBlocked.toDouble() / queriesTotal.toDouble()

    val rssMegabytes: Double
        get() = rssBytes / (1024.0 * 1024.0)
}

/** Local loopback DNS probe entry inside `POST /api/v1/self-check`. */
data class SelfCheckLocalDns(
    val ok: Boolean = false,
    val latencyMs: Long = 0L,
    val error: String = "",
)

/** Live 4-hop connectivity self-check returned by `POST /api/v1/self-check`. */
data class SelfCheckResult(
    val ok: Boolean = false,
    val verdict: String = "unknown",
    val localDns: SelfCheckLocalDns = SelfCheckLocalDns(),
    val bootstrap: Map<String, String> = emptyMap(),
    val upstream: Map<String, String> = emptyMap(),
    val fallback: Map<String, String> = emptyMap(),
    val bootstrapOk: Int = 0,
    val bootstrapTotal: Int = 0,
    val upstreamOk: Int = 0,
    val upstreamTotal: Int = 0,
    val fallbackOk: Int = 0,
    val fallbackTotal: Int = 0,
) {
    val verdictTitle: String
        get() = when (verdict) {
            "ok" -> "DNS 链路正常"
            "bootstrap_blocked" -> "引导 DNS 不可达"
            "degraded_with_fallback" -> "主上游异常，备用可用"
            "upstream_failed" -> "上游 DNS 全部不可达"
            "local_listener_failed" -> "本地 DNS 监听无响应"
            else -> "无法确认链路状态"
        }
}

/** One entry from `GET /api/v1/stats` (`top_blocked_domains` / `top_queried_domains`). */
data class TopDomainStat(
    val domain: String,
    val count: Long,
)

/** One entry from `GET /api/v1/stats` (`top_blocked_uids`). */
data class TopUidStat(
    val uid: Int,
    val count: Long,
)

/** One active blocked-domain retry burst from `GET /api/v1/stats` (`retry_storms`). */
data class RetryStormStat(
    val uid: Int = 0,
    val domain: String,
    val count: Long,
    val windowSeconds: Int = 60,
)

/** Top-N rankings returned by `GET /api/v1/stats`. */
data class TopDomainsSnapshot(
    val blocked: List<TopDomainStat> = emptyList(),
    val queried: List<TopDomainStat> = emptyList(),
    val filterHits: Map<String, Long> = emptyMap(),
    val blockedUids: List<TopUidStat> = emptyList(),
    val retryStorms: List<RetryStormStat> = emptyList(),
)

/** Local module-bundled companion APK version compared against installed app versionCode. */
data class BundledCompanionUpdate(
    val installedVersionCode: Long = 0L,
    val bundledVersionCode: Long = 0L,
    val scriptPath: String = "",
) {
    val hasUpdate: Boolean
        get() = bundledVersionCode > 0L &&
            installedVersionCode > 0L &&
            bundledVersionCode > installedVersionCode &&
            scriptPath.isNotBlank()
}

/** One active subscription reported by `dns_filter_json` in `bindhosts.sh --status`. */
data class ActiveSubscription(
    val id: Long,
    val name: String,
    val url: String,
    val sourceUrl: String,
    val listType: String, // "block" | "allow" | "rewrite"
    val enabled: Boolean,
    val rulesCount: Int?,
    val lastUpdated: String,
    val status: String,
    val isLocalMirror: Boolean,
    val duplicateRules: Int = 0,
) {
    val rawAddress: String get() = sourceUrl.ifBlank { url }
    val isRewrite: Boolean get() = listType == "rewrite"
}

/** One rule history snapshot (`id:count`) from `history=` in `bindhosts.sh --status`. */
data class RuleHistoryEntry(
    val id: String,
    val count: Int,
)

/** One online recommendation item from `webui-job.sh config rule-catalog`. */
data class CatalogItem(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val url: String,
    val special: String = "",
    val companionNote: String = "",
    val overlapNote: String = "",
    val brands: List<String> = emptyList(),
) {
    val isShared: Boolean get() = special == "shared" || url == "shared"
}

/** Parsed online catalog payload from `rule-catalog` / `rule-catalog refresh`. */
data class RuleCatalog(
    val revision: Long = 0L,
    val items: List<CatalogItem> = emptyList(),
)

/** DNS engine policy (`bindhosts.sh --dns-policy-info` / `--dns-policy`). */
data class DnsPolicyInfo(
    val available: Boolean = false,
    val blockMode: String = "ip", // ip | nxdomain | refused
    val optimisticCache: Boolean = true,
    val blockDohCanary: Boolean = true,
    val blockDot853: Boolean = false,
    val blockHttpDns: Boolean = false,
    val ipv6DnsMode: String = "off", // off | redirect | block
    val aaaaPolicy: String = "off", // off | ipv4_preferred | nodata_all
    val aaaaPolicySupported: Boolean = false,
    val blockDoh: Boolean = false,
    val supportsBlockDoh: Boolean = false,
    val sniBlock: Boolean = false,
    val supportsSniBlock: Boolean = false,
)

/** Aggregated domain entry from `webui-job.sh observe-result <id>`. */
data class ObservationDomain(
    val domain: String,
    val count: Int,
    val reason: String,
    val filterId: String,
    val ruleText: String,
    val source: String,
) {
    val isWhitelisted: Boolean
        get() = reason.startsWith("FilteredWhiteList", ignoreCase = true) ||
            reason.startsWith("NotFilteredWhiteList", ignoreCase = true)

    val isBlocked: Boolean
        get() = !reason.equals("FilteredSafeSearch", ignoreCase = true) &&
            !isWhitelisted &&
            (reason.startsWith("Filtered", ignoreCase = true) ||
                ((filterId.toLongOrNull() ?: 0L) > 0L && !reason.startsWith("NotFiltered", ignoreCase = true)))
}

/** Subset of `bindhosts.sh --status` + `settings.conf` shown and controlled by the app. */
data class ModuleStatus(
    val moduleVersion: String = "",
    val coreVersion: String = "",
    val state: String = "",
    val takeover: String = "",
    val vpnCompat: String = "",
    val vpnCompatState: String = "",
    val wifiPause: String = "",
    val privateDnsMode: String = "",
    val ipv6DnsEnabled: Boolean = false,
    val ipv6DnsBlocked: Boolean = false,
    val blockedRules: Int = 0,
    val blockingMode: String = "balanced",
    val filteringEnabled: Boolean? = null,
    val autoUpdate: Boolean = false,
    val autostart: Boolean = false,
    val noticeEnabled: Boolean = true,
    val noticeDismissedIds: Set<String> = emptySet(),
    val perAppTproxy: Boolean = false,
    val perAppDnsMode: String = "",
    val tproxySupported: Boolean = false,
    val sniSupported: Boolean = false,
    val sniBlockEnabled: Boolean = false,
    val sniBlockSupported: Boolean = false,
    val dnsRedirect: Boolean = false,
    val dnsRedirectRaw: String = "",
    val dnsCoreRunning: String = "",
    val dnsListener: String = "",
    val watchdogRunning: String = "",
    val watchdogTripped: Boolean = false,
    val watchdogFuseReason: String = "",
    val httpdnsBlocked: Boolean = false,
    val dot853Blocked: Boolean = false,
    val lastUpdateEpoch: Long = 0L,
    val dnsRssKb: Long = 0L,
    val dnsPssKb: Long = 0L,
    val dnsMemSource: String = "",
    val dnsMemSampledAt: Long = 0L,
    val dnsCacheEntries: Int = 0,
    val dnsHealth: String = "",
    val deviceBrand: String = "",
    val bundledCompanionVersion: Long = 0L,
    val bundledCompanionScript: String = "",
    val subscriptions: List<ActiveSubscription> = emptyList(),
    val history: List<RuleHistoryEntry> = emptyList(),
    val statsQueriesTotal: Long? = null,
    val statsQueriesBlocked: Long? = null,
    val statsAvgMs: Double? = null,
) {
    val takeoverOn: Boolean get() = takeover == "on"

    val ipv6DnsMode: String
        get() = when {
            !ipv6DnsEnabled -> "off"
            ipv6DnsBlocked -> "block"
            else -> "redirect"
        }

    val watchdogRebootRequired: Boolean
        get() = dnsHealth == "vpn_resume_wait" && watchdogRunning == "0"

    val watchdogFuseActive: Boolean
        get() = watchdogTripped && dnsCoreRunning != "1"

    val coreRunning: Boolean
        get() = when (dnsCoreRunning) {
            "1" -> true
            "0" -> false
            else -> state in setOf("active", "degraded", "bypassed")
        }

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

    val takeoverModeSubtitle: String
        get() = when {
            dnsHealth in setOf("vpn_paused", "vpn_state_unknown", "vpn_resume_wait", "wifi_paused", "wifi_resume_wait") || !takeoverOn -> "已暂停"
            dnsHealth == "takeover_state_unknown" -> "接管状态未知"
            dnsRedirect && (perAppTproxy || perAppDnsMode == "tproxy") -> "分应用 TPROXY 接管中"
            dnsRedirect -> "全局 IPv4 重定向"
            else -> "尚未接管"
        }

    val takeoverStatusTag: String
        get() = when {
            watchdogFuseActive -> "已熔断"
            dnsRedirect -> "重定向已应用"
            dnsHealth == "vpn_paused" -> if (vpnCompatState.startsWith("netproxy_")) "NetProxy 下暂停" else "VPN 下暂停"
            dnsHealth == "wifi_paused" -> "可信 Wi-Fi 下暂停"
            dnsHealth == "vpn_state_unknown" -> "状态未知，已旁路"
            dnsHealth == "vpn_resume_wait" -> if (watchdogRebootRequired) "需重启" else "等待恢复"
            dnsHealth == "wifi_resume_wait" -> "等待恢复"
            dnsHealth == "vpn_compat_error" -> "自动旁路状态异常"
            dnsHealth == "wifi_compat_error" -> "可信 Wi-Fi 兼容异常"
            dnsRedirectRaw == "0" && takeover == "off" -> "主动关闭"
            dnsRedirectRaw == "0" -> "重定向未应用"
            dnsRedirectRaw == "unknown" -> "重定向状态未知"
            !takeoverOn -> "主动关闭"
            else -> "未生效"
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
    val vpnCompatState: String = "",
    val wifiPause: String = "",
    val watchdogTripped: Boolean = false,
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
    val listType: String = "block", // "block" | "rewrite"
) {
    val isCustom: Boolean get() = id == "custom"
    val isShared: Boolean get() = url == "shared" || id == "shared"
    val isRewrite: Boolean get() = listType == "rewrite"
}

/** Parsed payload of `webui-config.sh list-sources`. */
data class RuleSourcesSnapshot(
    val mode: String = "balanced",
    val sources: List<RuleSource> = emptyList(),
    val pendingAdds: List<String> = emptyList(),
    val pendingRemoves: List<String> = emptyList(),
    val pendingReplaces: List<Pair<String, String>> = emptyList(),
    val loadError: String? = null,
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

/** One maintenance notice from `scripts/notice.sh list|history`. */
data class NoticeItem(
    val id: String,
    val type: String,
    val title: String,
    val body: String,
    val url: String,
    val priority: String,
    val isRead: Boolean = false,
) {
    val isHighPriority: Boolean get() = priority == "high"
}

/** Result of `webui-config.sh check-update`. */
data class UpdateCheckResult(
    val ok: Boolean,
    val summary: String,
    val raw: String = "",
    val currentVersion: String = "",
    val currentCode: Int = 0,
    val remoteVersion: String = "",
    val remoteCode: Int = 0,
    val hasUpdate: Boolean = false,
    val upToDate: Boolean = false,
    val localNewer: Boolean = false,
    val downloadUrl: String = "",
    val changelogUrl: String = "",
)

/** Result of `bindhosts.sh --check-domain <domain>`. */
data class DomainCheckResult(
    val domain: String,
    val ok: Boolean,
    val verdictTitle: String,
    val detail: String,
    val matchedRule: String = "",
    val isBlocked: Boolean = false,
    val isNotFound: Boolean = false,
    val isRewritten: Boolean = false,
)

/** Installed Android app info used by the Domain Observation & Live Query pickers. */
data class InstalledAppInfo(
    val uid: Int,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

/** Trusted Wi-Fi list & current SSID from `bindhosts.sh --get-trusted-wifi` / `--current-wifi-ssid`. */
data class TrustedWifiState(
    val currentSsid: String = "",
    val ssids: List<String> = emptyList(),
    val loaded: Boolean = false,
    val error: String = "",
)

/** Editable upstream DNS fields from `webui-job.sh dns-info`. */
data class DnsUpstreamConfig(
    val upstreamDns: List<String> = emptyList(),
    val bootstrapDns: List<String> = emptyList(),
    val fallbackDns: List<String> = emptyList(),
    val upstreamMode: String = "load_balance", // load_balance | parallel | fastest_addr
)

/** Full response of `webui-job.sh dns-info`. */
data class DnsUpstreamInfo(
    val editable: Boolean = false,
    val backupAvailable: Boolean = false,
    val revision: String = "",
    val config: DnsUpstreamConfig = DnsUpstreamConfig(),
)

/** Single server row from `webui-job.sh dns-test <payload>`. */
data class DnsTestRow(
    val server: String,
    val ok: Boolean,
)

/** Saved AI provider status from `webui-job.sh ai-status`. */
data class AiConfigState(
    val configured: Boolean = false,
    val endpoint: String = "https://api.deepseek.com/chat/completions",
    val model: String = "deepseek-flash",
    val hasKey: Boolean = false,
)

/** Response of `bindhosts.sh --feedback submit|export`. */
data class FeedbackReply(
    val ok: Boolean,
    val id: String = "",
    val replyToken: String = "",
    val path: String = "",
    val message: String = "",
)

/** Single reply inside a tracked feedback thread (`bindhosts.sh --feedback status`). */
data class FeedbackThreadComment(
    val id: Long = 0L,
    val role: String = "dev",
    val body: String = "",
    val createdAt: String = "",
)

/** Status payload returned by `bindhosts.sh --feedback status|reply`. */
data class FeedbackThreadStatus(
    val ok: Boolean,
    val id: String = "",
    val issueState: String = "open",
    val remainingFollowups: Int = 5,
    val replies: List<FeedbackThreadComment> = emptyList(),
    val message: String = "",
)

/** Locally persisted submitted feedback ticket + latest fetched reply thread. */
data class FeedbackTicketRecord(
    val id: String,
    val replyToken: String,
    val kind: String,
    val preview: String,
    val createdAtMs: Long,
    val issueState: String = "open",
    val seenDevCount: Int = 0,
    val knownDevCount: Int = 0,
    val remainingFollowups: Int = 5,
    val lastCheckedAtMs: Long = 0L,
    val replies: List<FeedbackThreadComment> = emptyList(),
) {
    val unreadCount: Int get() = (knownDevCount - seenDevCount).coerceAtLeast(0)
}

/** Parsed result of a timed observation job (`webui-job.sh observe-result <id>`). */
data class ObservationResult(
    val domains: List<ObservationDomain> = emptyList(),
    val truncated: Boolean = false,
    val error: String? = null,
)

/** Single domain verdict returned by `webui-job.sh ai-poll <id>`. */
data class AiAnalysisItem(
    val domain: String,
    val verdict: String,
    val reason: String,
) {
    fun isSelectable(falsePositiveMode: Boolean): Boolean =
        if (falsePositiveMode) verdict != "keep_blocked" else verdict != "essential"
}

/** Polling response from `webui-job.sh ai-poll <id>`. */
data class AiPollState(
    val status: String, // queued | running | success | failed
    val mode: String = "analyze",
    val results: List<AiAnalysisItem> = emptyList(),
    val error: String = "",
)
