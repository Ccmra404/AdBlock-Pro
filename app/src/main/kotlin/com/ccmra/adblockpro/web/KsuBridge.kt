package com.ccmra.adblockpro.web

import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * `window.ksu` for the embedded module WebUI: the `exec` subset defined by
 * `webroot/kernelsu.js`. Every command runs as root on [Dispatchers.IO] and
 * answers through the caller's global callback.
 */
class KsuBridge(private val webView: WebView) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @JavascriptInterface
    fun exec(command: String, optionsJson: String?, callbackName: String) {
        // The name is spliced into evaluateJavascript, so it must be opaque.
        if (!KsuCallbacks.isValid(callbackName)) return
        val cwd = cwdOf(optionsJson)
        scope.launch {
            val result = RootShell.run(withCwd(command, cwd), EXEC_TIMEOUT_MS)
            val script = "window['$callbackName'](${result.code}, " +
                "${JSONObject.quote(String(result.stdout, Charsets.UTF_8))}, " +
                "${JSONObject.quote(result.stderr)});"
            webView.post { webView.evaluateJavascript(script, null) }
        }
    }

    fun close() {
        scope.cancel()
    }

    private fun cwdOf(optionsJson: String?): String? = try {
        optionsJson?.let { JSONObject(it).optString("cwd") }?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun withCwd(command: String, cwd: String?): String =
        if (cwd == null) command else "cd ${RootShell.quote(cwd)} && $command"
}

private const val EXEC_TIMEOUT_MS = 30_000L
