package com.ccmra.adblockpro.web

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.content.FileProvider
import com.ccmra.adblockpro.MainActivity
import com.ccmra.adblockpro.data.AppControlClient
import com.ccmra.adblockpro.notify.StatusNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
     * Loopback control request for the companion app. The native client only
     * permits the allowlisted GET/POST routes, and answers with
     * `{ok, status, body, error, fallback}` where `fallback` means the loopback
     * transport is unavailable and the caller should use the `su` path.
     */
    @JavascriptInterface
    fun abpRequest(method: String?, path: String?, bodyJson: String?, callbackName: String) {
        if (!KsuCallbacks.isValid(callbackName)) return
        scope.launch {
            val response = AppControlClient.shared.request(method, path, bodyJson)
            val payload = JSONObject()
                .put("ok", response.ok)
                .put("status", response.statusCode)
                .put("body", response.body)
                .put("error", response.error)
                .put("fallback", response.transportUnavailable)
                .toString()
            val script = "window['$callbackName'](${JSONObject.quote(payload)});"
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

    /**
     * Opens a notice or feedback link with the system browser. Only `https://`
     * is accepted so the page can never turn this into an arbitrary intent.
     */
    @JavascriptInterface
    fun openUrl(url: String?): Boolean {
        val target = url?.trim().orEmpty()
        if (target.length > MAX_URL_LENGTH || !target.startsWith("https://")) return false
        val uri = try {
            Uri.parse(target)
        } catch (_: Exception) {
            return false
        }
        if (uri.scheme != "https" || uri.host.isNullOrBlank()) return false
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            webView.context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Shares the exported diagnostic archive through `ACTION_SEND`. The WebUI
     * only supplies the archive path: the bytes are read as root from the fixed
     * export folder into `cacheDir/diag`, re-checked, then granted to the
     * chooser as a one-shot read through [FileProvider]. The share itself needs
     * no storage permission and never touches the network.
     */
    @JavascriptInterface
    fun shareFile(path: String?): Boolean {
        val name = DiagnosticShare.archiveName(path) ?: return false
        val context = webView.context
        val source = File(DiagnosticShare.EXPORT_DIR, name)
        val copy = RootShell.run("cat ${RootShell.quote(source.path)}", SHARE_TIMEOUT_MS)
        if (copy.code != 0 || copy.stdout.isEmpty()) return false
        if (!DiagnosticShare.hasArchiveMagic(name, copy.stdout)) return false
        val targetDir = File(context.cacheDir, "diag")
        val target = File(targetDir, name)
        return try {
            targetDir.mkdirs()
            // One archive at a time is enough; drop stale copies first.
            targetDir.listFiles()?.forEach { existing -> if (existing.name != name) existing.delete() }
            target.writeBytes(copy.stdout)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = DiagnosticShare.mimeType(name)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "分享诊断包")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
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
private const val MAX_URL_LENGTH = 2048
private const val SHARE_TIMEOUT_MS = 15_000L
