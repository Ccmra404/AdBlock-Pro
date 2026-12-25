package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleStatusParserTest {

    private val statusOutput = """
        state=active blocked=1240 mode=balanced
        filtering_enabled=true
        dns_takeover=on
        vpn_compat=off
        vpn_compat_state=none
        autostart=on
        dns_core_running=1
        dns_health=active
        dns_cache_entries=312
        dns_rss_kb=41200
        module=version=v0.15.0 / AdBlockPro DNS 0.1.0
        update_due=no
        last_update=1765000000
        history=20261211000000-1240
        module_source_map=https://example.com/list.txt	10007.txt
        dns_filter_json={"enabled":true,"interval":1,"filters":[]}
        dns_stats_json={"num_dns_queries":1200}
        dns_listener=1
        private_dns_mode=hostname
        enable_ipv6_dns=false
    """.trimIndent()

    @Test
    fun `reads takeover, proxy state and module versions`() {
        val status = ModuleStatusParser.parse(statusOutput)

        assertEquals("v0.15.0", status.moduleVersion)
        assertEquals("AdBlockPro DNS 0.1.0", status.coreVersion)
        assertEquals("active", status.state)
        assertTrue(status.takeoverOn)
        assertEquals("none", status.vpnCompatState)
        assertEquals("未检测到 VPN", status.vpnLabel)
    }

    @Test
    fun `flags a system private dns specifier as a conflict`() {
        val status = ModuleStatusParser.parse(statusOutput)

        assertEquals("hostname", status.privateDnsMode)
        assertTrue(status.privateDnsConflict)
        assertFalse(ModuleStatusParser.parse("private_dns_mode=off").privateDnsConflict)
        assertFalse(ModuleStatusParser.parse("private_dns_mode=unknown").privateDnsConflict)
    }

    @Test
    fun `reads the ipv6 flag the appended settings line carries`() {
        val status = ModuleStatusParser.parse("enable_ipv6_dns=true\nblock_ipv6_dns=false")

        assertTrue(status.ipv6DnsEnabled)
        assertFalse(ModuleStatusParser.parse(statusOutput).ipv6DnsEnabled)
    }

    @Test
    fun `ignores diagnostic noise and messages`() {
        val status = ModuleStatusParser.parse(
            """
            [!] abp-dns 不可用
            diag_root_uid=0
            diag_dns_takeover=off
            history=
            garbage-without-separator
            dns_takeover=off
            """.trimIndent(),
        )

        assertEquals("off", status.takeover)
        assertFalse(status.takeoverOn)
        assertEquals("", status.state)
        assertEquals("未知", status.stateLabel)
    }

    @Test
    fun `empty output yields an empty status instead of throwing`() {
        val status = ModuleStatusParser.parse("")

        assertEquals("", status.moduleVersion)
        assertEquals("", status.takeover)
        assertFalse(status.privateDnsConflict)
        assertEquals("仅接管 IPv4 DNS，IPv6 未接管", status.ipv6Label)
    }

    @Test
    fun `parses watchdog fuse status and suppresses banner when core is running`() {
        val tripped = ModuleStatusParser.parse(
            "dns_core_running=0\nwatchdog_tripped=1\nwatchdog_fuse_reason=crash_loop_3_in_window\n",
        )
        assertTrue(tripped.watchdogTripped)
        assertTrue(tripped.watchdogFuseActive)
        assertEquals("crash_loop_3_in_window", tripped.watchdogFuseReason)

        val recovered = ModuleStatusParser.parse(
            "dns_core_running=1\nwatchdog_tripped=1\nwatchdog_fuse_reason=crash_loop_3_in_window\n",
        )
        assertTrue(recovered.watchdogTripped)
        assertFalse(recovered.watchdogFuseActive)
    }

    @Test
    fun `parses notice_enabled and sanitized notice_dismissed ids`() {
        val status = ModuleStatusParser.parse(
            "notice_enabled=off\nnotice_dismissed=2026-12-poll,bad id,../evil,n_2\n",
        )
        assertFalse(status.noticeEnabled)
        assertEquals(setOf("2026-12-poll", "n_2"), status.noticeDismissedIds)
    }

    @Test
    fun `parses bundled companion update fields and rejects untrusted script paths`() {
        val valid = ModuleStatusParser.parse(
            "bundled_companion_version=150600\n" +
                "bundled_companion_script=/data/adb/modules_update/bindhosts_personal/scripts/install-companion.sh\n",
        )
        assertEquals(150600L, valid.bundledCompanionVersion)
        assertEquals(
            "/data/adb/modules_update/bindhosts_personal/scripts/install-companion.sh",
            valid.bundledCompanionScript,
        )

        val rejected = ModuleStatusParser.parse(
            "bundled_companion_version=-5\n" +
                "bundled_companion_script=/data/local/tmp/evil.sh\n",
        )
        assertEquals(0L, rejected.bundledCompanionVersion)
        assertEquals("", rejected.bundledCompanionScript)
    }
}

class CoreStatusParserTest {

    private val statusPayload =
        """{"engine":"abp-dns","display_name":"AdBlockPro DNS","version":"0.1.0","uptime_seconds":42,""" +
            """"rules":152340,"cache_entries":311,"filtering_enabled":true,"querylog_enabled":false,""" +
            """"rss_bytes":24117248,"dns":{"listen_udp":"127.0.0.1:53","upstream_dns":["1.1.1.1"],""" +
            """"bootstrap_dns":[],"fallback_dns":[],"upstream_mode":"parallel"},""" +
            """"queries":{"total":1024,"blocked":256,"allowed":768,"avg_duration_ms":12.5}}"""

    @Test
    fun `reads the fields the overview shows`() {
        val status = CoreStatusParser.parse(statusPayload)!!

        assertEquals("AdBlockPro DNS", status.displayName)
        assertEquals("0.1.0", status.version)
        assertEquals(152340, status.rules)
        assertEquals(311, status.cacheEntries)
        assertEquals(24117248L, status.rssBytes)
        assertEquals(true, status.filteringEnabled)
        assertEquals(1024L, status.queriesTotal)
        assertEquals(256L, status.queriesBlocked)
        assertEquals(12.5, status.avgDurationMs, 0.0001)
        assertNull(status.apiVersion)
        assertEquals(0, status.duplicateRules)
        assertTrue(status.capabilities.isEmpty())
        val v1 = CoreStatusParser.parse(
            """{"display_name":"AdBlockPro DNS","api_version":1,"duplicate_rules":32,"capabilities":["verdict_filter","network_reset","duplicate_rules"],"queries":{"total":0}}""",
        )!!
        assertEquals(1, v1.apiVersion)
        assertEquals(32, v1.duplicateRules)
        assertTrue(v1.hasCapability("verdict_filter"))
        assertTrue(v1.hasCapability("network_reset"))
        assertFalse(v1.hasCapability("nonexistent"))
    }

    @Test
    fun `derives block rate and rss megabytes`() {
        val status = CoreStatusParser.parse(statusPayload)!!

        assertEquals(0.25, status.blockRate, 0.0001)
        assertEquals(23.0, status.rssMegabytes, 0.05)
        assertEquals(0.0, CoreStatusParser.parse("""{"display_name":"x","queries":{"total":0}}""")!!.blockRate, 0.0)
    }

    @Test
    fun `parses upstream_health entries and counts penalized peers`() {
        val payload = """
            {"display_name":"AdBlockPro DNS","queries":{"total":10},"upstream_health":[
              {"server":"https://dns.alidns.com/dns-query","avg_ms":18,"successes":42,"failures":0,"penalized":false},
              {"server":"119.29.29.29","avg_ms":410,"successes":3,"failures":5,"penalized":true}
            ]}
        """.trimIndent()
        val status = CoreStatusParser.parse(payload)!!
        assertEquals(2, status.upstreamHealth.size)
        assertEquals("https://dns.alidns.com/dns-query", status.upstreamHealth[0].server)
        assertEquals(18L, status.upstreamHealth[0].avgMs)
        assertEquals(42L, status.upstreamHealth[0].successes)
        assertFalse(status.upstreamHealth[0].penalized)
        assertEquals("119.29.29.29", status.upstreamHealth[1].server)
        assertEquals(5L, status.upstreamHealth[1].failures)
        assertTrue(status.upstreamHealth[1].penalized)
        assertEquals(1, status.penalizedUpstreamCount)
    }

    @Test
    fun `rejects payloads without a display name`() {
        assertNull(CoreStatusParser.parse(""))
        assertNull(CoreStatusParser.parse("""{"engine":"abp-dns"}"""))
        assertNull(CoreStatusParser.parse("""{"error":"authentication required"}"""))
    }
}
