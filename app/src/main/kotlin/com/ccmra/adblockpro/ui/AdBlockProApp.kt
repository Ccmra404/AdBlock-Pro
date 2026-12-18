package com.ccmra.adblockpro.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.IconButton
import androidx.compose.ui.res.painterResource
import com.ccmra.adblockpro.R
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.ActionResult
import com.ccmra.adblockpro.data.AiAnalysisItem
import com.ccmra.adblockpro.data.AiConfigState
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.data.BundledCompanionUpdate
import com.ccmra.adblockpro.data.DnsPolicyInfo
import com.ccmra.adblockpro.data.DomainCheckResult
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.NoticeItem
import com.ccmra.adblockpro.data.ObservationDomain
import com.ccmra.adblockpro.data.OperationLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.data.RuleCatalog
import com.ccmra.adblockpro.data.RuleSourcesSnapshot
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.data.TopDomainStat
import com.ccmra.adblockpro.data.UpdateCheckResult
import com.ccmra.adblockpro.ui.screens.AiSettingsModal
import com.ccmra.adblockpro.ui.screens.AppFilterModal
import com.ccmra.adblockpro.ui.screens.BackupRestoreModal
import com.ccmra.adblockpro.ui.screens.DnsUpstreamModal
import com.ccmra.adblockpro.ui.screens.FeedbackModal
import com.ccmra.adblockpro.ui.screens.HeroStateTone
import com.ccmra.adblockpro.ui.screens.HomeScreen
import com.ccmra.adblockpro.ui.screens.LogsScreen
import com.ccmra.adblockpro.ui.screens.ObserveAndListsScreen
import com.ccmra.adblockpro.ui.screens.RulesScreen
import com.ccmra.adblockpro.ui.screens.SettingsScreen
import com.ccmra.adblockpro.ui.screens.TrustedWifiModal
import com.ccmra.adblockpro.ui.screens.resolveHeroSummary
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalIsDarkTheme
import com.ccmra.adblockpro.ui.theme.LocalModalSnackbarHostState
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.PulsingStatusDot
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.ui.theme.springClickable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationItem as MiuixNavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils

@Composable
fun AdBlockProApp(
    repository: AppRepository,
    prefs: UiPreferencesState,
    statusNotificationEnabled: Boolean,
    privateDnsOverrideMode: String?,
    hasIpv6Dns: Boolean = false,
    foregroundTick: Int = 0,
    onUpdatePrefs: (UiPreferencesState) -> Unit,
    onToggleStatusNotification: (Boolean) -> Unit,
    onRefreshPrivateDns: () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val saveableStateHolder = rememberSaveableStateHolder()
    val tokens = LocalAppTokens.current
    val uiStyle = LocalUiStyle.current
    val latestPrivateDnsOverride by rememberUpdatedState(privateDnsOverrideMode)

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var topBlockedDomains by remember { mutableStateOf<List<TopDomainStat>>(emptyList()) }
    var overviewLoading by remember { mutableStateOf(true) }
    var busyAction by remember { mutableStateOf<String?>(null) }

    // Cancellable single-flight jobs for race-free refreshes
    val overviewJob = remember { mutableStateOf<Job?>(null) }
    val queryLogJob = remember { mutableStateOf<Job?>(null) }
    val logDetailJob = remember { mutableStateOf<Job?>(null) }
    val catalogJob = remember { mutableStateOf<Job?>(null) }

    // Rules & Online Catalog
    var sourcesSnapshot by remember { mutableStateOf(RuleSourcesSnapshot()) }
    var catalog by remember { mutableStateOf<RuleCatalog?>(null) }
    var catalogLoading by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var catalogAutoRefreshed by remember { mutableStateOf(false) }
    var updatingRules by remember { mutableStateOf(false) }
    var updateProgressLog by remember { mutableStateOf("") }
    var domainCheckResult by remember { mutableStateOf<DomainCheckResult?>(null) }
    var domainCheckLoading by remember { mutableStateOf(false) }

    // Lists & Domain Observation + AI Analysis
    var queryLogResult by remember { mutableStateOf<QueryLogResult?>(null) }
    var queryLogEnabled by remember { mutableStateOf<Boolean?>(null) }
    var queryLoading by remember { mutableStateOf(false) }
    var selectedUid by rememberSaveable { mutableStateOf<Int?>(null) }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var observationRunning by remember { mutableStateOf(false) }
    var observationStatus by remember { mutableStateOf("") }
    var observationResults by remember { mutableStateOf<List<ObservationDomain>>(emptyList()) }
    var observationTruncated by remember { mutableStateOf(false) }
    var observationError by remember { mutableStateOf<String?>(null) }
    var aiRunning by remember { mutableStateOf(false) }
    var aiStatus by remember { mutableStateOf("") }
    var aiMode by remember { mutableStateOf("analyze") }
    var aiResults by remember { mutableStateOf<List<AiAnalysisItem>>(emptyList()) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var pendingAiConfirm by remember { mutableStateOf<Triple<List<String>, Boolean, AiConfigState>?>(null) }
    var blacklist by remember { mutableStateOf<List<String>>(emptyList()) }
    var whitelist by remember { mutableStateOf<List<String>>(emptyList()) }
    var personalListsError by remember { mutableStateOf<String?>(null) }
    var sharedRules by remember { mutableStateOf<List<String>>(emptyList()) }
    var sharedRulesError by remember { mutableStateOf<String?>(null) }
    var openSharedRulesTrigger by remember { mutableIntStateOf(0) }

    // Settings
    var dnsPolicy by remember { mutableStateOf<DnsPolicyInfo?>(null) }
    var dnsPolicyLoading by remember { mutableStateOf(false) }
    var activeWebTool by remember { mutableStateOf<WebToolSection?>(null) }

    // Logs
    var logs by remember { mutableStateOf<List<OperationLogEntry>>(emptyList()) }
    var logsLoading by remember { mutableStateOf(false) }
    var logsError by remember { mutableStateOf<String?>(null) }
    var logDetailTitle by remember { mutableStateOf<String?>(null) }
    var logDetailBody by remember { mutableStateOf<String?>(null) }

    // Notices, Diagnostics & Update Check
    var notices by remember { mutableStateOf<List<NoticeItem>>(emptyList()) }
    var noticesError by remember { mutableStateOf<String?>(null) }
    var noticesLoading by remember { mutableStateOf(false) }
    var noticeActionBusy by remember { mutableStateOf(false) }
    var showNoticesDialog by remember { mutableStateOf(false) }
    var noticeAutoOpened by remember { mutableStateOf(false) }
    var activeNoticeIndex by remember { mutableIntStateOf(0) }
    var diagnoseRunning by remember { mutableStateOf(false) }
    var diagnoseOutput by remember { mutableStateOf<String?>(null) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var availableRemoteVersion by remember { mutableStateOf(UiPreferencesStore.readCachedRemoteVersion(context)) }
    var bundledCompanionUpdate by remember { mutableStateOf<BundledCompanionUpdate?>(null) }

    LaunchedEffect(Unit, foregroundTick) {
        runCatching { repository.checkBundledCompanionUpdate(context) }.getOrNull()?.let {
            bundledCompanionUpdate = it
        }
    }

    LaunchedEffect(Unit) {
        if (!UiPreferencesStore.shouldCheckModuleUpdate(context)) return@LaunchedEffect
        val res = runCatching { repository.checkModuleUpdate() }.getOrNull() ?: return@LaunchedEffect
        if (res.ok) {
            val ver = if (res.hasUpdate) res.remoteVersion else ""
            availableRemoteVersion = ver
            UiPreferencesStore.writeUpdateCheckCache(context, ver)
        }
    }

    BackHandler(
        enabled = currentTab != MainTab.HOME &&
            activeWebTool == null &&
            !showNoticesDialog &&
            diagnoseOutput == null &&
            updateCheckResult == null &&
            pendingAiConfirm == null,
    ) {
        currentTab = MainTab.HOME
    }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun openExternalUrl(url: String) {
        if (!url.startsWith("https://")) return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            showMessage("无法打开外部链接")
        }
    }

    fun refreshOverview() {
        overviewJob.value?.cancel()
        overviewJob.value = scope.launch {
            overviewLoading = true
            try {
                val loaded = repository.loadSnapshot()
                val overrideMode = latestPrivateDnsOverride
                snapshot = if (!overrideMode.isNullOrBlank() && loaded.module != null) {
                    loaded.copy(module = loaded.module.copy(privateDnsMode = overrideMode))
                } else {
                    loaded
                }
            } finally {
                overviewLoading = false
            }
            // Refresh Top-N stats after releasing overviewLoading so slow fallback never blocks first paint.
            val top = runCatching { repository.loadTopDomains() }.getOrNull()
            if (top != null) {
                topBlockedDomains = top.blocked
            }
        }
    }

    fun refreshRules() {
        scope.launch {
            sourcesSnapshot = repository.loadRuleSources()
        }
    }

    fun loadCatalog(forceRefresh: Boolean, silent: Boolean = false) {
        catalogJob.value?.cancel()
        catalogJob.value = scope.launch {
            val prevRev = catalog?.revision ?: 0L
            if (!silent) {
                catalogLoading = true
                catalogError = null
            }
            try {
                val (loaded, err) = repository.loadRuleCatalog(refresh = forceRefresh)
                if (loaded != null) {
                    catalog = loaded
                    catalogError = null
                    if (forceRefresh) {
                        catalogAutoRefreshed = true
                        if (!silent) {
                            showMessage(
                                if (prevRev > 0L && loaded.revision > prevRev) "推荐目录已更新至修订 ${loaded.revision}"
                                else "推荐目录已是最新（修订 ${loaded.revision}）",
                            )
                        }
                    }
                } else if (!silent && err != null) {
                    catalogError = err
                }
            } finally {
                if (!silent) catalogLoading = false
            }
        }
    }

    fun openCatalogSequential() {
        if (catalogLoading) return
        catalogJob.value?.cancel()
        catalogJob.value = scope.launch {
            if (catalog == null) {
                catalogLoading = true
                catalogError = null
                try {
                    val (loaded, err) = repository.loadRuleCatalog(refresh = false)
                    if (loaded != null) catalog = loaded else catalogError = err
                } finally {
                    catalogLoading = false
                }
            }
            if (!catalogAutoRefreshed) {
                val (refreshed, _) = repository.loadRuleCatalog(refresh = true)
                if (refreshed != null) {
                    catalog = refreshed
                    catalogError = null
                    catalogAutoRefreshed = true
                }
            }
        }
    }

    fun refreshQueryLog(uid: Int? = selectedUid) {
        queryLogJob.value?.cancel()
        queryLogJob.value = scope.launch {
            queryLoading = true
            try {
                queryLogEnabled = repository.loadQueryLogEnabled()
                queryLogResult = repository.loadQueryLog(uid = uid, limit = 200)
            } finally {
                queryLoading = false
            }
        }
    }

    fun refreshPersonalLists() {
        scope.launch {
            val (b, w, err) = repository.loadPersonalLists()
            blacklist = b
            whitelist = w
            personalListsError = err
        }
    }

    fun refreshLogs() {
        scope.launch {
            logsLoading = true
            try {
                val (loaded, err) = repository.loadOperationLogs()
                logs = loaded
                logsError = err
            } finally {
                logsLoading = false
            }
        }
    }

    fun runAction(
        label: String,
        afterRefreshRules: Boolean = false,
        afterRefreshLists: Boolean = false,
        onAfterSuccess: (() -> Unit)? = null,
        block: suspend () -> ActionResult,
    ) {
        if (busyAction != null) return
        busyAction = label
        scope.launch {
            val res = try {
                block()
            } finally {
                busyAction = null
            }
            showMessage(res.message)
            if (res.ok) onAfterSuccess?.invoke()
            refreshOverview()
            if (afterRefreshRules) refreshRules()
            if (afterRefreshLists) refreshPersonalLists()
        }
    }

    fun startDiagnose() {
        if (diagnoseRunning || busyAction != null) return
        diagnoseOutput = "正在执行环境诊断…"
        diagnoseRunning = true
        scope.launch {
            val res = try {
                repository.runDiagnoseWithProgress { log -> diagnoseOutput = log }
            } finally {
                diagnoseRunning = false
            }
            if (!res.ok) showMessage(res.message)
            refreshOverview()
        }
    }

    LaunchedEffect(Unit) {
        launch {
            val (list, err) = repository.loadNotices(forceRefresh = false)
            notices = list
            noticesError = err
            if (err == null && !noticeAutoOpened && !showNoticesDialog) {
                val highIdx = list.indexOfFirst { it.isHighPriority }
                if (highIdx >= 0) {
                    noticeAutoOpened = true
                    activeNoticeIndex = highIdx
                    showNoticesDialog = true
                }
            }
        }
        launch { installedApps = repository.loadInstalledApps(context) }
    }

    LaunchedEffect(privateDnsOverrideMode) {
        val current = snapshot ?: return@LaunchedEffect
        val mod = current.module ?: return@LaunchedEffect
        if (!privateDnsOverrideMode.isNullOrBlank()) {
            snapshot = current.copy(module = mod.copy(privateDnsMode = privateDnsOverrideMode))
        }
    }

    LaunchedEffect(currentTab, foregroundTick) {
        when (currentTab) {
            MainTab.HOME -> refreshOverview()
            MainTab.RULES -> {
                refreshOverview()
                refreshRules()
            }
            MainTab.LISTS -> {
                refreshPersonalLists()
                refreshQueryLog(selectedUid)
            }
            MainTab.SETTINGS -> refreshOverview()
            MainTab.LOGS -> refreshLogs()
        }
    }

    val topBar: @Composable (Boolean) -> Unit = { applyStatusBarPadding ->
        val isDark = LocalIsDarkTheme.current
        val filteringOn = snapshot?.core?.filteringEnabled ?: snapshot?.module?.filteringEnabled ?: true
        val heroTone = resolveHeroSummary(snapshot, filteringOn, loading = overviewLoading).tone
        AppTopBar(
            statusTone = heroTone,
            unreadNotices = notices.size,
            isDark = isDark,
            applyStatusBarPadding = applyStatusBarPadding,
            onOpenNotices = {
                activeNoticeIndex = 0
                showNoticesDialog = true
                if (!noticesLoading) {
                    noticesLoading = true
                    scope.launch {
                        val (list, err) = repository.loadNotices(forceRefresh = true)
                        noticesLoading = false
                        if (err == null) {
                            notices = list
                            if (activeNoticeIndex >= list.size) activeNoticeIndex = 0
                        }
                        noticesError = err
                    }
                }
            },
            onQuickToggleStyle = {
                val next = if (prefs.style == UiStyle.MIUIX) UiStyle.MATERIAL else UiStyle.MIUIX
                onUpdatePrefs(prefs.copy(style = next))
                showMessage("已切换为「${next.label}」风格")
            },
            onQuickToggleTheme = {
                val next = if (isDark) ThemeMode.LIGHT else ThemeMode.DARK
                onUpdatePrefs(prefs.copy(themeMode = next))
            },
        )
    }

    val renderTabContent: @Composable (Modifier, Boolean) -> Unit = { contentMod, isWide ->
        AnimatedContent(
            targetState = currentTab,
            modifier = contentMod,
            transitionSpec = {
                (fadeIn(animationSpec = tween(200, easing = FastOutSlowInEasing)) +
                    slideInVertically(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        initialOffsetY = { it / 28 },
                    )) togetherWith fadeOut(animationSpec = tween(120))
            },
            label = "tabTransition",
        ) { targetTab ->
            saveableStateHolder.SaveableStateProvider(targetTab) {
                when (targetTab) {
                    MainTab.HOME -> HomeScreen(
                        snapshot = snapshot,
                        overviewLoading = overviewLoading,
                        hasIpv6Dns = hasIpv6Dns,
                        topBlocked = topBlockedDomains,
                        bundledCompanionUpdate = bundledCompanionUpdate,
                        busyAction = busyAction,
                        isWide = isWide,
                        onRefresh = ::refreshOverview,
                        onToggleFiltering = { enabled ->
                            runAction("filtering") { repository.setFiltering(enabled) }
                        },
                        onDisablePrivateDns = {
                            runAction("private_dns", onAfterSuccess = onRefreshPrivateDns) {
                                repository.disablePrivateDns()
                            }
                        },
                        onEnableIpv6Smart = {
                            runAction("ipv6_dns") { repository.setIpv6DnsMode("redirect") }
                        },
                        onInstallBundledCompanion = {
                            val script = bundledCompanionUpdate?.scriptPath.orEmpty()
                            if (script.isNotBlank()) {
                                runAction("install_companion") { repository.installBundledCompanion(script) }
                            }
                        },
                        onQuickAllowDomain = { domain ->
                            runAction("quick_allow_top", afterRefreshLists = true) {
                                repository.addPersonalDomain(isBlock = false, rawDomain = domain, applyNow = true)
                            }
                        },
                        onShowMessage = ::showMessage,
                        onRunDiagnose = ::startDiagnose,
                        onNavigateTab = { currentTab = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                    MainTab.RULES -> RulesScreen(
                        snapshot = snapshot,
                        sourcesSnapshot = sourcesSnapshot,
                        catalog = catalog,
                        catalogLoading = catalogLoading,
                        catalogError = catalogError,
                        updatingRules = updatingRules,
                        updateProgressLog = updateProgressLog,
                        domainCheckResult = domainCheckResult,
                        domainCheckLoading = domainCheckLoading,
                        busyAction = busyAction,
                        onOpenCatalog = ::openCatalogSequential,
                        onRefreshCatalog = { loadCatalog(forceRefresh = true, silent = false) },
                        onAddCustomSource = { url, name ->
                            runAction("add_source", afterRefreshRules = true) { repository.addCustomSource(url, name) }
                        },
                        onToggleSubscription = { sub, enabled ->
                            runAction("sub_toggle", afterRefreshRules = true) { repository.toggleSubscription(sub, enabled) }
                        },
                        onRenameSubscription = { sub, newName ->
                            runAction("sub_rename", afterRefreshRules = true) { repository.renameSubscription(sub, newName) }
                        },
                        onEditSubscriptionUrl = { oldUrl, newUrl ->
                            runAction("sub_edit_url", afterRefreshRules = true) { repository.editSubscriptionUrl(oldUrl, newUrl) }
                        },
                        onRemoveSubscription = { sub ->
                            runAction("sub_remove", afterRefreshRules = true) { repository.removeSubscription(sub) }
                        },
                        onUpdateRules = {
                            if (updatingRules || busyAction != null) return@RulesScreen
                            updatingRules = true
                            updateProgressLog = "正在拉取并校验规则订阅…"
                            scope.launch {
                                val res = try {
                                    repository.updateRulesWithProgress { log -> updateProgressLog = log }
                                } finally {
                                    updatingRules = false
                                }
                                showMessage(res.message)
                                refreshOverview()
                                refreshRules()
                            }
                        },
                        onCheckDomain = { domain ->
                            if (domainCheckLoading) return@RulesScreen
                            scope.launch {
                                domainCheckLoading = true
                                try {
                                    domainCheckResult = repository.checkDomain(domain)
                                } finally {
                                    domainCheckLoading = false
                                }
                            }
                        },
                        onQuickBlockDomain = { domain ->
                            runAction(
                                label = "quick_block",
                                afterRefreshLists = true,
                                onAfterSuccess = {
                                    scope.launch { domainCheckResult = repository.checkDomain(domain) }
                                },
                            ) {
                                repository.addPersonalDomain(isBlock = true, rawDomain = domain, applyNow = true)
                            }
                        },
                        onQuickAllowDomain = { domain ->
                            runAction(
                                label = "quick_allow",
                                afterRefreshLists = true,
                                onAfterSuccess = {
                                    scope.launch { domainCheckResult = repository.checkDomain(domain) }
                                },
                            ) {
                                repository.addPersonalDomain(isBlock = false, rawDomain = domain, applyNow = true)
                            }
                        },
                        onRollbackHistory = { entry ->
                            runAction("rollback", afterRefreshRules = true) { repository.rollbackHistory(entry.id) }
                        },
                        onCancelPendingAdd = { url ->
                            runAction("cancel_pending_add", afterRefreshRules = true) { repository.cancelPendingAdd(url) }
                        },
                        onCleanupPendingRemove = { url ->
                            runAction("cleanup_pending_rm", afterRefreshRules = true) { repository.cleanupPendingRemove(url) }
                        },
                        onOpenSharedRules = {
                            currentTab = MainTab.LISTS
                            openSharedRulesTrigger++
                        },
                        onShowMessage = ::showMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                    MainTab.LISTS -> ObserveAndListsScreen(
                        sniSupported = snapshot?.module?.sniSupported == true,
                        ipv6DnsMode = snapshot?.module?.ipv6DnsMode ?: "off",
                        queryLogResult = queryLogResult,
                        queryLogEnabled = queryLogEnabled,
                        queryLoading = queryLoading,
                        selectedUid = selectedUid,
                        installedApps = installedApps,
                        observationRunning = observationRunning,
                        observationStatus = observationStatus,
                        observationResults = observationResults,
                        observationTruncated = observationTruncated,
                        observationError = observationError,
                        aiRunning = aiRunning,
                        aiStatus = aiStatus,
                        aiMode = aiMode,
                        aiResults = aiResults,
                        aiError = aiError,
                        blacklist = blacklist,
                        whitelist = whitelist,
                        personalListsError = personalListsError,
                        sharedRules = sharedRules,
                        sharedRulesError = sharedRulesError,
                        openSharedRulesTrigger = openSharedRulesTrigger,
                        busyAction = busyAction,
                        onRefreshApps = {
                            scope.launch {
                                installedApps = repository.loadInstalledApps(context)
                                showMessage("已刷新应用列表（${installedApps.size} 个）")
                            }
                        },
                        onStartTimedObservation = { pkg, durationSec, sni ->
                            if (observationRunning || busyAction != null) return@ObserveAndListsScreen
                            observationRunning = true
                            observationError = null
                            observationTruncated = false
                            aiResults = emptyList()
                            aiError = null
                            observationStatus = "正在准备 $durationSec 秒域名观察并打开目标应用…"
                            scope.launch {
                                val res = try {
                                    repository.runObservationJob(
                                        durationSec = durationSec,
                                        packageName = pkg,
                                        sniEnabled = sni,
                                        onStatus = { observationStatus = it },
                                    )
                                } finally {
                                    observationRunning = false
                                }
                                observationResults = res.domains
                                observationTruncated = res.truncated
                                observationError = res.error
                                if (res.error == null) showMessage("观察完成，记录到 ${res.domains.size} 个域名")
                            }
                        },
                        onClearAppCache = { pkg, label ->
                            runAction("clear_app_cache") { repository.clearAppCache(pkg, label) }
                        },
                        onRequestAiAnalysis = { domains, falsePositive ->
                            if (aiRunning || busyAction != null) return@ObserveAndListsScreen
                            scope.launch {
                                val (cfg, err) = repository.loadAiConfig()
                                if (err != null) {
                                    showMessage(err)
                                    return@launch
                                }
                                if (cfg == null || !cfg.configured) {
                                    activeWebTool = WebToolSection.AI_SETTINGS
                                    showMessage("请先保存 AI 接口配置，再返回名单页分析")
                                    return@launch
                                }
                                pendingAiConfirm = Triple(domains.take(50), falsePositive, cfg)
                            }
                        },
                        onClearAiResults = {
                            aiResults = emptyList()
                            aiError = null
                        },
                        onOpenAiSettings = { activeWebTool = WebToolSection.AI_SETTINGS },
                        onBatchImportPersonal = { isBlock, domains ->
                            runAction("ai_import", afterRefreshLists = true) {
                                repository.importPersonalText(isBlock, domains.joinToString("\n"))
                            }
                        },
                        onSelectUid = { uid ->
                            selectedUid = uid
                            refreshQueryLog(uid)
                        },
                        onRefreshQueryLog = { refreshQueryLog(selectedUid) },
                        onToggleQueryLogEnabled = { enabled ->
                            if (busyAction != null) return@ObserveAndListsScreen
                            scope.launch {
                                busyAction = "querylog_toggle"
                                val res = try {
                                    repository.setQueryLogEnabled(enabled)
                                } finally {
                                    busyAction = null
                                }
                                showMessage(res.message)
                                refreshQueryLog(selectedUid)
                            }
                        },
                        onAddPersonalDomain = { isBlock, domain ->
                            runAction("personal_add", afterRefreshLists = true) {
                                repository.addPersonalDomain(isBlock, domain, applyNow = true)
                            }
                        },
                        onRemovePersonalDomain = { isBlock, domain ->
                            runAction("personal_rm", afterRefreshLists = true) {
                                repository.removePersonalDomain(isBlock, domain, applyNow = true)
                            }
                        },
                        onImportPersonalText = { targetBlock, text ->
                            runAction("import_personal", afterRefreshLists = true) {
                                repository.importPersonalText(targetBlock, text)
                            }
                        },
                        onExportPersonalRules = {
                            runAction("export_personal") { repository.exportPersonalRules() }
                        },
                        onOpenSharedRules = {
                            scope.launch {
                                val (list, err) = repository.loadSharedRules()
                                sharedRules = list
                                sharedRulesError = err
                            }
                        },
                        onSyncSharedRules = {
                            runAction("sync_shared") {
                                val res = repository.syncSharedRules()
                                if (res.ok) {
                                    val (list, err) = repository.loadSharedRules()
                                    sharedRules = list
                                    sharedRulesError = err
                                }
                                res
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    MainTab.SETTINGS -> SettingsScreen(
                        snapshot = snapshot,
                        prefs = prefs,
                        statusNotificationEnabled = statusNotificationEnabled,
                        dnsPolicy = dnsPolicy,
                        dnsPolicyLoading = dnsPolicyLoading,
                        busyAction = busyAction,
                        availableRemoteVersion = availableRemoteVersion,
                        bundledCompanionUpdate = bundledCompanionUpdate,
                        onChangeStyle = { style ->
                            onUpdatePrefs(prefs.copy(style = style))
                            showMessage("已切换为「${style.label}」风格")
                        },
                        onChangeThemeMode = { mode -> onUpdatePrefs(prefs.copy(themeMode = mode)) },
                        onChangeAccent = { accent -> onUpdatePrefs(prefs.copy(accent = accent)) },
                        onChangeFontScale = { scale -> onUpdatePrefs(prefs.copy(fontScale = scale)) },
                        onToggleTakeover = { enabled -> runAction("takeover") { repository.setTakeover(enabled) } },
                        onToggleVpnCompat = { enabled ->
                            runAction("vpn") { repository.setSimpleConfig("vpn-compat", enabled, "VPN/TUN 自动兼容") }
                        },
                        onToggleAutostart = { enabled ->
                            runAction("autostart") { repository.setSimpleConfig("autostart", enabled, "开机启动 DNS 核心") }
                        },
                        onToggleAutoUpdate = { enabled ->
                            runAction("auto_update") { repository.setSimpleConfig("auto-update", enabled, "每日更新规则") }
                        },
                        onToggleStatusNotification = onToggleStatusNotification,
                        onOpenDnsPolicy = {
                            scope.launch {
                                dnsPolicyLoading = true
                                try {
                                    dnsPolicy = repository.loadDnsPolicy(
                                        httpdnsBlocked = snapshot?.module?.httpdnsBlocked ?: false,
                                        ipv6DnsMode = snapshot?.module?.ipv6DnsMode ?: "off",
                                    )
                                } finally {
                                    dnsPolicyLoading = false
                                }
                            }
                        },
                        onSaveDnsPolicy = { updated ->
                            val prevHttpDns = snapshot?.module?.httpdnsBlocked ?: false
                            val prevIpv6 = snapshot?.module?.ipv6DnsMode ?: "off"
                            runAction("dns_policy") { repository.saveDnsPolicy(updated, prevHttpDns, prevIpv6) }
                        },
                        onRunDiagnose = ::startDiagnose,
                        onRestartCore = { runAction("restart") { repository.restartCore() } },
                        onEmergencyDisableTakeover = { runAction("emergency_off") { repository.setTakeover(false) } },
                        onCheckUpdate = {
                            if (busyAction != null) return@SettingsScreen
                            scope.launch {
                                busyAction = "check_update"
                                val res = try {
                                    repository.checkModuleUpdate()
                                } finally {
                                    busyAction = null
                                }
                                if (res.ok) {
                                    val ver = if (res.hasUpdate) res.remoteVersion else ""
                                    availableRemoteVersion = ver
                                    UiPreferencesStore.writeUpdateCheckCache(context, ver)
                                }
                                updateCheckResult = res
                            }
                        },
                        onInstallBundledCompanion = {
                            val script = bundledCompanionUpdate?.scriptPath.orEmpty()
                            if (script.isNotBlank()) {
                                runAction("install_companion") { repository.installBundledCompanion(script) }
                            }
                        },
                        onOpenExternalUrl = ::openExternalUrl,
                        onOpenWebTool = { section -> activeWebTool = section },
                        modifier = Modifier.fillMaxSize(),
                    )
                    MainTab.LOGS -> LogsScreen(
                        logs = logs,
                        loading = logsLoading,
                        logsError = logsError,
                        busyAction = busyAction,
                        selectedDetailTitle = logDetailTitle,
                        selectedDetailBody = logDetailBody,
                        onRefresh = ::refreshLogs,
                        onCopyAllLogs = {
                            scope.launch {
                                val full = repository.loadRecentFullLogsText()
                                if (full.isNotEmpty()) {
                                    clipboard.setText(AnnotatedString(full))
                                    showMessage("已复制最近 20 条操作日志")
                                } else {
                                    showMessage("暂无可复制的日志")
                                }
                            }
                        },
                        onExportLogs = {
                            runAction("export_logs") { repository.exportOperationLogs() }
                        },
                        onOpenDetail = { entry ->
                            logDetailJob.value?.cancel()
                            logDetailTitle = AppDataParsers.humanActionTitle(entry.action, entry.argument)
                            logDetailBody = "正在读取日志输出…"
                            logDetailJob.value = scope.launch {
                                logDetailBody = repository.loadOperationLogDetail(entry.id)
                            }
                        },
                        onDismissDetail = {
                            logDetailJob.value?.cancel()
                            logDetailTitle = null
                            logDetailBody = null
                        },
                        onClearLogs = {
                            runAction("clear_logs") {
                                val res = repository.clearOperationLogs()
                                refreshLogs()
                                res
                            }
                        },
                        onShowMessage = ::showMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    // Shared top-level dialogs — rendered INSIDE MiuixScaffold when in Miuix mode so
    // SuperDialog & SuperBottomSheet attach cleanly to MiuixScaffold's popupHost.
    val renderTopLevelDialogs: @Composable () -> Unit = {
        if (showNoticesDialog) {
            NoticesDialog(
                notices = notices,
                activeIndex = activeNoticeIndex,
                loading = noticesLoading && notices.isEmpty(),
                busy = noticeActionBusy,
                error = noticesError,
                onAcknowledge = { id ->
                    if (!noticeActionBusy) {
                        noticeActionBusy = true
                        scope.launch {
                            val (list, err) = repository.dismissNotice(id)
                            noticeActionBusy = false
                            if (err != null) {
                                showMessage(err)
                            } else {
                                notices = list
                                if (list.isEmpty()) {
                                    showNoticesDialog = false
                                    activeNoticeIndex = 0
                                } else {
                                    activeNoticeIndex = activeNoticeIndex.coerceAtMost(list.lastIndex)
                                }
                            }
                        }
                    }
                },
                onFollowLink = { notice ->
                    if (!noticeActionBusy) {
                        noticeActionBusy = true
                        val targetUrl = notice.url
                        scope.launch {
                            val (list, err) = repository.dismissNotice(notice.id)
                            noticeActionBusy = false
                            if (err == null) {
                                notices = list
                                if (list.isEmpty()) {
                                    showNoticesDialog = false
                                    activeNoticeIndex = 0
                                } else {
                                    activeNoticeIndex = activeNoticeIndex.coerceAtMost(list.lastIndex)
                                }
                            } else {
                                showMessage(err)
                            }
                            openExternalUrl(targetUrl)
                        }
                    }
                },
                onClose = {
                    if (!noticeActionBusy) showNoticesDialog = false
                },
            )
        }

        if (diagnoseOutput != null) {
            DualConfirmDialog(
                title = if (diagnoseRunning) "环境诊断（运行中…）" else "环境诊断",
                onDismiss = { if (!diagnoseRunning) diagnoseOutput = null },
                confirmText = "关闭",
                onConfirm = { if (!diagnoseRunning) diagnoseOutput = null },
                dismissText = null,
                confirmEnabled = !diagnoseRunning,
                dismissable = !diagnoseRunning,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (diagnoseRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在采集环境诊断信息…", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                        }
                    }
                    Text(
                        text = diagnoseOutput.orEmpty(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        ),
                        color = tokens.onCanvas,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
        }

        pendingAiConfirm?.let { (domains, falsePositive, cfg) ->
            DualConfirmDialog(
                title = if (falsePositive) "发送域名给 AI 误杀排查？" else "发送域名给 AI？",
                onDismiss = { pendingAiConfirm = null },
                confirmText = if (falsePositive) "确认并排查" else "确认并分析",
                onConfirm = {
                    pendingAiConfirm = null
                    if (aiRunning) return@DualConfirmDialog
                    aiRunning = true
                    aiMode = if (falsePositive) "false_positive" else "analyze"
                    aiStatus = if (falsePositive) "正在提交误杀排查任务…" else "正在提交 AI 分析任务…"
                    aiResults = emptyList()
                    aiError = null
                    scope.launch {
                        val poll = try {
                            repository.startAndPollAiAnalysis(
                                domains = domains,
                                endpoint = cfg.endpoint,
                                model = cfg.model,
                                falsePositive = falsePositive,
                                onStatus = { aiStatus = it },
                            )
                        } finally {
                            aiRunning = false
                        }
                        aiMode = poll.mode
                        if (poll.status == "success") {
                            aiResults = poll.results
                            aiError = null
                            showMessage("AI 分析完成，共 ${poll.results.size} 条结果")
                        } else {
                            aiError = poll.error.ifBlank { "AI 分析失败，未修改名单" }
                        }
                    }
                },
            ) {
                Text(
                    text = if (falsePositive) {
                        "将 ${domains.size} 个所选域名发送到 ${cfg.endpoint}（模型 ${cfg.model}），按可能被误杀/正常服务方向复核。服务商会收到这些域名，可能产生 API 费用。不会发送应用名、IP 或完整日志，也不会自动修改名单。"
                    } else {
                        "将 ${domains.size} 个所选域名发送到 ${cfg.endpoint}（模型 ${cfg.model}）。服务商会收到这些域名，可能产生 API 费用。不会发送完整日志，也不会自动修改名单。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
            }
        }

        updateCheckResult?.let { result ->
            val downloadTarget = result.downloadUrl.takeIf { it.startsWith("https://") }
                ?: "https://github.com/Ccmra404/AdBlock-Pro/releases/latest"
            DualConfirmDialog(
                title = "模块更新检查",
                onDismiss = { updateCheckResult = null },
                confirmText = if (result.hasUpdate) "前往下载" else "知道了",
                onConfirm = {
                    val shouldOpen = result.hasUpdate
                    updateCheckResult = null
                    if (shouldOpen) openExternalUrl(downloadTarget)
                },
                dismissText = if (result.hasUpdate) "稍后再说" else null,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        text = when {
                            !result.ok -> "检查失败"
                            result.hasUpdate -> "发现新版本"
                            result.upToDate -> "已是最新"
                            result.localNewer -> "本地版本较新"
                            else -> "已读取远端版本"
                        },
                        containerColor = when {
                            !result.ok -> tokens.redContainer
                            result.hasUpdate -> tokens.amberContainer
                            else -> tokens.greenContainer
                        },
                        contentColor = when {
                            !result.ok -> tokens.onRedContainer
                            result.hasUpdate -> tokens.onAmberContainer
                            else -> tokens.onGreenContainer
                        },
                    )
                    Text(
                        text = result.summary,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.onCanvas,
                    )
                    if (result.ok && result.remoteVersion.isNotBlank()) {
                        Text(
                            text = buildString {
                                append("当前版本：${result.currentVersion}")
                                if (result.currentCode > 0) append("（${result.currentCode}）")
                                append("\n远端版本：${result.remoteVersion}")
                                if (result.remoteCode > 0) append("（${result.remoteCode}）")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    if (result.changelogUrl.startsWith("https://")) {
                        DualTonalButton(
                            text = "查看更新日志",
                            onClick = { openExternalUrl(result.changelogUrl) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // All 6 deep settings subpages rendered 100% natively (zero WebView)
        when (activeWebTool) {
            WebToolSection.TRUSTED_WIFI -> TrustedWifiModal(
                repository = repository,
                onShowMessage = ::showMessage,
                onDismiss = {
                    activeWebTool = null
                    refreshOverview()
                },
            )
            WebToolSection.APP_FILTER -> AppFilterModal(
                repository = repository,
                module = snapshot?.module,
                installedApps = installedApps,
                onRefreshApps = {
                    scope.launch { installedApps = repository.loadInstalledApps(context) }
                },
                onModuleChanged = ::refreshOverview,
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            WebToolSection.DNS_UPSTREAM -> DnsUpstreamModal(
                repository = repository,
                cacheEntries = snapshot?.core?.cacheEntries ?: snapshot?.module?.dnsCacheEntries ?: 0,
                onModuleChanged = ::refreshOverview,
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            WebToolSection.BACKUP -> BackupRestoreModal(
                repository = repository,
                onModuleChanged = {
                    refreshOverview()
                    refreshRules()
                    refreshPersonalLists()
                },
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            WebToolSection.AI_SETTINGS -> AiSettingsModal(
                repository = repository,
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            WebToolSection.FEEDBACK -> FeedbackModal(
                repository = repository,
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            null -> Unit
        }
    }

    val miuixPopupHostWithSnackbar: @Composable () -> Unit = {
        Box(modifier = Modifier.fillMaxSize()) {
            MiuixPopupUtils.MiuixPopupHost()
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                SnackbarHost(snackbarHostState)
            }
        }
    }

    CompositionLocalProvider(LocalModalSnackbarHostState provides snackbarHostState) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.canvas),
        ) {
            val isWide = maxWidth >= 600.dp
            if (isWide) {
                val wideContent: @Composable (PaddingValues) -> Unit = { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                    ) {
                        NavigationRail(
                            containerColor = tokens.navBar,
                            modifier = Modifier.fillMaxHeight(),
                        ) {
                            Spacer(Modifier.height(12.dp))
                            MainTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = tokens.onAccentContainer,
                                        selectedTextColor = tokens.onCanvas,
                                        indicatorColor = tokens.accentContainer,
                                        unselectedIconColor = tokens.onCanvasSecondary,
                                        unselectedTextColor = tokens.onCanvasSecondary,
                                    ),
                                )
                            }
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(modifier = Modifier.fillMaxWidth().widthIn(max = 960.dp)) { topBar(false) }
                            renderTabContent(Modifier.weight(1f).fillMaxWidth().widthIn(max = 960.dp), true)
                        }
                    }
                    renderTopLevelDialogs()
                }
                if (uiStyle == UiStyle.MIUIX) {
                    MiuixScaffold(
                        containerColor = tokens.canvas,
                        popupHost = miuixPopupHostWithSnackbar,
                    ) { innerPadding ->
                        wideContent(innerPadding)
                    }
                } else {
                    Scaffold(
                        containerColor = tokens.canvas,
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        content = wideContent,
                    )
                }
            } else if (uiStyle == UiStyle.MIUIX) {
                val navItems = remember {
                    MainTab.entries.map { MiuixNavigationItem(label = it.label, icon = it.icon) }
                }
                MiuixScaffold(
                    containerColor = tokens.canvas,
                    topBar = { topBar(true) },
                    popupHost = miuixPopupHostWithSnackbar,
                    bottomBar = {
                        MiuixNavigationBar(
                            items = navItems,
                            selected = MainTab.entries.indexOf(currentTab),
                            onClick = { idx -> MainTab.entries.getOrNull(idx)?.let { currentTab = it } },
                            color = tokens.navBar,
                        )
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        renderTabContent(Modifier.fillMaxSize(), false)
                    }
                    renderTopLevelDialogs()
                }
            } else {
                Scaffold(
                    containerColor = tokens.canvas,
                    topBar = { topBar(true) },
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar(containerColor = tokens.navBar, tonalElevation = 0.dp) {
                            MainTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = tokens.onAccentContainer,
                                        selectedTextColor = tokens.onCanvas,
                                        indicatorColor = tokens.accentContainer,
                                        unselectedIconColor = tokens.onCanvasSecondary,
                                        unselectedTextColor = tokens.onCanvasSecondary,
                                    ),
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    renderTabContent(Modifier.fillMaxSize().padding(innerPadding), false)
                    renderTopLevelDialogs()
                }
            }
        }
    }
}

@Composable
private fun AppTopBar(
    statusTone: HeroStateTone,
    unreadNotices: Int,
    isDark: Boolean,
    applyStatusBarPadding: Boolean = true,
    onOpenNotices: () -> Unit,
    onQuickToggleStyle: () -> Unit,
    onQuickToggleTheme: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.canvas)
            .let { if (applyStatusBarPadding) it.statusBarsPadding() else it }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.accentContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_tile),
                    contentDescription = null,
                    tint = if (isMiuix) tokens.accent else tokens.onAccentContainer,
                    modifier = Modifier.size(21.dp),
                )
            }
            Text(
                text = "AdBlock Pro",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                ),
                color = tokens.onCanvas,
            )
            PulsingStatusDot(
                color = when (statusTone) {
                    HeroStateTone.ACTIVE -> tokens.green
                    HeroStateTone.BYPASS -> tokens.amber
                    HeroStateTone.OFF, HeroStateTone.ERROR -> tokens.red
                    HeroStateTone.PENDING -> tokens.onCanvasSecondary
                },
                active = statusTone == HeroStateTone.ACTIVE,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TopBarCircleAction(onClick = onOpenNotices) {
                BadgedBox(
                    badge = {
                        if (unreadNotices > 0) {
                            Badge { Text(unreadNotices.toString()) }
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsNone,
                        contentDescription = "维护公告",
                        tint = tokens.onCanvasSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            TopBarCircleAction(onClick = onQuickToggleStyle) {
                Icon(
                    imageVector = Icons.Rounded.Style,
                    contentDescription = "切换界面风格",
                    tint = tokens.onCanvasSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
            TopBarCircleAction(onClick = onQuickToggleTheme) {
                Icon(
                    imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = "切换深浅模式",
                    tint = tokens.onCanvasSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun TopBarCircleAction(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val shape = RoundedCornerShape(12.dp)
    if (isMiuix) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(shape)
                .springClickable(pressedScale = 0.9f, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    } else {
        Surface(
            modifier = Modifier
                .size(38.dp)
                .clip(shape)
                .springClickable(pressedScale = 0.92f, onClick = onClick),
            shape = shape,
            color = tokens.cardHigh,
            border = BorderStroke(1.dp, tokens.cardBorder),
        ) {
            Box(contentAlignment = Alignment.Center) {
                content()
            }
        }
    }
}

@Composable
private fun NoticesDialog(
    notices: List<NoticeItem>,
    activeIndex: Int,
    loading: Boolean = false,
    busy: Boolean = false,
    error: String? = null,
    onAcknowledge: (String) -> Unit,
    onFollowLink: (NoticeItem) -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val current = notices.getOrNull(activeIndex.coerceIn(0, (notices.size - 1).coerceAtLeast(0)))

    if (current == null) {
        DualConfirmDialog(
            title = "维护公告",
            onDismiss = onClose,
            confirmText = "关闭",
            onConfirm = onClose,
            dismissText = null,
            confirmEnabled = !busy,
            dismissable = !busy,
        ) {
            when {
                loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在检查最新公告…", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                }
                !error.isNullOrBlank() -> Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.red,
                )
                else -> Text(
                    text = "当前暂无新的维护公告或功能投票。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
        return
    }

    val isPoll = current.type == "poll"
    val kindLabel = if (isPoll) "功能投票" else "维护公告"
    val hasUrl = current.url.startsWith("https://")
    val urlHost = remember(current.url) {
        if (!hasUrl) "" else runCatching { Uri.parse(current.url).host.orEmpty() }.getOrDefault("")
    }
    val more = notices.size > 1
    val ackLabel = if (more) "下一条" else "我知道了"
    val linkLabel = if (isPoll) "前往参与" else "查看详情"

    DualConfirmDialog(
        title = current.title,
        onDismiss = onClose,
        confirmText = if (hasUrl) linkLabel else ackLabel,
        onConfirm = {
            if (hasUrl) onFollowLink(current) else onAcknowledge(current.id)
        },
        dismissText = if (hasUrl) ackLabel else "关闭",
        onDismissButtonClick = if (hasUrl) ({ onAcknowledge(current.id) }) else null,
        confirmEnabled = !busy,
        dismissable = !busy,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = tokens.cardHigh,
                        border = BorderStroke(1.dp, tokens.cardBorder),
                    ) {
                        Text(
                            text = kindLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvasSecondary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                    if (more) {
                        Text(
                            text = "${activeIndex.coerceIn(0, notices.lastIndex) + 1} / ${notices.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
                if (hasUrl) {
                    IconButton(
                        onClick = onClose,
                        enabled = !busy,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "稍后查看",
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (current.body.isNotBlank()) {
                Text(
                    text = current.body,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                    color = tokens.onCanvasSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }

            if (hasUrl && urlHost.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = tokens.onCanvasSecondary.copy(alpha = 0.75f),
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "将打开外部链接：$urlHost",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.onCanvasSecondary.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
