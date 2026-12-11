package com.ccmra.adblockpro.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Every privileged read and write of the companion app.
 *
 * All work runs on [Dispatchers.IO] behind `su -c` with a hard timeout, so a
 * missing root grant, a missing module or a hung shell can only produce a
 * structured failure - never a crash and never a blocked caller.
 */
class RootModuleClient(private val io: CoroutineDispatcher = Dispatchers.IO) {

    suspend fun snapshot(): Snapshot = withContext(io) {
        val moduleResult = Shell.run(MODULE_STATUS_COMMAND, READ_TIMEOUT_MS)
        val coreResult = Shell.run(CORE_STATUS_COMMAND, READ_TIMEOUT_MS)
        val module = moduleResult.stdout.takeIf { moduleResult.ok }?.let(ModuleStatusParser::parse)
        val core = coreResult.stdout.takeIf { coreResult.ok }?.let(CoreStatusParser::parse)
        val error = when {
            module == null && core == null -> moduleResult.error.ifBlank { coreResult.error }
            else -> ""
        }
        Snapshot(core = core, module = module, error = error.takeIf { it.isNotBlank() })
    }

    suspend fun setTakeover(enabled: Boolean): ActionResult = action(
        TOGGLE_TIMEOUT_MS,
        takeoverCommand(enabled),
        takeoverMessage(enabled),
    )

    suspend fun setFiltering(enabled: Boolean): ActionResult = action(
        TOGGLE_TIMEOUT_MS,
        "$CURL $CURL_ARGS -X POST -H 'Content-Type: application/json' -d '{\"enabled\":$enabled}' $API/filtering",
        if (enabled) "广告过滤已开启" else "广告过滤已关闭",
    )

    suspend fun clearDnsCache(): ActionResult = action(
        SHORT_TIMEOUT_MS,
        CACHE_CLEAR_COMMAND,
        "DNS 缓存已清理",
    )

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
        val takeoverIndex = result.stdout.indexOf(WIDGET_TAKEOVER_MARKER)
        val coreIndex = result.stdout.indexOf(WIDGET_CORE_MARKER)
        if (takeoverIndex < 0 || coreIndex <= takeoverIndex) return@withContext WidgetStatus()
        val takeover = result.stdout
            .substring(takeoverIndex + WIDGET_TAKEOVER_MARKER.length, coreIndex)
            .trim()
        WidgetStatus(
            takeover = when (takeover) {
                "on" -> true
                "off" -> false
                else -> null
            },
            core = CoreStatusParser.parse(result.stdout.substring(coreIndex + WIDGET_CORE_MARKER.length)),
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

    suspend fun clearDnsCacheShortcut(): ActionResult =
        action(SHORTCUT_TIMEOUT_MS, CACHE_CLEAR_COMMAND, "DNS 缓存已清理")

    private fun takeoverCommand(enabled: Boolean): String =
        "$BINDHOSTS_SCRIPT --takeover ${if (enabled) "on" else "off"}"

    private fun takeoverMessage(enabled: Boolean): String =
        if (enabled) "DNS 接管已开启" else "DNS 接管已关闭"

    private suspend fun action(timeoutMs: Long, command: String, success: String): ActionResult =
        withContext(io) {
            val result = Shell.run(command, timeoutMs)
            if (result.ok) ActionResult(true, success) else ActionResult(false, result.error)
        }
}

/** Result of one `su -c` call: exit status plus trimmed-away-none output. */
internal data class ShellResult(val ok: Boolean, val stdout: String, val error: String)

internal object Shell {

    private const val MAX_OUTPUT = 24_000

    private val NO_ROOT = ShellResult(false, "", "未获得 Root 授权，或 su 不可用")

    fun run(command: String, timeoutMs: Long): ShellResult {
        val process = try {
            ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        } catch (_: IOException) {
            return NO_ROOT
        } catch (_: SecurityException) {
            return NO_ROOT
        }

        // Drain the pipe on its own thread: a status dump can outgrow the pipe
        // buffer and would otherwise deadlock the wait below.
        val output = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (output.length < MAX_OUTPUT) output.appendRange(buffer, 0, read)
                    }
                }
            } catch (_: IOException) {
                // Process killed or pipe closed; the exit status decides.
            }
        }
        reader.isDaemon = true
        reader.start()

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (!finished) {
            process.destroyForcibly()
            return ShellResult(false, "", "Root 命令超时（${timeoutMs} ms）")
        }
        reader.join(200)
        val code = try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }
        val text = output.toString()
        if (code == 0) return ShellResult(true, text, "")
        val detail = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        return ShellResult(false, text, detail?.takeIf { it.isNotEmpty() } ?: "Root 命令失败（退出码 $code）")
    }
}

private const val BINDHOSTS_SCRIPT = "/data/adb/modules/bindhosts_personal/bindhosts.sh"
private const val CURL = "/data/adb/adblockpro/bin/curl"
private const val CURL_ARGS =
    "--unix-socket /data/adb/adblockpro/run/abp-dns.sock --max-time 2 -fsS"
private const val API = "http://localhost/api/v1"
private const val TAKEOVER_STATE = "/data/adb/bindhosts_personal/dns-takeover"
private const val CACHE_CLEAR_COMMAND = "$CURL $CURL_ARGS -X POST $API/cache/clear"
private const val UNAVAILABLE = "模块不可用"

// `--status` plus the ipv6 settings the status output does not carry.
private const val MODULE_STATUS_COMMAND =
    "sh $BINDHOSTS_SCRIPT --status 2>/dev/null; " +
        "grep -E '^(enable_ipv6_dns|block_ipv6_dns)=' /data/adb/adblockpro/settings.conf 2>/dev/null"

private const val CORE_STATUS_COMMAND = "$CURL $CURL_ARGS $API/status"

// One root round trip for the widget/card: two markers fence the state file and
// the JSON body, so both parse without a second `su`.
private const val WIDGET_TAKEOVER_MARKER = "@abp-takeover"
private const val WIDGET_CORE_MARKER = "@abp-core"
private const val WIDGET_STATUS_COMMAND =
    "echo $WIDGET_TAKEOVER_MARKER; cat $TAKEOVER_STATE 2>/dev/null; " +
        "echo $WIDGET_CORE_MARKER; $CURL $CURL_ARGS $API/status"

private const val READ_TIMEOUT_MS = 3_000L
private const val WIDGET_TIMEOUT_MS = 2_000L
private const val TILE_TIMEOUT_MS = 1_500L
private const val SHORT_TIMEOUT_MS = 3_000L
private const val TOGGLE_TIMEOUT_MS = 5_000L
// Launcher shortcuts run headless: 2 s per command, the socket client's own cap.
private const val SHORTCUT_TIMEOUT_MS = 2_000L

// stop + start re-installs the DNS firewall, which cannot finish in 3 s.
private const val RESTART_TIMEOUT_MS = 15_000L
