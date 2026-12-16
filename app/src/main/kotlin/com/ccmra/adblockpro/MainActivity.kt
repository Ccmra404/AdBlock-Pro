package com.ccmra.adblockpro

import android.Manifest
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.ccmra.adblockpro.notify.StatusNotificationManager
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
 * The app's only activity: an edge-to-edge WebView hosting the WebUI bundled
 * in the APK's `assets/` (the repository `webroot/`) from a virtual
 * `https://adblockpro.local` origin, so ES modules load without `file://` CORS
 * errors. Every request is answered from the bundled assets through
 * [BundledWebAssets]; nothing goes to the network. Root access is still
 * required by [StartupPreflight] and the `window.ksu` bridge. It is exported
 * solely to carry the LAUNCHER intent filter and never reads incoming intents.
 */
class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private lateinit var emptyState: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptyMessage: TextView
    private lateinit var emptyRetry: Button
    private lateinit var emptyProgress: ProgressBar
    private var loadJob: Job? = null
    private var waitingJob: Job? = null
    private var loadGeneration = 0
    private lateinit var webAssets: BundledWebAssets
    private lateinit var preflight: StartupPreflight
    private var bridge: KsuBridge? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastPrivateDnsPayload: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

        val root = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.app_background))
        }
        webAssets = BundledWebAssets(assets)
        preflight = StartupPreflight(readAsset = webAssets::read)
        webView = createWebView()
        emptyState = createEmptyState()
        root.addView(webView, matchParent())
        root.addView(emptyState, matchParent())
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // The WebUI and both bars share the system light/dark setting, so the
        // status and navigation bars never show a mismatched block.
        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }

        load(showWaitingImmediately = false)
    }

    override fun onStart() {
        super.onStart()
        // Re-arm on every foreground entry: the page may have reloaded while away.
        lastPrivateDnsPayload = null
        registerPrivateDnsWatch()
        // The optional card follows the app open, and costs no root call when off.
        StatusNotificationManager.refresh(this)
    }

    override fun onStop() {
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
        webView.post {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('abp:private-dns', {detail: JSON.parse(${JSONObject.quote(payload)})}))",
                null,
            )
        }
    }

    /**
     * Runs the startup preflight off the UI thread and shows either the WebUI or
     * the failure card for the exact state. A retry cancels the previous load,
     * which interrupts and kills its blocking `su` child, and the generation
     * token keeps a superseded coroutine from touching the UI.
     */
    private fun load(showWaitingImmediately: Boolean = false) {
        loadJob?.cancel()
        waitingJob?.cancel()
        val generation = ++loadGeneration
        if (showWaitingImmediately) {
            showWaiting()
        } else {
            webView.visibility = View.GONE
            emptyState.visibility = View.GONE
            // Delay showing the "waiting for Root" card so already-granted cold
            // starts go straight into the WebUI without a brief flash.
            waitingJob = scope.launch {
                delay(WAITING_CARD_DELAY_MS)
                if (generation == loadGeneration) showWaiting()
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
                is StartupResult.Ready -> showWebUi(result.html)
                is StartupResult.Failure -> showFailure(result.reason)
                StartupResult.Cancelled -> Unit
            }
        }
    }

    /**
     * The first `su` call raises the Magisk / KernelSU prompt, so the card stays
     * visible with a spinner instead of a blank screen while the user decides.
     */
    private fun showWaiting() {
        webView.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        emptyTitle.text = getString(R.string.startup_waiting_title)
        emptyMessage.text = getString(R.string.startup_waiting_message)
        emptyProgress.visibility = View.VISIBLE
        emptyRetry.visibility = View.INVISIBLE
        emptyRetry.isEnabled = false
    }

    private fun showFailure(failure: StartupFailure) {
        val (message, action) = when (failure) {
            StartupFailure.ROOT_TIMEOUT ->
                R.string.startup_root_timeout_message to R.string.startup_root_timeout_action
            StartupFailure.ROOT_DENIED ->
                R.string.startup_root_denied_message to R.string.startup_root_denied_action
            StartupFailure.MODULE_UNAVAILABLE ->
                R.string.startup_module_unavailable_message to R.string.startup_module_unavailable_action
            StartupFailure.MODULE_PENDING_REBOOT ->
                R.string.startup_module_pending_reboot_message to R.string.startup_module_pending_reboot_action
            StartupFailure.ASSET_LOAD_FAILED ->
                R.string.startup_asset_load_failed_message to R.string.startup_asset_load_failed_action
        }
        webView.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        emptyTitle.text = getString(R.string.empty_title)
        emptyMessage.text = getString(message)
        emptyProgress.visibility = View.GONE
        emptyRetry.text = getString(action)
        emptyRetry.visibility = View.VISIBLE
        emptyRetry.isEnabled = true
    }

    private fun showWebUi(html: ByteArray) {
        emptyState.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadDataWithBaseURL(
            "${WebAssetPath.ORIGIN}/",
            String(html, Charsets.UTF_8),
            "text/html",
            "UTF-8",
            null,
        )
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
                if (request.isForMainFrame) showFailure(StartupFailure.ASSET_LOAD_FAILED)
            }
        }
    }

    private fun createEmptyState(): View {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bgColor = getColor(R.color.app_background)
        val cardColor = Color.parseColor(if (night) "#17171A" else "#FFFFFF")
        val borderColor = Color.parseColor(if (night) "#1FFFFFFF" else "#0F000000")
        val badgeColor = Color.parseColor(if (night) "#242429" else "#F0F1F4")
        val titleColor = Color.parseColor(if (night) "#F5F5F7" else "#111113")
        val bodyColor = Color.parseColor(if (night) "#A1A1AA" else "#5F6368")
        val btnBg = Color.parseColor(if (night) "#F5F5F7" else "#111113")
        val btnText = Color.parseColor(if (night) "#111113" else "#FFFFFF")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(32), dp(28), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * d
                setColor(cardColor)
                setStroke(dp(1).coerceAtLeast(1), borderColor)
            }

            addView(FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(badgeColor)
                }
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_tile)
                    imageTintList = ColorStateList.valueOf(titleColor)
                    val iconSize = dp(28)
                    layoutParams = FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
                })
                layoutParams = LinearLayout.LayoutParams(dp(60), dp(60)).apply {
                    bottomMargin = dp(20)
                }
            })

            emptyTitle = TextView(context).apply {
                text = getString(R.string.startup_waiting_title)
                textSize = 19f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(titleColor)
                gravity = Gravity.CENTER
            }
            addView(emptyTitle)

            emptyMessage = TextView(context).apply {
                text = getString(R.string.startup_waiting_message)
                textSize = 14f
                setTextColor(bodyColor)
                setLineSpacing(0f, 1.45f)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(24)
                }
            }
            addView(emptyMessage)

            // Only the waiting state shows the spinner; the button takes its
            // place for the four failure states.
            emptyProgress = ProgressBar(
                context,
                null,
                android.R.attr.progressBarStyleSmall,
            ).apply {
                indeterminateTintList = ColorStateList.valueOf(bodyColor)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    bottomMargin = dp(20)
                }
            }
            addView(emptyProgress)

            emptyRetry = Button(context).apply {
                text = getString(R.string.empty_retry)
                textSize = 15f
                isAllCaps = false
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(btnText)
                stateListAnimator = null
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 24f * d
                    setColor(btnBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(48),
                )
                setOnClickListener { load(showWaitingImmediately = true) }
            }
            addView(emptyRetry)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(bgColor)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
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

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
}

private const val APP_ICON_PREFIX = "/app-icon/"
private const val APP_ICON_SUFFIX = ".png"
private const val ICON_SIZE_PX = 96
private const val WAITING_CARD_DELAY_MS = 400L
