package com.ccmra.adblockpro

import android.Manifest
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.notify.StatusNotificationManager
import com.ccmra.adblockpro.ui.AdBlockProApp
import com.ccmra.adblockpro.ui.UiPreferencesState
import com.ccmra.adblockpro.ui.UiPreferencesStore
import com.ccmra.adblockpro.ui.theme.AdBlockProTheme
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalIsDarkTheme
import com.ccmra.adblockpro.web.BundledWebAssets
import com.ccmra.adblockpro.web.StartupFailure
import com.ccmra.adblockpro.web.StartupPreflight
import com.ccmra.adblockpro.web.StartupResult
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

private sealed interface LaunchState {
    data object SilentBoot : LaunchState
    data object WaitingForRoot : LaunchState
    data object Ready : LaunchState
    data class Failed(val reason: StartupFailure) : LaunchState
}

/**
 * Native Jetpack Compose entry activity supporting dual themes
 * (HyperOS Miuix + Android Native Material 3) and full-size responsive layouts.
 */
class MainActivity : ComponentActivity() {

    private lateinit var webAssets: BundledWebAssets
    private lateinit var preflight: StartupPreflight
    private val repository = AppRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var loadJob: Job? = null
    private var waitingJob: Job? = null
    private var loadGeneration = 0
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var launchState by mutableStateOf<LaunchState>(LaunchState.SilentBoot)
    private var uiPrefs by mutableStateOf(UiPreferencesState())
    private var statusNotificationEnabled by mutableStateOf(false)
    private var privateDnsMode by mutableStateOf<String?>(null)
    private var hasIpv6Dns by mutableStateOf(false)
    private var foregroundTick by mutableIntStateOf(0)

    private val statusNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                enableStatusNotification()
            } else {
                StatusNotificationManager.cancel(this)
                statusNotificationEnabled = false
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        webAssets = BundledWebAssets(assets)
        preflight = StartupPreflight(readAsset = webAssets::read)
        uiPrefs = UiPreferencesStore.read(this)
        statusNotificationEnabled = StatusNotificationManager.isEnabled(this) &&
            StatusNotificationManager.hasPermission(this)

        setContent {
            AdBlockProTheme(prefs = uiPrefs) {
                val isDark = LocalIsDarkTheme.current
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !isDark
                        isAppearanceLightNavigationBars = !isDark
                    }
                }

                when (val state = launchState) {
                    LaunchState.SilentBoot -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LocalAppTokens.current.canvas),
                    )
                    LaunchState.WaitingForRoot -> StartupStatusCard(
                        title = getString(R.string.startup_waiting_title),
                        message = getString(R.string.startup_waiting_message),
                        loading = true,
                        actionLabel = null,
                        onAction = {},
                    )
                    is LaunchState.Failed -> {
                        val titleRes = when (state.reason) {
                            StartupFailure.ROOT_TIMEOUT -> R.string.startup_root_timeout_title
                            StartupFailure.ROOT_DENIED -> R.string.startup_root_denied_title
                            StartupFailure.MODULE_UNAVAILABLE -> R.string.startup_module_unavailable_title
                            StartupFailure.MODULE_PENDING_REBOOT -> R.string.startup_module_pending_reboot_title
                            StartupFailure.ASSET_LOAD_FAILED -> R.string.startup_asset_load_failed_title
                        }
                        val (msgRes, actRes) = when (state.reason) {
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
                        val steps = if (state.reason == StartupFailure.ROOT_DENIED) {
                            listOf(
                                "打开 Magisk / KernelSU / APatch → 超级用户",
                                "找到 AdBlock Pro 并开启 Root 授权",
                                "若启用了 Zygisk Next 或隐藏列表，授权后请先强行停止再重开",
                            )
                        } else {
                            emptyList()
                        }
                        val showAppInfo = state.reason == StartupFailure.ROOT_DENIED ||
                            state.reason == StartupFailure.ROOT_TIMEOUT
                        StartupStatusCard(
                            title = getString(titleRes),
                            message = getString(msgRes),
                            steps = steps,
                            loading = false,
                            actionLabel = getString(actRes),
                            onAction = { startPreflight(showWaitingImmediately = true) },
                            secondaryLabel = if (showAppInfo) getString(R.string.startup_open_app_info) else null,
                            onSecondaryAction = if (showAppInfo) {
                                {
                                    runCatching {
                                        startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", packageName, null)
                                            },
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                    LaunchState.Ready -> AdBlockProApp(
                        repository = repository,
                        prefs = uiPrefs,
                        statusNotificationEnabled = statusNotificationEnabled,
                        privateDnsOverrideMode = privateDnsMode,
                        hasIpv6Dns = hasIpv6Dns,
                        foregroundTick = foregroundTick,
                        onUpdatePrefs = { updated ->
                            uiPrefs = updated
                            UiPreferencesStore.write(this, updated)
                        },
                        onToggleStatusNotification = ::handleStatusNotificationToggle,
                        onRefreshPrivateDns = {
                            privateDnsMode = null
                            refreshActiveNetwork()
                        },
                    )
                }
            }
        }

        startPreflight(showWaitingImmediately = false)
    }

    override fun onStart() {
        super.onStart()
        registerPrivateDnsWatch()
        refreshActiveNetwork()
        statusNotificationEnabled = StatusNotificationManager.isEnabled(this) &&
            StatusNotificationManager.hasPermission(this)
        StatusNotificationManager.refresh(this)
        if (launchState == LaunchState.Ready) {
            foregroundTick++
        }
    }

    override fun onStop() {
        unregisterPrivateDnsWatch()
        AdBlockWidgetProvider.requestRefresh(this)
        StatusNotificationManager.refresh(this)
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Kept public for both native Settings and the Advanced WebView modal's KsuBridge. */
    fun requestStatusNotificationPermission() {
        if (StatusNotificationManager.hasPermission(this)) {
            enableStatusNotification()
            return
        }
        statusNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun handleStatusNotificationToggle(enabled: Boolean) {
        if (!enabled) {
            StatusNotificationManager.cancel(this)
            statusNotificationEnabled = false
            return
        }
        requestStatusNotificationPermission()
    }

    private fun enableStatusNotification() {
        StatusNotificationManager.setEnabled(this, true)
        StatusNotificationManager.refresh(this)
        statusNotificationEnabled = true
    }

    private fun startPreflight(showWaitingImmediately: Boolean) {
        loadJob?.cancel()
        waitingJob?.cancel()
        val generation = ++loadGeneration
        if (showWaitingImmediately) {
            launchState = LaunchState.WaitingForRoot
        } else {
            launchState = LaunchState.SilentBoot
            waitingJob = scope.launch {
                delay(WAITING_CARD_DELAY_MS)
                if (generation == loadGeneration && launchState == LaunchState.SilentBoot) {
                    launchState = LaunchState.WaitingForRoot
                }
            }
        }
        loadJob = scope.launch {
            val result = try {
                runInterruptible(Dispatchers.IO) { preflight.run() }
            } catch (_: CancellationException) {
                return@launch
            }
            if (generation != loadGeneration) return@launch
            waitingJob?.cancel()
            launchState = when (result) {
                is StartupResult.Ready -> LaunchState.Ready
                is StartupResult.Failure -> LaunchState.Failed(result.reason)
                StartupResult.Cancelled -> launchState
            }
        }
    }

    private fun registerPrivateDnsWatch() {
        if (networkCallback != null) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                updatePrivateDns(network, linkProperties)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val props = try {
                    manager.getLinkProperties(network)
                } catch (_: Exception) {
                    null
                }
                updatePrivateDns(network, props, networkCapabilities)
            }

            override fun onLost(network: Network) {
                refreshActiveNetwork()
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: Exception) {
            // No default network yet.
        }
    }

    private fun unregisterPrivateDnsWatch() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    private fun refreshActiveNetwork() {
        val manager = getSystemService(ConnectivityManager::class.java)
        val network = try {
            manager?.activeNetwork
        } catch (_: Exception) {
            null
        }
        val props = try {
            network?.let { manager?.getLinkProperties(it) }
        } catch (_: Exception) {
            null
        }
        updatePrivateDns(network, props)
    }

    private fun updatePrivateDns(
        network: Network?,
        linkProperties: LinkProperties?,
        capsOverride: NetworkCapabilities? = null,
    ) {
        if (linkProperties == null) {
            runOnUiThread {
                privateDnsMode = null
                hasIpv6Dns = false
            }
            return
        }
        val active = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            linkProperties.isPrivateDnsActive
        val server = if (active) linkProperties.privateDnsServerName.orEmpty() else ""
        val mode = when {
            !active -> "off"
            server.isNotEmpty() -> server
            else -> "opportunistic"
        }
        val caps = capsOverride ?: try {
            network?.let { getSystemService(ConnectivityManager::class.java)?.getNetworkCapabilities(it) }
        } catch (_: Exception) {
            null
        }
        val isVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val v6Dns = !isVpn && linkProperties.dnsServers.any {
            it is java.net.Inet6Address && !it.isLoopbackAddress && !it.isAnyLocalAddress
        }
        runOnUiThread {
            privateDnsMode = mode
            hasIpv6Dns = v6Dns
        }
    }
}

@Composable
private fun StartupStatusCard(
    title: String,
    message: String,
    loading: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
    steps: List<String> = emptyList(),
    secondaryLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val tokens = LocalAppTokens.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.canvas)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        DualCard(
            modifier = Modifier.widthIn(max = 400.dp),
            cornerRadius = 26.dp,
            insidePadding = PaddingValues(horizontal = 24.dp, vertical = 26.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(tokens.accentContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tile),
                        contentDescription = null,
                        tint = tokens.onAccentContainer,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = tokens.onCanvas,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.onCanvasSecondary,
                    textAlign = TextAlign.Center,
                )
                if (steps.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        steps.forEachIndexed { idx, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(tokens.accentContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = (idx + 1).toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = tokens.onAccentContainer,
                                    )
                                }
                                Text(
                                    text = step,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = tokens.accent,
                    )
                } else if (!actionLabel.isNullOrBlank()) {
                    DualPrimaryButton(
                        text = actionLabel,
                        onClick = onAction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!secondaryLabel.isNullOrBlank() && onSecondaryAction != null) {
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = onSecondaryAction) {
                            Text(
                                text = secondaryLabel,
                                color = tokens.onCanvasSecondary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val WAITING_CARD_DELAY_MS = 400L
