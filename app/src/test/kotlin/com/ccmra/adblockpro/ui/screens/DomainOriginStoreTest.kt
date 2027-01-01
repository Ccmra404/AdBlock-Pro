package com.ccmra.adblockpro.ui.screens

import com.ccmra.adblockpro.data.InstalledAppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainOriginStoreTest {

    private fun app(pkg: String, label: String, uid: Int = 10001) =
        InstalledAppInfo(packageName = pkg, label = label, uid = uid, isSystem = false)

    @Test
    fun recordDomainOrigins_dedupesMovesNewestFirstAndCapsPerDomain() {
        val coolapk = app("com.coolapk.market", "酷安", 10101)
        val weibo = app("com.sina.weibo", "微博", 10102)
        val bilibili = app("tv.danmaku.bili", "哔哩哔哩", 10103)
        val tieba = app("com.baidu.tieba", "百度贴吧", 10104)

        var map = emptyMap<String, List<DomainOrigin>>()
        map = recordDomainOrigins(map, listOf("ADS.UMENG.COM."), coolapk)
        map = recordDomainOrigins(map, listOf("ads.umeng.com"), weibo)
        map = recordDomainOrigins(map, listOf("ads.umeng.com"), bilibili)
        map = recordDomainOrigins(map, listOf("ads.umeng.com"), tieba)

        val origins = map["ads.umeng.com"].orEmpty()
        assertEquals(3, origins.size)
        assertEquals(listOf("com.baidu.tieba", "tv.danmaku.bili", "com.sina.weibo"), origins.map { it.packageName })

        // Re-recording an existing app moves it to front without duplicates
        map = recordDomainOrigins(map, listOf("ads.umeng.com"), weibo)
        assertEquals(
            listOf("com.sina.weibo", "com.baidu.tieba", "tv.danmaku.bili"),
            map["ads.umeng.com"].orEmpty().map { it.packageName },
        )
    }

    @Test
    fun recordDomainOrigins_enforcesMaxDomainsLruCap() {
        val coolapk = app("com.coolapk.market", "酷安")
        var map = emptyMap<String, List<DomainOrigin>>()
        map = recordDomainOrigins(map, listOf("a.example.com", "b.example.com", "c.example.com"), coolapk, maxDomains = 3)
        // Touch a.example.com so b.example.com becomes oldest
        map = recordDomainOrigins(map, listOf("a.example.com"), coolapk, maxDomains = 3)
        map = recordDomainOrigins(map, listOf("d.example.com"), coolapk, maxDomains = 3)

        assertEquals(listOf("c.example.com", "a.example.com", "d.example.com"), map.keys.toList())
        assertFalse("b.example.com" in map)
    }

    @Test
    fun removeDomainOrigin_normalizesAndRemovesOnlyTarget() {
        val coolapk = app("com.coolapk.market", "酷安")
        val map = recordDomainOrigins(emptyMap(), listOf("a.example.com", "b.example.com"), coolapk)
        val after = removeDomainOrigin(map, "A.EXAMPLE.COM.")

        assertFalse("a.example.com" in after)
        assertTrue("b.example.com" in after)
    }

    @Test
    fun matchesPersonalDomainSearch_matchesDomainLabelAndPackage() {
        val origins = listOf(
            DomainOrigin("com.coolapk.market", "酷安"),
            DomainOrigin("com.sina.weibo", "Weibo 国际版"),
        )
        assertTrue(matchesPersonalDomainSearch("gdt.qq.com", origins, ""))
        assertTrue(matchesPersonalDomainSearch("gdt.qq.com", origins, "GDT"))
        assertTrue(matchesPersonalDomainSearch("gdt.qq.com", origins, "酷安"))
        assertTrue(matchesPersonalDomainSearch("gdt.qq.com", origins, "weibo"))
        assertTrue(matchesPersonalDomainSearch("gdt.qq.com", origins, "coolapk.market"))
        assertFalse(matchesPersonalDomainSearch("gdt.qq.com", origins, "淘宝"))
    }

    @Test
    fun encodeAndDecodeDomainOrigins_roundTripsSpecialCharactersLosslessly() {
        val weirdApp = app("com.test.app", "测试|应用=100\t换行\n完毕%25")
        val coolapk = app("com.coolapk.market", "酷安")
        var map = recordDomainOrigins(emptyMap(), listOf("ads.example.com"), weirdApp)
        map = recordDomainOrigins(map, listOf("ads.example.com", "cdn.example.com"), coolapk)

        val encoded = encodeDomainOrigins(map)
        val decoded = decodeDomainOrigins(encoded)

        assertEquals(map, decoded)
        assertEquals("来源：酷安 · 测试|应用=100\t换行\n完毕%25", formatDomainOriginsSummary(decoded["ads.example.com"].orEmpty()))
        assertNull(formatDomainOriginsSummary(emptyList()))
    }

    @Test
    fun extractDistinctOriginApps_dedupesAcrossDomainsAndRespectsMax() {
        val coolapk = app("com.coolapk.market", "酷安")
        val weibo = app("com.sina.weibo", "微博")
        var map = recordDomainOrigins(emptyMap(), listOf("a.example.com", "b.example.com"), coolapk)
        map = recordDomainOrigins(map, listOf("b.example.com", "c.example.com"), weibo)

        val apps = extractDistinctOriginApps(listOf("A.EXAMPLE.COM.", "b.example.com", "other.example.com"), map)
        assertEquals(listOf("com.coolapk.market", "com.sina.weibo"), apps.map { it.packageName })
        assertEquals(1, extractDistinctOriginApps(listOf("a.example.com", "b.example.com"), map, maxApps = 1).size)
    }
}
