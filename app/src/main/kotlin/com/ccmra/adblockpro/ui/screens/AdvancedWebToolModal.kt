package com.ccmra.adblockpro.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.web.BundledWebAssets
import com.ccmra.adblockpro.web.KsuBridge
import com.ccmra.adblockpro.web.PackageNames
import com.ccmra.adblockpro.web.RootShell
import com.ccmra.adblockpro.web.WebAssetPath
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Full-screen modal for deep legacy tools (Upstream DNS editor, AI analysis,
 * per-app exclusion list, config backup/restore, diagnostic archive export,
 * feedback submission).
 *
 * Importantly, this modal opens directly on the Settings (`manage`) view AND
 * hides the WebUI's bottom navigation bar / sidebar so a user NEVER sees two
 * bottom navigation bars stacked on top of each other.
 */
@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
@Composable
fun AdvancedWebToolModal(
    webAssets: BundledWebAssets,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalAppTokens.current
    BackHandler(onBack = onClose)

    val holder = remember(context) { WebToolHolder() }
    DisposableEffect(holder) {
        onDispose {
            holder.bridge?.close()
            holder.webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            holder.bridge = null
            holder.webView = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.canvas)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.navBar)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = tokens.onCanvas,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "高级工具箱",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onCanvas,
            )
        }

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    holder.webView = this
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
                    holder.bridge = KsuBridge(this).also { addJavascriptInterface(it, "ksu") }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            if (request.url.scheme == "data") return null
                            appIconResponse(ctx, request.url)?.let { return it }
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
                            // Hide WebUI's bottom bar and jump straight to Settings tools so
                            // there is never a double bottom bar.
                            view.evaluateJavascript(
                                """
                                (function(){
                                  var st = document.createElement('style');
                                  st.textContent = '.mobile-nav,.sidebar,.topbar{display:none!important} main,.page-shell{padding-bottom:24px!important}';
                                  document.head.appendChild(st);
                                  var btn = document.querySelector('[data-page="manage"]');
                                  if (btn) btn.click();
                                })();
                                """.trimIndent(),
                                null,
                            )
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            val url = request.url.toString()
                            if (WebAssetPath.normalize(url) != null) return false
                            RootShell.openExternal(url)
                            return true
                        }
                    }
                    val html = webAssets.read("index.html")
                    if (html != null) {
                        loadDataWithBaseURL(
                            "${WebAssetPath.ORIGIN}/",
                            String(html, Charsets.UTF_8),
                            "text/html",
                            "UTF-8",
                            null,
                        )
                    }
                }
            },
        )
    }
}

private class WebToolHolder {
    var webView: WebView? = null
    var bridge: KsuBridge? = null
}

private fun appIconResponse(context: android.content.Context, url: Uri): WebResourceResponse? {
    if (url.scheme != "https" || url.host != "adblockpro.local") return null
    val path = url.path ?: return null
    if (!path.startsWith("/app-icon/") || !path.endsWith(".png")) return null
    val pkg = path.removePrefix("/app-icon/").removeSuffix(".png")
    if (!PackageNames.isValid(pkg)) return refused()
    val bytes = try {
        val icon = context.packageManager.getApplicationIcon(pkg)
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 96, 96)
        icon.draw(Canvas(bitmap))
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    } catch (_: Exception) {
        null
    } ?: return refused()
    return WebResourceResponse(
        "image/png",
        null,
        200,
        "OK",
        mapOf("Cache-Control" to "max-age=3600"),
        ByteArrayInputStream(bytes),
    )
}

private fun refused() = WebResourceResponse(
    "text/plain",
    "utf-8",
    404,
    "Not Found",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
