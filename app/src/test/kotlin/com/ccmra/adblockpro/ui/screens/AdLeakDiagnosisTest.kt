package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.QueryLogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdLeakDiagnosisTest {

    private fun healthyModule(
        httpdnsBlocked: Boolean = true,
        dot853Blocked: Boolean = true,
        ipv6DnsEnabled: Boolean = true,
    ) = ModuleStatus(
        state = "active",
        takeover = "on",
        dnsCoreRunning = "1",
        filteringEnabled = true,
        privateDnsMode = "off",
        vpnCompatState = "none",
        ipv6DnsEnabled = ipv6DnsEnabled,
        httpdnsBlocked = httpdnsBlocked,
        dot853Blocked = dot853Blocked,
    )

    private fun entry(
        domain: String,
        blocked: Boolean = false,
        whitelisted: Boolean = false,
        rewritten: Boolean = false,
    ) = QueryLogEntry(
        domain = domain,
        qtype = "A",
        blocked = blocked,
        reason = when {
            blocked -> "FilteredBlackList"
            whitelisted -> "FilteredWhiteList"
            rewritten -> "Rewrite"
            else -> "NotFilteredNotFound"
        },
        rule = "",
        cname = "",
        clientUid = 10200,
        elapsedMs = "1.2",
        time = "2026-12-25T12:00:00Z",
        source = "dns",
    )

    @Test
    fun `detects private dns, vpn pause and ipv6 bypass`() {
        val mod = healthyModule(ipv6DnsEnabled = false).copy(
            privateDnsMode = "hostname",
            vpnCompatState = "vpn",
        )
        val report = diagnoseAdLeaks(
            module = mod,
            core = null,
            hasIpv6Dns = true,
            entries = emptyList(),
            selectedApp = null,
            personalBlacklist = emptySet(),
        )

        val categories = report.causes.map { it.category }
        assertTrue(categories.contains(AdLeakCategory.TRAFFIC_BYPASS))
        assertTrue(report.causes.any { it.title.contains("私人 DNS") })
        assertTrue(report.causes.any { it.title.contains("VPN") })
        assertTrue(report.causes.any { it.title.contains("IPv6 DNS") })
        assertTrue(report.causes.none { it.title.contains("%") || it.detail.contains("%") })
    }

    @Test
    fun `aggregates unblocked ad sdk domains as rule gap and marks personal blacklist`() {
        val entries = listOf(
            entry("api.pangolin-sdk-toutiao.com", blocked = false),
            entry("api.pangolin-sdk-toutiao.com", blocked = false),
            entry("gdt.qq.com", blocked = false),
            entry("ads.blocked.example", blocked = true),
            entry("api.coolapk.com", blocked = false),
            entry("umeng.com", blocked = false, whitelisted = true),
        )
        val report = diagnoseAdLeaks(
            module = healthyModule(),
            core = CoreStatus("AdBlockPro DNS", "0.1.0", 1000, 10, 1024, true, 100, 20, 1.0),
            hasIpv6Dns = false,
            entries = entries,
            selectedApp = InstalledAppInfo(uid = 10200, packageName = "com.example.app", label = "示例应用", isSystem = false),
            personalBlacklist = setOf("gdt.qq.com"),
        )

        assertEquals(6, report.totalQueries)
        assertEquals(1, report.blockedQueries)
        assertEquals(5, report.allowedQueries)
        assertTrue(report.causes.any { it.category == AdLeakCategory.RULE_GAP })
        assertEquals(2, report.leakedSdkDomains.size)
        // Unblacklisted candidate comes first
        assertEquals("api.pangolin-sdk-toutiao.com", report.leakedSdkDomains[0].domain)
        assertEquals(2, report.leakedSdkDomains[0].hitCount)
        assertFalse(report.leakedSdkDomains[0].alreadyBlacklisted)
        assertEquals("gdt.qq.com", report.leakedSdkDomains[1].domain)
        assertTrue(report.leakedSdkDomains[1].alreadyBlacklisted)
        assertTrue(report.leakedSdkDomains[1].exactBlacklisted)
    }

    @Test
    fun `warns about protocol bypass when app has zero queries while engine is healthy`() {
        val report = diagnoseAdLeaks(
            module = healthyModule(httpdnsBlocked = false, dot853Blocked = false),
            core = null,
            hasIpv6Dns = false,
            entries = emptyList(),
            selectedApp = InstalledAppInfo(uid = 10200, packageName = "com.example.app", label = "示例应用", isSystem = false),
            personalBlacklist = emptySet(),
        )

        assertTrue(report.causes.any { it.category == AdLeakCategory.PROTOCOL_BYPASS && it.title.contains("暂未捕获") })
        assertTrue(report.causes.any { it.category == AdLeakCategory.PROTOCOL_BYPASS && it.detail.contains("HTTPDNS") })
    }

    @Test
    fun `reports same-origin or cached ceiling when traffic passes cleanly without sdk leaks`() {
        val entries = listOf(
            entry("ads.example.com", blocked = true),
            entry("api.normal-app.com", blocked = false),
        )
        val report = diagnoseAdLeaks(
            module = healthyModule(),
            core = null,
            hasIpv6Dns = false,
            entries = entries,
            selectedApp = InstalledAppInfo(uid = 10200, packageName = "com.example.app", label = "示例应用", isSystem = false),
            personalBlacklist = emptySet(),
        )

        assertTrue(report.leakedSdkDomains.isEmpty())
        assertEquals(1, report.causes.size)
        assertEquals(AdLeakCategory.SAME_ORIGIN_OR_CACHE, report.causes[0].category)
        assertFalse(report.causes[0].detail.contains("%"))
    }

    @Test
    fun `excludes servfail, sni and aaaa_policy entries from ad leak candidates`() {
        val entries = listOf(
            entry("sdk.sigmob.cn").copy(status = "SERVFAIL"),
            entry("ad.gdt.qq.com").copy(source = "sni"),
            entry("api.pangolin-sdk-toutiao.com").copy(upstream = "aaaa_policy"),
            entry("api.normal-app.com"),
        )
        val report = diagnoseAdLeaks(
            module = healthyModule(),
            core = null,
            hasIpv6Dns = false,
            entries = entries,
            selectedApp = null,
            personalBlacklist = emptySet(),
        )

        assertTrue(report.leakedSdkDomains.isEmpty())
        assertFalse(report.causes.any { it.category == AdLeakCategory.RULE_GAP })
    }
}
