package com.ccmra.adblockpro.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * Exercises the real `ProcessBuilder` path of [RootShell] with an ordinary OS
 * process, because `su` only exists on a device. The production path is
 * `runInterruptible(Dispatchers.IO)`, which interrupts this thread when the
 * coroutine is cancelled.
 */
class RootShellCancellationTest {

    @Test
    fun `an interrupted run kills the child and returns without waiting for the timeout`() {
        val started = AtomicReference<Process?>(null)
        val result = AtomicReference<ShellOutput?>(null)
        val worker = Thread {
            result.set(RootShell.runProcess(SLEEPER, LONG_TIMEOUT_MS) { started.set(it) })
        }
        worker.isDaemon = true
        worker.start()

        val process = awaitProcess(started)
        val cancelAt = System.nanoTime()
        worker.interrupt()
        worker.join(5_000L)
        val elapsedMs = (System.nanoTime() - cancelAt) / 1_000_000

        assertFalse("runProcess ignored the interrupt", worker.isAlive)
        assertTrue("cancellation took ${elapsedMs}ms of ${LONG_TIMEOUT_MS}ms", elapsedMs < 3_000L)

        val output = result.get()
        assertNotNull("runProcess never returned", output)
        val settled = output!!
        assertFalse("cancellation must not be reported as a timeout", settled.timedOut)
        assertTrue("the child should be reported as cancelled", settled.cancelled)
        assertEquals(-1, settled.code)

        assertTrue("the child process survived cancellation", waitUntil { !process.isAlive })
    }

    @Test
    fun `a command that outlives its timeout is killed and reported as timed out`() {
        val started = AtomicReference<Process?>(null)

        val output = RootShell.runProcess(SLEEPER, SHORT_TIMEOUT_MS) { started.set(it) }

        assertTrue(output.timedOut)
        assertFalse(output.cancelled)
        assertEquals(-1, output.code)
        val process = awaitProcess(started)
        assertTrue("the timed out child survived", waitUntil { !process.isAlive })
    }

    @Test
    fun `an ordinary command still returns its exit code and stderr`() {
        val output = RootShell.runProcess(listOf(JAVA_BIN, "-version"), LONG_TIMEOUT_MS)

        assertEquals(0, output.code)
        assertTrue(
            "expected the JVM version on stderr, got '${output.stderr}'",
            output.stderr.contains("version"),
        )
        assertFalse(output.timedOut)
        assertFalse(output.cancelled)
        assertFalse(output.suUnavailable)
    }

    private fun awaitProcess(holder: AtomicReference<Process?>): Process {
        assertTrue("the child process never started", waitUntil { holder.get() != null })
        return holder.get()!!
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }

    private companion object {
        const val LONG_TIMEOUT_MS = 10_000L
        const val SHORT_TIMEOUT_MS = 250L

        val isWindows: Boolean =
            System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)

        /** CI runs Linux, the maintainer's box runs Windows; both block for ~30 s. */
        val SLEEPER: List<String> = if (isWindows) {
            listOf("ping", "-n", "30", "127.0.0.1")
        } else {
            listOf("sleep", "30")
        }

        val JAVA_BIN: String = java.io.File(
            System.getProperty("java.home"),
            if (isWindows) "bin/java.exe" else "bin/java",
        ).path
    }
}
