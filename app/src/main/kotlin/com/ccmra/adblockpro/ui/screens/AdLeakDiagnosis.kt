package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.QueryLogEntry

enum class AdLeakSeverity {
    BLOCKER,
    WARNING,
    INFO,
}

enum class AdLeakCategory {
    TRAFFIC_BYPASS,
    RULE_GAP,
    PROTOCOL_BYPASS,
    SAME_ORIGIN_OR_CACHE,
}

data class AdLeakCause(
    val category: AdLeakCategory,
    val severity: AdLeakSeverity,
    val title: String,
    val detail: String,
)

data class LeakedSdkCandidate(
    val domain: String,
    val hitCount: Int,
    val sdkHint: String,
    val alreadyBlacklisted: Boolean,
    val exactBlacklisted: Boolean = false,
)

data class AdLeakReport(
    val totalQueries: Int,
    val blockedQueries: Int,
    val allowedQueries: Int,
    val causes: List<AdLeakCause>,
    val leakedSdkDomains: List<LeakedSdkCandidate>,
)

/**
 * Classifies why an app may still display ads into actionable pure-DNS root causes:
 * 1. Traffic not reaching `abp-dns` (core off, Private DNS, VPN/Wi-Fi pause, IPv6 DNS bypass);
 * 2. Known ad SDK domains allowed through (rule gap);
 * 3. App-level encrypted/HTTPDNS bypass (missing bypass shields or zero queries seen);
 * 4. Same-origin business API or locally cached splash ad (pure DNS physical ceiling).
 */
fun diagnoseAdLeaks(
    module: ModuleStatus?,
    core: CoreStatus?,
    hasIpv6Dns: Boolean,
    entries: List<QueryLogEntry>,
    selectedApp: InstalledAppInfo?,
    personalBlacklist: Set<String>,
    sdkMatcher: (String) -> String? = AppDataParsers::matchSdkHint,
): AdLeakReport {
    val causes = ArrayList<AdLeakCause>()
    var hasTrafficBlocker = false

    if (module != null) {
        when {
            module.watchdogFuseActive -> {
                hasTrafficBlocker = true
                causes += AdLeakCause(
                    category = AdLeakCategory.TRAFFIC_BYPASS,
                    severity = AdLeakSeverity.BLOCKER,
                    title = "看门狗已熔断，当前未接管 DNS",
                    detail = "引擎连续异常已自动放行全机网络，请先在首页恢复服务后再复测。",
                )
            }
            !module.coreRunning || !module.takeoverOn -> {
                hasTrafficBlocker = true
                causes += AdLeakCause(
                    category = AdLeakCategory.TRAFFIC_BYPASS,
                    severity = AdLeakSeverity.BLOCKER,
                    title = "DNS 接管当前未运行",
                    detail = "流量正在直连系统默认 DNS，请先开启 DNS 接管。",
                )
            }
        }

        val filteringOn = core?.filteringEnabled ?: module.filteringEnabled ?: true
        if (!filteringOn) {
            hasTrafficBlocker = true
            causes += AdLeakCause(
                category = AdLeakCategory.TRAFFIC_BYPASS,
                severity = AdLeakSeverity.BLOCKER,
                title = "规则过滤已暂停",
                detail = "引擎仅做 DNS 转发而不拦截广告域名，请在首页恢复过滤。",
            )
        }

        if (module.privateDnsConflict) {
            hasTrafficBlocker = true
            causes += AdLeakCause(
                category = AdLeakCategory.TRAFFIC_BYPASS,
                severity = AdLeakSeverity.BLOCKER,
                title = "系统私人 DNS 正在绕过模块",
                detail = "当前系统私人 DNS 模式为 ${module.privateDnsMode}，应用加密查询不会经过 abp-dns，请到系统网络设置关闭私人 DNS。",
            )
        }

        when {
            module.vpnCompatState in setOf("vpn", "netproxy_tun", "netproxy_ebpf", "resume_wait") -> {
                hasTrafficBlocker = true
                causes += AdLeakCause(
                    category = AdLeakCategory.TRAFFIC_BYPASS,
                    severity = AdLeakSeverity.BLOCKER,
                    title = "代理/VPN 活跃，模块处于自动避让",
                    detail = "${module.vpnLabel}，避让期间流量由代理接管而非模块过滤。",
                )
            }
            module.wifiPause == "paused" -> {
                hasTrafficBlocker = true
                causes += AdLeakCause(
                    category = AdLeakCategory.TRAFFIC_BYPASS,
                    severity = AdLeakSeverity.BLOCKER,
                    title = "当前连接可信 Wi-Fi，已自动暂停接管",
                    detail = "可信 Wi-Fi 白名单生效期间不会过滤广告，如需拦截请移除该 Wi-Fi。",
                )
            }
        }

        if (hasIpv6Dns && module.ipv6DnsMode == "off") {
            causes += AdLeakCause(
                category = AdLeakCategory.TRAFFIC_BYPASS,
                severity = AdLeakSeverity.WARNING,
                title = "检测到 IPv6 DNS，可能从 IPv6 绕过拦截",
                detail = "当前仅接管 IPv4 DNS，应用优先走 IPv6 解析时不会命中规则。可在设置中开启 IPv6 防绕过或启用智能 AAAA 策略。",
            )
        }
    }

    val normalizedBlacklist = normalizePersonalDomainSet(personalBlacklist)
    class SdkAcc(val domain: String, val sdkHint: String, var hits: Int = 0)
    val sdkByDomain = LinkedHashMap<String, SdkAcc>()

    var blockedCount = 0
    var allowedCount = 0
    for (entry in entries) {
        if (entry.blocked) {
            blockedCount++
            continue
        }
        allowedCount++
        if (!AppDataParsers.isCountableAdLeakEntry(entry)) continue
        val domain = AppDataParsers.normalizeDomain(entry.domain)
        if (domain.isEmpty()) continue
        val hint = sdkMatcher(domain)?.takeIf { it.isNotBlank() } ?: continue
        val acc = sdkByDomain.getOrPut(domain) { SdkAcc(domain = domain, sdkHint = hint) }
        acc.hits += 1
    }

    val leakedSdkDomains = sdkByDomain.values
        .map { acc ->
            LeakedSdkCandidate(
                domain = acc.domain,
                hitCount = acc.hits,
                sdkHint = acc.sdkHint,
                alreadyBlacklisted = domainMatchesPersonalList(acc.domain, normalizedBlacklist),
                exactBlacklisted = acc.domain in normalizedBlacklist,
            )
        }
        .sortedWith(
            compareBy<LeakedSdkCandidate> { it.alreadyBlacklisted }
                .thenByDescending { it.hitCount }
                .thenBy { it.domain },
        )

    if (leakedSdkDomains.isNotEmpty()) {
        causes += AdLeakCause(
            category = AdLeakCategory.RULE_GAP,
            severity = AdLeakSeverity.WARNING,
            title = "发现 ${leakedSdkDomains.size} 个未拦截的广告 SDK 域名（规则缺口）",
            detail = "下方列出本应用最近放行的已知广告 SDK 域名，可直接点「加黑」并清理应用缓存复测。",
        )
    }

    if (!hasTrafficBlocker && entries.isEmpty()) {
        val targetLabel = selectedApp?.label?.let { "「$it」" } ?: "目标应用"
        causes += AdLeakCause(
            category = AdLeakCategory.PROTOCOL_BYPASS,
            severity = AdLeakSeverity.WARNING,
            title = "暂未捕获到${targetLabel}的 DNS 查询",
            detail = "请先切到${targetLabel}触发广告后再点刷新；若依然为 0 条，通常说明该应用内置 HTTPDNS 或 DoH 绕过了系统 DNS。",
        )
    }

    if (module != null && !hasTrafficBlocker) {
        val disabledShields = buildList {
            if (!module.httpdnsBlocked) add("HTTPDNS 拦截")
            if (!module.dot853Blocked) add("DoT 853 拦截")
        }
        if (disabledShields.isNotEmpty()) {
            causes += AdLeakCause(
                category = AdLeakCategory.PROTOCOL_BYPASS,
                severity = AdLeakSeverity.INFO,
                title = "部分防绕过开关尚未开启",
                detail = "当前未开启：${disabledShields.joinToString("、")}。可在「设置 → 拦截与缓存策略」按需开启（国内大厂开屏还可尝试开启 DoH 443 拦截）。",
            )
        }
    }

    if (!hasTrafficBlocker && entries.isNotEmpty() && leakedSdkDomains.isEmpty()) {
        causes += AdLeakCause(
            category = AdLeakCategory.SAME_ORIGIN_OR_CACHE,
            severity = AdLeakSeverity.INFO,
            title = "流量已正常经过引擎，未见已知广告 SDK 漏拦",
            detail = "最近共记录 ${entries.size} 条查询（已拦 $blockedCount 条）。若仍有开屏或信息流广告，通常为应用本地已缓存素材（可先清缓存复测）或与正常业务共用的同域接口（纯 DNS 物理上限，强拦会导致正常功能异常）。",
        )
    }

    return AdLeakReport(
        totalQueries = entries.size,
        blockedQueries = blockedCount,
        allowedQueries = allowedCount,
        causes = causes,
        leakedSdkDomains = leakedSdkDomains,
    )
}
