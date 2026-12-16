package com.ccmra.adblockpro.web

/** Distinct reasons the WebUI cannot be shown, each with its own app copy. */
internal enum class StartupFailure {
    ROOT_TIMEOUT,
    ROOT_DENIED,
    MODULE_UNAVAILABLE,
    ASSET_LOAD_FAILED,
}

internal sealed interface StartupResult {
    /** Plain class: comparing the `ByteArray` payload would be misleading anyway. */
    class Ready(val html: ByteArray) : StartupResult
    data class Failure(val reason: StartupFailure) : StartupResult

    /** The caller was cancelled; nothing ran to completion and no state is valid. */
    data object Cancelled : StartupResult
}

/**
 * Startup gate for [com.ccmra.adblockpro.MainActivity]: one independent root
 * request with a prompt-sized timeout, then a short module check and a short
 * read of the APK-bundled index asset.
 *
 * The first `su` call on a fresh install raises the Magisk / KernelSU prompt.
 * Waiting for it is the whole point of [ROOT_TIMEOUT_MS]: killing `su` early
 * cancels the prompt, which is why shell checks keep their own short timeout.
 * The root and module checks stay in place: the module must still be installed
 * and enabled, and the app still needs Root for the WebUI bridge. Only the
 * `index.html` read comes from the APK assets instead of the module's webroot.
 *
 * Run it inside `runInterruptible(Dispatchers.IO)` so a cancelled load kills the
 * blocking `su` child instead of leaving it waiting for the prompt.
 *
 * Both dependencies are injectable so the state machine runs as a plain JVM
 * unit test, without a device, `su` or a WebView.
 */
internal class StartupPreflight(
    private val runCommand: (command: String, timeoutMs: Long) -> ShellOutput = RootShell::run,
    private val readAsset: (relativePath: String) -> ByteArray?,
) {

    fun run(): StartupResult {
        val root = runCommand(ROOT_CHECK_COMMAND, ROOT_TIMEOUT_MS)
        if (isCancelled(root)) return StartupResult.Cancelled
        rootFailure(root)?.let { return StartupResult.Failure(it) }

        val module = runCommand(MODULE_CHECK_COMMAND, SHORT_TIMEOUT_MS)
        if (isCancelled(module)) return StartupResult.Cancelled
        if (module.timedOut || module.code != 0) {
            return StartupResult.Failure(StartupFailure.MODULE_UNAVAILABLE)
        }

        val html = readAsset(WebAssetPath.INDEX)
        if (isCancelled()) return StartupResult.Cancelled
        if (html == null || html.isEmpty()) {
            return StartupResult.Failure(StartupFailure.ASSET_LOAD_FAILED)
        }
        return StartupResult.Ready(html)
    }

    /**
     * `su -c id` is answered as soon as the user taps Allow or Deny in the prompt.
     * A refusal is always [StartupFailure.ROOT_DENIED]; a slow prompt is not.
     */
    private fun rootFailure(result: ShellOutput): StartupFailure? = when {
        result.timedOut -> StartupFailure.ROOT_TIMEOUT
        result.suUnavailable -> StartupFailure.ROOT_DENIED
        result.code != 0 -> StartupFailure.ROOT_DENIED
        !isRootUid(result.stdout) -> StartupFailure.ROOT_DENIED
        else -> null
    }

    /**
     * Cancellation wins over every failure state, and consumes the interrupt flag
     * a cancelled `runInterruptible` block leaves behind on its IO thread.
     */
    private fun isCancelled(result: ShellOutput? = null): Boolean =
        result?.cancelled == true || Thread.interrupted()

    /** Magisk and KernelSU both report `uid=0(root)`; `uid=01` must not pass. */
    private fun isRootUid(stdout: ByteArray): Boolean =
        ROOT_UID_PATTERN.containsMatchIn(String(stdout, Charsets.UTF_8))

    companion object {
        /**
         * Covers Magisk's 10 s default prompt and the 60 s maximum a user can
         * configure; the call still returns as soon as the prompt is answered.
         */
        const val ROOT_TIMEOUT_MS = 65_000L

        /** The module check, once the root grant is settled. */
        const val SHORT_TIMEOUT_MS = 4_000L

        private const val ROOT_CHECK_COMMAND = "id"
        private val ROOT_UID_PATTERN = Regex("""\buid=0\b""")

        private const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"

        private const val MODULE_CHECK_COMMAND =
            "[ -d $MODULE_DIR ] && [ ! -e $MODULE_DIR/disable ] && [ ! -e $MODULE_DIR/remove ]"
    }
}
