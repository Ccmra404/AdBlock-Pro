package com.ccmra.adblockpro.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.NoticeItem
import com.ccmra.adblockpro.data.OperationLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.data.RuleSourcesSnapshot
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.data.UpdateCheckResult
import com.ccmra.adblockpro.ui.screens.AdvancedWebToolModal
import com.ccmra.adblockpro.ui.screens.HomeScreen
import com.ccmra.adblockpro.ui.screens.LogsScreen
import com.ccmra.adblockpro.ui.screens.ObserveAndListsScreen
import com.ccmra.adblockpro.ui.screens.RulesScreen
import com.ccmra.adblockpro.ui.screens.SettingsScreen
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.web.BundledWebAssets
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationItem as MiuixNavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold

@Composable
fun AdBlockProApp(
    repository: AppRepository,
    webAssets: BundledWebAssets,
    prefs: UiPreferencesState,
    statusNotificationEnabled: Boolean,
    privateDnsOverrideMode: String?,
    onUpdatePrefs: (UiPreferencesState) -> Unit,
    onToggleStatusNotification: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val tokens = LocalAppTokens.current
    val uiStyle = LocalUiStyle.current

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var overviewLoading by remember { mutableStateOf(true) }
    var busyAction by remember { mutableStateOf<String?>(null) }

    var sourcesSnapshot by remember { mutableStateOf(RuleSourcesSnapshot()) }
    var updatingRules by remember { mutableStateOf(false) }
    var updateProgressLog by remember { mutableStateOf("") }

    var queryLogResult by remember { mutableStateOf<QueryLogResult?>(null) }
    var queryLogEnabled by remember { mutableStateOf<Boolean?>(null) }
    var queryLoading by remember { mutableStateOf(false) }
    var selectedUid by remember { mutableStateOf<Int?>(null) }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var blacklist by remember { mutableStateOf<List<String>>(emptyList()) }
    var whitelist by remember { mutableStateOf<List<String>>(emptyList()) }

    var logs by remember { mutableStateOf<List<OperationLogEntry>>(emptyList()) }
    var logsLoading by remember { mutableStateOf(false) }
    var logDetailTitle by remember { mutableStateOf<String?>(null) }
    var logDetailBody by remember { mutableStateOf<String?>(null) }

    var notices by remember { mutableStateOf<List<NoticeItem>>(emptyList()) }
    var showNoticesDialog by remember { mutableStateOf(false) }
    var diagnoseRunning by remember { mutableStateOf(false) }
    var diagnoseOutput by remember { mutableStateOf<String?>(null) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var showAdvancedToolbox by remember { mutableStateOf(false) }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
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

    fun runAction(label: String, afterRefreshRules: Boolean = false, block: suspend () -> com.ccmra.adblockpro.data.ActionResult) {
        scope.launch {
            busyAction = label
            val res = block()
            busyAction = null
            showMessage(res.message)
            refreshOverview()
            if (afterRefreshRules) refreshRules()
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
            MainTab.RULES -> refreshRules()
            MainTab.OBSERVE -> {
                refreshQueryLog(selectedUid)
                refreshPersonalLists()
            }
            MainTab.SETTINGS -> refreshOverview()
            MainTab.LOGS -> refreshLogs()
        }
    }

    if (showAdvancedToolbox) {
        AdvancedWebToolModal(
            webAssets = webAssets,
            onClose = {
                showAdvancedToolbox = false
                refreshOverview()
                refreshRules()
                refreshPersonalLists()
            },
        )
        return
    }

    val topBar: @Composable () -> Unit = {
        AppTopBar(
            tab = currentTab,
            running = snapshot?.module?.state == "active" || snapshot?.core != null,
            unreadNotices = notices.size,
            uiStyle = uiStyle,
            isLoading = overviewLoading || queryLoading || logsLoading,
            onOpenNotices = {
                showNoticesDialog = true
                scope.launch { notices = repository.loadNotices(forceRefresh = true) }
            },
            onQuickToggleStyle = {
                val next = if (prefs.style == UiStyle.MIUIX) UiStyle.MATERIAL else UiStyle.MIUIX
                onUpdatePrefs(prefs.copy(style = next))
                showMessage("已切换为「${next.label}」风格")
            },
            onRefresh = {
                when (currentTab) {
                    MainTab.HOME, MainTab.SETTINGS -> refreshOverview()
                    MainTab.RULES -> {
                        refreshOverview()
                        refreshRules()
                    }
                    MainTab.OBSERVE -> {
                        refreshQueryLog(selectedUid)
                        refreshPersonalLists()
                    }
                    MainTab.LOGS -> refreshLogs()
                }
            },
        )
    }

    val renderTabContent: @Composable (Modifier, Boolean) -> Unit = { contentMod, isWide ->
        when (currentTab) {
            MainTab.HOME -> HomeScreen(
                snapshot = snapshot,
                isLoading = overviewLoading,
                busyAction = busyAction,
                isWide = isWide,
                onRefresh = ::refreshOverview,
                onToggleFiltering = { enabled ->
                    runAction("filtering") { repository.setFiltering(enabled) }
                },
                onClearCache = {
                    runAction("cache") { repository.clearDnsCache() }
                },
                onDisablePrivateDns = {
                    runAction("private_dns") { repository.disablePrivateDns() }
                },
                onRunDiagnose = {
                    diagnoseOutput = "正在执行环境诊断…"
                    diagnoseRunning = true
                    scope.launch {
                        val res = repository.runDiagnoseWithProgress { log -> diagnoseOutput = log }
                        diagnoseRunning = false
                        if (!res.ok) showMessage(res.message)
                        refreshOverview()
                    }
                },
                onNavigateTab = { currentTab = it },
                modifier = contentMod,
            )
            MainTab.RULES -> RulesScreen(
                snapshot = snapshot,
                sourcesSnapshot = sourcesSnapshot,
                updatingRules = updatingRules,
                updateProgressLog = updateProgressLog,
                busyAction = busyAction,
                onSelectMode = { mode ->
                    runAction("mode", afterRefreshRules = true) { repository.setBlockingMode(mode) }
                },
                onToggleSource = { src, enabled ->
                    runAction("source", afterRefreshRules = true) { repository.setSourceEnabled(src.url, enabled) }
                },
                onAddSource = { url, name ->
                    runAction("add_source", afterRefreshRules = true) { repository.addCustomSource(url, name) }
                },
                onRemoveSource = { src ->
                    runAction("rm_source", afterRefreshRules = true) { repository.removeSource(src.url) }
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
                modifier = contentMod,
            )
            MainTab.OBSERVE -> ObserveAndListsScreen(
                queryLogResult = queryLogResult,
                queryLogEnabled = queryLogEnabled,
                queryLoading = queryLoading,
                selectedUid = selectedUid,
                installedApps = installedApps,
                blacklist = blacklist,
                whitelist = whitelist,
                busyAction = busyAction,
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
                    scope.launch {
                        busyAction = "personal_add"
                        val res = repository.addPersonalDomain(isBlock, domain, applyNow = true)
                        busyAction = null
                        showMessage(res.message)
                        refreshPersonalLists()
                        refreshOverview()
                    }
                },
                onRemovePersonalDomain = { isBlock, domain ->
                    scope.launch {
                        busyAction = "personal_rm"
                        val res = repository.removePersonalDomain(isBlock, domain, applyNow = true)
                        busyAction = null
                        showMessage(res.message)
                        refreshPersonalLists()
                        refreshOverview()
                    }
                },
                modifier = contentMod,
            )
            MainTab.SETTINGS -> SettingsScreen(
                snapshot = snapshot,
                prefs = prefs,
                statusNotificationEnabled = statusNotificationEnabled,
                busyAction = busyAction,
                onChangeStyle = { style ->
                    onUpdatePrefs(prefs.copy(style = style))
                    showMessage("已切换为「${style.label}」风格")
                },
                onChangeThemeMode = { mode -> onUpdatePrefs(prefs.copy(themeMode = mode)) },
                onChangeAccent = { accent -> onUpdatePrefs(prefs.copy(accent = accent)) },
                onToggleTakeover = { enabled ->
                    runAction("takeover") { repository.setTakeover(enabled) }
                },
                onTogglePerAppTproxy = { enabled ->
                    runAction("tproxy") { repository.setPerAppTproxy(enabled) }
                },
                onToggleHttpDns = { enabled ->
                    runAction("httpdns") { repository.setHttpDns(enabled) }
                },
                onToggleVpnCompat = { enabled ->
                    runAction("vpn") { repository.setSimpleConfig("vpn-compat", enabled, "VPN 自动避让") }
                },
                onToggleAutoUpdate = { enabled ->
                    runAction("auto_update") { repository.setSimpleConfig("auto-update", enabled, "规则自动更新") }
                },
                onToggleAutostart = { enabled ->
                    runAction("autostart") { repository.setSimpleConfig("autostart", enabled, "开机自启") }
                },
                onToggleNoticeChannel = { enabled ->
                    runAction("notice") { repository.setSimpleConfig("notice", enabled, "维护公告频道") }
                },
                onToggleStatusNotification = onToggleStatusNotification,
                onCheckUpdate = {
                    scope.launch {
                        busyAction = "check_update"
                        val res = repository.checkModuleUpdate()
                        busyAction = null
                        updateCheckResult = res
                    }
                },
                onClearCache = { runAction("cache") { repository.clearDnsCache() } },
                onRestartCore = { runAction("restart") { repository.restartCore() } },
                onRunDiagnose = {
                    diagnoseOutput = "正在执行环境诊断…"
                    diagnoseRunning = true
                    scope.launch {
                        val res = repository.runDiagnoseWithProgress { log -> diagnoseOutput = log }
                        diagnoseRunning = false
                        if (!res.ok) showMessage(res.message)
                        refreshOverview()
                    }
                },
                onOpenAdvancedToolbox = { showAdvancedToolbox = true },
                modifier = contentMod,
            )
            MainTab.LOGS -> LogsScreen(
                logs = logs,
                loading = logsLoading,
                selectedDetailTitle = logDetailTitle,
                selectedDetailBody = logDetailBody,
                onRefresh = ::refreshLogs,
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
                modifier = contentMod,
            )
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.canvas),
    ) {
        val isWide = maxWidth >= 600.dp
        if (isWide) {
            // Responsive wide layout (tablets / foldables / landscape): NavigationRail + centered pane
            Scaffold(
                containerColor = tokens.canvas,
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { innerPadding ->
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
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 960.dp),
                        ) {
                            topBar()
                        }
                        renderTabContent(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .widthIn(max = 960.dp),
                            true,
                        )
                    }
                }
            }
        } else if (uiStyle == UiStyle.MIUIX) {
            // Authentic HyperOS Miuix Scaffold + Miuix NavigationBar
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
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    renderTabContent(Modifier.fillMaxSize(), false)
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp),
                    ) {
                        SnackbarHost(snackbarHostState)
                    }
                }
            }
        } else {
            // Authentic Android Native Material 3 Scaffold + M3 NavigationBar
            Scaffold(
                containerColor = tokens.canvas,
                topBar = topBar,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    NavigationBar(
                        containerColor = tokens.navBar,
                        tonalElevation = 0.dp,
                    ) {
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
                renderTabContent(
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    false,
                )
            }
        }
    }

    if (showNoticesDialog) {
        NoticesDialog(
            notices = notices,
            onDismissNotice = { id ->
                scope.launch { notices = repository.dismissNotice(id) }
            },
            onOpenUrl = { url ->
                if (url.startsWith("https://")) {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        showMessage("无法打开外部链接")
                    }
                }
            },
            onClose = { showNoticesDialog = false },
        )
    }

    if (diagnoseOutput != null) {
        AlertDialog(
            onDismissRequest = { if (!diagnoseRunning) diagnoseOutput = null },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("环境诊断", fontWeight = FontWeight.SemiBold)
                    if (diagnoseRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                }
            },
            text = {
                Text(
                    text = diagnoseOutput.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { diagnoseOutput = null },
                    enabled = !diagnoseRunning,
                ) {
                    Text("关闭")
                }
            },
        )
    }

    updateCheckResult?.let { result ->
        AlertDialog(
            onDismissRequest = { updateCheckResult = null },
            title = { Text("更新检查结果", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = result.raw.ifBlank { result.summary },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { updateCheckResult = null }) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun AppTopBar(
    tab: MainTab,
    running: Boolean,
    unreadNotices: Int,
    uiStyle: UiStyle,
    isLoading: Boolean,
    onOpenNotices: () -> Unit,
    onQuickToggleStyle: () -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.canvas)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(if (uiStyle == UiStyle.MIUIX) RoundedCornerShape(10.dp) else CircleShape)
                        .background(tokens.iconWell),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = tokens.onCanvas,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Text(
                    text = if (tab == MainTab.HOME) "AdBlock Pro" else tab.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp,
                    ),
                    color = tokens.onCanvas,
                )
                if (tab == MainTab.HOME) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (running) tokens.green else tokens.amber),
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenNotices) {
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
                            tint = tokens.onCanvas,
                        )
                    }
                }
                IconButton(onClick = onQuickToggleStyle) {
                    Icon(
                        imageVector = Icons.Rounded.Style,
                        contentDescription = "切换界面风格",
                        tint = tokens.onCanvas,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isLoading) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        tint = tokens.onCanvas,
                    )
                }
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
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("维护公告", fontWeight = FontWeight.SemiBold) },
        text = {
            if (notices.isEmpty()) {
                Text(
                    text = "当前暂无新的维护公告。如需管理通知栏状态卡片或版本更新，请前往「设置 → 通知与更新」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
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
                                Text(
                                    text = notice.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (notice.url.startsWith("https://")) {
                                    DualTonalButton(
                                        text = "查看详情",
                                        onClick = { onOpenUrl(notice.url) },
                                    )
                                }
                                DualTonalButton(
                                    text = "不再提醒",
                                    onClick = { onDismissNotice(notice.id) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text("关闭") }
        },
    )
}
