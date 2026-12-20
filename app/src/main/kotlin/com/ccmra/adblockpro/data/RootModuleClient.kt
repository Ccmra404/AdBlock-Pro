package com.ccmra.adblockpro.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Every privileged read and write of the companion app.
 *
 * Core status, filtering and cache clear try the loopback Bearer client first
 * (no `su` once its in-memory session is warm) and fall back to `su` + the
 * Unix socket when the module has no app-session handshake. All work runs on
 * [Dispatchers.IO] with a hard timeout, so a missing root grant, a missing
 * module or a hung shell can only produce a structured failure - never a crash
 * and never a blocked caller.
 */
class RootModuleClient(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val appControl: AppControlClient = AppControlClient.shared,
) {

    suspend fun snapshot(): Snapshot = withContext(io) {
        val moduleResult = Shell.run(MODULE_STATUS_COMMAND, READ_TIMEOUT_MS)
        val module = moduleResult.stdout.takeIf { moduleResult.ok }?.let(ModuleStatusParser::parse)
        val coreRead = readCoreStatus()
        val core = coreRead.core
        val error = when {
            module == null && core == null -> moduleResult.error.ifBlank { coreRead.error }
            else -> ""
        }
        Snapshot(core = core, module = module, error = error.takeIf { it.isNotBlank() })
    }

    suspend fun setTakeover(enabled: Boolean): ActionResult = action(
        TOGGLE_TIMEOUT_MS,
        takeoverCommand(enabled),
        takeoverMessage(enabled),
    )

    suspend fun setFiltering(enabled: Boolean): ActionResult {
        val message = if (enabled) "广告过滤已开启" else "广告过滤已关闭"
        return controlOrSu(
            path = "/api/v1/filtering",
            success = message,
            body = """{"enabled":$enabled}""",
        ) {
            action(
                TOGGLE_TIMEOUT_MS,
                "$CURL $CURL_ARGS -X POST -H 'Content-Type: application/json' -d '{\"enabled\":$enabled}' $API/filtering",
                message,
            )
        }
    }

    suspend fun clearDnsCache(): ActionResult = controlOrSu(
        path = "/api/v1/cache/clear",
        success = "DNS 缓存已清理",
    ) {
        action(SHORT_TIMEOUT_MS, CACHE_CLEAR_COMMAND, "DNS 缓存已清理")
    }

    suspend fun disablePrivateDns(): ActionResult = action(
        SHORT_TIMEOUT_MS,
        "$BINDHOSTS_SCRIPT --disable-private-dns",
        "已请求关闭系统私人 DNS",
    )

    suspend fun restartCore(): ActionResult = action(
        RESTART_TIMEOUT_MS,
        "$BINDHOSTS_SCRIPT --restart",
        "DNS 核心已重启",
    )

    /**
     * Widget/card read: the takeover state file plus one `/status` call in a
     * single `su` invocation, so one event costs one root round trip.
     */
    suspend fun widgetStatus(): WidgetStatus = withContext(io) {
        val result = Shell.run(WIDGET_STATUS_COMMAND, WIDGET_TIMEOUT_MS)
        if (!result.ok) return@withContext WidgetStatus()
        val out = result.stdout
        fun section(marker: String, nextMarker: String? = null): String {
            val start = out.indexOf(marker)
            if (start < 0) return ""
            val from = start + marker.length
            val end = if (nextMarker != null) out.indexOf(nextMarker, from) else out.length
            if (end < 0 || end < from) return ""
            return out.substring(from, end).trim()
        }
        val takeover = section(WIDGET_TAKEOVER_MARKER, WIDGET_VPN_MARKER)
        val vpnState = section(WIDGET_VPN_MARKER, WIDGET_WIFI_MARKER)
        val wifiState = section(WIDGET_WIFI_MARKER, WIDGET_FUSE_MARKER)
        val fuseRaw = section(WIDGET_FUSE_MARKER, WIDGET_CORE_MARKER)
        val coreRaw = section(WIDGET_CORE_MARKER)
        val tripped = FUSE_TRIPPED_REGEX.containsMatchIn(
            fuseRaw.substringBefore("\"stderr_tail\""),
        )
        WidgetStatus(
            takeover = when (takeover) {
                "on" -> true
                "off" -> false
                else -> null
            },
            core = if (coreRaw.isBlank()) null else CoreStatusParser.parse(coreRaw),
            vpnCompatState = when (vpnState) {
                "vpn", "netproxy_tun", "netproxy_ebpf", "unknown", "resume_wait", "error" -> vpnState
                else -> ""
            },
            wifiPause = when (wifiState) {
                "wifi", "resume_wait", "error" -> wifiState
                else -> ""
            },
            watchdogTripped = tripped,
        )
    }

    /** Tile probe: one state file, so the QS panel never waits on `--status`. */
    suspend fun probeTakeover(): Boolean? = withContext(io) {
        val result = Shell.run("test -x $BINDHOSTS_SCRIPT && cat $TAKEOVER_STATE", TILE_TIMEOUT_MS)
        if (!result.ok) return@withContext null
        when (result.stdout.trim()) {
            "on" -> true
            "off" -> false
            else -> null
        }
    }

    /** Launcher shortcut: read the state, then flip it, within [SHORTCUT_TIMEOUT_MS] per step. */
    suspend fun setTakeoverShortcut(): ActionResult {
        val enabled = probeTakeover() ?: return ActionResult(false, UNAVAILABLE)
        return action(SHORTCUT_TIMEOUT_MS, takeoverCommand(!enabled), takeoverMessage(!enabled))
    }

    suspend fun clearDnsCacheShortcut(): ActionResult = controlOrSu(
        path = "/api/v1/cache/clear",
        success = "DNS 缓存已清理",
    ) {
        action(SHORTCUT_TIMEOUT_MS, CACHE_CLEAR_COMMAND, "DNS 缓存已清理")
    }

    private fun takeoverCommand(enabled: Boolean): String =
        "$BINDHOSTS_SCRIPT --takeover ${if (enabled) "on" else "off"}"

    private fun takeoverMessage(enabled: Boolean): String =
        if (enabled) "DNS 接管已开启" else "DNS 接管已关闭"

    private fun readCoreStatus(): CoreRead {
        val response = appControl.request("GET", "/api/v1/status")
        if (response.ok) return CoreRead(CoreStatusParser.parse(response.body), "")
        if (!response.transportUnavailable) {
            return CoreRead(null, response.error.ifBlank { UNAVAILABLE })
        }
        val result = Shell.run(CORE_STATUS_COMMAND, READ_TIMEOUT_MS)
        val core = result.stdout.takeIf { result.ok }?.let(CoreStatusParser::parse)
        return CoreRead(core, if (result.ok) "" else result.error)
    }

    private suspend fun controlOrSu(
        path: String,
        success: String,
        body: String? = null,
        fallback: suspend () -> ActionResult,
    ): ActionResult {
        val response = withContext(io) { appControl.request("POST", path, body) }
        if (response.ok) return ActionResult(true, success)
        if (!response.transportUnavailable) {
            return ActionResult(false, response.error.ifBlank { UNAVAILABLE })
        }
        return fallback()
    }

    private suspend fun action(timeoutMs: Long, command: String, success: String): ActionResult =
        withContext(io) {
            val result = Shell.run(command, timeoutMs)
            if (result.ok) ActionResult(true, success) else ActionResult(false, result.error)
        }
}

private data class CoreRead(val core: CoreStatus?, val error: String)

/** Result of one `su -c` call: exit status plus trimmed-away-none output. */
data class ShellResult(val ok: Boolean, val stdout: String, val error: String)

internal object Shell {

    private const val DEFAULT_MAX_OUTPUT = 262_144
    private const val MAX_STDERR = 16_384

    private val NO_ROOT = ShellResult(false, "", "未获得 Root 授权，或 su 不可用")

    fun run(
        command: String,
        timeoutMs: Long,
        maxOutput: Int = DEFAULT_MAX_OUTPUT,
        stdin: String? = null,
    ): ShellResult {
        val process = try {
            ProcessBuilder("su", "-c", command).start()
        } catch (_: IOException) {
            return NO_ROOT
        } catch (_: SecurityException) {
            return NO_ROOT
        }

        if (stdin != null) {
            val writer = Thread {
                try {
                    process.outputStream.use { out ->
                        out.write(stdin.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                } catch (_: IOException) {
                    // Process exited early; exit status decides.
                }
            }
            writer.isDaemon = true
            writer.start()
        } else {
            try {
                process.outputStream.close()
            } catch (_: IOException) {
                // Ignore.
            }
        }

        // Drain stdout and stderr on separate threads so stderr never corrupts
        // stdout JSON and neither pipe can deadlock waitFor.
        val stdoutBuf = StringBuilder()
        val stderrBuf = StringBuilder()
        val outReader = Thread {
            drainStream(process.inputStream, stdoutBuf, maxOutput.coerceAtLeast(4_096))
        }.apply {
            isDaemon = true
            start()
        }
        val errReader = Thread {
            drainStream(process.errorStream, stderrBuf, MAX_STDERR)
        }.apply {
            isDaemon = true
            start()
        }

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (!finished) {
            process.destroyForcibly()
            return ShellResult(false, "", "Root 命令超时（${timeoutMs} ms）")
        }
        outReader.join(300)
        errReader.join(300)
        val code = try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }
        val stdoutText = stdoutBuf.toString()
        if (code == 0) return ShellResult(true, stdoutText, "")
        val stderrLine = stderrBuf.toString().lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        val stdoutLine = stdoutText.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        val detail = stderrLine?.takeIf { it.isNotEmpty() } ?: stdoutLine?.takeIf { it.isNotEmpty() }
        return ShellResult(false, stdoutText, detail ?: "Root 命令失败（退出码 $code）")
    }

    private fun drainStream(stream: java.io.InputStream, target: StringBuilder, limit: Int) {
        try {
            stream.bufferedReader(Charsets.UTF_8).use { input ->
                val buffer = CharArray(4096)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val remaining = limit - target.length
                    if (remaining > 0) {
                        target.appendRange(buffer, 0, minOf(read, remaining))
                    }
                }
            }
        } catch (_: IOException) {
            // Process killed or pipe closed; exit status decides.
        }
    }
}

private const val BINDHOSTS_SCRIPT = "/data/adb/modules/bindhosts_personal/bindhosts.sh"
private const val CURL = "/data/adb/adblockpro/bin/curl"
private const val CURL_ARGS =
    "--unix-socket /data/adb/adblockpro/run/abp-dns.sock --max-time 2 -fsS"
private const val API = "http://localhost/api/v1"
private const val TAKEOVER_STATE = "/data/adb/bindhosts_personal/dns-takeover"
private const val VPN_COMPAT_STATE = "/data/adb/bindhosts_personal/vpn-compat-state"
private const val WIFI_PAUSE_STATE = "/data/adb/adblockpro/run/wifi-pause"
private const val WATCHDOG_FUSE_STATE = "/data/adb/adblockpro/run/watchdog-fuse.json"
private const val CACHE_CLEAR_COMMAND = "$CURL $CURL_ARGS -X POST $API/cache/clear"
private const val UNAVAILABLE = "模块不可用"

// `--status` plus the ipv6 settings the status output does not carry.
private const val MODULE_STATUS_COMMAND =
    "sh $BINDHOSTS_SCRIPT --status 2>/dev/null || exit 1; " +
        "grep -E '^(enable_ipv6_dns|block_ipv6_dns)=' /data/adb/adblockpro/settings.conf 2>/dev/null || true"

private const val CORE_STATUS_COMMAND = "$CURL $CURL_ARGS $API/status"

// One root round trip for the widget/card: markers fence each lightweight file
// and the JSON body, so stopped/fused cores still report accurate state.
private const val WIDGET_TAKEOVER_MARKER = "@abp-takeover"
private const val WIDGET_VPN_MARKER = "@abp-vpn"
private const val WIDGET_WIFI_MARKER = "@abp-wifi"
private const val WIDGET_FUSE_MARKER = "@abp-fuse"
private const val WIDGET_CORE_MARKER = "@abp-core"
private const val WIDGET_STATUS_COMMAND =
    "echo $WIDGET_TAKEOVER_MARKER; cat $TAKEOVER_STATE 2>/dev/null; " +
        "echo $WIDGET_VPN_MARKER; cat $VPN_COMPAT_STATE 2>/dev/null; " +
        "echo $WIDGET_WIFI_MARKER; cat $WIFI_PAUSE_STATE 2>/dev/null; " +
        "echo $WIDGET_FUSE_MARKER; cat $WATCHDOG_FUSE_STATE 2>/dev/null; " +
        "echo $WIDGET_CORE_MARKER; $CURL $CURL_ARGS $API/status 2>/dev/null || true"
private val FUSE_TRIPPED_REGEX = Regex(""""tripped"\s*:\s*true""")

private const val READ_TIMEOUT_MS = 3_000L
private const val WIDGET_TIMEOUT_MS = 2_000L
private const val TILE_TIMEOUT_MS = 1_500L
private const val SHORT_TIMEOUT_MS = 3_000L
private const val TOGGLE_TIMEOUT_MS = 5_000L
// Launcher shortcuts run headless: 2 s per command, the socket client's own cap.
private const val SHORTCUT_TIMEOUT_MS = 2_000L

// stop + start re-installs the DNS firewall, which cannot finish in 3 s.
private const val RESTART_TIMEOUT_MS = 15_000L
