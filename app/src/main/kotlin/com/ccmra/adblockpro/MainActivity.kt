package com.ccmra.adblockpro

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Color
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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.ccmra.adblockpro.web.KsuBridge
import com.ccmra.adblockpro.web.ModuleWebAssets
import com.ccmra.adblockpro.web.RootShell
import com.ccmra.adblockpro.web.WebAssetPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * The app's only activity: an edge-to-edge WebView hosting the module's
 * `webroot/` UI from a virtual `https://adblockpro.local` origin, so ES modules
 * load without `file://` CORS errors. Every request is answered from the
 * module files through `su`; nothing goes to the network. It is exported solely
 * to carry the LAUNCHER intent filter and never reads incoming intents.
 */
class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private lateinit var emptyState: View
    private var bridge: KsuBridge? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val root = FrameLayout(this)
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

        load()
    }

    override fun onDestroy() {
        scope.cancel()
        bridge?.close()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    /** Shows the WebUI only once the module webroot is readable through `su`. */
    private fun load() {
        emptyState.visibility = View.GONE
        webView.visibility = View.GONE
        scope.launch {
            val htmlBytes = withContext(Dispatchers.IO) {
                ModuleWebAssets.read(WebAssetPath.INDEX)
            }
            if (htmlBytes == null) {
                showUnavailable()
                return@launch
            }
            emptyState.visibility = View.GONE
            webView.visibility = View.VISIBLE
            webView.loadDataWithBaseURL(
                "${WebAssetPath.ORIGIN}/",
                String(htmlBytes, Charsets.UTF_8),
                "text/html",
                "UTF-8",
                null,
            )
        }
    }

    private fun showUnavailable() {
        webView.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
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
                val path = WebAssetPath.normalize(request.url.toString()) ?: return refused()
                val bytes = ModuleWebAssets.read(path) ?: return refused()
                return WebResourceResponse(
                    WebAssetPath.mimeType(path),
                    null,
                    200,
                    "OK",
                    mapOf("Cache-Control" to "no-store"),
                    ByteArrayInputStream(bytes),
                )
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
                if (request.isForMainFrame) showUnavailable()
            }
        }
    }

    private fun createEmptyState(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        val padding = (32 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)

        addView(TextView(context).apply {
            text = getString(R.string.empty_title)
            textSize = 20f
            gravity = Gravity.CENTER
        })
        addView(TextView(context).apply {
            text = getString(R.string.empty_message)
            gravity = Gravity.CENTER
            val spacing = (12 * resources.displayMetrics.density).toInt()
            setPadding(0, spacing, 0, spacing)
        })
        addView(Button(context).apply {
            text = getString(R.string.empty_retry)
            setOnClickListener { load() }
        })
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
