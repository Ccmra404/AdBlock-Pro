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
              {"id":2,"name":"秋风规则","url":"/data/adb/adblockpro/bin/userfilters/adblock-pro-source-abc.txt","enabled":true,"rules_count":984,"duplicate_rules":17,"last_updated":"2026-12-15T13:52:50Z","status":"ok"}
            ],"whitelist_filters":[]}
        """.trimIndent()

        val subs = AppDataParsers.parseActiveSubscriptions(
            json,
            mapOf("/data/adb/adblockpro/bin/userfilters/adblock-pro-source-abc.txt" to "https://cdn.uura.cn/awa.txt"),
        )
        assertEquals(1, subs.size)
        assertEquals("秋风规则", subs[0].name)
        assertEquals(984, subs[0].rulesCount)
        assertEquals(17, subs[0].duplicateRules)
        assertEquals("https://cdn.uura.cn/awa.txt", subs[0].rawAddress)
    }

    @Test
    fun parsesRewriteSubscriptionsSourcesAndDomainCheck() {
        val json = """
            {"enabled":true,"filters":[],"whitelist_filters":[],"rewrite_filters":[
              {"id":9,"name":"GitHub Hosts","url":"/data/adb/adblockpro/bin/userfilters/adblock-pro-source-gh.txt","enabled":true,"rules_count":42,"last_updated":"2026-12-18T12:00:00Z","status":"ok"}
            ]}
        """.trimIndent()
        val subs = AppDataParsers.parseActiveSubscriptions(
            json,
            mapOf("/data/adb/adblockpro/bin/userfilters/adblock-pro-source-gh.txt" to "https://hosts.example/github.txt"),
        )
        assertEquals(1, subs.size)
        assertEquals("rewrite", subs[0].listType)
        assertTrue(subs[0].isRewrite)
        assertTrue(subs[0].isLocalMirror)
        assertEquals("https://hosts.example/github.txt", subs[0].rawAddress)

        val sources = AppDataParsers.parseRuleSources(
            "mode\tbalanced\nsource\tcustom\tGitHub Hosts\thttps://hosts.example/github.txt\tenabled\tconfigured\tremovable\trewrite\n",
        )
        assertEquals(1, sources.sources.size)
        assertEquals("rewrite", sources.sources[0].listType)
        assertTrue(sources.sources[0].isRewrite)

        val check = AppDataParsers.parseDomainCheck(
            "github.com",
            """{"reason":"Rewrite","rule":"140.82.114.4 github.com","filter_id":9,"ip_addrs":["140.82.114.4"]}""",
        )
        assertTrue(check.ok)
        assertTrue(check.isRewritten)
        assertFalse(check.isBlocked)
        assertEquals("已命中 DNS 重写", check.verdictTitle)
        assertTrue(check.detail.contains("140.82.114.4"))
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
    fun parsesDnsPolicyCapabilitiesAndBuildsCompatPayload() {
        val legacy4 = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=off\n",
        )
        assertFalse(legacy4.aaaaPolicySupported)
        assertFalse(legacy4.supportsBlockDoh)
        assertFalse(legacy4.blockDoh)
        assertEquals("ip:on:off:off", AppDataParsers.buildDnsPolicyPayload(legacy4.copy(blockDoh = true)))

        val legacy5 = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=nxdomain\noptimistic_cache=off\nblock_doh_canary=on\nblock_dot_853=on\naaaa_policy=nodata_all\n",
        )
        assertTrue(legacy5.aaaaPolicySupported)
        assertEquals("nodata_all", legacy5.aaaaPolicy)
        assertFalse(legacy5.supportsBlockDoh)
        assertFalse(legacy5.blockDoh)
        assertEquals(
            "nxdomain:off:on:on:nodata_all",
            AppDataParsers.buildDnsPolicyPayload(legacy5.copy(blockDoh = true)),
        )

        val modern6On = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=refused\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=on\naaaa_policy=off\nblock_doh=on\n",
        )
        assertTrue(modern6On.aaaaPolicySupported)
        assertTrue(modern6On.supportsBlockDoh)
        assertTrue(modern6On.blockDoh)
        assertEquals("refused:on:off:on:off:on", AppDataParsers.buildDnsPolicyPayload(modern6On))
        assertEquals("refused:on:off:on:off:off", AppDataParsers.buildDnsPolicyPayload(modern6On.copy(blockDoh = false)))
        val ipv4Pref = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=off\naaaa_policy=ipv4_preferred\nblock_doh=off\n",
        )
        assertEquals("ipv4_preferred", ipv4Pref.aaaaPolicy)
        assertEquals("ip:on:off:off:ipv4_preferred:off", AppDataParsers.buildDnsPolicyPayload(ipv4Pref))

        val blockDohWithoutAaaa = AppDataParsers.parseDnsPolicy(
            "available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=off\nblock_doh=on\n",
        )
        assertFalse(blockDohWithoutAaaa.aaaaPolicySupported)
        assertTrue(blockDohWithoutAaaa.supportsBlockDoh)
        assertTrue(blockDohWithoutAaaa.blockDoh)
        assertEquals("ip:on:off:off:off:on", AppDataParsers.buildDnsPolicyPayload(blockDohWithoutAaaa))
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
            ipv6_dns_mode=redirect
            sni_supported=1
            history=20261216215306-15453:15453,20261215215246-15089:15089
        """.trimIndent()

        val status = ModuleStatusParser.parse(raw)
        assertEquals(15453, status.blockedRules)
        assertTrue(status.dnsRedirect)
        assertTrue(status.sniSupported)
        assertTrue(status.httpdnsBlocked)
        assertTrue(status.ipv6DnsEnabled)
        assertFalse(status.ipv6DnsBlocked)
        assertEquals("redirect", status.ipv6DnsMode)
        assertEquals(2, status.history.size)
        assertEquals("20261216215306-15453", status.history[0].id)

        val blockStatus = ModuleStatusParser.parse("enable_ipv6_dns=true\nblock_ipv6_dns=true")
        assertEquals("block", blockStatus.ipv6DnsMode)
        val policy = AppDataParsers.parseDnsPolicy("available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=on\nblock_dot_853=off", httpdnsBlocked = true, ipv6DnsMode = "redirect")
        assertEquals("redirect", policy.ipv6DnsMode)
        assertTrue(policy.blockHttpDns)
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

        val excluded = AppDataParsers.parseAppFilterExcluded(
            "excluded\t0:com.example.a\nexcluded\t10:com.work.app\nexcluded\tcom.bare.invalid\nignored\tbad\n",
        )
        assertEquals(setOf("0:com.example.a", "10:com.work.app"), excluded)
        assertEquals("0:com.example.a", AppDataParsers.appFilterKey(10234, "com.example.a"))
        assertEquals("10:com.work.app", AppDataParsers.appFilterKey(1010234, "com.work.app"))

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

        val loopbackConfig = DnsUpstreamConfig(
            upstreamDns = listOf("https://dns.alidns.com/dns-query", "1.1.1.1"),
            fallbackDns = listOf("223.5.5.5", "1.1.1.1"),
            bootstrapDns = listOf("119.29.29.29", "223.5.5.5"),
        )
        val loopbackBody = AppDataParsers.encodeLoopbackDnsTestJson(loopbackConfig)
        assertTrue(loopbackBody.contains("\"upstream_dns\":[\"https://dns.alidns.com/dns-query\",\"1.1.1.1\",\"223.5.5.5\",\"119.29.29.29\"]"))
        assertTrue(loopbackBody.contains("\"bootstrap_dns\":[\"119.29.29.29\",\"223.5.5.5\"]"))

        val loopbackRows = AppDataParsers.parseLoopbackDnsTestResults(
            """{"https://dns.alidns.com/dns-query":"OK","https://dns.alidns.com:443/dns-query":"OK","1.1.1.1":"i/o timeout","223.5.5.5":"OK","119.29.29.29":"OK"}""",
            AppDataParsers.loopbackDnsTestTargets(loopbackConfig),
        )
        assertEquals(4, loopbackRows.size)
        assertEquals("https://dns.alidns.com/dns-query", loopbackRows[0].server)
        assertTrue(loopbackRows[0].ok)
        assertEquals("1.1.1.1", loopbackRows[1].server)
        assertFalse(loopbackRows[1].ok)
        assertEquals("223.5.5.5", loopbackRows[2].server)
        assertTrue(loopbackRows[2].ok)
        assertEquals("119.29.29.29", loopbackRows[3].server)
        assertTrue(loopbackRows[3].ok)

        assertEquals(null, AppDataParsers.validateDnsDraft(loopbackConfig))
        assertEquals(
            "至少保留一个不限域名的默认上游 DNS",
            AppDataParsers.validateDnsDraft(
                DnsUpstreamConfig(upstreamDns = listOf("[/corp.lan/]192.168.1.1")),
            ),
        )
        assertNotNull(
            AppDataParsers.validateDnsDraft(
                DnsUpstreamConfig(
                    upstreamDns = listOf("223.5.5.5"),
                    bootstrapDns = listOf("foo:bar:baz"),
                ),
            ),
        )
        assertNotNull(
            AppDataParsers.validateDnsDraft(
                DnsUpstreamConfig(
                    upstreamDns = listOf("223.5.5.5"),
                    fallbackDns = listOf("[/corp.lan/]192.168.1.1"),
                ),
            ),
        )

        val ai = AppDataParsers.parseAiConfig("""{"configured":true,"endpoint":"https://api.deepseek.com/chat/completions","model":"","has_key":true}""")
        assertNotNull(ai)
        assertTrue(ai!!.configured)
        assertEquals("deepseek-flash", ai.model)

        val (normUrl, normErr) = AppDataParsers.normalizeAiEndpoint("https://api.deepseek.com")
        assertEquals("https://api.deepseek.com/chat/completions", normUrl)
        assertEquals(null, normErr)
        val (lanUrl, lanErr) = AppDataParsers.normalizeAiEndpoint("http://192.168.1.20:11434/v1")
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", lanUrl)
        assertEquals(null, lanErr)
        val (pubIpUrl, pubIpErr) = AppDataParsers.normalizeAiEndpoint("http://1.1.1.1/v1")
        assertEquals(null, pubIpUrl)
        assertNotNull(pubIpErr)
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

    @Test
    fun parsesMultiPageJsonObservationSnapshotAndMetadata() {
        val page1 = """{"data":[{"time":"2026-12-17T10:00:05Z","question":{"name":"ad.gdt.qq.com.","type":"A"},"reason":"FilteredBlackList","rule":"||gdt.qq.com^","source":"dns"},{"time":"2026-12-17T09:59:00Z","question":{"name":"old.example.com","type":"A"},"reason":"NotFilteredNotFound","source":"dns"}]}"""
        val page2 = """{"data":[{"time":"2026-12-17T10:00:08Z","question":{"name":"ad.gdt.qq.com","type":"HTTPS"},"reason":"NotFilteredNotFound","source":"sni"},{"time":"2026-12-17T10:00:09Z","question":{"name":"api.example.com","type":"A"},"reason":"NotFilteredNotFound","source":"dns"}]}"""
        val raw = "$page1\n__ABP_PAGE__\n$page2\n__ABP_META__truncated=1\n"
        val startMs = java.time.Instant.parse("2026-12-17T10:00:00Z").toEpochMilli()

        val result = AppDataParsers.parseObservationSnapshot(raw, startMs)
        assertEquals(null, result.error)
        assertTrue(result.truncated)
        assertEquals(2, result.domains.size)
        assertEquals("ad.gdt.qq.com", result.domains[0].domain)
        assertEquals(2, result.domains[0].count)
        assertTrue(result.domains[0].isBlocked)
        assertEquals("sni", result.domains[0].source)
        assertEquals("api.example.com", result.domains[1].domain)
    }

    @Test
    fun treatsWhitelistedObservationAsUnblockedAndRanksSuspectDomainsFirst() {
        val items = listOf(
            ObservationDomain("blocked.gdt.qq.com", 9, "FilteredBlackList", "10", "||gdt.qq.com^", "dns"),
            ObservationDomain("api.example.com", 20, "NotFilteredNotFound", "", "", "dns"),
            ObservationDomain("allow.example.com", 2, "FilteredWhiteList", "1", "@@||allow.example.com^", "dns"),
            ObservationDomain("allow2.gdt.qq.com", 3, "NotFilteredWhiteList", "2", "@@||allow2.gdt.qq.com^", "dns"),
            ObservationDomain("safe.example.com", 4, "filteredsafesearch", "5", "", "dns"),
            ObservationDomain("notfiltered-with-id.example.com", 6, "NotFilteredNotFound", "1", "", "dns"),
            ObservationDomain("sdk.e.qq.com", 1, "NotFilteredNotFound", "", "", "dns"),
            ObservationDomain("a.sdk.e.qq.com", 5, "NotFilteredNotFound", "", "", "dns"),
            ObservationDomain("api-access.pangolin-sdk-toutiao1.com", 5, "NotFilteredNotFound", "", "", "dns"),
        )
        assertTrue(items[0].isBlocked)
        assertTrue(items[2].isWhitelisted && !items[2].isBlocked)
        assertTrue(items[3].isWhitelisted && !items[3].isBlocked)
        assertFalse(items[4].isBlocked)
        assertFalse(items[5].isBlocked)
        assertTrue(ObservationDomain("wf.example.com", 1, "FilteredWhiteListWithFilter", "9", "", "dns").let { it.isWhitelisted && !it.isBlocked })
        assertTrue(AppDataParsers.sortObservationDomains(emptyList()).isEmpty())

        val ranked = AppDataParsers.sortObservationDomains(items).map { it.domain }
        assertEquals(
            listOf(
                "a.sdk.e.qq.com",
                "api-access.pangolin-sdk-toutiao1.com",
                "sdk.e.qq.com",
                "allow2.gdt.qq.com",
                "allow.example.com",
                "api.example.com",
                "notfiltered-with-id.example.com",
                "safe.example.com",
                "blocked.gdt.qq.com",
            ),
            ranked,
        )
    }

    @Test
    fun parsesSharedRulesAndUpdateCheckAndRuleSourcesPendingReplace() {
        val sharedRaw = "revision=2026122901\nupdated_at=1797500000\n" +
            "domain\t@@||wximg.wxs.qq.com^\n" +
            "domain\tads.example.com\n" +
            "domain\tbad line\n" +
            "domain\ttracker.test.cn\n" +
            "domain\t||wxs.qq.com^\$badfilter\n" +
            "domain\t0.0.0.0 dns.weixin.qq.com.cn\$badfilter\n"
        assertEquals(
            listOf(
                "@@||wximg.wxs.qq.com^",
                "ads.example.com",
                "tracker.test.cn",
                "||wxs.qq.com^\$badfilter",
                "0.0.0.0 dns.weixin.qq.com.cn\$badfilter",
            ),
            AppDataParsers.parseSharedRules(sharedRaw),
        )

        val updateNew = AppDataParsers.parseUpdateCheck(
            "v0.15.2\t67\n{\"version\":\"v0.15.3\",\"versionCode\":68,\"zipUrl\":\"https://github.com/Ccmra404/AdBlock-Pro/releases/download/v0.15.3/AdBlock-Pro.zip\",\"changelog\":\"https://github.com/Ccmra404/AdBlock-Pro/releases/tag/v0.15.3\"}",
        )
        assertTrue(updateNew.ok)
        assertTrue(updateNew.hasUpdate)
        assertEquals("v0.15.3", updateNew.remoteVersion)
        assertEquals(68, updateNew.remoteCode)

        val updateSame = AppDataParsers.parseUpdateCheck("v0.15.2\t67\n{\"version\":\"v0.15.2\",\"versionCode\":67}")
        assertTrue(updateSame.ok)
        assertTrue(updateSame.upToDate)

        val sources = AppDataParsers.parseRuleSources(
            "mode\tbalanced\npending_add\thttps://a.example/1.txt\npending_remove\thttps://b.example/2.txt\npending_replace\thttps://old.example/x.txt\thttps://new.example/y.txt\n",
        )
        assertEquals(listOf("https://a.example/1.txt"), sources.pendingAdds)
        assertEquals(listOf("https://b.example/2.txt"), sources.pendingRemoves)
        assertEquals(listOf("https://old.example/x.txt" to "https://new.example/y.txt"), sources.pendingReplaces)
    }

    @Test
    fun parsesAiPollAndCoreStatusQueryLogEnabled() {
        val startJson = AppDataParsers.encodeAiStartJson(
            domains = listOf("ads.example.com", "login.example.com"),
            endpoint = "https://api.deepseek.com/chat/completions",
            model = "deepseek-flash",
            falsePositive = true,
        )
        assertTrue(startJson.contains("\"mode\":\"false_positive\""))

        val pollOk = AppDataParsers.parseAiPoll(
            raw = """{"status":"success","mode":"false_positive","results":[{"domain":"ads.example.com","verdict":"keep_blocked","reason":"广告上报"},{"domain":"login.example.com","verdict":"false_positive","reason":"登录接口"}]}""",
            expectedDomains = listOf("ads.example.com", "login.example.com"),
            falsePositive = true,
        )
        assertEquals("success", pollOk.status)
        assertEquals(2, pollOk.results.size)
        assertFalse(pollOk.results[0].isSelectable(falsePositiveMode = true))
        assertTrue(pollOk.results[1].isSelectable(falsePositiveMode = true))

        val core = CoreStatusParser.parse("""{"display_name":"AdBlockPro DNS","version":"0.1.0","rules":100,"cache_entries":5,"rss_bytes":1024,"filtering_enabled":true,"querylog_enabled":false,"queries":{"total":10,"blocked":2,"avg_duration_ms":0.2}}""")
        assertNotNull(core)
        assertEquals(false, core!!.queryLogEnabled)

        val top = AppDataParsers.parseTopDomains(
            """{"top_blocked_domains":[{"Ads.Example.COM.":142},{"ads.example.com":8},{"bad":0},{"neg.example":-5},{"str.example":"err 404"},{"track.foo.cn" : 19}],"top_queried_domains":[{"api.example.com":300}],"filter_hits":{"10007":842,"1791638912":310,"zero":0,"bad":"x"}}""",
        )
        assertEquals(2, top.blocked.size)
        assertEquals("ads.example.com", top.blocked[0].domain)
        assertEquals(150L, top.blocked[0].count)
        assertEquals("track.foo.cn", top.blocked[1].domain)
        assertEquals(19L, top.blocked[1].count)
        assertEquals(1, top.queried.size)
        assertEquals("api.example.com", top.queried[0].domain)
        assertEquals(300L, top.queried[0].count)
        assertEquals(mapOf("10007" to 842L, "1791638912" to 310L), top.filterHits)
        val withUids = AppDataParsers.parseTopDomains(
            """{"top_blocked_uids":[{"uid":10202,"count":15},{"uid":10201,"count":88},{"uid":0,"count":99}],"retry_storms":[{"uid":10201,"domain":"ADS.UMENG.COM.","count":145,"window_seconds":60},{"domain":"bad.example","count":0}]}""",
        )
        assertEquals(listOf(TopUidStat(10201, 88L), TopUidStat(10202, 15L)), withUids.blockedUids)
        assertEquals(
            listOf(RetryStormStat(uid = 10201, domain = "ads.umeng.com", count = 145L, windowSeconds = 60)),
            withUids.retryStorms,
        )
        val nullBlocked = AppDataParsers.parseTopDomains(
            """{"top_blocked_domains":null,"top_queried_domains":[{"api.example.com":10}]}""",
        )
        assertTrue(nullBlocked.blocked.isEmpty())
        assertEquals(1, nullBlocked.queried.size)
        assertTrue(AppDataParsers.parseTopDomains("{}").blocked.isEmpty())
    }

    @Test
    fun matchesExpandedDomesticAdSdkSignatures() {
        assertEquals("字节穿山甲/巨量", AppDataParsers.matchSdkHint("api-access.pangolin-sdk-toutiao1.com"))
        assertEquals("腾讯广点通", AppDataParsers.matchSdkHint("adsmind.ugdtimg.com"))
        assertEquals("字节跳动统计", AppDataParsers.matchSdkHint("mssdk.volces.com"))
        assertEquals("TopOn 聚合广告", AppDataParsers.matchSdkHint("adx-bj.anythinktech.com"))
        assertEquals("Sigmob 聚合广告", AppDataParsers.matchSdkHint("sdk.sigmob.cn"))
        assertEquals("倍孜广告 SDK", AppDataParsers.matchSdkHint("api.beizi.biz"))
        assertEquals("快手联盟", AppDataParsers.matchSdkHint("p1.adukwai.com"))
        assertEquals("快手联盟", AppDataParsers.matchSdkHint("gdfp.gifshow.com"))
        assertEquals("字节穿山甲/巨量", AppDataParsers.matchSdkHint("api.csjplatform.com"))
        assertEquals("腾讯灯塔/统计", AppDataParsers.matchSdkHint("android.bugly.qq.com"))
        assertEquals("小米广告 SDK", AppDataParsers.matchSdkHint("sdkconfig.ad.xiaomi.com"))
        assertEquals("华为鲸鸿动能", AppDataParsers.matchSdkHint("pps.hicloud.com"))
        assertEquals("OPPO/一加/真我广告", AppDataParsers.matchSdkHint("adx.ads.oppomobile.com"))
        assertEquals("vivo 广告 SDK", AppDataParsers.matchSdkHint("adreq.vivo.com.cn"))
        assertEquals("Mintegral 汇量广告", AppDataParsers.matchSdkHint("net.rayjump.com"))
        assertEquals("京东广告/埋点", AppDataParsers.matchSdkHint("mars.jd.com"))
        assertEquals(null, AppDataParsers.matchSdkHint("grs.hicloud.com"))
        assertEquals(null, AppDataParsers.matchSdkHint("account.xiaomi.com"))
        assertEquals(null, AppDataParsers.matchSdkHint("api.github.com"))
    }

    @Test
    fun selectsAndFormatsSuspectUnblockedDomains() {
        fun entry(
            domain: String,
            blocked: Boolean = false,
            reason: String = "NotFilteredNotFound",
            source: String = "dns",
            status: String = "NOERROR",
            upstream: String = "",
        ) =
            QueryLogEntry(
                domain = domain,
                qtype = "A",
                blocked = blocked,
                reason = reason,
                rule = "",
                cname = "",
                clientUid = 10123,
                elapsedMs = "2",
                time = "",
                source = source,
                status = status,
                upstream = upstream,
            )
        val entries = listOf(
            entry("SDK.Sigmob.CN."),
            entry("sdk.sigmob.cn"),
            entry("adsmind.ugdtimg.com"),
            entry("bad domain.sigmob.cn"),
            entry("blocked.sigmob.cn", blocked = true, reason = "FilteredBlackList"),
            entry("allow.sigmob.cn", blocked = false, reason = "NotFilteredWhiteList"),
            entry("allow2.sigmob.cn", blocked = false, reason = "filteredwhitelist"),
            entry("rw.sigmob.cn", blocked = false, reason = "Rewrite"),
            entry("rw2.sigmob.cn", blocked = false, reason = "RewriteRule"),
            entry("sni.sigmob.cn", source = "sni"),
            entry("servfail.sigmob.cn", status = "SERVFAIL"),
            entry("aaaa.sigmob.cn", upstream = "aaaa_policy"),
            entry("api.github.com"),
        )
        val picked = AppDataParsers.selectSuspectUnblockedDomains(entries, limit = 10)
        assertEquals(2, picked.size)
        assertEquals("sdk.sigmob.cn", picked[0].domain)
        assertEquals(2, picked[0].count)
        assertEquals("adsmind.ugdtimg.com", picked[1].domain)
        assertEquals(1, picked[1].count)
        assertTrue(AppDataParsers.selectSuspectUnblockedDomains(entries, limit = 0).isEmpty())
        assertEquals(1, AppDataParsers.selectSuspectUnblockedDomains(entries, limit = 1).size)

        assertEquals("打开京东仍弹开屏", AppDataParsers.appendSuspectDomains("打开京东仍弹开屏", emptyList()))
        assertEquals("", AppDataParsers.appendSuspectDomains("abc", picked, maxChars = 0))
        val blankBase = AppDataParsers.appendSuspectDomains("   ", picked)
        assertTrue(blankBase.startsWith("[疑似漏拦域名（用户手动勾选）]"))
        val formatted = AppDataParsers.appendSuspectDomains("打开京东仍弹开屏", picked)
        assertTrue(formatted.contains("[疑似漏拦域名（用户手动勾选）]"))
        assertTrue(formatted.contains("- sdk.sigmob.cn (Sigmob 聚合广告, x2)"))
        val zeroCount = AppDataParsers.appendSuspectDomains(
            "x",
            listOf(AppDataParsers.SuspectDomainCandidate("sdk.sigmob.cn", "Sigmob 聚合广告", 0)),
        )
        assertTrue(!zeroCount.contains("x0"))
        // Whole-line budget never emits a partial header or domain line.
        val fullBase = "a".repeat(1995)
        assertEquals(fullBase, AppDataParsers.appendSuspectDomains(fullBase, picked, maxChars = 2000))
        // High surrogate at the truncation boundary must not be left dangling.
        val withEmoji = "a".repeat(1999) + "\uD83D\uDE00"
        val trimmed = AppDataParsers.appendSuspectDomains(withEmoji, emptyList(), maxChars = 2000)
        assertEquals(1999, trimmed.length)
    }

    @Test
    fun buildsExternalAiPromptAndFormatsDomainsForCopy() {
        assertEquals(null, AppDataParsers.buildExternalAiPrompt(emptyList()))
        assertEquals(null, AppDataParsers.buildExternalAiPrompt(listOf("", "   ", "bad domain;rm")))
        assertEquals(null, AppDataParsers.formatDomainsForCopy(listOf("", "not a domain")))

        val input = listOf(
            "Ads.Example.COM.",
            "ads.example.com",
            "bad;domain",
            "api.example.com",
        )
        assertEquals("ads.example.com\napi.example.com", AppDataParsers.formatDomainsForCopy(input))
        assertEquals("ads.example.com", AppDataParsers.formatDomainsForCopy(listOf("Ads.Example.COM.")))

        val prompt = AppDataParsers.buildExternalAiPrompt(input)
        assertNotNull(prompt)
        assertTrue(prompt!!.contains("[拦截名单]"))
        assertTrue(prompt.contains("[放行名单]"))
        assertTrue(prompt.endsWith("候选域名：\nads.example.com\napi.example.com"))
        assertFalse(prompt.contains("bad;domain"))
    }

    @Test
    fun detectsCorePolicyChangesSeparatelyFromScriptToggles() {
        val base = DnsPolicyInfo(
            available = true,
            blockMode = "ip",
            optimisticCache = true,
            blockDohCanary = false,
            blockDot853 = false,
            blockHttpDns = false,
            ipv6DnsMode = "off",
            aaaaPolicy = "off",
            aaaaPolicySupported = true,
            blockDoh = false,
            supportsBlockDoh = true,
            sniBlock = false,
            supportsSniBlock = true,
        )
        assertFalse(
            AppDataParsers.dnsPolicyCoreFieldsChanged(
                base.copy(blockHttpDns = true, ipv6DnsMode = "redirect", sniBlock = true),
                base,
            ),
        )
        assertTrue(AppDataParsers.dnsPolicyCoreFieldsChanged(base.copy(blockMode = "nxdomain"), base))
        assertTrue(AppDataParsers.dnsPolicyCoreFieldsChanged(base.copy(aaaaPolicy = "ipv4_preferred"), base))
        assertTrue(AppDataParsers.dnsPolicyCoreFieldsChanged(base.copy(blockDoh = true), base))
    }

    @Test
    fun translatesSniBlockAndIpv6DnsActionTitles() {
        assertEquals("开启 SNI/QUIC 防绕过", AppDataParsers.humanActionTitle("--set-sni-block", "on"))
        assertEquals("关闭 SNI/QUIC 防绕过", AppDataParsers.humanActionTitle("sni-block", "off"))
        assertEquals("开启 IPv6 智能双栈", AppDataParsers.humanActionTitle("--set-ipv6-dns", "redirect"))
        assertEquals("开启 IPv6 DNS 阻断回退", AppDataParsers.humanActionTitle("ipv6-dns", "block"))
        assertEquals("关闭 IPv6 DNS 接管", AppDataParsers.humanActionTitle("--set-ipv6-dns", "off"))
    }

    @Test
    fun parsesFeedbackReplyWithTokenAndThreadStatus() {
        val tok = "v1.42." + "b".repeat(32)
        val reply = AppDataParsers.parseFeedbackReply("""{"ok":true,"id":"FB-20270101-0001","reply_token":"$tok"}""")
        assertNotNull(reply)
        assertEquals("FB-20270101-0001", reply!!.id)
        assertEquals(tok, reply.replyToken)

        val statusRaw = """{"ok":true,"id":"FB-20270101-0001","issue_state":"open","remaining_followups":4,"replies":[{"id":9,"role":"dev","body":"已解决","created_at":"2027-01-01T10:00:00Z"},{"id":10,"role":"user","body":"多谢","created_at":"2027-01-01T10:02:00Z"}]}"""
        val st = AppDataParsers.parseFeedbackThreadStatus(statusRaw)
        assertNotNull(st)
        assertEquals("open", st!!.issueState)
        assertEquals(4, st.remainingFollowups)
        assertEquals(2, st.replies.size)
        assertEquals("dev", st.replies[0].role)
        assertEquals("已解决", st.replies[0].body)
        assertEquals("user", st.replies[1].role)
        assertEquals("多谢", st.replies[1].body)
    }

    @Test
    fun parsesSelfCheckVerdictsAndHops() {
        val raw = """{
            "ok": true,
            "verdict": "degraded_with_fallback",
            "local_dns": {"ok": true, "latency_ms": 3},
            "bootstrap": {"223.5.5.5": "ok"},
            "upstream": {"https://dns.alidns.com/dns-query": "timeout"},
            "fallback": {"119.29.29.29": "ok"},
            "bootstrap_ok": 1,
            "bootstrap_total": 1,
            "upstream_ok": 0,
            "upstream_total": 1,
            "fallback_ok": 1,
            "fallback_total": 1
        }""".trimIndent()
        val sc = AppDataParsers.parseSelfCheckResult(raw)
        assertNotNull(sc)
        assertTrue(sc!!.ok)
        assertEquals("degraded_with_fallback", sc.verdict)
        assertEquals("主上游异常，备用可用", sc.verdictTitle)
        assertTrue(sc.localDns.ok)
        assertEquals(3L, sc.localDns.latencyMs)
        assertEquals(mapOf("https://dns.alidns.com/dns-query" to "timeout"), sc.upstream)
        assertEquals(1, sc.fallbackOk)
        assertFalse(sc.verdictTitle.contains("%"))

        assertEquals(null, AppDataParsers.parseSelfCheckResult("{}"))
        assertEquals(null, AppDataParsers.parseSelfCheckResult("not-json"))
    }

    @Test
    fun buildsAndCountsSplitDnsDraftRules() {
        val (scoped, err1) = AppDataParsers.appendSplitDnsRule(
            existingText = "223.5.5.5",
            domainsInput = "*.Corp.LAN, home.arpa., corp.lan",
            targetServer = "192.168.1.1",
            unqualifiedOnly = false,
        )
        assertEquals(null, err1)
        assertEquals("223.5.5.5\n[/corp.lan/home.arpa/]192.168.1.1", scoped)

        val (unq, err2) = AppDataParsers.appendSplitDnsRule(
            existingText = scoped!!,
            domainsInput = "",
            targetServer = "192.168.1.1:5353",
            unqualifiedOnly = true,
        )
        assertEquals(null, err2)
        assertEquals("223.5.5.5\n[/corp.lan/home.arpa/]192.168.1.1\n[//]192.168.1.1:5353", unq)
        assertEquals(2, AppDataParsers.countSplitDnsRules(unq!!))

        // Duplicate entry does not append a duplicate line.
        val (dedup, errDup) = AppDataParsers.appendSplitDnsRule(unq, "", "192.168.1.1:5353", true)
        assertEquals(null, errDup)
        assertEquals(unq, dedup)

        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "", "192.168.1.1", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "-bad.lan", "192.168.1.1", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "corp.lan", "   ", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "corp.lan", "127.0.0.1:53", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "corp.lan", "udp://192.168.1.1", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "corp.lan", "[fd00::1]", false).second)
        assertNotNull(AppDataParsers.appendSplitDnsRule("223.5.5.5", "corp.lan", "dns.corp.lan", false).second)

        val eightLines = (1..8).joinToString("\n") { "223.5.5.$it" }
        assertNotNull(AppDataParsers.appendSplitDnsRule(eightLines, "corp.lan", "192.168.1.1", false).second)
    }
}
