package com.ccmra.adblockpro.web

import android.content.pm.ApplicationInfo
import android.os.Build
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.ccmra.adblockpro.MainActivity
import com.ccmra.adblockpro.notify.StatusNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * `window.ksu` for the embedded module WebUI: the `exec` subset defined by
 * `webroot/kernelsu.js`, plus the package catalogue and haptics the same file
 * already probes for. Every command runs as root on [Dispatchers.IO] and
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

    /**
     * `listPackages('user')` from `kernelsu.js`: package names as a JSON array.
     * `QUERY_ALL_PACKAGES` is the only way to see every installed app here; the
     * module's own package is never offered back to the picker.
     */
    @JavascriptInterface
    fun listPackages(type: String?): String = JSONArray(installedPackageNames(type)).toString()

    /**
     * `getPackagesInfo(namesJson)` from `kernelsu.js`: `[{packageName, appLabel}]`
     * for the names that still resolve. Unknown or malformed names are skipped,
     * never thrown, because the WebUI falls back to showing the package name.
     */
    @JavascriptInterface
    fun getPackagesInfo(packagesJson: String): String {
        val manager = webView.context.packageManager
        val result = JSONArray()
        for (name in PackageNames.parse(packagesJson)) {
            val label = try {
                manager.getApplicationLabel(manager.getApplicationInfo(name, 0)).toString()
            } catch (_: Exception) {
                null
            } ?: continue
            result.put(
                JSONObject()
                    .put("packageName", name)
                    .put("appLabel", label.take(MAX_LABEL_LENGTH)),
            )
        }
        return result.toString()
    }

    /** `performHapticFeedback` needs no VIBRATE permission and respects the system setting. */
    @JavascriptInterface
    fun haptic(kind: String?) {
        val feedback = when (kind) {
            "confirm" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }
            else -> HapticFeedbackConstants.CLOCK_TICK
        }
        webView.post { webView.performHapticFeedback(feedback) }
    }

    /** Current state of the optional status card; the WebUI renders the row only if the setter exists. */
    @JavascriptInterface
    fun getStatusNotificationEnabled(): Boolean = StatusNotificationManager.isEnabled(webView.context)

    /**
     * Enables or disables the optional quiet status card. Turning it on without
     * POST_NOTIFICATIONS (Android 13+) hands the runtime prompt to
     * [MainActivity] on the UI thread and reports the still-off state; granting
     * enables the card and announces the result back to the page.
     */
    @JavascriptInterface
    fun setStatusNotificationEnabled(enabled: Boolean): Boolean {
        val context = webView.context
        if (!enabled) {
            StatusNotificationManager.cancel(context)
            return false
        }
        if (StatusNotificationManager.hasPermission(context)) {
            StatusNotificationManager.setEnabled(context, true)
            StatusNotificationManager.refresh(context)
            return true
        }
        (context as? MainActivity)?.let { activity ->
            activity.runOnUiThread { activity.requestStatusNotificationPermission() }
        }
        return StatusNotificationManager.isEnabled(context)
    }

    fun close() {
        scope.cancel()
    }

    private fun installedPackageNames(type: String?): List<String> {
        val context = webView.context
        val userOnly = type == "user"
        return try {
            context.packageManager.getInstalledApplications(0)
                .asSequence()
                .filter { it.packageName != context.packageName }
                .filter { !userOnly || !isPreloaded(it) }
                .map { it.packageName }
                .sorted()
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** A system app the user never installed, unless a store update replaced it. */
    private fun isPreloaded(info: ApplicationInfo): Boolean =
        (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

    private fun cwdOf(optionsJson: String?): String? = try {
        optionsJson?.let { JSONObject(it).optString("cwd") }?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun withCwd(command: String, cwd: String?): String =
        if (cwd == null) command else "cd ${RootShell.quote(cwd)} && $command"
}

private const val EXEC_TIMEOUT_MS = 30_000L
private const val MAX_LABEL_LENGTH = 255
