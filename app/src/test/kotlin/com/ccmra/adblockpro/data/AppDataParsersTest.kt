package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataParsersTest {

    @Test
    fun parsesOnlineRuleCatalogJson() {
        val json = """
            {"schemaVersion":1,"revision":2026121201,"items":[
              {"id":"10007","name":"10007 基础广告规则","category":"基础拦截","description":"常见广告规则","url":"https://example.com/10007","listType":"block","format":"adblock-dns","source":"github"},
              {"id":"xiaomi","name":"小米设备遥测","category":"设备遥测","description":"小米遥测","url":"https://example.com/mi","brands":["xiaomi","redmi"]}
            ]}
        """.trimIndent()

        val catalog = AppDataParsers.parseRuleCatalog(json)
        assertNotNull(catalog)
        assertEquals(2026121201L, catalog!!.revision)
        assertEquals(2, catalog.items.size)
        assertEquals(listOf("xiaomi", "redmi"), catalog.items[1].brands)
    }

    @Test
    fun parsesActiveSubscriptionsSkippingInternalFiles() {
        val json = """
            {"enabled":true,"filters":[
              {"id":1,"name":"AdBlock Pro 共享抓包规则","url":"/data/adb/adblockpro/bin/userfilters/adblock-pro-shared-app-rules.txt","enabled":true,"rules_count":39},
              {"id":2,"name":"秋风规则","url":"/data/adb/adblockpro/bin/userfilters/adblock-pro-source-abc.txt","enabled":true,"rules_count":984,"last_updated":"2026-12-15T13:52:50Z","status":"ok"}
            ],"whitelist_filters":[]}
        """.trimIndent()

        val subs = AppDataParsers.parseActiveSubscriptions(
            json,
            mapOf("/data/adb/adblockpro/bin/userfilters/adblock-pro-source-abc.txt" to "https://cdn.uura.cn/awa.txt"),
        )
        assertEquals(1, subs.size)
        assertEquals("秋风规则", subs[0].name)
        assertEquals(984, subs[0].rulesCount)
        assertEquals("https://cdn.uura.cn/awa.txt", subs[0].rawAddress)
    }

    @Test
    fun parsesDnsPolicyAndDomainCheck() {
        val policy = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=nxdomain\noptimistic_cache=on\nblock_doh_canary=on\nblock_dot_853=off\n",
            httpdnsBlocked = true,
        )
        assertTrue(policy.available)
        assertEquals("nxdomain", policy.blockMode)
        assertTrue(policy.optimisticCache)
        assertFalse(policy.blockDot853)
        assertTrue(policy.blockHttpDns)

        val check = AppDataParsers.parseDomainCheck(
            "ads.example.com",
            """{"reason":"FilteredBlackList","rule":"||ads.example.com^"}""",
        )
        assertTrue(check.ok)
        assertTrue(check.isBlocked)
        assertEquals("||ads.example.com^", check.matchedRule)
    }

    @Test
    fun parsesObservationResultAndSdkHint() {
        val raw = "domain\trequests\tlast_seen\treason\tfilter_id\trule\tsource\n" +
            "ad.gdt.qq.com\t5\t1797430000\tFilteredBlackList\t12\t||gdt.qq.com^\tdns\n"
        val items = AppDataParsers.parseObservationResult(raw)
        assertEquals(1, items.size)
        assertTrue(items[0].isBlocked)
        assertEquals("腾讯广点通", AppDataParsers.matchSdkHint("ad.gdt.qq.com"))
    }

    @Test
    fun humanizesRawLogSummaries() {
        val diag = OperationLogEntry("1797425068329", "success", "--diagnose", "", "diag_mem_pid=26712")
        assertEquals("环境诊断完成", AppDataParsers.humanizeLogSummary(diag))
        val filt = OperationLogEntry("1797348304704", "success", "--filtering", "on", "[+] DNS filtering on; DNS resolver remains available.")
        assertEquals("已开启广告过滤", AppDataParsers.humanizeLogSummary(filt))
    }

    @Test
    fun parsesExtendedModuleStatusWithSubscriptionsAndHistory() {
        val raw = """
            state=active blocked=15453 mode=balanced
            filtering_enabled=true
            dns_takeover=on
            dns_redirect=1
            per_app_tproxy=on
            per_app_dns_mode=tproxy
            block_httpdns=on
            sni_supported=1
            history=20261216215306-15453:15453,20261215215246-15089:15089
        """.trimIndent()

        val status = ModuleStatusParser.parse(raw)
        assertEquals(15453, status.blockedRules)
        assertTrue(status.dnsRedirect)
        assertTrue(status.sniSupported)
        assertTrue(status.httpdnsBlocked)
        assertEquals(2, status.history.size)
        assertEquals("20261216215306-15453", status.history[0].id)
    }

    @Test
    fun parsesVpnBypassAndWatchdogFields() {
        val raw = """
            state=bypassed blocked=15453 mode=balanced
            filtering_enabled=true
            dns_takeover=on
            vpn_compat=on
            vpn_compat_state=vpn
            dns_core_running=1
            dns_health=vpn_paused
            watchdog_running=1
            dns_listener=1
            dns_redirect=0
        """.trimIndent()

        val status = ModuleStatusParser.parse(raw)
        assertTrue(status.coreRunning)
        assertFalse(status.dnsRedirect)
        assertEquals("0", status.dnsRedirectRaw)
        assertEquals("vpn_paused", status.dnsHealth)
        assertEquals("VPN 下暂停", status.takeoverStatusTag)
    }

    @Test
    fun parsesSettingsSubpagePayloadsAndEncoders() {
        assertEquals(listOf("Home-5G", "Office_WiFi"), AppDataParsers.parseTrustedWifiList("\"Home-5G\", Office_WiFi, Home-5G"))

        val excluded = AppDataParsers.parseAppFilterExcluded("excluded\tcom.example.a\nexcluded\tcom.example.b\nignored\tbad\n")
        assertEquals(setOf("com.example.a", "com.example.b"), excluded)

        val rev = "a".repeat(64)
        val dnsJson = """{"editable":true,"backup_available":false,"revision":"$rev","config":{"upstream_dns":["223.5.5.5","119.29.29.29"],"bootstrap_dns":["223.5.5.5"],"fallback_dns":[],"upstream_mode":"parallel"}}"""
        val dnsInfo = AppDataParsers.parseDnsUpstreamInfo(dnsJson)
        assertNotNull(dnsInfo)
        assertTrue(dnsInfo!!.editable)
        assertFalse(dnsInfo.backupAvailable)
        assertEquals(listOf("223.5.5.5", "119.29.29.29"), dnsInfo.config.upstreamDns)
        assertEquals("parallel", dnsInfo.config.upstreamMode)

        val encodedSave = AppDataParsers.encodeDnsSaveJson(dnsInfo.config, rev)
        assertTrue(encodedSave.contains("\"upstream_mode\":\"parallel\""))
        assertTrue(encodedSave.contains("\"revision\":\"$rev\""))

        val testRows = AppDataParsers.parseDnsTestResults("""[{"server":"223.5.5.5","ok":true},{"server":"1.1.1.1","ok":false}]""")
        assertEquals(2, testRows.size)
        assertTrue(testRows[0].ok)
        assertFalse(testRows[1].ok)

        val ai = AppDataParsers.parseAiConfig("""{"configured":true,"endpoint":"https://api.deepseek.com/chat/completions","model":"deepseek-chat","has_key":true}""")
        assertNotNull(ai)
        assertTrue(ai!!.configured)
        assertEquals("deepseek-chat", ai.model)

        val (normUrl, normErr) = AppDataParsers.normalizeAiEndpoint("https://api.deepseek.com")
        assertEquals("https://api.deepseek.com/chat/completions", normUrl)
        assertEquals(null, normErr)
        val (badUrl, badErr) = AppDataParsers.normalizeAiEndpoint("http://api.example.com/v1")
        assertEquals(null, badUrl)
        assertNotNull(badErr)

        val fb = AppDataParsers.parseFeedbackReply("""{"ok":true,"id":"FB-20261217-1234"}""")
        assertNotNull(fb)
        assertTrue(fb!!.ok)
        assertEquals("FB-20261217-1234", fb.id)

        assertTrue(AppDataParsers.isValidBackupFilename("AdBlock-Pro-config-20261217-194500.tar.gz"))
        assertTrue(AppDataParsers.isValidBackupFilename("AdBlock-Pro-config-20261217-194500-42.tar.gz"))
        assertFalse(AppDataParsers.isValidBackupFilename("../evil.tar.gz"))
    }
}
