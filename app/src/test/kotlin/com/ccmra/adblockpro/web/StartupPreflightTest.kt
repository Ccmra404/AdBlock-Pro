package com.ccmra.adblockpro.web

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPreflightTest {

    private data class Call(val command: String, val timeoutMs: Long)

    private val calls = mutableListOf<Call>()
    private val assetReads = mutableListOf<String>()

    private fun shell(
        code: Int = 0,
        stdout: String = "",
        timedOut: Boolean = false,
        suUnavailable: Boolean = false,
        cancelled: Boolean = false,
    ) = ShellOutput(
        code,
        stdout.toByteArray(Charsets.UTF_8),
        "",
        timedOut,
        suUnavailable,
        cancelled,
    )

    private fun preflight(
        root: () -> ShellOutput = { shell(stdout = ROOT_ID_OUTPUT) },
        module: () -> ShellOutput = { shell() },
        asset: (String) -> ByteArray? = { "index".toByteArray() },
    ): StartupResult = StartupPreflight(
        runCommand = { command, timeoutMs ->
            calls += Call(command, timeoutMs)
            if (command == ROOT_COMMAND) root() else module()
        },
        readAsset = { path ->
            assetReads += path
            asset(path)
        },
    ).run()

    private fun failureOf(result: StartupResult): StartupFailure {
        assertTrue("expected a failure, got $result", result is StartupResult.Failure)
        return (result as StartupResult.Failure).reason
    }

    @Test
    fun `happy path spends the long timeout on root and the short one on the module`() {
        val result = preflight()

        assertTrue("expected Ready, got $result", result is StartupResult.Ready)
        assertArrayEquals("index".toByteArray(), (result as StartupResult.Ready).html)
        assertEquals(
            listOf(Call(ROOT_COMMAND, 65_000L), Call(MODULE_CHECK, 4_000L)),
            calls,
        )
        assertEquals(listOf(WebAssetPath.INDEX), assetReads)
    }

    @Test
    fun `root timeout maps to ROOT_TIMEOUT and stops before the module check`() {
        val result = preflight(root = { shell(code = -1, timedOut = true) })

        assertEquals(StartupFailure.ROOT_TIMEOUT, failureOf(result))
        assertEquals(listOf(Call(ROOT_COMMAND, 65_000L)), calls)
        assertTrue("a refused prompt must not read the bundled index asset", assetReads.isEmpty())
    }

    @Test
    fun `a non-zero su exit maps to ROOT_DENIED`() {
        val result = preflight(root = { shell(code = 1) })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
        assertEquals(listOf(Call(ROOT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a missing su binary maps to ROOT_DENIED`() {
        val result = preflight(root = { shell(code = -1, suUnavailable = true) })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
        assertEquals(listOf(Call(ROOT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a shell identity without uid 0 maps to ROOT_DENIED`() {
        val result = preflight(root = { shell(stdout = "uid=2000(shell) gid=2000(shell)") })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
    }

    @Test
    fun `a uid that only starts with 0 is not root`() {
        val result = preflight(root = { shell(stdout = "uid=01(rootish) gid=01") })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
    }

    @Test
    fun `a cancelled root check returns Cancelled and skips the module check`() {
        val result = preflight(root = { shell(code = -1, cancelled = true) })

        assertEquals(StartupResult.Cancelled, result)
        assertEquals(listOf(Call(ROOT_COMMAND, 65_000L)), calls)
        assertTrue("a cancelled prompt must not read the bundled index asset", assetReads.isEmpty())
    }

    @Test
    fun `cancellation wins over a timeout flag`() {
        val result = preflight(root = { shell(code = -1, timedOut = true, cancelled = true) })

        assertEquals(StartupResult.Cancelled, result)
    }

    @Test
    fun `an interrupted thread returns Cancelled and consumes the flag`() {
        val result: StartupResult
        val flagLeftSet: Boolean
        try {
            result = preflight(root = {
                Thread.currentThread().interrupt()
                shell(stdout = ROOT_ID_OUTPUT)
            })
            flagLeftSet = Thread.currentThread().isInterrupted
        } finally {
            // Never leave the test thread interrupted for the next test.
            Thread.interrupted()
        }

        assertEquals(StartupResult.Cancelled, result)
        assertFalse("the interrupt flag must be consumed", flagLeftSet)
        assertEquals(listOf(Call(ROOT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a cancelled module check returns Cancelled and skips the index read`() {
        val result = preflight(module = { shell(code = -1, cancelled = true) })

        assertEquals(StartupResult.Cancelled, result)
        assertTrue(assetReads.isEmpty())
    }

    @Test
    fun `a retry after a cancelled run still reads the bundled index asset`() {
        var first = true
        var cancellations = 0
        val preflight = StartupPreflight(
            runCommand = { command, timeoutMs ->
                calls += Call(command, timeoutMs)
                if (command == ROOT_COMMAND && first) {
                    first = false
                    cancellations++
                    shell(code = -1, cancelled = true)
                } else if (command == ROOT_COMMAND) {
                    shell(stdout = ROOT_ID_OUTPUT)
                } else {
                    shell()
                }
            },
            readAsset = { path ->
                assetReads += path
                "index".toByteArray()
            },
        )

        assertEquals(StartupResult.Cancelled, preflight.run())
        assertEquals(1, cancellations)
        assertTrue("a fresh run must read the bundled index asset", preflight.run() is StartupResult.Ready)
        assertEquals(listOf(WebAssetPath.INDEX), assetReads)
    }

    /**
     * The module check is one shell expression: the shell, not this app, decides
     * which of the three conditions failed, so the command itself is the contract.
     */
    @Test
    fun `the module check requires the directory and the absence of disable and remove`() {
        preflight()

        assertEquals(MODULE_CHECK, calls[1].command)
        assertTrue(MODULE_CHECK.contains("[ -d $MODULE_DIR ]"))
        assertTrue(MODULE_CHECK.contains("[ ! -e $MODULE_DIR/disable ]"))
        assertTrue(MODULE_CHECK.contains("[ ! -e $MODULE_DIR/remove ]"))
    }

    // A missing directory, a `disable` flag or a pending `remove` all make the
    // module check exit non-zero; the client only needs that verdict.
    @Test
    fun `an unavailable module maps to MODULE_UNAVAILABLE`() {
        val result = preflight(module = { shell(code = 1) })

        assertEquals(StartupFailure.MODULE_UNAVAILABLE, failureOf(result))
        assertTrue(assetReads.isEmpty())
    }

    @Test
    fun `a hanging module check maps to MODULE_UNAVAILABLE`() {
        val result = preflight(module = { shell(code = -1, timedOut = true) })

        assertEquals(StartupFailure.MODULE_UNAVAILABLE, failureOf(result))
    }

    @Test
    fun `a missing index maps to ASSET_LOAD_FAILED`() {
        val result = preflight(asset = { null })

        assertEquals(StartupFailure.ASSET_LOAD_FAILED, failureOf(result))
        assertEquals(listOf(WebAssetPath.INDEX), assetReads)
    }

    @Test
    fun `an empty index maps to ASSET_LOAD_FAILED`() {
        val result = preflight(asset = { ByteArray(0) })

        assertEquals(StartupFailure.ASSET_LOAD_FAILED, failureOf(result))
    }

    private companion object {
        const val ROOT_COMMAND = "id"
        const val ROOT_ID_OUTPUT = "uid=0(root) gid=0(root) context=u:r:su:s0"
        const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"
        const val MODULE_CHECK =
            "[ -d $MODULE_DIR ] && [ ! -e $MODULE_DIR/disable ] && [ ! -e $MODULE_DIR/remove ]"
    }
}
