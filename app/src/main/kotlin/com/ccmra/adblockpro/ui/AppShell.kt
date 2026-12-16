package com.ccmra.adblockpro.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ccmra.adblockpro.data.ActionResult
import com.ccmra.adblockpro.data.AppControlClient
import com.ccmra.adblockpro.data.RootModuleClient
import com.ccmra.adblockpro.data.Snapshot
import kotlinx.coroutines.launch

enum class AppDestination(
    val label: String,
    val icon: ImageVector,
) {
    Overview("总览", Icons.Rounded.Home),
    LiveLog("实时查询", Icons.Rounded.Search),
    WebUi("完整面板", Icons.Rounded.Settings),
}

@Composable
fun AppShell(
    webView: WebView,
    rootClient: RootModuleClient,
    appControl: AppControlClient,
    privateDnsState: PrivateDnsState,
    isForeground: Boolean,
    onStateMutated: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var destination by rememberSaveable { mutableStateOf(AppDestination.Overview) }
    var selectedAppUid by rememberSaveable { mutableStateOf<Int?>(null) }

    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var overviewLoading by remember { mutableStateOf(false) }
    var busyAction by remember { mutableStateOf<String?>(null) }
    var appsCatalog by remember { mutableStateOf(InstalledAppsCatalog()) }
    var overviewReloadNonce by remember { mutableIntStateOf(0) }

    fun runOverviewAction(label: String, action: suspend () -> ActionResult) {
        if (busyAction != null) return
        scope.launch {
            busyAction = label
            try {
                val result = action()
                if (result.message.isNotBlank()) {
                    snackbarHostState.showSnackbar(result.message)
                }
                overviewLoading = true
                try {
                    snapshot = rootClient.snapshot()
                } finally {
                    overviewLoading = false
                }
                onStateMutated()
            } finally {
                busyAction = null
            }
        }
    }

    LaunchedEffect(Unit) {
        appsCatalog = loadInstalledAppsCatalog(context)
    }

    LaunchedEffect(destination, isForeground, overviewReloadNonce) {
        if (destination == AppDestination.Overview && isForeground) {
            overviewLoading = true
            try {
                snapshot = rootClient.snapshot()
            } finally {
                overviewLoading = false
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp || maxHeight < 480.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        for (item in AppDestination.entries) {
                            NavigationBarItem(
                                selected = destination == item,
                                onClick = { destination = item },
                                icon = {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = item.label,
                                    )
                                },
                                label = { Text(text = item.label) },
                            )
                        }
                    }
                }
            },
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        for (item in AppDestination.entries) {
                            NavigationRailItem(
                                selected = destination == item,
                                onClick = { destination = item },
                                icon = {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = item.label,
                                    )
                                },
                                label = { Text(text = item.label) },
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    // Keep the single WebView instance mounted across tab switches
                    // so open dialogs, scroll position and JS state are never lost.
                    WebViewHost(
                        webView = webView,
                        visible = destination == AppDestination.WebUi,
                        modifier = Modifier.fillMaxSize(),
                    )

                    when (destination) {
                        AppDestination.Overview -> OverviewScreen(
                            snapshot = snapshot,
                            isLoading = overviewLoading,
                            busyAction = busyAction,
                            privateDnsState = privateDnsState,
                            onRefresh = { overviewReloadNonce++ },
                            onToggleTakeover = { enabled ->
                                runOverviewAction(if (enabled) "正在开启接管…" else "正在暂停接管…") {
                                    rootClient.setTakeover(enabled)
                                }
                            },
                            onToggleFiltering = { enabled ->
                                runOverviewAction(if (enabled) "正在开启过滤…" else "正在关闭过滤…") {
                                    rootClient.setFiltering(enabled)
                                }
                            },
                            onClearCache = {
                                runOverviewAction("正在清理缓存…") {
                                    rootClient.clearDnsCache()
                                }
                            },
                            onRestartCore = {
                                runOverviewAction("正在重启核心…") {
                                    rootClient.restartCore()
                                }
                            },
                            onDisablePrivateDns = {
                                runOverviewAction("正在关闭私人 DNS…") {
                                    rootClient.disablePrivateDns()
                                }
                            },
                            onOpenWebUi = { destination = AppDestination.WebUi },
                        )

                        AppDestination.LiveLog -> LiveQueryLogScreen(
                            appControl = appControl,
                            appsCatalog = appsCatalog,
                            selectedUid = selectedAppUid,
                            onSelectUid = { selectedAppUid = it },
                            isForeground = isForeground,
                        )

                        AppDestination.WebUi -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun WebViewHost(
    webView: WebView,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            webView.visibility = if (visible) View.VISIBLE else View.GONE
            webView
        },
        update = { view ->
            val target = if (visible) View.VISIBLE else View.GONE
            if (view.visibility != target) {
                view.visibility = target
            }
        },
        modifier = modifier,
    )
}
