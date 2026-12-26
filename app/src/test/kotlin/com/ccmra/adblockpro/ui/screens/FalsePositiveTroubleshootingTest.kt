package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.QueryLogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FalsePositiveTroubleshootingTest {

    private fun entry(
        domain: String,
        blocked: Boolean = true,
        time: String = "2026-06-01T10:00:00Z",
        rule: String = "",
        filterId: Long = 0L,
        reason: String = if (blocked) "FilteredBlackList" else "NotFilteredNotFound",
    ) = QueryLogEntry(
        domain = domain,
        qtype = "A",
        blocked = blocked,
        reason = reason,
        rule = rule,
        cname = "",
        clientUid = 10200,
        elapsedMs = "1",
        time = time,
        source = "dns",
        filterId = filterId,
    )

    @Test
    fun `empty entries return empty candidates`() {
        val result = aggregateBlockedCandidates(emptyList(), emptySet())
        assertTrue("expected empty candidate list", result.isEmpty())
    }

    @Test
    fun `only blocked entries are aggregated with normalized domain and latest metadata`() {
        val entries = listOf(
            entry("allowed.coolapk.com", blocked = false, rule = "allow"),
            entry("  IMG.COOLAPK.COM. ", blocked = true, time = "2026-06-01T10:00:01Z", rule = "||coolapk.com^", filterId = 12L),
            entry("img.coolapk.com", blocked = true, time = "2026-06-01T10:00:05Z", rule = "", filterId = 0L),
            entry("   ", blocked = true, time = "2026-06-01T10:00:06Z"),
            entry("static.coolapk.com", blocked = true, time = "2026-06-01T10:00:02Z", rule = "||static.coolapk.com^", filterId = 0L),
        )

        val result = aggregateBlockedCandidates(entries, emptySet())
        assertEquals(2, result.size)

        val first = result[0]
        assertEquals("img.coolapk.com", first.domain)
        assertEquals(2, first.hitCount)
        assertEquals("2026-06-01T10:00:05Z", first.latestTime)
        assertEquals("||coolapk.com^", first.ruleText)
        assertEquals(12L, first.filterListId)
        assertNull("non-SDK domain should have null sdkHint", first.sdkHint)
        assertFalse("domain not in personal whitelist", first.alreadyWhitelisted)

        val second = result[1]
        assertEquals("static.coolapk.com", second.domain)
        assertEquals(1, second.hitCount)
        assertNull("zero filterId should map to null", second.filterListId)
    }

    @Test
    fun `non-sdk domains rank ahead of known ad sdk domains even with lower hit count`() {
        val entries = listOf(
            entry("gdt.qq.com", blocked = true, filterId = 3L),
            entry("gdt.qq.com", blocked = true, filterId = 3L),
            entry("gdt.qq.com", blocked = true, filterId = 3L),
            entry("pangolin-sdk-toutiao.com", blocked = true, filterId = 4L),
            entry("pangolin-sdk-toutiao.com", blocked = true, filterId = 4L),
            entry("theme.xiaomi.com", blocked = true, filterId = 9L),
        )

        val result = aggregateBlockedCandidates(entries, emptySet())
        assertEquals(
            listOf("theme.xiaomi.com", "gdt.qq.com", "pangolin-sdk-toutiao.com"),
            result.map { it.domain },
        )
        assertNull("business domain should not have sdkHint", result[0].sdkHint)
        assertEquals("腾讯广点通", result[1].sdkHint)
        assertEquals("字节穿山甲/巨量", result[2].sdkHint)
    }

    @Test
    fun `parent domain whitelist matches subdomains and sinks them below unwhitelisted domains`() {
        val entries = listOf(
            entry("img.coolapk.com", blocked = true),
            entry("img.coolapk.com", blocked = true),
            entry("img.coolapk.com", blocked = true),
            entry("notcoolapk.com", blocked = true),
            entry("gdt.qq.com", blocked = true),
        )

        val result = aggregateBlockedCandidates(
            entries = entries,
            personalWhitelist = setOf("  COOLAPK.COM. "),
        )
        assertEquals(
            listOf("notcoolapk.com", "gdt.qq.com", "img.coolapk.com"),
            result.map { it.domain },
        )
        assertFalse("partial suffix must not match whitelist", result[0].alreadyWhitelisted)
        assertFalse("sdk domain not whitelisted", result[1].alreadyWhitelisted)
        assertTrue("subdomain should match parent whitelist entry", result[2].alreadyWhitelisted)
        assertFalse("parent-only match must not mark exactWhitelisted", result[2].exactWhitelisted)

        val exact = aggregateBlockedCandidates(
            entries = listOf(entry("img.coolapk.com", blocked = true)),
            personalWhitelist = setOf("img.coolapk.com"),
        )
        assertTrue("exact match must mark alreadyWhitelisted", exact[0].alreadyWhitelisted)
        assertTrue("exact match must allow one-tap undo via exactWhitelisted", exact[0].exactWhitelisted)
    }

    @Test
    fun `same tier candidates sort by descending hit count then lexicographical domain`() {
        val entries = listOf(
            entry("b.cdn.example", blocked = true),
            entry("b.cdn.example", blocked = true),
            entry("a.cdn.example", blocked = true),
            entry("a.cdn.example", blocked = true),
            entry("z.cdn.example", blocked = true),
            entry("z.cdn.example", blocked = true),
            entry("z.cdn.example", blocked = true),
            entry("custom-ad.example", blocked = true),
            entry("custom-ad.example", blocked = true),
            entry("custom-ad.example", blocked = true),
            entry("custom-ad.example", blocked = true),
        )

        val result = aggregateBlockedCandidates(
            entries = entries,
            personalWhitelist = emptySet(),
            sdkMatcher = { if (it == "custom-ad.example") "自定义 SDK" else null },
        )
        assertEquals(
            listOf("z.cdn.example", "a.cdn.example", "b.cdn.example", "custom-ad.example"),
            result.map { it.domain },
        )
        assertEquals(3, result[0].hitCount)
        assertEquals(2, result[1].hitCount)
        assertEquals(2, result[2].hitCount)
        assertEquals("自定义 SDK", result[3].sdkHint)
    }

    @Test
    fun `matches installed app package names typed into whitelist input`() {
        val apps = listOf(
            InstalledAppInfo(uid = 10200, packageName = "com.tencent.tmgp.sgame", label = "王者荣耀", isSystem = false),
            InstalledAppInfo(uid = 10201, packageName = "com.miHoYo.Yuanshen", label = "原神", isSystem = false),
        )
        assertEquals("王者荣耀", findInstalledAppByPackageInput("  COM.TENCENT.TMGP.SGAME. ", apps)?.label)
        assertEquals("原神", findInstalledAppByPackageInput("com.mihoyo.yuanshen", apps)?.label)
        assertNull(findInstalledAppByPackageInput("login.example.com", apps))
        assertNull(findInstalledAppByPackageInput("   ", apps))
    }
}
