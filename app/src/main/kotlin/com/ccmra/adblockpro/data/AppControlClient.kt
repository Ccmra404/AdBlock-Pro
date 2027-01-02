package com.ccmra.adblockpro.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale

/** In-memory loopback session. It is never persisted, logged or written to disk. */
data class AppSession(val port: Int, val token: String)

/** Structured outcome of one app control request. */
data class AppControlResponse(
    val ok: Boolean,
    val statusCode: Int,
    val body: String,
    val error: String,
    val transportUnavailable: Boolean = false,
)

/** Structured outcome of `GET /api/v1/querylog`. */
data class QueryLogResult(
    val ok: Boolean,
    val entries: List<QueryLogEntry> = emptyList(),
    val oldest: String = "",
    val error: String = "",
    val transportUnavailable: Boolean = false,
)

/**
 * Loopback Bearer client for the module's `abp-dns` app control listener.
 *
 * The session is obtained through the root handshake script, kept in memory
 * only, and reused across requests. A `401`, `403` or transport failure clears
 * the cached session and retries once after a fresh handshake. If the handshake
 * itself fails (an older module without `app-session.sh`, or a missing
 * `app-signers.conf`), [AppControlResponse.transportUnavailable] is true so
 * callers can fall back to their `su` path.
 */
class AppControlClient(
    private val myUidProvider: () -> Int = { android.os.Process.myUid() },
    private val handshakeRunner: (command: String, timeoutMs: Long) -> ShellResult = { command, timeoutMs ->
        Shell.run(command, timeoutMs)
    },
    private val host: String = DEFAULT_APP_HOST,
    private val connectTimeoutMs: Int = DEFAULT_APP_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_APP_TIMEOUT_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    private val sessionLock = Any()
    private var session: AppSession? = null
    private val networkResetLock = Any()
    private var lastNetworkResetAtMs: Long = Long.MIN_VALUE

    fun request(
        method: String?,
        path: String?,
        body: String? = null,
        readTimeoutOverrideMs: Int? = null,
    ): AppControlResponse {
        if (method == null || path == null || !allowed(method, path)) {
            return AppControlResponse(
                ok = false,
                statusCode = 0,
                body = "",
                error = "控制接口请求不在白名单内",
            )
        }

        var retried = false
        while (true) {
            val cached = currentSession()
            val active: AppSession
            if (cached != null) {
                active = cached
            } else {
                val outcome = handshake()
                val issued = outcome.session
                if (issued == null) {
                    return AppControlResponse(
                        ok = false,
                        statusCode = 0,
                        body = "",
                        error = outcome.error.ifBlank { "控制接口握手失败" },
                        transportUnavailable = true,
                    )
                }
                storeSession(issued)
                active = issued
            }

            val response = performHttp(active, method, path, body, readTimeoutOverrideMs)
            val retryable = response.statusCode == 401 ||
                response.statusCode == 403 ||
                response.statusCode == 0
            if (!response.ok && retryable) {
                clearSession(active)
                if (!retried) {
                    retried = true
                    continue
                }
                return response.copy(transportUnavailable = true)
            }
            return response
        }
    }

    fun fetchQueryLog(
        uid: Int? = null,
        limit: Int = 200,
        verdict: String? = null,
        search: String? = null,
    ): QueryLogResult {
        val normalizedVerdict = verdict
            ?.trim()
            ?.lowercase(Locale.US)
            ?.takeUnless { it.isEmpty() || it == "all" }
        val normalizedSearch = normalizeQueryLogSearch(search)
        val baseQuery = buildString {
            if (uid != null) {
                append("uid=").append(uid).append('&')
            }
            append("limit=").append(limit)
            if (normalizedSearch != null) {
                append("&search=").append(normalizedSearch)
            }
        }
        val query = if (normalizedVerdict != null) {
            "$baseQuery&verdict=$normalizedVerdict"
        } else {
            baseQuery
        }
        var response = request("GET", "/api/v1/querylog?$query")
        if (!response.ok && response.statusCode == 400 && normalizedVerdict != null) {
            // Backward compatibility: older abp-dns cores may return 400 on ?verdict=.
            response = request("GET", "/api/v1/querylog?$baseQuery")
        }
        if (!response.ok) {
            return QueryLogResult(
                ok = false,
                error = response.error.ifBlank { "读取查询日志失败" },
                transportUnavailable = response.transportUnavailable,
            )
        }
        val payload = QueryLogParser.parsePayload(response.body)
            ?: return QueryLogResult(
                ok = false,
                error = "查询日志返回无效数据",
            )
        return QueryLogResult(
            ok = true,
            entries = payload.entries,
            oldest = payload.oldest,
        )
    }

    /**
     * Best-effort, debounced `POST /api/v1/network-reset` when the device
     * switches active network (e.g. Wi-Fi <-> Cellular).
     *
     * Never runs the root handshake: if no loopback session is currently active,
     * this is a silent no-op so network callbacks never trigger `su`.
     */
    fun notifyNetworkReset(minIntervalMs: Long = DEFAULT_NETWORK_RESET_COOLDOWN_MS): Boolean {
        val active = currentSession() ?: return false
        val cooldown = minIntervalMs.coerceAtLeast(0L)
        val now = clockMs()
        val allowedNow = synchronized(networkResetLock) {
            val prev = lastNetworkResetAtMs
            if (prev != Long.MIN_VALUE && now - prev in 0L until cooldown) {
                false
            } else {
                lastNetworkResetAtMs = now
                true
            }
        }
        if (!allowedNow) return false
        val response = performHttp(active, "POST", "/api/v1/network-reset", "{}")
        if (!response.ok && (response.statusCode == 401 || response.statusCode == 403 || response.statusCode == 0)) {
            clearSession(active)
        }
        return response.ok
    }

    private fun allowed(method: String, path: String): Boolean {
        if (path.contains('#') || path.contains("..")) return false
        if (method == "GET" && (isAllowedQueryLogPath(path) || isAllowedCheckHostPath(path))) return true
        if (path.contains('?')) return false
        return when (method) {
            "GET" -> path in GET_ROUTES
            "POST" -> path in POST_ROUTES
            else -> false
        }
    }

    private fun currentSession(): AppSession? = synchronized(sessionLock) { session }

    private fun storeSession(value: AppSession) {
        synchronized(sessionLock) { session = value }
    }

    private fun clearSession(expected: AppSession) {
        synchronized(sessionLock) {
            if (session == expected) session = null
        }
    }

    private fun handshake(): HandshakeOutcome {
        val uid = try {
            myUidProvider()
        } catch (_: Exception) {
            return HandshakeOutcome(null, "无法读取应用 UID")
        }
        if (uid < 0) return HandshakeOutcome(null, "应用 UID 无效")

        val result = try {
            handshakeRunner("sh $HANDSHAKE_SCRIPT $uid", HANDSHAKE_TIMEOUT_MS)
        } catch (_: Exception) {
            return HandshakeOutcome(null, "控制接口握手失败")
        }
        if (!result.ok) {
            return HandshakeOutcome(null, result.error.ifBlank { "控制接口握手失败" })
        }
        val parsed = parseSession(result.stdout)
            ?: return HandshakeOutcome(null, "控制接口握手返回无效数据")
        return HandshakeOutcome(parsed)
    }

    private fun performHttp(
        active: AppSession,
        method: String,
        path: String,
        body: String?,
        readTimeoutOverrideMs: Int? = null,
    ): AppControlResponse {
        var connection: HttpURLConnection? = null
        return try {
            val opened = URL("http://$host:${active.port}$path")
                .openConnection(Proxy.NO_PROXY) as HttpURLConnection
            connection = opened
            opened.requestMethod = method
            opened.connectTimeout = connectTimeoutMs
            opened.readTimeout = readTimeoutOverrideMs ?: readTimeoutMs
            opened.instanceFollowRedirects = false
            opened.useCaches = false
            opened.setRequestProperty("Accept", "application/json")
            opened.setRequestProperty("Authorization", "Bearer ${active.token}")

            if (!body.isNullOrEmpty()) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                opened.doOutput = true
                opened.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                opened.outputStream.use { output -> output.write(bytes) }
            }

            val status = opened.responseCode
            val stream = if (status in 200..299) opened.inputStream else opened.errorStream
            val text = readLimited(stream)
            val ok = status in 200..299
            AppControlResponse(
                ok = ok,
                statusCode = status,
                body = text,
                error = if (ok) "" else "控制接口 HTTP $status",
            )
        } catch (_: IOException) {
            AppControlResponse(
                ok = false,
                statusCode = 0,
                body = "",
                error = "无法连接控制接口",
            )
        } catch (_: SecurityException) {
            AppControlResponse(
                ok = false,
                statusCode = 0,
                body = "",
                error = "无法连接控制接口",
            )
        } catch (_: IllegalArgumentException) {
            AppControlResponse(
                ok = false,
                statusCode = 0,
                body = "",
                error = "控制接口请求无效",
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(input: InputStream?): String {
        if (input == null) return ""
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        input.use { stream ->
            while (output.size() < MAX_RESPONSE_BYTES) {
                val remaining = MAX_RESPONSE_BYTES - output.size()
                val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                if (read <= 0) break
                output.write(buffer, 0, read)
            }
        }
        return String(output.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        /** Thread-safe default instance shared by [RootModuleClient] and the WebView bridge. */
        val shared: AppControlClient by lazy { AppControlClient() }
    }
}

private data class HandshakeOutcome(val session: AppSession?, val error: String = "")

private fun parseSession(raw: String): AppSession? = SessionJsonParser(raw).parse()

private class SessionJsonParser(private val source: String) {
    private var index = 0

    fun parse(): AppSession? {
        skipWhitespace()
        if (!consume('{')) return null
        skipWhitespace()

        var port: Int? = null
        var token: String? = null
        if (peek() == '}') {
            index++
        } else {
            while (true) {
                skipWhitespace()
                val key = readString() ?: return null
                skipWhitespace()
                if (!consume(':')) return null
                skipWhitespace()
                when (key) {
                    "port" -> {
                        val value = readInteger() ?: return null
                        if (value !in 1..65535) return null
                        port = value
                    }
                    "token" -> {
                        val value = readString() ?: return null
                        if (value.isEmpty() || value.length > MAX_TOKEN_LENGTH) return null
                        token = value
                    }
                    else -> if (!skipValue()) return null
                }
                skipWhitespace()
                if (consume(',')) continue
                if (consume('}')) break
                return null
            }
        }
        skipWhitespace()
        if (index != source.length) return null
        val parsedPort = port ?: return null
        val parsedToken = token ?: return null
        return AppSession(parsedPort, parsedToken)
    }

    private fun skipWhitespace() {
        while (index < source.length && source[index].isWhitespace()) index++
    }

    private fun peek(): Char? = if (index < source.length) source[index] else null

    private fun isDigit(): Boolean {
        val c = peek() ?: return false
        return c in '0'..'9'
    }

    private fun consume(ch: Char): Boolean {
        if (index < source.length && source[index] == ch) {
            index++
            return true
        }
        return false
    }

    private fun readString(): String? {
        if (!consume('"')) return null
        val out = StringBuilder()
        while (index < source.length) {
            val c = source[index++]
            when (c) {
                '"' -> return out.toString()
                '\\' -> {
                    if (index >= source.length) return null
                    when (val escaped = source[index++]) {
                        '"', '\\', '/' -> out.append(escaped)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > source.length) return null
                            val code = source.substring(index, index + 4).toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> return null
                    }
                }
                else -> {
                    if (c < ' ') return null
                    out.append(c)
                }
            }
        }
        return null
    }

    private fun readInteger(): Int? {
        val start = index
        if (index < source.length && source[index] == '-') index++
        val digitsStart = index
        while (isDigit()) index++
        if (index == digitsStart) return null
        return source.substring(start, index).toIntOrNull()
    }

    private fun skipValue(): Boolean {
        val c = peek() ?: return false
        return when {
            c == '"' -> readString() != null
            c == '-' || c in '0'..'9' -> skipNumber()
            c == 't' -> consumeLiteral("true")
            c == 'f' -> consumeLiteral("false")
            c == 'n' -> consumeLiteral("null")
            else -> false
        }
    }

    private fun consumeLiteral(literal: String): Boolean {
        if (!source.startsWith(literal, index)) return false
        index += literal.length
        return true
    }

    private fun skipNumber(): Boolean {
        if (peek() == '-') index++
        var digits = 0
        while (isDigit()) {
            index++
            digits++
        }
        if (digits == 0) return false
        if (peek() == '.') {
            index++
            var fraction = 0
            while (isDigit()) {
                index++
                fraction++
            }
            if (fraction == 0) return false
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            var exponent = 0
            while (isDigit()) {
                index++
                exponent++
            }
            if (exponent == 0) return false
        }
        return true
    }
}

private const val DEFAULT_APP_HOST = "127.0.0.1"
private const val DEFAULT_APP_TIMEOUT_MS = 2_000
private const val DEFAULT_NETWORK_RESET_COOLDOWN_MS = 2_000L
private const val HANDSHAKE_TIMEOUT_MS = 3_000L
private const val HANDSHAKE_SCRIPT = "/data/adb/adblockpro/scripts/app-session.sh"
private const val MAX_TOKEN_LENGTH = 256
private const val MAX_RESPONSE_BYTES = 256 * 1024

internal val ALLOWED_QUERYLOG_VERDICTS = setOf(
    "blocked",
    "allowed",
    "whitelisted",
    "rewritten",
)

internal fun normalizeQueryLogVerdict(verdict: String?): String? {
    val trimmed = verdict?.trim()?.lowercase(Locale.US)
    if (trimmed.isNullOrEmpty() || trimmed == "all") return null
    return trimmed.takeIf { it in ALLOWED_QUERYLOG_VERDICTS }
}

internal fun normalizeQueryLogSearch(search: String?): String? {
    val trimmed = search?.trim()?.lowercase(Locale.US)
    if (trimmed.isNullOrEmpty()) return null
    return trimmed.takeIf { QUERYLOG_SEARCH_PATTERN.matches(it) }
}

private val QUERYLOG_UID_PATTERN = Regex("^[1-9][0-9]{0,8}$")
private val QUERYLOG_LIMIT_PATTERN = Regex("^[1-9][0-9]{0,3}$")
private val QUERYLOG_SEARCH_PATTERN = Regex("^[a-zA-Z0-9._-]{1,128}$")

private fun isAllowedQueryLogPath(path: String): Boolean {
    if (path == "/api/v1/querylog") return true
    if (!path.startsWith("/api/v1/querylog?")) return false
    val query = path.substring("/api/v1/querylog?".length)
    if (query.isEmpty()) return false
    val seen = HashSet<String>(5)
    for (part in query.split('&')) {
        val eq = part.indexOf('=')
        if (eq <= 0) return false
        val key = part.substring(0, eq)
        val value = part.substring(eq + 1)
        if (!seen.add(key)) return false
        val valid = when (key) {
            "uid" -> QUERYLOG_UID_PATTERN.matches(value)
            "limit" -> QUERYLOG_LIMIT_PATTERN.matches(value)
            "verdict" -> value in ALLOWED_QUERYLOG_VERDICTS
            "search" -> QUERYLOG_SEARCH_PATTERN.matches(value)
            else -> false
        }
        if (!valid) return false
    }
    return true
}

private val CHECK_HOST_DOMAIN_PATTERN = Regex("^[a-zA-Z0-9._-]{1,253}$")
private val CHECK_HOST_QTYPE_PATTERN = Regex("^[A-Za-z0-9]{1,12}$")

private fun isAllowedCheckHostPath(path: String): Boolean {
    if (!path.startsWith("/api/v1/filtering/check_host?")) return false
    val query = path.substring("/api/v1/filtering/check_host?".length)
    if (query.isEmpty()) return false
    val seen = HashSet<String>(2)
    var hasName = false
    for (part in query.split('&')) {
        val eq = part.indexOf('=')
        if (eq <= 0) return false
        val key = part.substring(0, eq)
        val value = part.substring(eq + 1)
        if (!seen.add(key)) return false
        val valid = when (key) {
            "name" -> {
                hasName = true
                CHECK_HOST_DOMAIN_PATTERN.matches(value)
            }
            "qtype" -> CHECK_HOST_QTYPE_PATTERN.matches(value)
            "uid" -> QUERYLOG_UID_PATTERN.matches(value)
            else -> false
        }
        if (!valid) return false
    }
    return hasName
}

private val GET_ROUTES = setOf(
    "/api/v1/health",
    "/api/v1/status",
    "/api/v1/stats",
    "/api/v1/dns_info",
    "/api/v1/querylog_config",
    "/api/v1/filtering/status",
    "/api/v1/filtering/app_rules",
    "/api/v1/sni-observe",
)

private val POST_ROUTES = setOf(
    "/api/v1/filtering",
    "/api/v1/filtering/set_app_rules",
    "/api/v1/test_upstream_dns",
    "/api/v1/self-check",
    "/api/v1/querylog_config",
    "/api/v1/querylog/clear",
    "/api/v1/cache/clear",
    "/api/v1/reload",
    "/api/v1/stats-reset",
    "/api/v1/network-reset",
    "/api/v1/sni-observe",
)
