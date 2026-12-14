package com.ccmra.adblockpro.web

/** Distinct reasons the WebUI cannot be shown, each with its own app copy. */
internal enum class StartupFailure {
    ROOT_TIMEOUT,
    ROOT_DENIED,
    MODULE_UNAVAILABLE,
    ASSET_LOAD_FAILED,
}

internal sealed interface StartupResult {
    data class Ready(val html: ByteArray) : StartupResult
    data class Failure(val reason: StartupFailure) : StartupResult
}

/**
 * Startup gate for [com.ccmra.adblockpro.MainActivity]: one independent root
 * request with a prompt-sized timeout, then a short module check and a short
 * asset read.
 *
 * The first `su` call on a fresh install raises the Magisk / KernelSU prompt.
 * Waiting for it is the whole point of [ROOT_TIMEOUT_MS]: killing `su` early
 * cancels the prompt, which is why file reads keep their own short timeout.
 *
 * Both dependencies are injectable so the state machine runs as a plain JVM
 * unit test, without a device, `su` or a WebView.
 */
internal class StartupPreflight(
    private val runCommand: (command: String, timeoutMs: Long) -> ShellOutput = RootShell::run,
    private val readAsset: (relativePath: String) -> ByteArray? = ModuleWebAssets::read,
) {

    fun run(): StartupResult {
        checkRoot()?.let { return it }
        if (!isModuleEnabled()) return StartupResult.Failure(StartupFailure.MODULE_UNAVAILABLE)
        val html = readAsset(WebAssetPath.INDEX)
        if (html == null || html.isEmpty()) {
            return StartupResult.Failure(StartupFailure.ASSET_LOAD_FAILED)
        }
        return StartupResult.Ready(html)
    }

    /** `su -c id` is answered as soon as the user taps Allow or Deny in the prompt. */
    private fun checkRoot(): StartupResult.Failure? {
        val result = runCommand(ROOT_CHECK_COMMAND, ROOT_TIMEOUT_MS)
        return when {
            result.timedOut -> StartupResult.Failure(StartupFailure.ROOT_TIMEOUT)
            result.suUnavailable -> StartupResult.Failure(StartupFailure.ROOT_DENIED)
            result.code != 0 -> StartupResult.Failure(StartupFailure.ROOT_DENIED)
            !isRootUid(result.stdout) -> StartupResult.Failure(StartupFailure.ROOT_DENIED)
            else -> null
        }
    }

    private fun isModuleEnabled(): Boolean {
        val result = runCommand(MODULE_CHECK_COMMAND, SHORT_TIMEOUT_MS)
        return !result.timedOut && result.code == 0
    }

    /** Magisk and KernelSU both report `uid=0(root)`; anything else is not root. */
    private fun isRootUid(stdout: ByteArray): Boolean =
        String(stdout, Charsets.UTF_8).contains(ROOT_UID_TOKEN)

    companion object {
        /**
         * Covers Magisk's 10 s default prompt and the 60 s maximum a user can
         * configure; the call still returns as soon as the prompt is answered.
         */
        const val ROOT_TIMEOUT_MS = 65_000L

        /** The module check and the index read, once the grant is settled. */
        const val SHORT_TIMEOUT_MS = 4_000L

        private const val ROOT_CHECK_COMMAND = "id"
        private const val ROOT_UID_TOKEN = "uid=0"

        private const val MODULE_DIR = "/data/adb/modules/bindhosts_personal"

        private val MODULE_CHECK_COMMAND =
            "[ -d $MODULE_DIR ] && [ ! -e $MODULE_DIR/disable ] && [ ! -e $MODULE_DIR/remove ]"
    }
}
