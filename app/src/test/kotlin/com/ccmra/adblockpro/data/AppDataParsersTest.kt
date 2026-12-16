package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataParsersTest {

    @Test
    fun parsesRuleSourcesTsv() {
        val raw = """
            mode	strict
            source	awa-full	秋风 AdGuard 全规则	https://cdn.uura.cn/AWAvenue/AWAvenue-Ads-Rule.txt	enabled	configured	removable
            source	antiad	anti-AD DNS	https://anti-ad.net/easylist.txt	disabled	catalog	removable
            source	shared	共享抓包规则	shared	enabled	configured	removable
        """.trimIndent()

        val parsed = AppDataParsers.parseRuleSources(raw)
        assertEquals("strict", parsed.mode)
        assertEquals(3, parsed.sources.size)
        assertTrue(parsed.sources[0].enabled)
        assertFalse(parsed.sources[1].enabled)
        assertTrue(parsed.sources[2].isShared)
    }

    @Test
    fun parsesDomainListSkippingCommentsAndDuplicates() {
        val raw = """
            # comment line
            ! adguard comment
            ad.example.com
            track.example.com
            ad.example.com
        """.trimIndent()

        assertEquals(listOf("ad.example.com", "track.example.com"), AppDataParsers.parseDomainList(raw))
        assertTrue(AppDataParsers.isValidDomain("sub.ad-test.example.com"))
        assertFalse(AppDataParsers.isValidDomain("not a domain"))
        assertFalse(AppDataParsers.isValidDomain("localhost"))
    }

    @Test
    fun parsesOperationLogsTsv() {
        val raw = """
            1797425068329	success	--diagnose		diag_mem_pid=26712
            1797348311706	failure	--set-httpdns	on	failed
        """.trimIndent()

        val logs = AppDataParsers.parseOperationLogs(raw)
        assertEquals(2, logs.size)
        assertTrue(logs[0].isSuccess)
        assertEquals("环境诊断", AppDataParsers.humanActionTitle(logs[0].action, logs[0].argument))
        assertTrue(logs[1].isFailure)
        assertEquals("开启 HTTPDNS 快速降级", AppDataParsers.humanActionTitle(logs[1].action, logs[1].argument))
    }

    @Test
    fun parsesNoticeJson() {
        val json = """
            {"schema_version":1,"notices":[
              {"id":"2026-12-maint","type":"maintenance","title":"规则源维护","body":"已切换备用镜像","url":"https://github.com/Ccmra404/AdBlock-Pro","priority":"high"}
            ]}
        """.trimIndent()

        val notices = AppDataParsers.parseNotices(json)
        assertEquals(1, notices.size)
        assertEquals("2026-12-maint", notices[0].id)
        assertEquals("规则源维护", notices[0].title)
        assertTrue(notices[0].isHighPriority)
    }

    @Test
    fun translatesRawCurlAndHttpErrors() {
        assertFalse(AppDataParsers.friendlyError("curl: (22) The requested URL returned error: 429").contains("curl"))
        assertFalse(AppDataParsers.friendlyError("控制接口 HTTP 401").contains("401"))
    }

    @Test
    fun parsesExtendedModuleStatusFields() {
        val raw = """
            state=active blocked=15453 mode=balanced
            filtering_enabled=true
            dns_takeover=on
            per_app_tproxy=on
            per_app_dns_mode=tproxy
            block_httpdns=on
            auto_update=on
            autostart=on
            notice_enabled=off
            last_update=1797342770
            dns_rss_kb=11908
            dns_cache_entries=14
        """.trimIndent()

        val status = ModuleStatusParser.parse(raw)
        assertEquals(15453, status.blockedRules)
        assertEquals("balanced", status.blockingMode)
        assertEquals(true, status.filteringEnabled)
        assertTrue(status.perAppTproxy)
        assertTrue(status.httpdnsBlocked)
        assertTrue(status.autoUpdate)
        assertTrue(status.autostart)
        assertFalse(status.noticeEnabled)
        assertEquals(1797342770L, status.lastUpdateEpoch)
        assertEquals(11908L, status.dnsRssKb)
        assertEquals(14, status.dnsCacheEntries)
    }
}
