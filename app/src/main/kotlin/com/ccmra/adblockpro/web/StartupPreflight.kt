package com.ccmra.adblockpro.web

/** Distinct reasons the WebUI cannot be shown, each with its own app copy. */
internal enum class StartupFailure {
    ROOT_TIMEOUT,
    ROOT_DENIED,
    MODULE_UNAVAILABLE,
    MODULE_PENDING_REBOOT,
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
 * Startup gate for [com.ccmra.adblockpro.MainActivity]: a single `su` call
 * verifies Root identity (`uid=0`) and checks that the module is installed and
 * enabled, followed by reading the APK-bundled index asset.
 *
 * The first `su` call on a fresh install raises the Magisk / KernelSU prompt.
 * Combining the identity and module checks into one `su` invocation halves
 * cold-start latency on already-granted devices while keeping [ROOT_TIMEOUT_MS]
 * for interactive prompts.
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
        val result = runCommand(PREFLIGHT_COMMAND, ROOT_TIMEOUT_MS)
        if (isCancelled(result)) return StartupResult.Cancelled
        rootFailure(result)?.let { return StartupResult.Failure(it) }
        if (!hasLine(result.stdout, MODULE_OK_MARKER)) {
            val failure = if (hasLine(result.stdout, MODULE_PENDING_MARKER)) {
                StartupFailure.MODULE_PENDING_REBOOT
            } else {
                StartupFailure.MODULE_UNAVAILABLE
            }
            return StartupResult.Failure(failure)
        }

        val html = readAsset(WebAssetPath.INDEX)
        if (isCancelled()) return StartupResult.Cancelled
        if (html == null || html.isEmpty()) {
            return StartupResult.Failure(StartupFailure.ASSET_LOAD_FAILED)
        }
        return StartupResult.Ready(html)
    }

    /**
     * `su -c id ...` is answered as soon as the user taps Allow or Deny in the prompt.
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

    private fun hasLine(stdout: ByteArray, marker: String): Boolean =
        String(stdout, Charsets.UTF_8).lineSequence().any { it.trim() == marker }

    companion object {
        /**
         * Covers Magisk's 10 s default prompt and the 60 s maximum a user can
         * configure; the call still returns as soon as the prompt is answered.
         */
        const val ROOT_TIMEOUT_MS = 65_000L

        private val ROOT_UID_PATTERN = Regex("""\buid=0\b""")

        private const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"
        private const val MODULE_UPDATE_DIR = "/data/adb/modules_update/bindhosts_personal"
        internal const val MODULE_OK_MARKER = "__ABP_MODULE_OK__"
        internal const val MODULE_PENDING_MARKER = "__ABP_MODULE_PENDING__"

        // Check bindhosts.sh (not just directory existence): on a fresh install
        // KernelSU + metamodule (e.g. magic_mount_rs) creates a stub $MODULE_DIR
        // before reboot while staging the real payload under $MODULE_UPDATE_DIR.
        internal const val PREFLIGHT_COMMAND =
            "id && if [ -f $MODULE_DIR/bindhosts.sh ] && [ ! -e $MODULE_DIR/disable ] && [ ! -e $MODULE_DIR/remove ]; then echo $MODULE_OK_MARKER; elif [ -d $MODULE_UPDATE_DIR ] && [ ! -e $MODULE_UPDATE_DIR/disable ] && [ ! -e $MODULE_UPDATE_DIR/remove ]; then echo $MODULE_PENDING_MARKER; fi"
    }
}
