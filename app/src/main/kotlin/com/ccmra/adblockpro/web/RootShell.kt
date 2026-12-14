package com.ccmra.adblockpro.web

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Result of one `su -c` call. [timedOut] and [suUnavailable] default to false so
 * callers that only need the exit code and streams stay unchanged; the startup
 * preflight reads them to tell a slow prompt from a refused one.
 */
internal data class ShellOutput(
    val code: Int,
    val stdout: ByteArray,
    val stderr: String,
    val timedOut: Boolean = false,
    val suUnavailable: Boolean = false,
    val cancelled: Boolean = false,
)

/**
 * One `su -c` call with separate stdout/stderr capture and a hard timeout, so a
 * missing root grant or a hung shell never blocks a WebView thread.
 *
 * A call interrupted by a cancelled coroutine (see `runInterruptible`) kills the
 * child immediately and reports [ShellOutput.cancelled], never a timeout.
 */
internal object RootShell {

    private const val MAX_BYTES = 1 shl 20
    private const val TRIM_LIMIT = 64 shl 10

    fun run(command: String, timeoutMs: Long): ShellOutput =
        execute(listOf("su", "-c", command), timeoutMs) {}
            ?: ShellOutput(-1, ByteArray(0), "未获得 Root 授权，或 su 不可用", suUnavailable = true)

    /**
     * The same capture and timeout for an arbitrary argv. Kept separate from
     * [run] so a JVM test can interrupt a real child process and check that the
     * kill path works without Android's `su`.
     */
    fun runProcess(
        command: List<String>,
        timeoutMs: Long,
        onStarted: (Process) -> Unit = {},
    ): ShellOutput = execute(command, timeoutMs, onStarted)
        ?: ShellOutput(-1, ByteArray(0), "无法启动命令：${command.firstOrNull().orEmpty()}")

    /**
     * Returns null when the process cannot be started, so [run] can tell "no
     * `su`" apart from "`su` refused". An interrupt is answered with
     * `destroyForcibly()` and a restored interrupt flag, so the caller's
     * `runInterruptible` still turns it into a `CancellationException`.
     */
    private fun execute(
        command: List<String>,
        timeoutMs: Long,
        onStarted: (Process) -> Unit,
    ): ShellOutput? {
        val process = try {
            ProcessBuilder(command).start()
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        onStarted(process)
        val stdout = Drain(process.inputStream, MAX_BYTES).apply { start() }
        val stderr = Drain(process.errorStream, TRIM_LIMIT).apply { start() }

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            // Cancelled coroutine: stop the child now instead of waiting out the
            // timeout, and keep the flag for `runInterruptible` to consume.
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            return ShellOutput(-1, ByteArray(0), "Root 命令已取消", cancelled = true)
        }
        if (!finished) {
            process.destroyForcibly()
            return ShellOutput(-1, ByteArray(0), "Root 命令超时（${timeoutMs} ms）", timedOut = true)
        }
        stdout.join(200)
        stderr.join(200)
        val code = try {
            process.exitValue()
        } catch (_: IllegalThreadStateException) {
            -1
        }
        return ShellOutput(code, stdout.bytes(), String(stderr.bytes(), Charsets.UTF_8).trim())
    }

    /** Opens [url] with the system handler, the same `am start` the WebUI uses. */
    fun openExternal(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        run("am start --user 0 -a android.intent.action.VIEW -d ${quote(url)}", 5_000)
    }

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private class Drain(private val stream: InputStream, private val limit: Int) : Thread() {
        private val buffer = ByteArrayOutputStream()

        init {
            isDaemon = true
        }

        override fun run() {
            try {
                val chunk = ByteArray(4096)
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    synchronized(buffer) {
                        if (buffer.size() < limit) buffer.write(chunk, 0, minOf(read, limit - buffer.size()))
                    }
                }
            } catch (_: IOException) {
                // Process killed or pipe closed; the exit status decides.
            }
        }

        fun bytes(): ByteArray = synchronized(buffer) { buffer.toByteArray() }
    }
}
