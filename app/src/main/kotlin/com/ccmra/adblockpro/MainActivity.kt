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
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.ccmra.adblockpro.data.AppControlClient
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.notify.StatusNotificationManager
import com.ccmra.adblockpro.ui.AdBlockProApp
import com.ccmra.adblockpro.ui.UiPreferencesState
import com.ccmra.adblockpro.ui.UiPreferencesStore
import com.ccmra.adblockpro.ui.screens.OFFICIAL_SITE_URL
import com.ccmra.adblockpro.ui.screens.StartupGuideScreen
import com.ccmra.adblockpro.ui.screens.StartupGuideStage
import com.ccmra.adblockpro.ui.theme.AdBlockProTheme
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalIsDarkTheme
import com.ccmra.adblockpro.web.BundledWebAssets
import com.ccmra.adblockpro.web.RootManagerDetector
import com.ccmra.adblockpro.web.RootManagerInfo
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
    private val networkStateLock = Any()
    private var lastObservedNetworkHandle: Long? = null
    private var lastObservedTransportMask: Int? = null

    private var launchState by mutableStateOf<LaunchState>(LaunchState.SilentBoot)
    private var detectedManager by mutableStateOf<RootManagerInfo?>(null)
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
        detectedManager = RootManagerDetector.detect(this)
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
                    LaunchState.WaitingForRoot -> StartupGuideScreen(
                        stage = StartupGuideStage.WaitingForRoot,
                        detectedManager = detectedManager,
                        onPrimaryAction = {},
                        onOpenManager = { manager ->
                            if (!RootManagerDetector.openManager(this, manager)) {
                                detectedManager = RootManagerDetector.detect(this)
                            }
                        },
                        onOpenOfficialDocs = ::openOfficialSite,
                    )
                    is LaunchState.Failed -> StartupGuideScreen(
                        stage = StartupGuideStage.Failed(state.reason),
                        detectedManager = detectedManager,
                        onPrimaryAction = { startPreflight(showWaitingImmediately = true) },
                        onOpenManager = { manager ->
                            if (!RootManagerDetector.openManager(this, manager)) {
                                detectedManager = RootManagerDetector.detect(this)
                            }
                        },
                        onOpenOfficialDocs = ::openOfficialSite,
                    )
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
        if (launchState == LaunchState.Ready) {
            StatusNotificationManager.refresh(this)
            foregroundTick++
        } else {
            // Read-only PackageManager refresh only; never auto-trigger `su` on resume.
            detectedManager = RootManagerDetector.detect(this)
        }
    }

    override fun onStop() {
        unregisterPrivateDnsWatch()
        if (launchState == LaunchState.Ready) {
            AdBlockWidgetProvider.requestRefresh(this)
            StatusNotificationManager.refresh(this)
        }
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

    private fun openOfficialSite() {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_SITE_URL)))
        }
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
            override fun onAvailable(network: Network) {
                val caps = try {
                    manager.getNetworkCapabilities(network)
                } catch (_: Exception) {
                    null
                }
                maybeNotifyNetworkReset(network, caps)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                updatePrivateDns(network, linkProperties)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                maybeNotifyNetworkReset(network, networkCapabilities)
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
        synchronized(networkStateLock) {
            lastObservedNetworkHandle = null
            lastObservedTransportMask = null
        }
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    private fun maybeNotifyNetworkReset(network: Network, caps: NetworkCapabilities?) {
        val handle = network.networkHandle
        val transportMask = buildTransportMask(caps)
        val switched = synchronized(networkStateLock) {
            val prevHandle = lastObservedNetworkHandle
            val prevMask = lastObservedTransportMask
            lastObservedNetworkHandle = handle
            if (transportMask != null) {
                lastObservedTransportMask = transportMask
            }
            when {
                prevHandle == null -> false // Initial callback on registration; do not reset.
                prevHandle != handle -> true
                prevMask != null && transportMask != null && prevMask != transportMask -> true
                else -> false
            }
        }
        if (switched) {
            scope.launch(Dispatchers.IO) {
                AppControlClient.shared.notifyNetworkReset()
            }
        }
    }

    private fun buildTransportMask(caps: NetworkCapabilities?): Int? {
        if (caps == null) return null
        var mask = 0
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) mask = mask or 1
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mask = mask or 2
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) mask = mask or 4
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) mask = mask or 8
        return mask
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

private const val WAITING_CARD_DELAY_MS = 400L
