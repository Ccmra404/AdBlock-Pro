package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryLogParserTest {

    @Test
    fun `parses blocked, allowed, and sni query log entries with metadata`() {
        val raw = """
            {
              "oldest": "2026-12-16T12:00:00Z",
              "data": [
                {
                  "client": "127.0.0.1",
                  "client_uid": 10504,
                  "client_proto": "udp",
                  "elapsedMs": "3",
                  "question": {"name": "ads.example.com.", "type": "A", "class": "IN"},
                  "reason": "FilteredBlackList",
                  "rule": "||ads.example.com^",
                  "rules": [{"text": "||ads.example.com^", "filter_list_id": 10001}],
                  "status": "NOERROR",
                  "time": "2026-12-16T12:00:05.123456Z",
                  "cname": "tracker.cdn.example.com.",
                  "source": "dns"
                },
                {
                  "question": {"name": "api.github.com", "type": "AAAA", "class": "IN"},
                  "reason": "NotFilteredNotFound",
                  "status": "NOERROR",
                  "time": "2026-12-16T12:00:02Z",
                  "client_uid": 10504,
                  "elapsedMs": 12,
                  "upstream": "tls://1.1.1.1:853",
                  "answer": [{"type": "AAAA", "value": "2606:50c0::1"}]
                },
                {
                  "question": {"name": "sni.example.org", "type": "HTTPS", "class": "IN"},
                  "reason": "SNI",
                  "status": "NOERROR",
                  "time": "2026-12-16T12:00:00Z",
                  "source": "sni"
                }
              ]
            }
        """.trimIndent()

        val payload = QueryLogParser.parsePayload(raw)!!
        assertEquals("2026-12-16T12:00:00Z", payload.oldest)
        assertEquals(3, payload.entries.size)

        val blocked = payload.entries[0]
        assertEquals("ads.example.com", blocked.domain)
        assertEquals("A", blocked.qtype)
        assertTrue(blocked.blocked)
        assertEquals("FilteredBlackList", blocked.reason)
        assertEquals("||ads.example.com^", blocked.rule)
        assertEquals("tracker.cdn.example.com", blocked.cname)
        assertEquals(10504, blocked.clientUid)
        assertEquals("3", blocked.elapsedMs)
        assertEquals("2026-12-16T12:00:05.123456Z", blocked.time)
        assertEquals("dns", blocked.source)
        assertEquals("NOERROR", blocked.status)
        assertEquals(10001L, blocked.filterId)
        assertEquals("udp", blocked.clientProto)
        assertEquals("", blocked.upstream)

        val allowed = payload.entries[1]
        assertEquals("api.github.com", allowed.domain)
        assertEquals("AAAA", allowed.qtype)
        assertFalse(allowed.blocked)
        assertEquals("NotFilteredNotFound", allowed.reason)
        assertEquals("", allowed.rule)
        assertEquals("", allowed.cname)
        assertEquals(10504, allowed.clientUid)
        assertEquals("12", allowed.elapsedMs)
        assertEquals(0L, allowed.filterId)
        assertEquals("tls://1.1.1.1:853", allowed.upstream)
        assertEquals("", allowed.clientProto)

        val sni = payload.entries[2]
        assertEquals("sni.example.org", sni.domain)
        assertFalse(sni.blocked)
        assertEquals("SNI", sni.reason)
        assertEquals("sni", sni.source)
        assertEquals(0, sni.clientUid)
    }

    @Test
    fun `falls back to rules array when top-level rule is absent and handles escapes`() {
        val raw = """
            {
              "oldest": "",
              "data": [
                {
                  "question": {"name": "escaped.example.com", "type": "TXT"},
                  "reason": "FilteredBlackList",
                  "rules": [{"text": "||escaped.example.com^\"quoted\"\u0021", "filter_list_id": 1}],
                  "time": "2026-12-16T12:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val entries = QueryLogParser.parse(raw)
        assertEquals(1, entries.size)
        assertTrue(entries[0].blocked)
        assertEquals("||escaped.example.com^\"quoted\"!", entries[0].rule)
    }

    @Test
    fun `treats whitelist reason as not blocked and skips entries without domain`() {
        val raw = """
            {
              "oldest": "",
              "data": [
                {"question": {"name": "", "type": "A"}, "reason": "FilteredBlackList"},
                "not-an-object",
                {"question": {"name": "allow.example.com", "type": "A"}, "reason": "FilteredWhiteList", "client_uid": -5},
                {"question": {"name": "allow2.example.com", "type": "A"}, "reason": "NotFilteredWhiteList", "rule": "@@||allow2.example.com^", "filterId": 12},
                {"question": {"name": "safe.example.com", "type": "A"}, "reason": "filteredsafesearch"}
              ]
            }
        """.trimIndent()

        val entries = QueryLogParser.parse(raw)
        assertEquals(3, entries.size)
        assertEquals("allow.example.com", entries[0].domain)
        assertTrue(entries[0].whitelisted)
        assertFalse(entries[0].blocked)
        assertFalse(entries[0].rewritten)
        assertEquals(0, entries[0].clientUid)
        assertTrue(entries[1].whitelisted && !entries[1].blocked)
        assertEquals(12L, entries[1].filterId)
        assertFalse(entries[2].blocked)
    }

    @Test
    fun `marks dns rewrite reasons as rewritten without treating them as blocked`() {
        val raw = """
            {
              "oldest": "",
              "data": [
                {
                  "question": {"name": "github.com", "type": "A"},
                  "reason": "Rewrite",
                  "rule": "140.82.114.4 github.com",
                  "rules": [{"text": "140.82.114.4 github.com", "filter_list_id": 7}],
                  "upstream": "rewrite",
                  "time": "2026-12-19T12:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val entries = QueryLogParser.parse(raw)
        assertEquals(1, entries.size)
        assertTrue(entries[0].rewritten)
        assertFalse(entries[0].blocked)
        assertEquals("140.82.114.4 github.com", entries[0].rule)
        assertEquals(7L, entries[0].filterId)
        assertEquals("rewrite", entries[0].upstream)
    }

    @Test
    fun `prefers top-level filterId over rules array`() {
        val raw = """
            {
              "oldest": "",
              "data": [
                {
                  "question": {"name": "ad.example.net", "type": "A"},
                  "reason": "FilteredBlackList",
                  "filterId": 42,
                  "rules": [{"text": "||ad.example.net^", "filter_list_id": 99}],
                  "time": "2026-12-19T12:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val entries = QueryLogParser.parse(raw)
        assertEquals(1, entries.size)
        assertEquals(42L, entries[0].filterId)
    }

    @Test
    fun `handles invalid filterId, overflow, float, and non-string metadata safely`() {
        val raw = """
            {
              "oldest": "",
              "data": [
                {
                  "question": {"name": "fallback.example.com", "type": "A"},
                  "reason": "FilteredBlackList",
                  "filterId": -3,
                  "rules": [
                    {"text": "bad", "filter_list_id": 0},
                    {"text": "neg", "filter_list_id": -9},
                    {"text": "good", "filter_list_id": "1234567890123"}
                  ],
                  "upstream": 123,
                  "client_proto": true,
                  "time": "2026-12-19T12:00:00Z"
                },
                {
                  "question": {"name": "overflow.example.com", "type": "A"},
                  "reason": "FilteredBlackList",
                  "filterId": 99999999999999999999999,
                  "rules": [{"text": "float", "filter_list_id": 12.5}],
                  "time": "2026-12-19T12:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val entries = QueryLogParser.parse(raw)
        assertEquals(2, entries.size)
        assertEquals(1234567890123L, entries[0].filterId)
        assertEquals("", entries[0].upstream)
        assertEquals("", entries[0].clientProto)
        assertEquals(0L, entries[1].filterId)
    }

    @Test
    fun `handles empty data and rejects malformed json safely`() {
        assertEquals(emptyList<QueryLogEntry>(), QueryLogParser.parse("""{"oldest":"","data":[]}"""))
        assertEquals(emptyList<QueryLogEntry>(), QueryLogParser.parse("""{"oldest":"","data":null}"""))

        assertNull(QueryLogParser.parsePayload(""))
        assertNull(QueryLogParser.parsePayload("not json"))
        assertNull(QueryLogParser.parsePayload("[]"))
        assertNull(QueryLogParser.parsePayload("""{"data":"wrong-type"}"""))
        assertNull(QueryLogParser.parsePayload("""{"data":[]} trailing"""))
        assertTrue(QueryLogParser.parse("broken").isEmpty())
    }
}
