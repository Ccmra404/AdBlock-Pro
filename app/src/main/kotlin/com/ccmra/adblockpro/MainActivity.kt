package com.ccmra.adblockpro

import android.Manifest
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.ccmra.adblockpro.data.AppControlClient
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.notify.StatusNotificationManager
import com.ccmra.adblockpro.ui.AppShell
import com.ccmra.adblockpro.ui.PrivateDnsState
import com.ccmra.adblockpro.ui.StartupUiState
import com.ccmra.adblockpro.ui.StartupView
import com.ccmra.adblockpro.ui.theme.AdBlockProTheme
import com.ccmra.adblockpro.web.BundledWebAssets
import com.ccmra.adblockpro.web.KsuBridge
import com.ccmra.adblockpro.web.PackageNames
import com.ccmra.adblockpro.web.RootShell
import com.ccmra.adblockpro.web.StartupFailure
import com.ccmra.adblockpro.web.StartupPreflight
import com.ccmra.adblockpro.web.StartupResult
import com.ccmra.adblockpro.web.WebAssetPath
import com.ccmra.adblockpro.widget.AdBlockWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * The app's launcher activity: hosts the Jetpack Compose Material 3 adaptive
 * shell (native Overview, native per-app Live Query Log, and the embedded full
 * WebUI tab). The single [WebView] instance serves the APK-bundled `assets/`
 * (the repository `webroot/`) strictly from the virtual
 * `https://adblockpro.local` origin through [BundledWebAssets] and
 * [KsuBridge]; nothing goes directly to the network from the WebView. Root
 * access is verified up front by [StartupPreflight]. It is exported solely to
 * carry the LAUNCHER intent filter and never reads incoming intents.
 */
class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private var loadJob: Job? = null
    private var waitingJob: Job? = null
    private var loadGeneration = 0
    private lateinit var webAssets: BundledWebAssets
    private lateinit var preflight: StartupPreflight
    private val rootClient = RootModuleClient()
    private var bridge: KsuBridge? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lastPrivateDnsPayload: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var startupState by mutableStateOf<StartupUiState>(StartupUiState.Blank)
    private var privateDnsState by mutableStateOf(PrivateDnsState())
    private var isForeground by mutableStateOf(false)

    // The card's runtime prompt is opt-in and event-driven, so it is registered
    // up front and launched only when the WebUI asks for the card.
    private val statusNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                enableStatusNotification()
            } else {
                StatusNotificationManager.cancel(this)
                publishStatusNotification(false)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        webAssets = BundledWebAssets(assets)
        preflight = StartupPreflight(readAsset = webAssets::read)
        webView = createWebView()

        // The Compose UI, WebUI, and system bars share the system light/dark setting.
        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }

        setContent {
            AdBlockProTheme {
                when (val current = startupState) {
                    StartupUiState.Ready -> AppShell(
                        webView = webView,
                        rootClient = rootClient,
                        appControl = AppControlClient.shared,
                        privateDnsState = privateDnsState,
                        isForeground = isForeground,
                        onStateMutated = {
                            AdBlockWidgetProvider.requestRefresh(this@MainActivity)
                            StatusNotificationManager.refresh(this@MainActivity)
                        },
                    )

                    else -> StartupView(
                        state = current,
                        onRetry = { load(showWaitingImmediately = true) },
                    )
                }
            }
        }

        load(showWaitingImmediately = false)
    }

    override fun onStart() {
        super.onStart()
        isForeground = true
        // Re-arm on every foreground entry: the page may have reloaded while away.
        lastPrivateDnsPayload = null
        registerPrivateDnsWatch()
        publishPrivateDns(currentLinkProperties(), force = true)
        // The optional card follows the app open, and costs no root call when off.
        StatusNotificationManager.refresh(this)
    }

    override fun onStop() {
        isForeground = false
        unregisterPrivateDnsWatch()
        // WebUI actions (takeover, cache, filtering) have no callback, so resync
        // the widget and card once the page goes away instead of polling.
        AdBlockWidgetProvider.requestRefresh(this)
        StatusNotificationManager.refresh(this)
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        bridge?.close()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    /**
     * Called by [KsuBridge] on the UI thread when the WebUI enables the status
     * card and Android 13+ still needs POST_NOTIFICATIONS. Granting enables the
     * card immediately; denying leaves it off.
     */
    fun requestStatusNotificationPermission() {
        if (StatusNotificationManager.hasPermission(this)) {
            enableStatusNotification()
            return
        }
        statusNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun enableStatusNotification() {
        StatusNotificationManager.setEnabled(this, true)
        StatusNotificationManager.refresh(this)
        publishStatusNotification(true)
    }

    /** The permission dialog answers later; keep the WebUI switch in step. */
    private fun publishStatusNotification(enabled: Boolean) {
        if (!::webView.isInitialized || isDestroyed) return
        webView.post {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('abp:status-notification', {detail: {enabled: $enabled}}))",
                null,
            )
        }
    }

    /**
     * Foreground-only, permission-free view of the system Private DNS setting.
     * The callback is removed in `onStop`, so nothing watches the network in the
     * background; `onPageFinished` re-reads it once for a freshly loaded page.
     */
    private fun registerPrivateDnsWatch() {
        if (networkCallback != null) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                publishPrivateDns(linkProperties)
            }

            override fun onLost(network: Network) {
                publishPrivateDns(null)
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: Exception) {
            // No default network yet; the page-finished refresh still reports it.
        }
    }

    private fun unregisterPrivateDnsWatch() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
            // Already gone or the manager is unavailable during teardown.
        }
    }

    private fun currentLinkProperties(): LinkProperties? {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            manager.activeNetwork?.let { manager.getLinkProperties(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun publishPrivateDns(linkProperties: LinkProperties?, force: Boolean = false) {
        if (!::webView.isInitialized || isDestroyed) return
        val active = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            linkProperties?.isPrivateDnsActive == true
        val server = if (active) linkProperties?.privateDnsServerName.orEmpty() else ""
        val mode = when {
            !active -> "off"
            server.isNotEmpty() -> "hostname"
            else -> "opportunistic"
        }
        val payload = JSONObject()
            .put("active", active)
            .put("mode", mode)
            .put("server", server)
            .toString()
        if (!force && payload == lastPrivateDnsPayload) return
        lastPrivateDnsPayload = payload
        val nextState = PrivateDnsState(active = active, mode = mode, server = server)
        webView.post {
            if (isDestroyed) return@post
            privateDnsState = nextState
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('abp:private-dns', {detail: JSON.parse(${JSONObject.quote(payload)})}))",
                null,
            )
        }
    }

    /**
     * Runs the startup preflight off the UI thread and shows either the Compose
     * shell (with the preloaded WebUI) or the failure card for the exact state.
     * A retry cancels the previous load, which interrupts and kills its
     * blocking `su` child, and the generation token keeps a superseded
     * coroutine from touching the UI.
     */
    private fun load(showWaitingImmediately: Boolean = false) {
        loadJob?.cancel()
        waitingJob?.cancel()
        val generation = ++loadGeneration
        if (showWaitingImmediately) {
            startupState = StartupUiState.Waiting
        } else {
            startupState = StartupUiState.Blank
            // Delay showing the "waiting for Root" card so already-granted cold
            // starts go straight into the app without a brief flash.
            waitingJob = scope.launch {
                delay(WAITING_CARD_DELAY_MS)
                if (generation == loadGeneration) {
                    startupState = StartupUiState.Waiting
                }
            }
        }
        loadJob = scope.launch {
            val result = try {
                runInterruptible(Dispatchers.IO) { preflight.run() }
            } catch (_: CancellationException) {
                // Superseded or destroyed; the newer load owns the card.
                return@launch
            }
            if (generation != loadGeneration) return@launch
            waitingJob?.cancel()
            when (result) {
                is StartupResult.Ready -> showApp(result.html)
                is StartupResult.Failure -> startupState = StartupUiState.Failed(result.reason)
                StartupResult.Cancelled -> Unit
            }
        }
    }

    private fun showApp(html: ByteArray) {
        webView.loadDataWithBaseURL(
            "${WebAssetPath.ORIGIN}/",
            String(html, Charsets.UTF_8),
            "text/html",
            "UTF-8",
            null,
        )
        startupState = StartupUiState.Ready
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun createWebView(): WebView = WebView(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            mediaPlaybackRequiresUserGesture = true
        }
        bridge = KsuBridge(this).also { addJavascriptInterface(it, "ksu") }
        webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (request.url.scheme == "data") return null
                appIconResponse(request.url)?.let { return it }
                val path = WebAssetPath.normalize(request.url.toString()) ?: return refused()
                val bytes = webAssets.read(path) ?: return refused()
                return WebResourceResponse(
                    WebAssetPath.mimeType(path),
                    null,
                    200,
                    "OK",
                    mapOf("Cache-Control" to "no-store"),
                    ByteArrayInputStream(bytes),
                )
            }

            override fun onPageFinished(view: WebView, url: String) {
                publishPrivateDns(currentLinkProperties(), force = true)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (WebAssetPath.normalize(url) != null) return false
                RootShell.openExternal(url)
                return true
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    startupState = StartupUiState.Failed(StartupFailure.ASSET_LOAD_FAILED)
                }
            }
        }
    }

    /**
     * `/app-icon/<pkg>.png` for the standalone app's app lists. The package name
     * must pass the same validation as the bridge, and any lookup or render
     * failure is a plain 404 so a broken icon never breaks the page.
     */
    private fun appIconResponse(url: Uri): WebResourceResponse? {
        if (url.scheme != "https" || url.host != "adblockpro.local") return null
        val path = url.path ?: return null
        if (!path.startsWith(APP_ICON_PREFIX) || !path.endsWith(APP_ICON_SUFFIX)) return null
        val packageName = path.removePrefix(APP_ICON_PREFIX).removeSuffix(APP_ICON_SUFFIX)
        if (!PackageNames.isValid(packageName)) return refused()
        val bytes = renderAppIcon(packageName) ?: return refused()
        return WebResourceResponse(
            "image/png",
            null,
            200,
            "OK",
            mapOf("Cache-Control" to "max-age=3600"),
            ByteArrayInputStream(bytes),
        )
    }

    private fun renderAppIcon(packageName: String): ByteArray? = try {
        val icon = packageManager.getApplicationIcon(packageName)
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX)
        icon.draw(Canvas(bitmap))
        ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    } catch (_: Exception) {
        null
    }

    private fun refused() = WebResourceResponse(
        "text/plain",
        "utf-8",
        404,
        "Not Found",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
}

private const val APP_ICON_PREFIX = "/app-icon/"
private const val APP_ICON_SUFFIX = ".png"
private const val ICON_SIZE_PX = 96
private const val WAITING_CARD_DELAY_MS = 400L
