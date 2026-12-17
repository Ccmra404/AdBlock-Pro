package com.ccmra.adblockpro.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Style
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppRepository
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
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.PulsingStatusDot
import com.ccmra.adblockpro.ui.theme.springClickable
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationItem as MiuixNavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold

@Composable
fun AdBlockProApp(
    repository: AppRepository,
    prefs: UiPreferencesState,
    statusNotificationEnabled: Boolean,
    privateDnsOverrideMode: String?,
    onUpdatePrefs: (UiPreferencesState) -> Unit,
    onToggleStatusNotification: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val tokens = LocalAppTokens.current
    val uiStyle = LocalUiStyle.current

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var overviewLoading by remember { mutableStateOf(true) }
    var busyAction by remember { mutableStateOf<String?>(null) }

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

    // Lists & Domain Observation
    var queryLogResult by remember { mutableStateOf<QueryLogResult?>(null) }
    var queryLogEnabled by remember { mutableStateOf<Boolean?>(null) }
    var queryLoading by remember { mutableStateOf(false) }
    var selectedUid by remember { mutableStateOf<Int?>(null) }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var observationRunning by remember { mutableStateOf(false) }
    var observationStatus by remember { mutableStateOf("") }
    var observationResults by remember { mutableStateOf<List<ObservationDomain>>(emptyList()) }
    var observationError by remember { mutableStateOf<String?>(null) }
    var blacklist by remember { mutableStateOf<List<String>>(emptyList()) }
    var whitelist by remember { mutableStateOf<List<String>>(emptyList()) }
    var sharedRules by remember { mutableStateOf<List<String>>(emptyList()) }

    // Settings
    var dnsPolicy by remember { mutableStateOf<DnsPolicyInfo?>(null) }
    var dnsPolicyLoading by remember { mutableStateOf(false) }
    var activeWebTool by remember { mutableStateOf<WebToolSection?>(null) }

    // Logs
    var logs by remember { mutableStateOf<List<OperationLogEntry>>(emptyList()) }
    var logsLoading by remember { mutableStateOf(false) }
    var logDetailTitle by remember { mutableStateOf<String?>(null) }
    var logDetailBody by remember { mutableStateOf<String?>(null) }

    // Notices, Diagnostics & Update Check
    var notices by remember { mutableStateOf<List<NoticeItem>>(emptyList()) }
    var showNoticesDialog by remember { mutableStateOf(false) }
    var diagnoseRunning by remember { mutableStateOf(false) }
    var diagnoseOutput by remember { mutableStateOf<String?>(null) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }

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
        scope.launch {
            overviewLoading = true
            val loaded = repository.loadSnapshot()
            snapshot = if (!privateDnsOverrideMode.isNullOrBlank() && loaded.module != null) {
                loaded.copy(module = loaded.module.copy(privateDnsMode = privateDnsOverrideMode))
            } else {
                loaded
            }
            overviewLoading = false
        }
    }

    fun refreshRules() {
        scope.launch {
            sourcesSnapshot = repository.loadRuleSources()
        }
    }

    fun loadCatalog(forceRefresh: Boolean, silent: Boolean = false) {
        scope.launch {
            val prevRev = catalog?.revision ?: 0L
            if (!silent) {
                catalogLoading = true
                catalogError = null
            }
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
            if (!silent) catalogLoading = false
        }
    }

    fun refreshQueryLog(uid: Int? = selectedUid) {
        scope.launch {
            queryLoading = true
            queryLogEnabled = repository.loadQueryLogEnabled()
            queryLogResult = repository.loadQueryLog(uid = uid, limit = 200)
            queryLoading = false
        }
    }

    fun refreshPersonalLists() {
        scope.launch {
            val (b, w) = repository.loadPersonalLists()
            blacklist = b
            whitelist = w
        }
    }

    fun refreshLogs() {
        scope.launch {
            logsLoading = true
            logs = repository.loadOperationLogs()
            logsLoading = false
        }
    }

    fun runAction(
        label: String,
        afterRefreshRules: Boolean = false,
        afterRefreshLists: Boolean = false,
        block: suspend () -> ActionResult,
    ) {
        scope.launch {
            busyAction = label
            val res = block()
            busyAction = null
            showMessage(res.message)
            refreshOverview()
            if (afterRefreshRules) refreshRules()
            if (afterRefreshLists) refreshPersonalLists()
        }
    }

    fun startDiagnose() {
        diagnoseOutput = "正在执行环境诊断…"
        diagnoseRunning = true
        scope.launch {
            val res = repository.runDiagnoseWithProgress { log -> diagnoseOutput = log }
            diagnoseRunning = false
            if (!res.ok) showMessage(res.message)
            refreshOverview()
        }
    }

    LaunchedEffect(Unit) {
        refreshOverview()
        launch { notices = repository.loadNotices(forceRefresh = false) }
        launch { installedApps = repository.loadInstalledApps(context) }
    }

    LaunchedEffect(privateDnsOverrideMode) {
        val current = snapshot ?: return@LaunchedEffect
        val mod = current.module ?: return@LaunchedEffect
        if (!privateDnsOverrideMode.isNullOrBlank()) {
            snapshot = current.copy(module = mod.copy(privateDnsMode = privateDnsOverrideMode))
        }
    }

    LaunchedEffect(currentTab) {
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

    val topBar: @Composable () -> Unit = {
        val isDark = LocalIsDarkTheme.current
        val filteringOn = snapshot?.core?.filteringEnabled ?: snapshot?.module?.filteringEnabled ?: true
        val heroTone = resolveHeroSummary(snapshot, filteringOn).tone
        AppTopBar(
            statusTone = heroTone,
            unreadNotices = notices.size,
            isDark = isDark,
            onOpenNotices = {
                showNoticesDialog = true
                scope.launch { notices = repository.loadNotices(forceRefresh = true) }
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
            when (targetTab) {
                MainTab.HOME -> HomeScreen(
                    snapshot = snapshot,
                    busyAction = busyAction,
                    isWide = isWide,
                    onRefresh = ::refreshOverview,
                    onToggleFiltering = { enabled ->
                        runAction("filtering") { repository.setFiltering(enabled) }
                    },
                    onDisablePrivateDns = {
                        runAction("private_dns") { repository.disablePrivateDns() }
                    },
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
                    onOpenCatalog = {
                        if (catalog == null && !catalogLoading) loadCatalog(forceRefresh = false)
                        if (!catalogAutoRefreshed) loadCatalog(forceRefresh = true, silent = true)
                    },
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
                    onRemoveSubscription = { sub ->
                        runAction("sub_remove", afterRefreshRules = true) { repository.removeSubscription(sub) }
                    },
                    onUpdateRules = {
                        if (updatingRules) return@RulesScreen
                        updatingRules = true
                        updateProgressLog = "正在拉取并校验规则订阅…"
                        scope.launch {
                            val res = repository.updateRulesWithProgress { log -> updateProgressLog = log }
                            updatingRules = false
                            showMessage(res.message)
                            refreshOverview()
                            refreshRules()
                        }
                    },
                    onToggleAutoUpdate = { enabled ->
                        runAction("auto_update") { repository.setSimpleConfig("auto-update", enabled, "每日更新规则") }
                    },
                    onCheckDomain = { domain ->
                        scope.launch {
                            domainCheckLoading = true
                            domainCheckResult = repository.checkDomain(domain)
                            domainCheckLoading = false
                        }
                    },
                    onQuickBlockDomain = { domain ->
                        runAction("quick_block", afterRefreshLists = true) {
                            repository.addPersonalDomain(isBlock = true, rawDomain = domain, applyNow = true)
                        }
                    },
                    onQuickAllowDomain = { domain ->
                        runAction("quick_allow", afterRefreshLists = true) {
                            repository.addPersonalDomain(isBlock = false, rawDomain = domain, applyNow = true)
                        }
                    },
                    onRollbackHistory = { entry ->
                        runAction("rollback", afterRefreshRules = true) { repository.rollbackHistory(entry.id) }
                    },
                    onOpenSharedRules = { currentTab = MainTab.LISTS },
                    onShowMessage = ::showMessage,
                    modifier = Modifier.fillMaxSize(),
                )
                MainTab.LISTS -> ObserveAndListsScreen(
                    sniSupported = snapshot?.module?.sniSupported == true,
                    queryLogResult = queryLogResult,
                    queryLogEnabled = queryLogEnabled,
                    queryLoading = queryLoading,
                    selectedUid = selectedUid,
                    installedApps = installedApps,
                    observationRunning = observationRunning,
                    observationStatus = observationStatus,
                    observationResults = observationResults,
                    observationError = observationError,
                    blacklist = blacklist,
                    whitelist = whitelist,
                    sharedRules = sharedRules,
                    busyAction = busyAction,
                    onRefreshApps = {
                        scope.launch {
                            installedApps = repository.loadInstalledApps(context)
                            showMessage("已刷新应用列表（${installedApps.size} 个）")
                        }
                    },
                    onStartTimedObservation = { pkg, durationSec, sni ->
                        if (observationRunning) return@ObserveAndListsScreen
                        observationRunning = true
                        observationError = null
                        observationStatus = "正在准备 $durationSec 秒域名观察并打开目标应用…"
                        scope.launch {
                            val (domains, err) = repository.runObservationJob(
                                durationSec = durationSec,
                                packageName = pkg,
                                sniEnabled = sni,
                                onStatus = { observationStatus = it },
                            )
                            observationRunning = false
                            observationResults = domains
                            observationError = err
                            if (err == null) showMessage("观察完成，记录到 ${domains.size} 个域名")
                        }
                    },
                    onSelectUid = { uid ->
                        selectedUid = uid
                        refreshQueryLog(uid)
                    },
                    onRefreshQueryLog = { refreshQueryLog(selectedUid) },
                    onToggleQueryLogEnabled = { enabled ->
                        scope.launch {
                            busyAction = "querylog_toggle"
                            val res = repository.setQueryLogEnabled(enabled)
                            busyAction = null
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
                        scope.launch { sharedRules = repository.loadSharedRules() }
                    },
                    onSyncSharedRules = {
                        runAction("sync_shared") {
                            val res = repository.syncSharedRules()
                            if (res.ok) sharedRules = repository.loadSharedRules()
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
                            dnsPolicy = repository.loadDnsPolicy(snapshot?.module?.httpdnsBlocked ?: false)
                            dnsPolicyLoading = false
                        }
                    },
                    onSaveDnsPolicy = { updated ->
                        val prevHttpDns = snapshot?.module?.httpdnsBlocked ?: false
                        runAction("dns_policy") { repository.saveDnsPolicy(updated, prevHttpDns) }
                    },
                    onRunDiagnose = ::startDiagnose,
                    onRestartCore = { runAction("restart") { repository.restartCore() } },
                    onEmergencyDisableTakeover = { runAction("emergency_off") { repository.setTakeover(false) } },
                    onCheckUpdate = {
                        scope.launch {
                            busyAction = "check_update"
                            val res = repository.checkModuleUpdate()
                            busyAction = null
                            updateCheckResult = res
                        }
                    },
                    onOpenExternalUrl = ::openExternalUrl,
                    onOpenWebTool = { section -> activeWebTool = section },
                    modifier = Modifier.fillMaxSize(),
                )
                MainTab.LOGS -> LogsScreen(
                    logs = logs,
                    loading = logsLoading,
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
                    onOpenDetail = { entry ->
                        logDetailTitle = AppDataParsers.humanActionTitle(entry.action, entry.argument)
                        logDetailBody = "正在读取日志输出…"
                        scope.launch {
                            logDetailBody = repository.loadOperationLogDetail(entry.id)
                        }
                    },
                    onDismissDetail = {
                        logDetailTitle = null
                        logDetailBody = null
                    },
                    onClearLogs = {
                        scope.launch {
                            val res = repository.clearOperationLogs()
                            showMessage(res.message)
                            refreshLogs()
                        }
                    },
                    onShowMessage = ::showMessage,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    // Shared top-level dialogs — rendered INSIDE MiuixScaffold when in Miuix mode so
    // SuperDialog & SuperBottomSheet attach cleanly to MiuixScaffold's popupHost.
    val renderTopLevelDialogs: @Composable () -> Unit = {
        if (showNoticesDialog) {
            NoticesDialog(
                notices = notices,
                onDismissNotice = { id -> scope.launch { notices = repository.dismissNotice(id) } },
                onOpenUrl = ::openExternalUrl,
                onClose = { showNoticesDialog = false },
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

        updateCheckResult?.let { result ->
            DualConfirmDialog(
                title = "更新检查结果",
                onDismiss = { updateCheckResult = null },
                confirmText = "知道了",
                onConfirm = { updateCheckResult = null },
                dismissText = null,
            ) {
                Text(
                    text = result.raw.ifBlank { result.summary },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvas,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                )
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
                        Box(modifier = Modifier.fillMaxWidth().widthIn(max = 960.dp)) { topBar() }
                        renderTabContent(Modifier.weight(1f).fillMaxWidth().widthIn(max = 960.dp), true)
                    }
                }
                renderTopLevelDialogs()
            }
            if (uiStyle == UiStyle.MIUIX) {
                MiuixScaffold(containerColor = tokens.canvas) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        wideContent(innerPadding)
                        Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                            SnackbarHost(snackbarHostState)
                        }
                    }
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
                topBar = topBar,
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
                    Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                        SnackbarHost(snackbarHostState)
                    }
                }
                renderTopLevelDialogs()
            }
        } else {
            Scaffold(
                containerColor = tokens.canvas,
                topBar = topBar,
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

@Composable
private fun AppTopBar(
    statusTone: HeroStateTone,
    unreadNotices: Int,
    isDark: Boolean,
    onOpenNotices: () -> Unit,
    onQuickToggleStyle: () -> Unit,
    onQuickToggleTheme: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.canvas)
            .statusBarsPadding()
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
    onDismissNotice: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    DualSheetModal(
        title = "维护公告",
        subtitle = if (notices.isEmpty()) "当前暂无新的维护公告" else "共 ${notices.size} 条公告",
        onDismiss = onClose,
    ) {
        if (notices.isEmpty()) {
            Text(
                text = "当前暂无新的维护公告。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                notices.forEach { notice ->
                    DualCard(insidePadding = PaddingValues(14.dp)) {
                        Text(
                            text = notice.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        if (notice.body.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(notice.body, style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (notice.url.startsWith("https://")) {
                                DualTonalButton(text = "查看详情", onClick = { onOpenUrl(notice.url) })
                            }
                            DualTonalButton(text = "不再提醒", onClick = { onDismissNotice(notice.id) })
                        }
                    }
                }
            }
        }
    }
}
