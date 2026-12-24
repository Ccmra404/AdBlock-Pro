package com.ccmra.adblockpro.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class NativeHttpFetcherTest {

    private val sampleCatalogJson = """
        {"schemaVersion":1,"revision":2026122401,"items":[
          {"id":"10007","name":"10007 基础广告规则","category":"基础拦截","description":"测试规则","url":"https://example.com/10007"}
        ]}
    """.trimIndent()

    private val sampleUpdateJson = """
        {"version":"v0.15.6","versionCode":71,"zipUrl":"https://github.com/Ccmra404/AdBlock-Pro/releases/download/v0.15.6/AdBlock-Pro-v0.15.6-arm64.zip","changelog":"https://github.com/Ccmra404/AdBlock-Pro/releases/download/v0.15.6/changelog.md"}
    """.trimIndent()

    @Test
    fun rejectsNonHttpsUrlsWithoutInvokingTransport() {
        val invoked = mutableListOf<String>()
        val fetcher = NativeHttpFetcher(
            transport = { url, _, _, _ ->
                invoked.add(url)
                sampleCatalogJson.toByteArray(Charsets.UTF_8)
            },
        )

        val rejected = listOf(
            "http://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json",
            "HTTPS://raw.githubusercontent.com/Ccmra404/AdBlock-Pro/main/rules/catalog.json",
            "file:///etc/hosts",
            "ftp://example.com/catalog.json",
            "https:///no-host/catalog.json",
            "https://example.com/with space.json",
            "",
        )

        for (bad in rejected) {
            assertFalse("URL should be rejected: $bad", NativeHttpFetcher.isAllowedHttpsUrl(bad))
        }

        val catalog = fetcher.fetchRuleCatalogJson(rejected)
        val update = fetcher.fetchUpdateJson(rejected)

        assertNull("non-HTTPS catalog URLs must return null", catalog)
        assertNull("non-HTTPS update URLs must return null", update)
        assertTrue("transport must never be called for non-HTTPS URLs", invoked.isEmpty())
    }

    @Test
    fun fallsBackToMirrorWhenPrimarySourceFailsOrReturnsInvalidBody() {
        val tried = mutableListOf<String>()
        val urls = listOf(
            "https://primary.example/catalog.json",
            "https://mirror1.example/catalog.json",
            "https://mirror2.example/catalog.json",
        )
        val fetcher = NativeHttpFetcher(
            transport = { url, _, _, _ ->
                tried.add(url)
                when (url) {
                    urls[0] -> throw IOException("simulated timeout")
                    urls[1] -> "<html>502 Bad Gateway</html>".toByteArray(Charsets.UTF_8)
                    urls[2] -> sampleCatalogJson.toByteArray(Charsets.UTF_8)
                    else -> null
                }
            },
        )

        val fetched = fetcher.fetchRuleCatalogJson(urls)

        assertNotNull("mirror fallback should return valid catalog JSON", fetched)
        assertEquals(urls, tried)
        val parsed = AppDataParsers.parseRuleCatalog(fetched!!)
        assertNotNull("returned JSON should parse via AppDataParsers", parsed)
        assertEquals(2026122401L, parsed!!.revision)
        assertEquals(1, parsed.items.size)
    }

    @Test
    fun rejectsOversizedResponseBodyInTransportAndBoundedReader() {
        val exactLimit = sampleCatalogJson.toByteArray(Charsets.UTF_8)
        val exactStream = NativeHttpFetcher.readBounded(ByteArrayInputStream(exactLimit), exactLimit.size)
        assertNotNull("response exactly at maxBytes should be accepted", exactStream)
        assertEquals(exactLimit.size, exactStream!!.size)

        val overLimit = ByteArray(exactLimit.size + 1) { 'x'.code.toByte() }
        val overStream = NativeHttpFetcher.readBounded(ByteArrayInputStream(overLimit), exactLimit.size)
        assertNull("response exceeding maxBytes must be rejected by readBounded", overStream)

        val tried = mutableListOf<String>()
        val fetcher = NativeHttpFetcher(
            maxBytes = 128,
            transport = { url, _, _, _ ->
                tried.add(url)
                ByteArray(129) { 'a'.code.toByte() }
            },
        )

        val catalog = fetcher.fetchRuleCatalogJson(listOf("https://oversize.example/catalog.json"))
        val update = fetcher.fetchUpdateJson(listOf("https://oversize.example/update.json"))

        assertNull("oversized catalog payload must be rejected", catalog)
        assertNull("oversized update payload must be rejected", update)
        assertEquals(2, tried.size)
    }

    @Test
    fun comparesUpdateJsonForHasUpdateUpToDateLocalNewerAndMalformedJson() {
        val hasUpdate = NativeHttpFetcher.compareModuleUpdate("v0.15.5", 70, sampleUpdateJson)
        assertTrue("valid update.json should parse ok", hasUpdate.ok)
        assertTrue("remoteCode 71 > currentCode 70 should report hasUpdate", hasUpdate.hasUpdate)
        assertFalse("hasUpdate case must not be upToDate", hasUpdate.upToDate)
        assertEquals("v0.15.5", hasUpdate.currentVersion)
        assertEquals(70, hasUpdate.currentCode)
        assertEquals("v0.15.6", hasUpdate.remoteVersion)
        assertEquals(71, hasUpdate.remoteCode)
        assertTrue(
            "downloadUrl should preserve release zipUrl",
            hasUpdate.downloadUrl.endsWith("/AdBlock-Pro-v0.15.6-arm64.zip"),
        )
        assertTrue(
            "changelogUrl should preserve release changelog",
            hasUpdate.changelogUrl.endsWith("/changelog.md"),
        )

        val upToDate = NativeHttpFetcher.compareModuleUpdate("v0.15.6", 71, sampleUpdateJson)
        assertTrue("same versionCode should parse ok", upToDate.ok)
        assertTrue("same versionCode should report upToDate", upToDate.upToDate)
        assertFalse("upToDate case must not report hasUpdate", upToDate.hasUpdate)
        assertEquals("当前已是最新版本 v0.15.6", upToDate.summary)

        val localNewer = NativeHttpFetcher.compareModuleUpdate("v0.15.7", 72, sampleUpdateJson)
        assertTrue("newer local versionCode should parse ok", localNewer.ok)
        assertTrue("local 72 > remote 71 should report localNewer", localNewer.localNewer)
        assertFalse("localNewer must not report hasUpdate", localNewer.hasUpdate)

        for (badJson in listOf("", "not-json", """{"version":"v0.15.6"}""", """{"version":"","versionCode":71}""")) {
            val bad = NativeHttpFetcher.compareModuleUpdate("v0.15.5", 70, badJson)
            assertFalse("malformed update.json must fail: $badJson", bad.ok)
            assertEquals("远端版本信息格式无效", bad.summary)
        }
    }

    @Test
    fun repositoryCachesRuleCatalogAndChecksUpdateNativelyWithoutSu(): Unit = runBlocking {
        var nowMs = 1_000_000L
        var catalogFetches = 0
        var updateFetches = 0
        val fetcher = NativeHttpFetcher(
            transport = { url, _, _, _ ->
                if (url.endsWith("catalog.json")) {
                    catalogFetches++
                    sampleCatalogJson.toByteArray(Charsets.UTF_8)
                } else if (url.endsWith("update.json")) {
                    updateFetches++
                    sampleUpdateJson.toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
            },
        )
        val repo = AppRepository(
            io = Dispatchers.Unconfined,
            httpFetcher = fetcher,
            clockMs = { nowMs },
        )

        val (first, firstErr) = repo.loadRuleCatalog(refresh = false)
        assertNull("first native catalog load should succeed without error", firstErr)
        assertNotNull("first native catalog load should return catalog", first)
        assertEquals(1, catalogFetches)

        // Within 10-minute TTL, non-refresh hits memory cache (zero network, zero su).
        nowMs += 5 * 60 * 1_000L
        val (second, secondErr) = repo.loadRuleCatalog(refresh = false)
        assertNull("cached catalog load should not error", secondErr)
        assertEquals(first!!.revision, second!!.revision)
        assertEquals(1, catalogFetches)

        // Explicit refresh bypasses memory cache.
        val (refreshed, refreshErr) = repo.loadRuleCatalog(refresh = true)
        assertNull("explicit refresh should succeed", refreshErr)
        assertNotNull("explicit refresh should return catalog", refreshed)
        assertEquals(2, catalogFetches)

        // After 10-minute TTL expires, non-refresh fetches again natively.
        nowMs += 10 * 60 * 1_000L
        val (expired, expiredErr) = repo.loadRuleCatalog(refresh = false)
        assertNull("expired catalog reload should succeed", expiredErr)
        assertNotNull("expired catalog reload should return catalog", expired)
        assertEquals(3, catalogFetches)

        // Known module version/code checks update.json natively without su.
        val update = repo.checkModuleUpdate(currentVersion = "v0.15.5", currentCode = 70)
        assertTrue("native update check should succeed", update.ok)
        assertTrue("native update check should detect update", update.hasUpdate)
        assertEquals("v0.15.6", update.remoteVersion)
        assertEquals(1, updateFetches)
    }

    @Test
    fun nativeNoticesRespectsDisableFlagFiltersVersionExpiryAndCachesForTenMinutes() = runBlocking {
        val sampleNotices = """
            {"schema_version":1,"notices":[
              {"id":"n-active","type":"poll","title":"路线投票","body":"详情","url":"https://adblockpro.ccmra.top/vote/","priority":"high","min_version_code":65,"max_version_code":80,"expires_at":"2027-01-01T00:00:00Z"},
              {"id":"n-dismissed","type":"maintenance","title":"已关闭公告","expires_at":"2027-01-01T00:00:00Z"},
              {"id":"n-expired","type":"maintenance","title":"已过期公告","expires_at":"2026-01-01T00:00:00Z"},
              {"id":"n-out-of-range","type":"maintenance","title":"版本不符","min_version_code":90}
            ]}
        """.trimIndent()

        var noticeFetches = 0
        var nowMs = 1_798_000_000_000L // 2026-12-23 UTC
        val fetcher = NativeHttpFetcher(
            transport = { url, _, _, _ ->
                if (url.contains("notice.json")) {
                    noticeFetches++
                    sampleNotices.toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
            },
        )
        val repo = AppRepository(io = Dispatchers.Unconfined, httpFetcher = fetcher, clockMs = { nowMs })

        // notice_enabled=off returns empty immediately without touching network or su.
        repo.seedNoticeState(enabled = false, dismissedIds = emptySet(), moduleVersionCode = 71)
        val (disabledList, disabledErr) = repo.loadNotices(forceRefresh = true)
        assertNull(disabledErr)
        assertTrue(disabledList.isEmpty())
        assertEquals(0, noticeFetches)

        // Enabled fetches once, filters out expired/out-of-range/dismissed, and serves history with isRead=true.
        repo.seedNoticeState(enabled = true, dismissedIds = setOf("n-dismissed"), moduleVersionCode = 71)
        val (active, activeErr) = repo.loadNotices(forceRefresh = false)
        assertNull(activeErr)
        assertEquals(listOf("n-active"), active.map { it.id })
        assertEquals("high", active[0].priority)
        assertEquals(1, noticeFetches)

        // Within 10-minute TTL, history reuses cached feed without network.
        nowMs += 3 * 60 * 1_000L
        val (history, historyErr) = repo.loadNoticeHistory(forceRefresh = false)
        assertNull(historyErr)
        assertEquals(listOf("n-active", "n-dismissed"), history.map { it.id })
        assertFalse(history[0].isRead)
        assertTrue(history[1].isRead)
        assertEquals(1, noticeFetches)

        // Explicit refresh fetches again.
        val (refreshed, refreshErr) = repo.loadNotices(forceRefresh = true)
        assertNull(refreshErr)
        assertEquals(1, refreshed.size)
        assertEquals(2, noticeFetches)
    }
}
