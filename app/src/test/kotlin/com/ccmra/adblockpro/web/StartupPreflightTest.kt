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
        probe: () -> ShellOutput = { shell(stdout = READY_OUTPUT) },
        asset: (String) -> ByteArray? = { "index".toByteArray() },
    ): StartupResult = StartupPreflight(
        runCommand = { command, timeoutMs ->
            calls += Call(command, timeoutMs)
            probe()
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
    fun `happy path verifies root and module in a single su invocation`() {
        val result = preflight()

        assertTrue("expected Ready, got $result", result is StartupResult.Ready)
        assertArrayEquals("index".toByteArray(), (result as StartupResult.Ready).html)
        assertEquals(
            listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)),
            calls,
        )
        assertEquals(listOf(WebAssetPath.INDEX), assetReads)
    }

    @Test
    fun `root timeout maps to ROOT_TIMEOUT and skips asset read`() {
        val result = preflight(probe = { shell(code = -1, timedOut = true) })

        assertEquals(StartupFailure.ROOT_TIMEOUT, failureOf(result))
        assertEquals(listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)), calls)
        assertTrue("a refused prompt must not read the bundled index asset", assetReads.isEmpty())
    }

    @Test
    fun `a non-zero su exit maps to ROOT_DENIED`() {
        val result = preflight(probe = { shell(code = 1) })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
        assertEquals(listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a missing su binary maps to ROOT_DENIED`() {
        val result = preflight(probe = { shell(code = -1, suUnavailable = true) })

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
        assertEquals(listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a shell identity without uid 0 maps to ROOT_DENIED`() {
        val result = preflight(
            probe = { shell(stdout = "uid=2000(shell) gid=2000(shell)\n${StartupPreflight.MODULE_OK_MARKER}\n") },
        )

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
    }

    @Test
    fun `a uid that only starts with 0 is not root`() {
        val result = preflight(
            probe = { shell(stdout = "uid=01(rootish) gid=01\n${StartupPreflight.MODULE_OK_MARKER}\n") },
        )

        assertEquals(StartupFailure.ROOT_DENIED, failureOf(result))
    }

    @Test
    fun `a cancelled probe returns Cancelled and skips the asset read`() {
        val result = preflight(probe = { shell(code = -1, cancelled = true) })

        assertEquals(StartupResult.Cancelled, result)
        assertEquals(listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)), calls)
        assertTrue("a cancelled prompt must not read the bundled index asset", assetReads.isEmpty())
    }

    @Test
    fun `cancellation wins over a timeout flag`() {
        val result = preflight(probe = { shell(code = -1, timedOut = true, cancelled = true) })

        assertEquals(StartupResult.Cancelled, result)
    }

    @Test
    fun `an interrupted thread returns Cancelled and consumes the flag`() {
        val result: StartupResult
        val flagLeftSet: Boolean
        try {
            result = preflight(probe = {
                Thread.currentThread().interrupt()
                shell(stdout = READY_OUTPUT)
            })
            flagLeftSet = Thread.currentThread().isInterrupted
        } finally {
            // Never leave the test thread interrupted for the next test.
            Thread.interrupted()
        }

        assertEquals(StartupResult.Cancelled, result)
        assertFalse("the interrupt flag must be consumed", flagLeftSet)
        assertEquals(listOf(Call(StartupPreflight.PREFLIGHT_COMMAND, 65_000L)), calls)
    }

    @Test
    fun `a retry after a cancelled run still reads the bundled index asset`() {
        var first = true
        val preflight = StartupPreflight(
            runCommand = { command, timeoutMs ->
                calls += Call(command, timeoutMs)
                if (first) {
                    first = false
                    shell(code = -1, cancelled = true)
                } else {
                    shell(stdout = READY_OUTPUT)
                }
            },
            readAsset = { path ->
                assetReads += path
                "index".toByteArray()
            },
        )

        assertEquals(StartupResult.Cancelled, preflight.run())
        assertTrue("a fresh run must read the bundled index asset", preflight.run() is StartupResult.Ready)
        assertEquals(listOf(WebAssetPath.INDEX), assetReads)
    }

    @Test
    fun `the combined command checks the active module script and absence of disable and remove`() {
        preflight()

        val command = calls.single().command
        assertTrue(command.contains("id &&"))
        assertTrue(command.contains("[ -f $MODULE_DIR/bindhosts.sh ]"))
        assertTrue(command.contains("[ ! -e $MODULE_DIR/disable ]"))
        assertTrue(command.contains("[ ! -e $MODULE_DIR/remove ]"))
    }

    @Test
    fun `root without module marker maps to MODULE_UNAVAILABLE`() {
        val result = preflight(probe = { shell(stdout = ROOT_ID_OUTPUT) })

        assertEquals(StartupFailure.MODULE_UNAVAILABLE, failureOf(result))
        assertTrue(assetReads.isEmpty())
    }

    @Test
    fun `partial substring marker does not pass module check`() {
        val result = preflight(probe = { shell(stdout = "$ROOT_ID_OUTPUT\nfoo${StartupPreflight.MODULE_OK_MARKER}bar\n") })

        assertEquals(StartupFailure.MODULE_UNAVAILABLE, failureOf(result))
        assertTrue(assetReads.isEmpty())
    }

    @Test
    fun `staged modules_update without active module maps to MODULE_PENDING_REBOOT`() {
        val result = preflight(
            probe = { shell(stdout = "$ROOT_ID_OUTPUT\n${StartupPreflight.MODULE_PENDING_MARKER}\n") },
        )

        assertEquals(StartupFailure.MODULE_PENDING_REBOOT, failureOf(result))
        assertTrue(assetReads.isEmpty())
    }

    @Test
    fun `active module wins even when a staged update also exists`() {
        val result = preflight(
            probe = {
                shell(
                    stdout = "$ROOT_ID_OUTPUT\n${StartupPreflight.MODULE_OK_MARKER}\n${StartupPreflight.MODULE_PENDING_MARKER}\n",
                )
            },
        )

        assertTrue("expected Ready when active module exists, got $result", result is StartupResult.Ready)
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
        const val ROOT_ID_OUTPUT = "uid=0(root) gid=0(root) context=u:r:su:s0"
        const val READY_OUTPUT = "$ROOT_ID_OUTPUT\n${StartupPreflight.MODULE_OK_MARKER}\n"
        const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"
    }
}
