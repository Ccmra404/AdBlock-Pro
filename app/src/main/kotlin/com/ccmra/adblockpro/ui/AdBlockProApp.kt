package com.ccmra.adblockpro.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.delay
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.ActionResult
import com.ccmra.adblockpro.data.AiAnalysisItem
import com.ccmra.adblockpro.data.AiConfigState
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.data.DnsPolicyInfo
import com.ccmra.adblockpro.data.DomainCheckResult
import com.ccmra.adblockpro.data.FeedbackTicketRecord
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.NoticeItem
import com.ccmra.adblockpro.data.ObservationDomain
import com.ccmra.adblockpro.data.OperationLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.data.RetryStormStat
import com.ccmra.adblockpro.data.RuleCatalog
import com.ccmra.adblockpro.data.RuleSourcesSnapshot
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.data.TopDomainStat
import com.ccmra.adblockpro.data.TopUidStat
import com.ccmra.adblockpro.data.UpdateCheckResult
import com.ccmra.adblockpro.ui.screens.AiSettingsModal
import com.ccmra.adblockpro.ui.screens.AppFilterModal
import com.ccmra.adblockpro.ui.screens.BackupRestoreModal
import com.ccmra.adblockpro.ui.screens.DnsUpstreamModal
import com.ccmra.adblockpro.ui.screens.FeedbackHistoryPrefs
import com.ccmra.adblockpro.ui.screens.FeedbackModal
import com.ccmra.adblockpro.ui.screens.applyFeedbackStatus
import com.ccmra.adblockpro.ui.screens.countUnreadFeedbackReplies
import com.ccmra.adblockpro.ui.screens.markAllFeedbackTicketsRead
import com.ccmra.adblockpro.ui.screens.prependFeedbackTicket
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
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset
import com.ccmra.adblockpro.ui.theme.LocalIsDarkTheme
import com.ccmra.adblockpro.ui.theme.LocalModalPresence
import com.ccmra.adblockpro.ui.theme.LocalModalSnackbarHostState
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.ModalPresenceEffect
import com.ccmra.adblockpro.ui.theme.ModalPresenceState
import com.ccmra.adblockpro.ui.theme.ModalPresentation
import com.ccmra.adblockpro.ui.theme.PulsingStatusDot
import com.ccmra.adblockpro.ui.theme.SquircleShape
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.ui.theme.springClickable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
    val modalPresence = remember { ModalPresenceState() }

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var topBlockedDomains by remember { mutableStateOf<List<TopDomainStat>>(emptyList()) }
    var topBlockedUids by remember { mutableStateOf<List<TopUidStat>>(emptyList()) }
    var retryStorms by remember { mutableStateOf<List<RetryStormStat>>(emptyList()) }
    var filterHits by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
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
    var pendingQueryLogDomain by remember { mutableStateOf<String?>(null) }
    var pendingQueryLogToken by remember { mutableIntStateOf(0) }
    var selectedUid by rememberSaveable { mutableStateOf<Int?>(null) }
    var queryLogVerdict by remember { mutableStateOf<String?>(null) }
    var queryLogSearch by remember { mutableStateOf<String?>(null) }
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
    var appRules by remember { mutableStateOf<Map<Int, List<String>>>(emptyMap()) }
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
    var noticeHistory by remember { mutableStateOf<List<NoticeItem>>(emptyList()) }
    var noticesError by remember { mutableStateOf<String?>(null) }
    var noticesLoading by remember { mutableStateOf(false) }
    var noticeActionBusy by remember { mutableStateOf(false) }
    var showSpotlightNotice by remember { mutableStateOf(false) }
    var showNoticeHistory by remember { mutableStateOf(false) }
    var noticeAutoOpened by remember { mutableStateOf(false) }
    var activeNoticeIndex by remember { mutableIntStateOf(0) }
    var diagnoseRunning by remember { mutableStateOf(false) }
    var diagnoseOutput by remember { mutableStateOf<String?>(null) }
    var selfCheckRunning by remember { mutableStateOf(false) }
    var selfCheckResult by remember { mutableStateOf<com.ccmra.adblockpro.data.SelfCheckResult?>(null) }
    var selfCheckError by remember { mutableStateOf<String?>(null) }
    var selfCheckDialogOpen by remember { mutableStateOf(false) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var availableRemoteVersion by remember { mutableStateOf(UiPreferencesStore.readCachedRemoteVersion(context)) }
    val bundledCompanionUpdate = remember(snapshot?.module, context) {
        repository.resolveBundledCompanionUpdate(context, snapshot?.module)
    }
    var feedbackTickets by remember(context) {
        mutableStateOf(FeedbackHistoryPrefs.load(context))
    }
    var feedbackHistoryRefreshing by remember { mutableStateOf(false) }
    var lastFeedbackAutoRefreshMs by remember { mutableStateOf(0L) }
    val unreadFeedbackReplies = remember(feedbackTickets) {
        countUnreadFeedbackReplies(feedbackTickets)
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
            !showSpotlightNotice &&
            !showNoticeHistory &&
            diagnoseOutput == null &&
            !selfCheckDialogOpen &&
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

    fun updateFeedbackTickets(transform: (List<FeedbackTicketRecord>) -> List<FeedbackTicketRecord>) {
        val next = transform(feedbackTickets)
        if (next != feedbackTickets) {
            feedbackTickets = next
            FeedbackHistoryPrefs.save(context, next)
        }
    }

    fun refreshFeedbackHistory(markRead: Boolean = false, showEmptyToast: Boolean = false) {
        val targets = feedbackTickets.filter { it.replyToken.isNotBlank() }.take(5)
        if (targets.isEmpty()) {
            if (showEmptyToast) showMessage("暂无可查询进度的反馈记录")
            return
        }
        if (feedbackHistoryRefreshing) return
        scope.launch {
            feedbackHistoryRefreshing = true
            try {
                lastFeedbackAutoRefreshMs = System.currentTimeMillis()
                var next = feedbackTickets
                for (t in targets) {
                    val st = repository.fetchFeedbackStatus(t.id, t.replyToken)
                    if (st.ok) {
                        next = applyFeedbackStatus(next, st, markRead = markRead)
                    }
                }
                if (markRead) next = markAllFeedbackTicketsRead(next)
                if (next != feedbackTickets) {
                    feedbackTickets = next
                    FeedbackHistoryPrefs.save(context, next)
                }
            } finally {
                feedbackHistoryRefreshing = false
            }
        }
    }

    fun maybeAutoRefreshFeedbackHistory() {
        val hasOpenTracked = feedbackTickets.any { it.replyToken.isNotBlank() && it.issueState != "closed" }
        if (hasOpenTracked && System.currentTimeMillis() - lastFeedbackAutoRefreshMs >= 15 * 60_000L) {
            refreshFeedbackHistory(markRead = false, showEmptyToast = false)
        }
    }

    LaunchedEffect(Unit) {
        delay(2_500L)
        maybeAutoRefreshFeedbackHistory()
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
                topBlockedUids = top.blockedUids
                retryStorms = top.retryStorms
                filterHits = top.filterHits
            }
        }
    }

    fun refreshRules() {
        scope.launch {
            sourcesSnapshot = repository.loadRuleSources()
            runCatching { repository.loadTopDomains() }.getOrNull()?.let { top ->
                topBlockedDomains = top.blocked
                topBlockedUids = top.blockedUids
                retryStorms = top.retryStorms
                filterHits = top.filterHits
            }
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

    fun refreshQueryLog(
        uid: Int? = selectedUid,
        verdict: String? = queryLogVerdict,
        search: String? = queryLogSearch,
    ) {
        queryLogJob.value?.cancel()
        queryLogJob.value = scope.launch {
            queryLoading = true
            try {
                queryLogEnabled = repository.loadQueryLogEnabled()
                queryLogResult = repository.loadQueryLog(uid = uid, limit = 200, verdict = verdict, search = search)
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
            if (snapshot?.core?.hasCapability("app_rules") == true) {
                appRules = runCatching { repository.loadAppRules() }.getOrDefault(appRules)
            }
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

    fun startSelfCheck() {
        if (selfCheckRunning || busyAction != null) return
        selfCheckDialogOpen = true
        selfCheckRunning = true
        selfCheckResult = null
        selfCheckError = null
        scope.launch {
            val (res, err) = try {
                repository.runSelfCheck()
            } finally {
                selfCheckRunning = false
            }
            if (res != null) {
                selfCheckResult = res
            } else {
                selfCheckError = err ?: "链路自检失败"
            }
        }
    }

    LaunchedEffect(Unit) {
        launch {
            val (list, err) = repository.loadNotices(forceRefresh = false)
            notices = list
            noticesError = err
            if (err == null && !noticeAutoOpened && !showSpotlightNotice && !showNoticeHistory) {
                val highIdx = list.indexOfFirst { it.isHighPriority }
                if (highIdx >= 0) {
                    noticeAutoOpened = true
                    activeNoticeIndex = highIdx
                    showSpotlightNotice = true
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
            MainTab.SETTINGS -> {
                refreshOverview()
                maybeAutoRefreshFeedbackHistory()
            }
            MainTab.LOGS -> refreshLogs()
        }
    }

    val topBar: @Composable (Boolean) -> Unit = { applyStatusBarPadding ->
        val isDark = LocalIsDarkTheme.current
        val filteringOn = snapshot?.core?.filteringEnabled ?: snapshot?.module?.filteringEnabled ?: true
        val heroTone = resolveHeroSummary(snapshot, filteringOn, loading = overviewLoading).tone
        AppTopBar(
            currentTab = currentTab,
            statusTone = heroTone,
            unreadNotices = notices.size,
            isDark = isDark,
            applyStatusBarPadding = applyStatusBarPadding,
            onOpenNotices = {
                showSpotlightNotice = false
                showNoticeHistory = true
                if (!noticesLoading) {
                    noticesLoading = true
                    scope.launch {
                        val (hist, err) = repository.loadNoticeHistory(forceRefresh = false)
                        noticesLoading = false
                        if (err == null) {
                            noticeHistory = hist
                            notices = hist.filter { !it.isRead }
                        }
                        noticesError = err
                    }
                }
            },
            onQuickToggleStyle = {
                val next = if (prefs.style == UiStyle.MIUIX) UiStyle.MATERIAL else UiStyle.MIUIX
                onUpdatePrefs(prefs.copy(style = next, accent = prefs.accent.coerceFor(next)))
                showMessage("已切换为「${next.label}」风格")
            },
            onQuickToggleTheme = {
                val next = if (isDark) ThemeMode.LIGHT else ThemeMode.DARK
                onUpdatePrefs(prefs.copy(themeMode = next))
            },
        )
    }

    val renderTabContent: @Composable (Modifier, Boolean) -> Unit = { contentMod, isWide ->
        KeepAliveTabHost(
            activeTab = currentTab,
            modifier = contentMod,
        ) { targetTab ->
            saveableStateHolder.SaveableStateProvider(targetTab) {
                when (targetTab) {
                    MainTab.HOME -> HomeScreen(
                        snapshot = snapshot,
                        overviewLoading = overviewLoading,
                        hasIpv6Dns = hasIpv6Dns,
                        topBlocked = topBlockedDomains,
                        topBlockedUids = topBlockedUids,
                        retryStorms = retryStorms,
                        installedApps = installedApps,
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
                        onAllowDomainForApp = { uid, appLabel, domain ->
                            if (busyAction != null) return@HomeScreen
                            busyAction = "app_rule"
                            val pkgBinding = if (snapshot?.core?.hasCapability("app_rule_packages") == true) {
                                com.ccmra.adblockpro.data.AppScopedRules.formatPackageBinding(
                                    uid,
                                    installedApps.firstOrNull { it.uid == uid }?.packageName,
                                )
                            } else {
                                null
                            }
                            scope.launch {
                                val (res, updated) = try {
                                    repository.setAppScopedDomainRule(uid, appLabel, domain, true, appRules, pkgBinding)
                                } finally {
                                    busyAction = null
                                }
                                if (updated != null) appRules = updated
                                showMessage(
                                    if (res.ok) "已对「$appLabel」放行 $domain"
                                    else res.message,
                                )
                                if (res.ok) refreshOverview()
                            }
                        },
                        onInspectDomainInQueryLog = { domain ->
                            selectedUid = null
                            pendingQueryLogDomain = domain
                            pendingQueryLogToken++
                            currentTab = MainTab.LISTS
                            queryLogVerdict = null
                            queryLogSearch = domain
                        },
                        onInspectUidInQueryLog = { uid ->
                            selectedUid = uid
                            pendingQueryLogDomain = null
                            pendingQueryLogToken++
                            currentTab = MainTab.LISTS
                            queryLogVerdict = "blocked"
                            queryLogSearch = null
                        },
                        onEnsureInstalledApps = {
                            if (installedApps.isEmpty()) {
                                scope.launch { installedApps = repository.loadInstalledApps(context) }
                            }
                        },
                        onShowMessage = ::showMessage,
                        supportsSelfCheck = snapshot?.core?.hasCapability("self_check") == true,
                        onRunSelfCheck = ::startSelfCheck,
                        onRunDiagnose = ::startDiagnose,
                        onNavigateTab = { currentTab = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                    MainTab.RULES -> RulesScreen(
                        snapshot = snapshot,
                        sourcesSnapshot = sourcesSnapshot,
                        filterHits = filterHits,
                        catalog = catalog,
                        catalogLoading = catalogLoading,
                        catalogError = catalogError,
                        updatingRules = updatingRules,
                        updateProgressLog = updateProgressLog,
                        domainCheckResult = domainCheckResult,
                        domainCheckLoading = domainCheckLoading,
                        installedApps = installedApps,
                        busyAction = busyAction,
                        isWide = isWide,
                        onOpenCatalog = ::openCatalogSequential,
                        onRefreshCatalog = { loadCatalog(forceRefresh = true, silent = false) },
                        onAddCustomSource = { url, name, listType ->
                            runAction("add_source", afterRefreshRules = true) { repository.addCustomSource(url, name, listType) }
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
                        onCheckDomain = { domain, uid ->
                            if (domainCheckLoading) return@RulesScreen
                            domainCheckLoading = true
                            scope.launch {
                                try {
                                    domainCheckResult = repository.checkDomain(domain, uid)
                                } finally {
                                    domainCheckLoading = false
                                }
                            }
                        },
                        onEnsureInstalledApps = {
                            if (installedApps.isEmpty()) {
                                scope.launch { installedApps = repository.loadInstalledApps(context) }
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
                        snapshot = snapshot,
                        hasIpv6Dns = hasIpv6Dns,
                        sniSupported = snapshot?.module?.sniSupported == true,
                        ipv6DnsMode = snapshot?.module?.ipv6DnsMode ?: "off",
                        queryLogResult = queryLogResult,
                        queryLogEnabled = queryLogEnabled,
                        subscriptionNames = remember(snapshot?.module?.subscriptions) {
                            snapshot?.module?.subscriptions
                                ?.filter { it.id > 0L }
                                ?.associate { it.id to it.name }
                                .orEmpty()
                        },
                        onShowMessage = ::showMessage,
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
                        appRules = appRules,
                        personalListsError = personalListsError,
                        sharedRules = sharedRules,
                        sharedRulesError = sharedRulesError,
                        openSharedRulesTrigger = openSharedRulesTrigger,
                        pendingQueryLogDomain = pendingQueryLogDomain,
                        pendingQueryLogToken = pendingQueryLogToken,
                        onConsumePendingQueryLogDomain = { pendingQueryLogDomain = null },
                        isActiveTab = currentTab == MainTab.LISTS,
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
                        onExcludeApp = { app ->
                            runAction("exclude_app") {
                                repository.setAppFilter("0:${app.packageName}", filtered = false)
                            }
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
                        onSelectQueryLogVerdict = { verdict, refresh ->
                            queryLogVerdict = verdict
                            if (refresh) refreshQueryLog(selectedUid, verdict, queryLogSearch)
                        },
                        onSearchQueryLog = { search, refresh ->
                            queryLogSearch = search
                            if (refresh) refreshQueryLog(selectedUid, queryLogVerdict, search)
                        },
                        onToggleQueryLogEnabled = { enabled ->
                            if (busyAction != null) return@ObserveAndListsScreen
                            busyAction = "querylog_toggle"
                            scope.launch {
                                val res = try {
                                    repository.setQueryLogEnabled(enabled)
                                } finally {
                                    busyAction = null
                                }
                                showMessage(res.message)
                                refreshQueryLog(selectedUid)
                            }
                        },
                        onClearQueryLog = {
                            if (busyAction != null) return@ObserveAndListsScreen
                            busyAction = "querylog_clear"
                            scope.launch {
                                val res = try {
                                    repository.clearQueryLog()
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
                        onSetAppScopedRule = { uid, appLabel, domain, allow ->
                            if (busyAction != null) return@ObserveAndListsScreen
                            busyAction = "app_rule"
                            val pkgBinding = if (snapshot?.core?.hasCapability("app_rule_packages") == true) {
                                com.ccmra.adblockpro.data.AppScopedRules.formatPackageBinding(
                                    uid,
                                    installedApps.firstOrNull { it.uid == uid }?.packageName,
                                )
                            } else {
                                null
                            }
                            scope.launch {
                                val (res, updated) = try {
                                    repository.setAppScopedDomainRule(uid, appLabel, domain, allow, appRules, pkgBinding)
                                } finally {
                                    busyAction = null
                                }
                                if (updated != null) appRules = updated
                                showMessage(res.message)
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
                        unreadFeedbackReplies = unreadFeedbackReplies,
                        supportsSelfCheck = snapshot?.core?.hasCapability("self_check") == true,
                        isWide = isWide,
                        onChangeStyle = { style ->
                            onUpdatePrefs(prefs.copy(style = style, accent = prefs.accent.coerceFor(style)))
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
                                        sniBlock = snapshot?.module?.sniBlockEnabled ?: false,
                                        supportsSniBlock = snapshot?.module?.sniBlockSupported == true,
                                    )
                                } finally {
                                    dnsPolicyLoading = false
                                }
                            }
                        },
                        onSaveDnsPolicy = { updated, baseline ->
                            runAction("dns_policy") { repository.saveDnsPolicy(updated, baseline) }
                        },
                        onRunSelfCheck = ::startSelfCheck,
                        onRunDiagnose = ::startDiagnose,
                        onRestartCore = { runAction("restart") { repository.restartCore() } },
                        onEmergencyDisableTakeover = { runAction("emergency_off") { repository.setTakeover(false) } },
                        onCheckUpdate = {
                            if (busyAction != null) return@SettingsScreen
                            busyAction = "check_update"
                            scope.launch {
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
        if (showSpotlightNotice) {
            NoticeSpotlightDialog(
                notices = notices,
                activeIndex = activeNoticeIndex,
                busy = noticeActionBusy,
                onAcknowledge = { id, closeAfter ->
                    if (!noticeActionBusy) {
                        noticeActionBusy = true
                        scope.launch {
                            val (list, err) = repository.dismissNotice(id)
                            noticeActionBusy = false
                            if (err != null) {
                                showMessage(err)
                            } else {
                                notices = list
                                if (closeAfter || list.isEmpty()) {
                                    showSpotlightNotice = false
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
                                    showSpotlightNotice = false
                                    activeNoticeIndex = 0
                                } else {
                                    activeNoticeIndex = activeNoticeIndex.coerceAtMost(list.lastIndex)
                                }
                                openExternalUrl(targetUrl)
                            } else {
                                showMessage(err)
                            }
                        }
                    }
                },
                onBackdropDismiss = {
                    if (!noticeActionBusy) showSpotlightNotice = false
                },
            )
        }

        if (showNoticeHistory) {
            NoticeHistoryModal(
                items = noticeHistory.ifEmpty { notices },
                loading = noticesLoading,
                busy = noticeActionBusy,
                error = noticesError,
                onRefresh = {
                    if (!noticesLoading) {
                        noticesLoading = true
                        scope.launch {
                            val (hist, err) = repository.loadNoticeHistory(forceRefresh = true)
                            noticesLoading = false
                            if (err == null) {
                                noticeHistory = hist
                                notices = hist.filter { !it.isRead }
                            }
                            noticesError = err
                        }
                    }
                },
                onMarkRead = { id ->
                    if (!noticeActionBusy) {
                        noticeActionBusy = true
                        scope.launch {
                            val (unread, err) = repository.dismissNotice(id)
                            noticeActionBusy = false
                            if (err != null) {
                                showMessage(err)
                            } else {
                                notices = unread
                                noticeHistory = noticeHistory.map { if (it.id == id) it.copy(isRead = true) else it }
                            }
                        }
                    }
                },
                onMarkAllRead = {
                    if (!noticeActionBusy) {
                        val sourceItems = noticeHistory.ifEmpty { notices }
                        val unreadIds = sourceItems.filter { !it.isRead }.map { it.id }
                        if (unreadIds.isNotEmpty()) {
                            val historyWasEmpty = noticeHistory.isEmpty()
                            noticeActionBusy = true
                            scope.launch {
                                var latestUnread = notices
                                var lastErr: String? = null
                                for (id in unreadIds) {
                                    val (list, err) = repository.dismissNotice(id)
                                    if (err != null) {
                                        lastErr = err
                                        break
                                    }
                                    latestUnread = list
                                }
                                noticeActionBusy = false
                                if (lastErr != null) {
                                    showMessage(lastErr)
                                } else {
                                    notices = latestUnread
                                    val unreadSet = latestUnread.map { it.id }.toSet()
                                    val baseHistory = if (historyWasEmpty) sourceItems else noticeHistory
                                    noticeHistory = baseHistory.map { it.copy(isRead = it.id !in unreadSet) }
                                }
                            }
                        }
                    }
                },
                onOpenUrl = { notice ->
                    if (!notice.isRead && !noticeActionBusy) {
                        noticeActionBusy = true
                        scope.launch {
                            val (unread, err) = repository.dismissNotice(notice.id)
                            noticeActionBusy = false
                            if (err == null) {
                                notices = unread
                                noticeHistory = noticeHistory.map { if (it.id == notice.id) it.copy(isRead = true) else it }
                            }
                            openExternalUrl(notice.url)
                        }
                    } else {
                        openExternalUrl(notice.url)
                    }
                },
                onClose = {
                    if (!noticeActionBusy) showNoticeHistory = false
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

        if (selfCheckDialogOpen) {
            DualConfirmDialog(
                title = if (selfCheckRunning) "链路自检（探测中…）" else (selfCheckResult?.verdictTitle ?: "链路自检"),
                onDismiss = { if (!selfCheckRunning) selfCheckDialogOpen = false },
                confirmText = "重新自检",
                onConfirm = { startSelfCheck() },
                dismissText = "关闭",
                confirmEnabled = !selfCheckRunning,
                dismissable = !selfCheckRunning,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (selfCheckRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在探测本地监听、引导 DNS 与加密上游…", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                        }
                    } else if (selfCheckError != null) {
                        Text(selfCheckError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = tokens.red)
                    } else {
                        selfCheckResult?.let { sc ->
                            val hops = listOf(
                                Triple(
                                    "本地监听",
                                    if (sc.localDns.ok) "正常 (${sc.localDns.latencyMs} ms)" else sc.localDns.error.ifBlank { "无响应" },
                                    sc.localDns.ok,
                                ),
                                Triple(
                                    "引导 DNS",
                                    if (sc.bootstrapTotal > 0) "${sc.bootstrapOk}/${sc.bootstrapTotal} 可用" else "未配置",
                                    sc.bootstrapTotal == 0 || sc.bootstrapOk > 0,
                                ),
                                Triple(
                                    "主上游",
                                    if (sc.upstreamTotal > 0) "${sc.upstreamOk}/${sc.upstreamTotal} 可用" else "未配置",
                                    sc.upstreamTotal == 0 || sc.upstreamOk > 0,
                                ),
                                Triple(
                                    "备用上游",
                                    if (sc.fallbackTotal > 0) "${sc.fallbackOk}/${sc.fallbackTotal} 可用" else "未配置",
                                    sc.fallbackTotal == 0 || sc.fallbackOk > 0,
                                ),
                            )
                            hops.forEach { (label, stateText, good) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(label, style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                                    Text(stateText, style = MaterialTheme.typography.bodySmall, color = if (good) tokens.green else tokens.red)
                                }
                            }
                            val failures = (sc.bootstrap.entries + sc.upstream.entries + sc.fallback.entries)
                                .filter { !it.value.equals("ok", ignoreCase = true) }
                                .take(4)
                            if (failures.isNotEmpty()) {
                                Text(
                                    failures.joinToString("\n") { "${it.key}: ${it.value}" },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                    ),
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                        }
                    }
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
                upstreamHealth = snapshot?.core?.upstreamHealth.orEmpty(),
                supportsSplitDns = snapshot?.core?.hasCapability("split_dns") == true,
                onModuleChanged = ::refreshOverview,
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            WebToolSection.BACKUP -> BackupRestoreModal(
                repository = repository,
                onModuleChanged = {
                    domainCheckResult = null
                    queryLogResult = null
                    observationResults = emptyList()
                    aiResults = emptyList()
                    aiError = null
                    sharedRules = emptyList()
                    sharedRulesError = null
                    logs = emptyList()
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
                tickets = feedbackTickets,
                refreshingHistory = feedbackHistoryRefreshing,
                onSaveTicket = { id, token, kind, desc ->
                    updateFeedbackTickets { current -> prependFeedbackTicket(current, id, token, kind, desc) }
                },
                onRefreshHistory = { refreshFeedbackHistory(markRead = true, showEmptyToast = true) },
                onMarkHistoryRead = {
                    updateFeedbackTickets { current -> markAllFeedbackTicketsRead(current) }
                },
                onApplyThreadStatus = { status ->
                    updateFeedbackTickets { current -> applyFeedbackStatus(current, status, markRead = true) }
                },
                onShowMessage = ::showMessage,
                onDismiss = { activeWebTool = null },
            )
            null -> Unit
        }
    }

    CompositionLocalProvider(
        LocalModalSnackbarHostState provides snackbarHostState,
        LocalModalPresence provides modalPresence,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.canvas),
        ) {
            val isWide = maxWidth >= 600.dp && maxHeight >= 480.dp
            val density = LocalDensity.current
            val imeInsets = WindowInsets.ime
            val imeVisible by remember(imeInsets, density) {
                derivedStateOf { imeInsets.getBottom(density) > 0 }
            }
            val modalOpen = modalPresence.isOpen
            val hideBottomBar = imeVisible || modalOpen
            val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val miuixFloatingBarVisible = !isWide && !hideBottomBar
            val miuixPopupHostWithSnackbar: @Composable () -> Unit = {
                Box(modifier = Modifier.fillMaxSize()) {
                    MiuixPopupUtils.MiuixPopupHost()
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 14.dp,
                                bottom = if (miuixFloatingBarVisible) 14.dp + 88.dp else 14.dp,
                            ),
                    ) {
                        SnackbarHost(snackbarHostState)
                    }
                }
            }
            if (isWide) {
                val wideContent: @Composable (PaddingValues) -> Unit = { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .imePadding(),
                    ) {
                        NavigationRail(
                            containerColor = tokens.navBar,
                            modifier = Modifier.fillMaxHeight(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Spacer(Modifier.height(12.dp))
                                MainTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { currentTab = tab },
                                        icon = { NavTabIcon(tab, unreadFeedbackReplies) },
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
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(modifier = Modifier.widthIn(max = 960.dp).fillMaxWidth()) { topBar(false) }
                            renderTabContent(Modifier.weight(1f).widthIn(max = 960.dp).fillMaxWidth(), true)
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
                        snackbarHost = {
                            SnackbarHost(
                                snackbarHostState,
                                modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
                            )
                        },
                        content = wideContent,
                    )
                }
            } else if (uiStyle == UiStyle.MIUIX) {
                MiuixScaffold(
                    containerColor = tokens.canvas,
                    topBar = { topBar(true) },
                    popupHost = miuixPopupHostWithSnackbar,
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding())
                            .imePadding(),
                    ) {
                        CompositionLocalProvider(LocalFloatingBottomInset provides if (hideBottomBar) 0.dp else 88.dp + navBarBottom) {
                            renderTabContent(Modifier.fillMaxSize(), false)
                        }
                        if (!hideBottomBar) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(100.dp + navBarBottom)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                tokens.canvas.copy(alpha = 0.68f),
                                                tokens.canvas.copy(alpha = 0.94f),
                                            ),
                                        ),
                                    ),
                            )
                            MiuixFloatingBottomBar(
                                currentTab = currentTab,
                                unreadFeedbackReplies = unreadFeedbackReplies,
                                onSelectTab = { currentTab = it },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .windowInsetsPadding(WindowInsets.navigationBars)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    renderTopLevelDialogs()
                }
            } else {
                Scaffold(
                    containerColor = tokens.canvas,
                    topBar = { topBar(true) },
                    snackbarHost = {
                        SnackbarHost(
                            snackbarHostState,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
                        )
                    },
                    bottomBar = {
                        if (!hideBottomBar) {
                            NavigationBar(containerColor = tokens.navBar, tonalElevation = 0.dp) {
                                MainTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { currentTab = tab },
                                        icon = { NavTabIcon(tab, unreadFeedbackReplies) },
                                        label = {
                                            Text(
                                                text = when (tab) {
                                                    MainTab.HOME -> "总览"
                                                    MainTab.RULES -> "规则"
                                                    MainTab.LISTS -> "名单"
                                                    MainTab.SETTINGS -> "设置"
                                                    MainTab.LOGS -> "日志"
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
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
                        }
                    },
                ) { innerPadding ->
                    renderTabContent(
                        Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding(),
                        false,
                    )
                    renderTopLevelDialogs()
                }
            }
        }
    }
}

@Composable
private fun KeepAliveTabHost(
    activeTab: MainTab,
    modifier: Modifier = Modifier,
    tabContent: @Composable (MainTab) -> Unit,
) {
    val visited = remember { mutableStateListOf(MainTab.HOME) }
    if (activeTab !in visited) {
        visited.add(activeTab)
    }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(activeTab) {
        fade.snapTo(0.88f)
        fade.animateTo(1f, tween(100, easing = FastOutSlowInEasing))
    }
    Layout(
        modifier = modifier.graphicsLayer { alpha = fade.value },
        content = {
            visited.forEach { tab ->
                key(tab) {
                    Box(modifier = Modifier.layoutId(tab)) {
                        tabContent(tab)
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val activeMeasurable = measurables.firstOrNull { it.layoutId == activeTab }
        val placeable = activeMeasurable?.measure(constraints)
        val width = placeable?.width ?: constraints.minWidth
        val height = placeable?.height ?: constraints.minHeight
        layout(width, height) {
            placeable?.placeRelative(0, 0)
        }
    }
}

@Composable
private fun NavTabIcon(
    tab: MainTab,
    unreadFeedbackReplies: Int,
    tint: Color? = null,
    size: Dp = 24.dp,
) {
    val showDot = tab == MainTab.SETTINGS && unreadFeedbackReplies > 0
    val iconContent: @Composable () -> Unit = {
        if (tint != null) {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                tint = tint,
                modifier = Modifier.size(size),
            )
        } else {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                modifier = Modifier.size(size),
            )
        }
    }
    if (!showDot) {
        iconContent()
        return
    }
    BadgedBox(
        badge = {
            Badge(
                modifier = Modifier.size(7.dp),
                containerColor = LocalAppTokens.current.red,
            )
        },
    ) {
        iconContent()
    }
}

@Composable
private fun MiuixFloatingBottomBar(
    currentTab: MainTab,
    unreadFeedbackReplies: Int,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val isDark = LocalIsDarkTheme.current
    val activePillBg = if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.92f)
    val activePillBorder = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (isDark) 0.22f else 0.95f),
            if (isDark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.06f),
        ),
    )
    val outerRim = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (isDark) 0.24f else 0.85f),
            if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.08f),
        ),
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(62.dp),
        shape = CircleShape,
        color = tokens.navBar,
        border = BorderStroke(0.85.dp, outerRim),
        shadowElevation = if (isDark) 8.dp else 10.dp,
        tonalElevation = 0.dp,
    ) {
        val tabs = MainTab.entries
        val selectedIndex = tabs.indexOf(currentTab).coerceAtLeast(0)
        val animatedIndexState = animateFloatAsState(
            targetValue = selectedIndex.toFloat(),
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 500f),
            label = "navPillIndex",
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 5.dp, vertical = 5.dp),
        ) {
            // Pure GPU draw-phase translation: zero recomposition and zero relayout while sliding.
            Surface(
                modifier = Modifier
                    .fillMaxWidth(1f / tabs.size)
                    .fillMaxHeight()
                    .graphicsLayer { translationX = size.width * animatedIndexState.value },
                shape = CircleShape,
                color = activePillBg,
                border = BorderStroke(0.6.dp, activePillBorder),
                shadowElevation = if (isDark) 0.dp else 2.dp,
                tonalElevation = 0.dp,
            ) {}
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val selected = currentTab == tab
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) tokens.accent else tokens.onCanvasSecondary,
                        animationSpec = tween(160),
                        label = "navItemColor",
                    )
                    val shortLabel = when (tab) {
                        MainTab.HOME -> "总览"
                        MainTab.RULES -> "规则"
                        MainTab.LISTS -> "名单"
                        MainTab.SETTINGS -> "设置"
                        MainTab.LOGS -> "日志"
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onSelectTab(tab) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        NavTabIcon(
                            tab = tab,
                            unreadFeedbackReplies = unreadFeedbackReplies,
                            tint = contentColor,
                            size = 20.dp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = shortLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppTopBar(
    currentTab: MainTab,
    statusTone: HeroStateTone,
    unreadNotices: Int,
    isDark: Boolean,
    applyStatusBarPadding: Boolean = true,
    onOpenNotices: () -> Unit,
    onQuickToggleStyle: () -> Unit,
    onQuickToggleTheme: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.canvas)
            .let { if (applyStatusBarPadding) it.statusBarsPadding() else it }
            .padding(
                horizontal = 16.dp,
                vertical = if (isMiuix) 10.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Crossfade(
            targetState = currentTab,
            modifier = Modifier.weight(1f),
            animationSpec = tween(120),
            label = "topBarTitle",
        ) { tab ->
            if (isMiuix) {
                if (tab == MainTab.HOME) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = SquircleShape(12.dp),
                            color = tokens.card,
                            border = BorderStroke(
                                0.75.dp,
                                Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(alpha = if (isDark) 0.22f else 0.9f),
                                        if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.07f),
                                    ),
                                ),
                            ),
                            shadowElevation = if (isDark) 0.dp else 1.5.dp,
                            tonalElevation = 0.dp,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_tile),
                                    contentDescription = null,
                                    tint = tokens.onCanvas,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }
                        Text(
                            text = "AdBlock Pro",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                            ),
                            color = tokens.onCanvas,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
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
                } else {
                    Text(
                        text = tab.title,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 27.sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = (-0.2).sp,
                        ),
                        color = tokens.onCanvas,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
            } else {
                // Pure AOSP single-layer TopAppBar: page title only, zero extra brand chrome.
                Text(
                    text = if (tab == MainTab.HOME) "AdBlock Pro" else tab.title,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Medium,
                        letterSpacing = (-0.3).sp,
                    ),
                    color = tokens.onCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 2.dp)
                        .fillMaxWidth(),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isMiuix) 8.dp else 2.dp),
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
                        tint = if (isMiuix) tokens.onCanvas else tokens.onCanvasSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            TopBarCircleAction(onClick = onQuickToggleStyle) {
                Icon(
                    imageVector = Icons.Rounded.Style,
                    contentDescription = "切换界面风格",
                    tint = if (isMiuix) tokens.onCanvas else tokens.onCanvasSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
            TopBarCircleAction(onClick = onQuickToggleTheme) {
                Icon(
                    imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = "切换深浅模式",
                    tint = if (isMiuix) tokens.onCanvas else tokens.onCanvasSecondary,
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
    val isDark = LocalIsDarkTheme.current
    if (isMiuix) {
        Surface(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .springClickable(pressedScale = 0.9f, onClick = onClick),
            shape = CircleShape,
            color = tokens.card,
            shadowElevation = if (isDark) 0.dp else 1.5.dp,
            tonalElevation = 0.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                content()
            }
        }
    } else {
        // Pure AOSP bare IconButton: zero card/outline container.
        IconButton(onClick = onClick) {
            content()
        }
    }
}

@Composable
private fun NoticeSpotlightDialog(
    notices: List<NoticeItem>,
    activeIndex: Int,
    busy: Boolean = false,
    onAcknowledge: (id: String, closeAfter: Boolean) -> Unit,
    onFollowLink: (NoticeItem) -> Unit,
    onBackdropDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isDark = LocalIsDarkTheme.current
    val scaledDensity = LocalDensity.current
    val scope = rememberCoroutineScope()
    val current = notices.getOrNull(activeIndex.coerceIn(0, (notices.size - 1).coerceAtLeast(0))) ?: return
    ModalPresenceEffect()

    val isPoll = current.type == "poll"
    val kindLabel = if (isPoll) "功能投票" else "维护公告"
    val hasUrl = current.url.startsWith("https://")
    val more = notices.size > 1
    val ackLabel = if (more) "下一条" else "我知道了"
    val linkLabel = if (isPoll) "前往参与 ↗" else "查看详情 ↗"

    var visible by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    // If dismissNotice fails, busy returns to false while the exit animation already hid the
    // dialog; restore visibility so the spotlight never becomes an unclosable permanent overlay.
    LaunchedEffect(busy) {
        if (!busy && closing) {
            closing = false
            visible = true
        }
    }

    fun animateAndRun(action: () -> Unit) {
        if (busy || closing) return
        closing = true
        visible = false
        scope.launch {
            delay(130L)
            action()
        }
    }

    Dialog(
        onDismissRequest = { animateAndRun(onBackdropDismiss) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
        ),
    ) {
        // Match WebUI's airy .notice-modal::backdrop (0.36 light / 0.56 dark) instead of Android's heavy 0.60 dim.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(if (isDark) 0.56f else 0.36f)
        }

        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            Box(contentAlignment = Alignment.Center) {
                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(180)) +
                        scaleIn(tween(180, easing = FastOutSlowInEasing), initialScale = 0.97f) +
                        slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 28 },
                    exit = fadeOut(tween(130)) +
                        scaleOut(tween(130), targetScale = 0.97f),
                ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .widthIn(max = 284.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = tokens.card,
                    border = BorderStroke(1.dp, tokens.cardBorder),
                    shadowElevation = 8.dp,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Top eyebrow: tiny dot + type label, right counter + subtle close (marks read so it won't nag).
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 10.dp, top = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(tokens.onCanvasSecondary.copy(alpha = 0.7f)),
                                )
                                Text(
                                    text = kindLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = tokens.onCanvasSecondary,
                                )
                                if (more) {
                                    Text(
                                        text = "· ${activeIndex.coerceIn(0, notices.lastIndex) + 1} / ${notices.size}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                        color = tokens.onCanvasSecondary.copy(alpha = 0.75f),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { animateAndRun { onAcknowledge(current.id, true) } },
                                enabled = !busy && !closing,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "关闭且不再提示",
                                    tint = tokens.onCanvasSecondary.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        // Compact WebUI-matched title & scrollable multi-line body.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(
                                text = current.title,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 16.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 22.sp,
                                ),
                                color = tokens.onCanvas,
                            )
                            if (current.body.isNotBlank()) {
                                Text(
                                    text = current.body,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 21.sp,
                                    ),
                                    color = tokens.onCanvasSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState()),
                                )
                            }
                        }

                        // Borderless right-aligned actions matching WebUI .notice-actions.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasUrl) {
                                TextButton(
                                    onClick = {
                                        if (!more) animateAndRun { onAcknowledge(current.id, true) }
                                        else onAcknowledge(current.id, false)
                                    },
                                    enabled = !busy && !closing,
                                ) {
                                    Text(
                                        text = ackLabel,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = tokens.onCanvasSecondary,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        if (!more) animateAndRun { onFollowLink(current) }
                                        else onFollowLink(current)
                                    },
                                    enabled = !busy && !closing,
                                ) {
                                    Text(
                                        text = linkLabel,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = tokens.accent,
                                    )
                                }
                            } else {
                                TextButton(
                                    onClick = {
                                        if (!more) animateAndRun { onAcknowledge(current.id, true) }
                                        else onAcknowledge(current.id, false)
                                    },
                                    enabled = !busy && !closing,
                                ) {
                                    Text(
                                        text = ackLabel,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = tokens.accent,
                                    )
                                }
                            }
                        }
                    }
                }
                }
                LocalModalSnackbarHostState.current?.let {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(0.86f)
                            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        SnackbarHost(it)
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeHistoryModal(
    items: List<NoticeItem>,
    loading: Boolean,
    busy: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onMarkRead: (String) -> Unit,
    onMarkAllRead: () -> Unit,
    onOpenUrl: (NoticeItem) -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isDark = LocalIsDarkTheme.current
    val unreadCount = items.count { !it.isRead }
    val sorted = remember(items) {
        items.sortedBy { if (it.isRead) 1 else 0 }
    }

    DualSheetModal(
        title = "公告与历史通知",
        subtitle = when {
            loading && items.isEmpty() -> "正在获取最新公告…"
            items.isEmpty() -> "当前暂无公告记录"
            unreadCount > 0 -> "未读 $unreadCount 条 · 共 ${items.size} 条"
            else -> "已全部阅读 · 共 ${items.size} 条历史通知"
        },
        onDismiss = onClose,
        dismissable = !busy,
        presentation = ModalPresentation.CENTER,
        maxWidthFraction = 0.88f,
        maxWidth = 356.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DualTonalButton(
                text = if (loading) "刷新中…" else "检查最新",
                onClick = onRefresh,
                enabled = !loading && !busy,
            )
            if (unreadCount > 0) {
                DualTonalButton(
                    text = "全部标为已读",
                    onClick = onMarkAllRead,
                    enabled = !busy && !loading,
                )
            }
        }

        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.red,
            )
        }

        if (loading && items.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("正在读取公告缓存…", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
            }
        } else if (sorted.isEmpty()) {
            Text(
                text = "暂无维护公告或历史通知。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                modifier = Modifier.padding(vertical = 10.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                sorted.forEach { notice ->
                    val isPoll = notice.type == "poll"
                    val kindLabel = if (isPoll) "功能投票" else "维护公告"
                    val hasUrl = notice.url.startsWith("https://")
                    val alpha = if (notice.isRead) 0.78f else 1f
                    DualCard(
                        containerColor = tokens.cardHigh.copy(alpha = if (isDark) 0.72f else 0.52f),
                        insidePadding = PaddingValues(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (notice.isRead) tokens.onCanvasSecondary.copy(alpha = 0.35f) else tokens.accent),
                                )
                                Text(
                                    text = kindLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                            Text(
                                text = if (notice.isRead) "已读" else "未读",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (notice.isRead) tokens.onCanvasSecondary.copy(alpha = 0.65f) else tokens.accent,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = notice.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas.copy(alpha = alpha),
                        )
                        if (notice.body.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = notice.body,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = tokens.onCanvasSecondary.copy(alpha = alpha),
                            )
                        }
                        if (hasUrl || !notice.isRead) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!notice.isRead) {
                                    TextButton(
                                        onClick = { onMarkRead(notice.id) },
                                        enabled = !busy,
                                    ) {
                                        Text("标为已读", color = tokens.onCanvasSecondary)
                                    }
                                }
                                if (hasUrl) {
                                    TextButton(
                                        onClick = { onOpenUrl(notice) },
                                        enabled = !busy,
                                    ) {
                                        Text(
                                            text = if (isPoll) "前往参与 ↗" else "查看详情 ↗",
                                            fontWeight = FontWeight.SemiBold,
                                            color = tokens.accent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
