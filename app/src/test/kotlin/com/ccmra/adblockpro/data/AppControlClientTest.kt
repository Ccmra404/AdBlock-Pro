package com.ccmra.adblockpro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AppControlClientTest {

    data class RecordedRequest(
        val method: String,
        val path: String,
        val authorization: String?,
        val contentType: String?,
        val body: String,
    )

    class TestServer(
        private val responder: (RecordedRequest) -> Pair<Int, String>,
    ) {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val running = AtomicBoolean(true)
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val worker = Thread {
            while (running.get()) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    if (!running.get()) break
                    continue
                }
                socket.use { client ->
                    client.soTimeout = 2_000
                    val input = BufferedInputStream(client.getInputStream())
                    val requestLine = readLine(input) ?: return@use
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return@use
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = readLine(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val bodyBytes = if (contentLength > 0) {
                        val buf = ByteArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = input.read(buf, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                        buf.copyOf(read)
                    } else {
                        ByteArray(0)
                    }
                    val request = RecordedRequest(
                        method = parts[0],
                        path = parts[1],
                        authorization = headers["authorization"],
                        contentType = headers["content-type"],
                        body = String(bodyBytes, Charsets.UTF_8),
                    )
                    requests.add(request)
                    val (status, payload) = responder(request)
                    val payloadBytes = payload.toByteArray(Charsets.UTF_8)
                    val reason = when (status) {
                        200 -> "OK"
                        400 -> "Bad Request"
                        401 -> "Unauthorized"
                        403 -> "Forbidden"
                        else -> "Status"
                    }
                    val head = "HTTP/1.1 $status $reason\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${payloadBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = client.getOutputStream()
                    out.write(head.toByteArray(Charsets.US_ASCII))
                    out.write(payloadBytes)
                    out.flush()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val port: Int get() = server.localPort

        fun stop() {
            running.set(false)
            runCatching { server.close() }
            worker.join(1_000)
        }

        private fun readLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            var sawAny = false
            while (true) {
                val b = input.read()
                if (b < 0) return if (sawAny) String(out.toByteArray(), Charsets.UTF_8) else null
                sawAny = true
                if (b == '\n'.code) {
                    val raw = out.toByteArray()
                    val len = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) raw.size - 1 else raw.size
                    return String(raw, 0, len, Charsets.UTF_8)
                }
                out.write(b)
            }
        }
    }

    @Test
    fun `first request handshakes once and later requests reuse the cached session`() {
        val server = TestServer { 200 to """{"status":"ok"}""" }
        try {
            val handshakes = mutableListOf<Pair<String, Long>>()
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { command, timeoutMs ->
                    handshakes += command to timeoutMs
                    ShellResult(
                        true,
                        """{"port":${server.port},"token":"token-one"}""",
                        "",
                    )
                },
            )

            val first = client.request("GET", "/api/v1/status")
            val second = client.request("GET", "/api/v1/stats")

            assertTrue(first.ok)
            assertTrue(second.ok)
            assertEquals(200, first.statusCode)
            assertEquals("""{"status":"ok"}""", first.body)
            assertEquals(1, handshakes.size)
            assertTrue(handshakes[0].first.endsWith("app-session.sh 10123"))
            assertEquals(3_000L, handshakes[0].second)
            assertEquals(2, server.requests.size)
            assertEquals("Bearer token-one", server.requests[0].authorization)
            assertEquals("Bearer token-one", server.requests[1].authorization)
            assertEquals("/api/v1/status", server.requests[0].path)
            assertEquals("/api/v1/stats", server.requests[1].path)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `post requests send the json body with the bearer token`() {
        val server = TestServer { 200 to """{"ok":true}""" }
        try {
            val client = AppControlClient(
                myUidProvider = { 10124 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"post-token"}""", "")
                },
            )

            val response = client.request("POST", "/api/v1/filtering", """{"enabled":true}""")

            assertTrue(response.ok)
            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/filtering", request.path)
            assertEquals("Bearer post-token", request.authorization)
            assertEquals("application/json; charset=utf-8", request.contentType)
            assertEquals("""{"enabled":true}""", request.body)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `401 clears the cached session re-handshakes and retries once`() {
        val acceptedToken = AtomicReference<String>("old-token")
        val server = TestServer { request ->
            if (request.authorization == "Bearer ${acceptedToken.get()}") {
                200 to """{"status":"ok"}"""
            } else {
                401 to """{"error":"authentication required"}"""
            }
        }
        try {
            var handshakes = 0
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    handshakes++
                    val token = if (handshakes == 1) "old-token" else "new-token"
                    ShellResult(true, """{"port":${server.port},"token":"$token"}""", "")
                },
            )

            assertTrue(client.request("GET", "/api/v1/health").ok)
            assertEquals(1, handshakes)

            // Simulate abp-dns restarting with a fresh token: the cached one is now 401.
            acceptedToken.set("new-token")
            val result = client.request("GET", "/api/v1/status")

            assertTrue(result.ok)
            assertEquals(200, result.statusCode)
            assertEquals(2, handshakes)
            assertEquals(3, server.requests.size)
            assertEquals("Bearer old-token", server.requests[0].authorization)
            assertEquals("Bearer old-token", server.requests[1].authorization)
            assertEquals("Bearer new-token", server.requests[2].authorization)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `connection failure clears the cache and retries against the new port`() {
        val firstServer = TestServer { 200 to """{"status":"first"}""" }
        val secondServer = TestServer { 200 to """{"status":"second"}""" }
        try {
            var handshakes = 0
            val client = AppControlClient(
                myUidProvider = { 10125 },
                handshakeRunner = { _, _ ->
                    handshakes++
                    val port = if (handshakes == 1) firstServer.port else secondServer.port
                    ShellResult(true, """{"port":$port,"token":"token-$handshakes"}""", "")
                },
            )

            assertTrue(client.request("GET", "/api/v1/health").ok)
            assertEquals(1, handshakes)

            firstServer.stop()
            val result = client.request("GET", "/api/v1/status")

            assertTrue(result.ok)
            assertEquals(200, result.statusCode)
            assertEquals("""{"status":"second"}""", result.body)
            assertEquals(2, handshakes)
            assertEquals(1, secondServer.requests.size)
            assertEquals("Bearer token-2", secondServer.requests.single().authorization)
        } finally {
            runCatching { firstServer.stop() }
            runCatching { secondServer.stop() }
        }
    }

    @Test
    fun `non-whitelisted methods and paths are rejected locally`() {
        val server = TestServer { 200 to """{"status":"ok"}""" }
        try {
            var handshakes = 0
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    handshakes++
                    ShellResult(true, """{"port":${server.port},"token":"token"}""", "")
                },
            )

            val rejected = listOf<Pair<String?, String?>>(
                "GET" to "/control/status",
                "GET" to "/api/v1/app/session",
                "GET" to "/api/v1/status?x=1",
                "GET" to "/api/v1/status?uid=1",
                "GET" to "/api/v1/querylog?uid=0",
                "GET" to "/api/v1/querylog?uid=-1",
                "GET" to "/api/v1/querylog?limit=0",
                "GET" to "/api/v1/querylog?limit=10000",
                "GET" to "/api/v1/querylog?foo=bar",
                "GET" to "/api/v1/querylog?uid=10504&foo=bar",
                "GET" to "/api/v1/querylog?uid=10504&uid=10505",
                "GET" to "/api/v1/querylog?limit=50&limit=10",
                "GET" to "/api/v1/querylog?verdict=all",
                "GET" to "/api/v1/querylog?verdict=bogus",
                "GET" to "/api/v1/querylog?verdict=",
                "GET" to "/api/v1/querylog?verdict=blocked&verdict=allowed",
                "GET" to "/api/v1/querylog?uid=10504&verdict=bad",
                "GET" to "/api/v1/querylog?",
                "GET" to "/api/v1/querylog#frag",
                "POST" to "/api/v1/querylog",
                "GET" to "/api/v1/../api/v1/status",
                "GET" to "/api/v1/status/../status",
                "DELETE" to "/api/v1/status",
                "PUT" to "/api/v1/filtering",
                "POST" to "/api/v1/status",
                "GET" to "/api/v1/filtering",
                null to "/api/v1/status",
                "GET" to null,
            )

            for ((method, path) in rejected) {
                val response = client.request(method, path, null)
                assertFalse("$method $path must be rejected", response.ok)
                assertEquals(0, response.statusCode)
                assertTrue(response.error.isNotBlank())
                assertFalse(response.transportUnavailable)
            }

            assertEquals(0, handshakes)
            assertTrue(server.requests.isEmpty())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `handshake failures map to transportUnavailable`() {
        val responses = listOf(
            ShellResult(false, "", "旧版模块没有 app-session.sh"),
            ShellResult(true, "not json", ""),
            ShellResult(true, """{"port":0,"token":"abc"}""", ""),
            ShellResult(true, """{"port":70000,"token":"abc"}""", ""),
            ShellResult(true, """{"port":8080,"token":""}""", ""),
            ShellResult(true, """{"port":8080,"token":"${"a".repeat(257)}"}""", ""),
            ShellResult(true, """{"port":"8080","token":"abc"}""", ""),
            ShellResult(true, """{"port":8080}""", ""),
            ShellResult(true, """{"port":8080,"token":"abc"} trailing""", ""),
        )

        for (handshake in responses) {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ -> handshake },
            )
            val response = client.request("GET", "/api/v1/status")
            assertFalse("handshake should fail: $handshake", response.ok)
            assertEquals(0, response.statusCode)
            assertTrue(response.transportUnavailable)
            assertTrue(response.error.isNotBlank())
        }
    }

    @Test
    fun `persistent 403 after retry marks transportUnavailable so callers fall back to su`() {
        val server = TestServer { 403 to """{"error":"caller uid is unavailable"}""" }
        try {
            var handshakes = 0
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    handshakes++
                    ShellResult(true, """{"port":${server.port},"token":"token-$handshakes"}""", "")
                },
            )

            val response = client.request("GET", "/api/v1/status")

            assertFalse(response.ok)
            assertEquals(403, response.statusCode)
            assertTrue(response.transportUnavailable)
            assertEquals(2, handshakes)
            assertEquals(2, server.requests.size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `querylog allows uid and limit query params and parses typed entries`() {
        val sampleBody = """{"oldest":"2026-12-16T12:00:00Z","data":[{"question":{"name":"ads.example.com","type":"A"},"reason":"FilteredBlackList","rule":"||ads.example.com^","client_uid":10504,"elapsedMs":"4","time":"2026-12-16T12:00:01Z"}]}"""
        val server = TestServer { 200 to sampleBody }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"ql-token"}""", "")
                },
            )

            assertTrue(client.request("GET", "/api/v1/querylog").ok)
            assertTrue(client.request("GET", "/api/v1/querylog?uid=10504").ok)
            assertTrue(client.request("GET", "/api/v1/querylog?limit=50").ok)
            assertTrue(client.request("GET", "/api/v1/querylog?limit=50&uid=10504").ok)

            val typed = client.fetchQueryLog(uid = 10504, limit = 50)
            assertTrue(typed.ok)
            assertFalse(typed.transportUnavailable)
            assertEquals("2026-12-16T12:00:00Z", typed.oldest)
            assertEquals(1, typed.entries.size)
            assertEquals("ads.example.com", typed.entries[0].domain)
            assertTrue(typed.entries[0].blocked)
            assertEquals(10504, typed.entries[0].clientUid)

            val allApps = client.fetchQueryLog(uid = null, limit = 200)
            assertTrue(allApps.ok)

            val invalid = client.fetchQueryLog(uid = 0, limit = 50)
            assertFalse(invalid.ok)
            assertFalse(invalid.transportUnavailable)
            assertTrue(invalid.entries.isEmpty())

            assertEquals(
                listOf(
                    "/api/v1/querylog",
                    "/api/v1/querylog?uid=10504",
                    "/api/v1/querylog?limit=50",
                    "/api/v1/querylog?limit=50&uid=10504",
                    "/api/v1/querylog?uid=10504&limit=50",
                    "/api/v1/querylog?limit=200",
                ),
                server.requests.map { it.path },
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun `fetchQueryLog propagates transportUnavailable when handshake fails`() {
        val client = AppControlClient(
            myUidProvider = { 10123 },
            handshakeRunner = { _, _ -> ShellResult(false, "", "handshake unavailable") },
        )

        val result = client.fetchQueryLog(uid = 10504, limit = 50)

        assertFalse(result.ok)
        assertTrue(result.transportUnavailable)
        assertTrue(result.entries.isEmpty())
        assertTrue(result.error.isNotBlank())
    }

    @Test
    fun `querylog search param is normalized validated and passed to server`() {
        val sampleBody = """{"oldest":"2026-12-16T12:00:00Z","data":[{"question":{"name":"ads.example.com","type":"A"},"reason":"FilteredBlackList","rule":"||ads.example.com^","client_uid":10504,"elapsedMs":"4","time":"2026-12-16T12:00:01Z"}]}"""
        val server = TestServer { 200 to sampleBody }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"search-token"}""", "")
                },
            )

            assertEquals("umeng.com", normalizeQueryLogSearch("  Umeng.COM "))
            assertEquals(null, normalizeQueryLogSearch("微信"))
            assertEquals(null, normalizeQueryLogSearch("ads&uid=1"))
            assertEquals(null, normalizeQueryLogSearch("   "))

            val hit = client.fetchQueryLog(uid = 10504, limit = 200, verdict = "blocked", search = "Umeng.com")
            assertTrue(hit.ok)
            val nonAscii = client.fetchQueryLog(uid = null, limit = 200, verdict = null, search = "微信")
            assertTrue(nonAscii.ok)

            assertEquals(
                listOf(
                    "/api/v1/querylog?uid=10504&limit=200&search=umeng.com&verdict=blocked",
                    "/api/v1/querylog?limit=200",
                ),
                server.requests.map { it.path },
            )
            assertFalse(client.request("GET", "/api/v1/querylog?search=bad%20val").ok)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `querylog verdict param is normalized validated and passed to server`() {
        val sampleBody = """{"oldest":"2026-12-16T12:00:00Z","data":[{"question":{"name":"ads.example.com","type":"A"},"reason":"FilteredBlackList","rule":"||ads.example.com^","client_uid":10504,"elapsedMs":"4","time":"2026-12-16T12:00:01Z"}]}"""
        val server = TestServer { 200 to sampleBody }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"verdict-token"}""", "")
                },
            )

            assertTrue(client.request("GET", "/api/v1/querylog?verdict=blocked").ok)
            assertTrue(client.request("GET", "/api/v1/querylog?verdict=whitelisted&limit=50&uid=10504").ok)
            assertTrue(client.fetchQueryLog(uid = 10504, limit = 50, verdict = " BLOCKED ").ok)
            assertTrue(client.fetchQueryLog(uid = null, limit = 200, verdict = "allowed").ok)
            assertTrue(client.fetchQueryLog(uid = null, limit = 200, verdict = "whitelisted").ok)
            assertTrue(client.fetchQueryLog(uid = null, limit = 200, verdict = "rewritten").ok)
            assertTrue(client.fetchQueryLog(uid = 10504, limit = 50, verdict = "all").ok)
            assertTrue(client.fetchQueryLog(uid = 10504, limit = 50, verdict = "  ").ok)

            val invalid = client.fetchQueryLog(uid = 10504, limit = 50, verdict = "bogus")
            assertFalse("invalid verdict must be rejected locally", invalid.ok)
            assertFalse(invalid.transportUnavailable)
            assertTrue(invalid.entries.isEmpty())

            assertEquals("blocked", normalizeQueryLogVerdict(" BLOCKED "))
            assertNull(normalizeQueryLogVerdict("all"))
            assertNull(normalizeQueryLogVerdict(""))
            assertNull(normalizeQueryLogVerdict("bogus"))

            assertEquals(
                listOf(
                    "/api/v1/querylog?verdict=blocked",
                    "/api/v1/querylog?verdict=whitelisted&limit=50&uid=10504",
                    "/api/v1/querylog?uid=10504&limit=50&verdict=blocked",
                    "/api/v1/querylog?limit=200&verdict=allowed",
                    "/api/v1/querylog?limit=200&verdict=whitelisted",
                    "/api/v1/querylog?limit=200&verdict=rewritten",
                    "/api/v1/querylog?uid=10504&limit=50",
                    "/api/v1/querylog?uid=10504&limit=50",
                ),
                server.requests.map { it.path },
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun `fetchQueryLog falls back once without verdict on 400 from older core`() {
        val sampleBody = """{"oldest":"2026-12-16T12:00:00Z","data":[{"question":{"name":"ads.example.com","type":"A"},"reason":"FilteredBlackList","rule":"||ads.example.com^","client_uid":10504,"elapsedMs":"4","time":"2026-12-16T12:00:01Z"}]}"""
        val server = TestServer { request ->
            if (request.path.contains("verdict=")) {
                400 to """{"error":"unsupported verdict parameter"}"""
            } else {
                200 to sampleBody
            }
        }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"fallback-token"}""", "")
                },
            )

            val result = client.fetchQueryLog(uid = 10504, limit = 50, verdict = "blocked")

            assertTrue("expected fallback without verdict to succeed", result.ok)
            assertFalse(result.transportUnavailable)
            assertEquals(1, result.entries.size)
            assertEquals("ads.example.com", result.entries[0].domain)
            assertEquals(
                listOf(
                    "/api/v1/querylog?uid=10504&limit=50&verdict=blocked",
                    "/api/v1/querylog?uid=10504&limit=50",
                ),
                server.requests.map { it.path },
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun `fetchQueryLog does not retry 400 when verdict was not sent`() {
        val server = TestServer { 400 to """{"error":"bad request"}""" }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"no-retry-token"}""", "")
                },
            )

            val result = client.fetchQueryLog(uid = 10504, limit = 50, verdict = null)

            assertFalse(result.ok)
            assertFalse(result.transportUnavailable)
            assertEquals(1, server.requests.size)
            assertEquals("/api/v1/querylog?uid=10504&limit=50", server.requests[0].path)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `allows check_host querylog_config filtering status and rejects malformed check_host queries`() {
        val server = TestServer { req ->
            when {
                req.path.startsWith("/api/v1/filtering/check_host?") ->
                    200 to """{"reason":"FilteredBlackList","rule":"||ads.example.com^"}"""
                req.path == "/api/v1/filtering/status" ->
                    200 to """{"enabled":true,"filters":[]}"""
                req.path == "/api/v1/querylog_config" ->
                    200 to """{"enabled":true}"""
                req.path == "/api/v1/querylog/clear" ->
                    200 to """{"ok":true}"""
                else -> 404 to """{"error":"not found"}"""
            }
        }
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    ShellResult(true, """{"port":${server.port},"token":"routes-token"}""", "")
                },
            )

            assertTrue(client.request("GET", "/api/v1/filtering/check_host?name=ads.example.com").ok)
            assertTrue(client.request("GET", "/api/v1/filtering/check_host?name=ads.example.com&qtype=AAAA").ok)
            assertTrue(client.request("GET", "/api/v1/filtering/status").ok)
            assertTrue(client.request("GET", "/api/v1/querylog_config").ok)
            assertTrue(client.request("POST", "/api/v1/querylog_config", """{"enabled":true}""").ok)
            assertTrue(client.request("POST", "/api/v1/querylog/clear", "{}").ok)

            // Malformed or injection check_host queries must be blocked client-side.
            val beforeReject = server.requests.size
            assertFalse(client.request("GET", "/api/v1/filtering/check_host").ok)
            assertFalse(client.request("GET", "/api/v1/filtering/check_host?name=").ok)
            assertFalse(client.request("GET", "/api/v1/filtering/check_host?name=ads.example.com&extra=1").ok)
            assertFalse(client.request("GET", "/api/v1/filtering/check_host?name=ads/evil").ok)
            assertFalse(client.request("GET", "/api/v1/filtering/check_host?name=ads.example.com&name=dup").ok)
            assertEquals(beforeReject, server.requests.size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `notifyNetworkReset skips without active session and debounces repeated switches`() {
        val server = TestServer { 200 to """{"ok":true}""" }
        var nowMs = 10_000L
        var handshakes = 0
        try {
            val client = AppControlClient(
                myUidProvider = { 10123 },
                handshakeRunner = { _, _ ->
                    handshakes++
                    ShellResult(true, """{"port":${server.port},"token":"reset-token"}""", "")
                },
                clockMs = { nowMs },
            )

            // No active session yet -> must be a silent no-op without calling su handshake.
            assertFalse("notifyNetworkReset must not run without active session", client.notifyNetworkReset())
            assertEquals(0, handshakes)
            assertEquals(0, server.requests.size)

            // Establish session via normal status request.
            assertTrue(client.request("GET", "/api/v1/status").ok)
            assertEquals(1, handshakes)

            // First switch fires POST /api/v1/network-reset.
            assertTrue(client.notifyNetworkReset(minIntervalMs = 2_000L))
            assertEquals("/api/v1/network-reset", server.requests.last().path)
            assertEquals("POST", server.requests.last().method)

            // Within cooldown window -> debounced.
            nowMs += 1_000L
            assertFalse(client.notifyNetworkReset(minIntervalMs = 2_000L))
            assertEquals(2, server.requests.size)

            // After cooldown window -> allowed again without another handshake.
            nowMs += 1_500L
            assertTrue(client.notifyNetworkReset(minIntervalMs = 2_000L))
            assertEquals(3, server.requests.size)
            assertEquals(1, handshakes)
        } finally {
            server.stop()
        }
    }
}
