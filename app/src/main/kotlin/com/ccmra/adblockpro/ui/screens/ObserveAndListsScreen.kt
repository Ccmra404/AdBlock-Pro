package com.ccmra.adblockpro.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ccmra.adblockpro.data.AiAnalysisItem
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppScopedRules
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ObservationDomain
import com.ccmra.adblockpro.data.QueryLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualCheckbox
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualIconWell
import com.ccmra.adblockpro.ui.theme.DualLinearProgress
import com.ccmra.adblockpro.ui.theme.DualLoadingCard
import com.ccmra.adblockpro.ui.theme.DualMenuOption
import com.ccmra.adblockpro.ui.theme.DualPopupMenu
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSheenCard
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset
import com.ccmra.adblockpro.ui.theme.LocalIsDarkTheme
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.ui.theme.m3HorizontalJoinedShape
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale

private val OBSERVE_DURATIONS = listOf(5, 10, 15, 30)

private enum class VerdictFilter(val label: String, val apiValue: String?) {
    ALL("全部", null),
    BLOCKED("已拦截", "blocked"),
    ALLOWED("未拦截", "allowed"),
    WHITELISTED("白名单", "whitelisted"),
    REWRITTEN("已重写", "rewritten"),
}

private enum class ObservationFilter(val label: String) {
    ALL("全部"),
    SUSPECT("疑似漏拦"),
    ALLOWED("未拦截"),
    BLOCKED("已拦截"),
}

/**
 * 1:1 feature-aligned Lists & Observation page matching `webroot/app.js` `personalRulesPage()`:
 * - Prominent Domain Observation hero card (expanded by default) with BOTH:
 *   1) Original timed app observation (`--observe` + SNI + SDK pre-labels + 1-tap block/allow)
 *   2) Zero-su live loopback DNS query stream (`GET /api/v1/querylog`)
 * - 名单概览 (2 balanced count cards + Export)
 * - 拦截名单 / 放行名单 segmented list with add, search & delete
 * - Collapsible 导入规则（兼容 AdAway / bindhosts）
 * - 共享抓包规则库 modal
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ObserveAndListsScreen(
    snapshot: Snapshot? = null,
    hasIpv6Dns: Boolean = false,
    sniSupported: Boolean,
    ipv6DnsMode: String = "off",
    queryLogResult: QueryLogResult?,
    queryLogEnabled: Boolean?,
    queryLoading: Boolean,
    selectedUid: Int?,
    installedApps: List<InstalledAppInfo>,
    observationRunning: Boolean,
    observationStatus: String,
    observationResults: List<ObservationDomain>,
    observationTruncated: Boolean = false,
    observationError: String?,
    aiRunning: Boolean = false,
    aiStatus: String = "",
    aiMode: String = "analyze",
    aiResults: List<AiAnalysisItem> = emptyList(),
    aiError: String? = null,
    blacklist: List<String>,
    whitelist: List<String>,
    appRules: Map<Int, List<String>> = emptyMap(),
    personalListsError: String? = null,
    sharedRules: List<String>,
    sharedRulesError: String? = null,
    subscriptionNames: Map<Long, String> = emptyMap(),
    openSharedRulesTrigger: Int = 0,
    pendingQueryLogDomain: String? = null,
    pendingQueryLogToken: Int = 0,
    onConsumePendingQueryLogDomain: () -> Unit = {},
    isActiveTab: Boolean = true,
    busyAction: String?,
    onShowMessage: (String) -> Unit = {},
    onRefreshApps: () -> Unit,
    onStartTimedObservation: (pkg: String, durationSec: Int, sni: Boolean) -> Unit,
    onClearAppCache: (pkg: String, label: String) -> Unit,
    onExcludeApp: ((InstalledAppInfo) -> Unit)? = null,
    onRequestAiAnalysis: (domains: List<String>, falsePositive: Boolean) -> Unit,
    onClearAiResults: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onBatchImportPersonal: (isBlock: Boolean, domains: List<String>) -> Unit,
    onSelectUid: (Int?) -> Unit,
    onRefreshQueryLog: () -> Unit,
    onSelectQueryLogVerdict: (verdict: String?, refresh: Boolean) -> Unit = { _, _ -> },
    onSearchQueryLog: ((search: String?, refresh: Boolean) -> Unit)? = null,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onClearQueryLog: () -> Unit = {},
    onAddPersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    onRemovePersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    onSetAppScopedRule: ((uid: Int, appLabel: String, domain: String, allow: Boolean?) -> Unit)? = null,
    onImportPersonalText: (targetBlock: Boolean, text: String) -> Unit,
    onExportPersonalRules: () -> Unit,
    onOpenSharedRules: () -> Unit,
    onSyncSharedRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.CHINA) }
    val copyDomainsToClipboard: (List<String>) -> Unit = { domains ->
        val text = AppDataParsers.formatDomainsForCopy(domains)
        if (text == null) {
            onShowMessage("暂无可复制的有效域名")
        } else {
            val count = text.lineSequence().count()
            clipboard.setText(AnnotatedString(text))
            onShowMessage(if (count == 1) "已复制 $text" else "已复制 $count 个所选域名")
        }
    }
    val copyExternalAiPrompt: (List<String>) -> Unit = { domains ->
        val prompt = AppDataParsers.buildExternalAiPrompt(domains)
        if (prompt == null) {
            onShowMessage("请先选择有效的域名")
        } else {
            clipboard.setText(AnnotatedString(prompt))
            onShowMessage("已复制 AI 分析模板和所选域名")
        }
    }
    val shareExternalAiPrompt: (List<String>) -> Unit = { domains ->
        val prompt = AppDataParsers.buildExternalAiPrompt(domains)
        if (prompt == null) {
            onShowMessage("请先选择有效的域名")
        } else if (!shareTextToExternalApp(context, prompt, "分享给外部 AI")) {
            clipboard.setText(AnnotatedString(prompt))
            onShowMessage("无法调起系统分享，已复制 AI 分析模板到剪贴板")
        }
    }

    var observeMode by rememberSaveable { mutableIntStateOf(0) } // 0 = 定时观察, 1 = 实时查询流
    var observationCardExpanded by rememberSaveable { mutableStateOf(true) }
    var listTab by rememberSaveable { mutableIntStateOf(0) } // 0 = 拦截名单, 1 = 放行名单
    var selectedObservePkg by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedObserveApp = remember(installedApps, selectedObservePkg) {
        selectedObservePkg?.let { pkg -> installedApps.firstOrNull { it.packageName == pkg } }
    }
    var observeDurationIdx by rememberSaveable { mutableIntStateOf(1) } // default 10s
    var sniChecked by rememberSaveable { mutableStateOf(false) }
    var showObserveAppPicker by remember { mutableStateOf(false) }
    var showLiveAppPicker by remember { mutableStateOf(false) }
    var showFalsePositiveModal by remember { mutableStateOf(false) }
    var showFalsePositiveAppPicker by remember { mutableStateOf(false) }
    var showAdLeakModal by remember { mutableStateOf(false) }
    var showAdLeakAppPicker by remember { mutableStateOf(false) }
    var clearCacheTarget by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var excludeAppTarget by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var packageGuardTarget by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var detailQueryTarget by remember { mutableStateOf<QueryLogEntry?>(null) }
    var showAddAppRuleModal by remember { mutableStateOf(false) }
    var showAddAppRulePicker by remember { mutableStateOf(false) }
    var addAppRuleTarget by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var addAppRuleDomain by remember { mutableStateOf("") }
    var addAppRuleAllow by remember { mutableStateOf(true) }

    var selectedObservedDomains by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedAiDomains by remember { mutableStateOf<Set<String>>(emptySet()) }
    var observationFilter by remember { mutableStateOf(ObservationFilter.ALL) }

    var liveSearch by rememberSaveable { mutableStateOf("") }
    var lastServerQuerySearch by remember { mutableStateOf<String?>(null) }
    var liveVerdict by remember { mutableStateOf(VerdictFilter.ALL) }
    var autoRefresh by rememberSaveable { mutableStateOf(false) }

    var newDomain by rememberSaveable { mutableStateOf("") }
    var listSearch by rememberSaveable { mutableStateOf("") }
    var importExpanded by rememberSaveable { mutableStateOf(false) }
    var importTargetBlock by rememberSaveable { mutableStateOf(true) }
    var importText by rememberSaveable { mutableStateOf("") }
    var showSharedDialog by remember { mutableStateOf(false) }
    var domainOrigins by remember(context) { mutableStateOf(DomainOriginPrefs.load(context)) }
    val recordOriginsForApp: (Collection<String>, InstalledAppInfo?) -> Unit = { domains, app ->
        val updated = recordDomainOrigins(domainOrigins, domains, app)
        if (updated !== domainOrigins) {
            domainOrigins = updated
            DomainOriginPrefs.save(context, updated)
        }
    }
    val removeOriginIfUnused: (Boolean, String) -> Unit = { isBlock, domain ->
        val normalized = AppDataParsers.normalizeDomain(domain)
        val otherList = if (isBlock) whitelist else blacklist
        val stillInOtherList = otherList.any { AppDataParsers.normalizeDomain(it) == normalized }
        if (!stillInOtherList) {
            val updated = removeDomainOrigin(domainOrigins, domain)
            if (updated !== domainOrigins) {
                domainOrigins = updated
                DomainOriginPrefs.save(context, updated)
            }
        }
    }

    LaunchedEffect(observationResults) {
        val valid = observationResults.map { it.domain }.toSet()
        selectedObservedDomains = selectedObservedDomains.intersect(valid)
        observationFilter = ObservationFilter.ALL
    }

    LaunchedEffect(aiResults, aiMode) {
        selectedAiDomains = emptySet()
    }

    LaunchedEffect(aiRunning) {
        if (aiRunning && observeMode != 0) {
            observeMode = 0
        }
    }

    val dismissFalsePositiveWizard: (Boolean) -> Unit = { shouldRefresh ->
        if (showFalsePositiveModal) {
            showFalsePositiveModal = false
            val restored = liveVerdict.apiValue
            onSearchQueryLog?.invoke(lastServerQuerySearch, false)
            onSelectQueryLogVerdict(
                restored,
                shouldRefresh && queryLogEnabled != false && (restored != "blocked" || lastServerQuerySearch != null),
            )
        }
    }

    val dismissAdLeakWizard: (Boolean) -> Unit = { shouldRefresh ->
        if (showAdLeakModal) {
            showAdLeakModal = false
            val restored = liveVerdict.apiValue
            onSearchQueryLog?.invoke(lastServerQuerySearch, false)
            onSelectQueryLogVerdict(
                restored,
                shouldRefresh && queryLogEnabled != false && (restored != null || lastServerQuerySearch != null),
            )
        }
    }

    LaunchedEffect(isActiveTab) {
        if (!isActiveTab) {
            detailQueryTarget = null
            showFalsePositiveAppPicker = false
            dismissFalsePositiveWizard(false)
            showAdLeakAppPicker = false
            dismissAdLeakWizard(false)
        }
    }

    LaunchedEffect(openSharedRulesTrigger) {
        if (openSharedRulesTrigger > 0) {
            onOpenSharedRules()
            showSharedDialog = true
        }
    }

    var handledPendingQueryLogToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(pendingQueryLogToken, pendingQueryLogDomain) {
        if (pendingQueryLogToken == 0 || pendingQueryLogToken == handledPendingQueryLogToken) return@LaunchedEffect
        handledPendingQueryLogToken = pendingQueryLogToken
        val target = pendingQueryLogDomain?.trim()?.takeIf { it.isNotEmpty() }
        showFalsePositiveModal = false
        showFalsePositiveAppPicker = false
        showAdLeakModal = false
        showAdLeakAppPicker = false
        observeMode = 1
        if (target != null) {
            liveSearch = target
            lastServerQuerySearch = com.ccmra.adblockpro.data.normalizeQueryLogSearch(target)
            liveVerdict = VerdictFilter.ALL
            onSelectQueryLogVerdict(null, false)
            onSearchQueryLog?.invoke(target, false)
            if (queryLogEnabled != false) onRefreshQueryLog()
            onConsumePendingQueryLogDomain()
            observationCardExpanded = true
        } else {
            liveSearch = ""
            lastServerQuerySearch = null
            liveVerdict = VerdictFilter.BLOCKED
            onSelectQueryLogVerdict("blocked", false)
            onSearchQueryLog?.invoke(null, false)
            if (queryLogEnabled != false) onRefreshQueryLog()
            onConsumePendingQueryLogDomain()
            observationCardExpanded = true
        }
    }

    LaunchedEffect(observeMode, liveSearch, queryLogEnabled, installedApps) {
        if (observeMode != 1 || queryLogEnabled == false || onSearchQueryLog == null) return@LaunchedEffect
        val raw = com.ccmra.adblockpro.data.normalizeQueryLogSearch(liveSearch)
        // ASCII app names (e.g. "Chrome", "Telegram") do not exist in abp-dns
        // querylog fields; keep server unfiltered so client-side app-label filter works.
        val matchesAppLabel = raw != null && !raw.contains('.') &&
            installedApps.any { it.label.contains(raw, ignoreCase = true) }
        val normalized = if (matchesAppLabel) null else raw
        if (normalized == lastServerQuerySearch) return@LaunchedEffect
        if (normalized != null) delay(300L)
        lastServerQuerySearch = normalized
        onSearchQueryLog(normalized, true)
    }

    LaunchedEffect(lifecycleOwner, isActiveTab, observeMode, autoRefresh, selectedUid, queryLogEnabled) {
        if (isActiveTab && observeMode == 1 && autoRefresh && queryLogEnabled != false) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(5_000L)
                    onRefreshQueryLog()
                }
            }
        }
    }

    val appsByUid = remember(installedApps) { installedApps.associateBy { it.uid } }
    val selectedLiveApp = selectedUid?.let { appsByUid[it] }
    val supportsAppRules = snapshot?.core?.hasCapability("app_rules") == true && onSetAppScopedRule != null
    val currentDomains = if (listTab == 0) blacklist else whitelist
    val currentListHasOrigins = remember(currentDomains, domainOrigins) {
        currentDomains.any { !domainOrigins[AppDataParsers.normalizeDomain(it)].isNullOrEmpty() }
    }
    val filteredDomains = remember(currentDomains, listSearch, domainOrigins) {
        if (listSearch.isBlank()) {
            currentDomains
        } else {
            currentDomains.filter { domain ->
                val origins = domainOrigins[AppDataParsers.normalizeDomain(domain)].orEmpty()
                matchesPersonalDomainSearch(domain, origins, listSearch)
            }
        }
    }
    val listSdkHints = remember(blacklist, listTab) {
        if (listTab != 0) emptyMap()
        else buildMap {
            for (domain in blacklist) {
                AppDataParsers.matchSdkHint(domain)?.let { put(domain, it) }
            }
        }
    }

    val bottomInset = LocalFloatingBottomInset.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "lists_heading") {
            EditorialPageHeading("个人规则")
        }

        // 1. Prominent Domain Observation Card (clean sheen surface, no watermark clutter)
        item(key = "observation_card") {
            val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
            val heroFg = if (isMiuix) tokens.onCanvas else tokens.onAccentContainer
            val heroSubFg = if (isMiuix) tokens.onCanvasSecondary else tokens.onAccentContainer.copy(alpha = 0.76f)
            DualSheenCard(
                containerColor = tokens.heroBg,
                borderColor = tokens.heroBorder,
                insidePadding = PaddingValues(20.dp),
                watermarkTint = null,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DualIconWell(
                        icon = Icons.Rounded.Language,
                        tint = tokens.onAccent,
                        containerColor = tokens.accent,
                        size = 44.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "域名观察",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = heroFg,
                        )
                        Text(
                            text = if (observeMode == 0) "开始时会重开应用并聚合抓取域名" else "零 Root 实时查看本机 DNS 请求",
                            style = MaterialTheme.typography.bodySmall,
                            color = heroSubFg,
                        )
                    }
                    FilterPillButton(
                        label = "刷新应用",
                        selected = false,
                        onClick = onRefreshApps,
                    )
                    Spacer(Modifier.width(6.dp))
                    FilterPillButton(
                        label = if (observationCardExpanded) "收起" else "展开",
                        selected = false,
                        onClick = { observationCardExpanded = !observationCardExpanded },
                    )
                }

                if (!observationCardExpanded) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (observationResults.isNotEmpty()) {
                            "已捕获 ${observationResults.size} 个域名 · 点击「展开」查看与操作"
                        } else {
                            "已折叠抓包与查询流 · 下方可直接管理个人名单"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = heroSubFg,
                    )
                } else {
                    Spacer(Modifier.height(12.dp))
                    DualSegmentedTabs(
                        tabs = listOf("定时抓包观察", "实时查询流"),
                        selectedIndex = observeMode,
                        onSelected = {
                            observeMode = it
                            if (it == 1) onSelectQueryLogVerdict(liveVerdict.apiValue, true)
                        },
                    )
                    Spacer(Modifier.height(12.dp))

                if (observeMode == 0) {
                    // Timed Observation — clean 2-column control row matching WebUI .observe-controls
                    var durationMenuOpen by remember { mutableStateOf(false) }
                    val isDark = LocalIsDarkTheme.current
                    val fieldBg = when {
                        isMiuix && isDark -> Color(0xFF111216)
                        isMiuix -> tokens.cardHigh
                        else -> tokens.card
                    }
                    val fieldBorder = when {
                        isMiuix && isDark -> BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f))
                        isMiuix || tokens.cardBorder == Color.Transparent -> null
                        else -> BorderStroke(0.75.dp, tokens.cardBorder)
                    }
                    val fieldLabelColor = heroSubFg
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "本机应用",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = fieldLabelColor,
                            )
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !observationRunning) { showObserveAppPicker = true },
                                shape = RoundedCornerShape(14.dp),
                                color = fieldBg,
                                border = fieldBorder,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (selectedObserveApp != null) {
                                        AppIconAvatar(
                                            packageName = selectedObserveApp!!.packageName,
                                            label = selectedObserveApp!!.label,
                                            size = 26.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Apps,
                                            contentDescription = null,
                                            tint = tokens.onCanvasSecondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Text(
                                        text = selectedObserveApp?.label ?: "例如：酷安",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (selectedObserveApp != null) FontWeight.Medium else FontWeight.Normal,
                                        ),
                                        color = if (selectedObserveApp != null) tokens.onCanvas else tokens.onCanvasSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        Column(modifier = Modifier.width(104.dp)) {
                            Text(
                                text = "观察时长",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = fieldLabelColor,
                            )
                            Spacer(Modifier.height(6.dp))
                            Box {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable(enabled = !observationRunning) { durationMenuOpen = true },
                                    shape = RoundedCornerShape(14.dp),
                                    color = fieldBg,
                                    border = fieldBorder,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "${OBSERVE_DURATIONS[observeDurationIdx]} 秒",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Medium,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            color = tokens.onCanvas,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = tokens.onCanvasSecondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                DualPopupMenu(
                                    expanded = durationMenuOpen,
                                    onDismiss = { durationMenuOpen = false },
                                    items = OBSERVE_DURATIONS.mapIndexed { idx, sec ->
                                        DualMenuOption(
                                            label = "$sec 秒",
                                            selected = idx == observeDurationIdx,
                                            onClick = { observeDurationIdx = idx },
                                        )
                                    },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    val canClearSelectedCache = selectedObserveApp != null &&
                        selectedObserveApp.packageName != "android" &&
                        selectedObserveApp.packageName != "com.android.systemui" &&
                        !observationRunning &&
                        busyAction == null
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DualPrimaryButton(
                            text = if (observationRunning) "观察中…" else "开始并打开应用",
                            enabled = selectedObserveApp != null && !observationRunning && busyAction == null,
                            onClick = {
                                val app = selectedObserveApp ?: return@DualPrimaryButton
                                onStartTimedObservation(
                                    app.packageName,
                                    OBSERVE_DURATIONS[observeDurationIdx],
                                    sniChecked && sniSupported,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (selectedObserveApp != null) {
                            DualTonalButton(
                                text = "清缓存",
                                enabled = canClearSelectedCache,
                                onClick = {
                                    selectedObserveApp?.let { clearCacheTarget = it }
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = sniSupported && !observationRunning) { sniChecked = !sniChecked }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "同时嗅探 HTTPS 首包 SNI（实验）",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = if (sniSupported) tokens.onCanvas else tokens.onCanvasSecondary,
                            )
                            if (!sniSupported) {
                                Text(
                                    text = "当前内核不支持 NFQUEUE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                        }
                        DualSwitch(
                            checked = sniChecked && sniSupported,
                            onCheckedChange = { if (sniSupported && !observationRunning) sniChecked = it },
                            enabled = sniSupported && !observationRunning,
                        )
                    }

                    if (observationRunning) {
                        Spacer(Modifier.height(10.dp))
                        DualLinearProgress()
                        if (observationStatus.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = observationStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }

                    var privacyExpanded by remember { mutableStateOf(false) }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { privacyExpanded = !privacyExpanded }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (privacyExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "记录范围与隐私",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    AnimatedVisibility(
                        visible = privacyExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Text(
                            text = "仅在点击开始后按所选应用与时长临时采集请求的域名，数据仅保留在本机，不会自动上传。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                        )
                    }

                    if (!observationError.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = observationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.red,
                        )
                    }

                    val aiPanelVisible = aiRunning || aiResults.isNotEmpty() || !aiError.isNullOrBlank()
                    if (aiPanelVisible && !observationRunning) {
                        Spacer(Modifier.height(12.dp))
                        val reverse = aiMode == "false_positive"
                        val selectableAi = aiResults.filter { it.isSelectable(reverse) }
                        val chosenAi = selectedAiDomains.filter { d -> selectableAi.any { it.domain == d } }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = fieldBg,
                            border = fieldBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = if (reverse) "AI 误杀排查结果" else "AI 域名分析结果",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.onCanvas,
                                    )
                                    Text(
                                        text = if (aiRunning) aiStatus.ifBlank { "AI 分析中…" } else "共 ${aiResults.size} 项 · 结果仅供核对，不会自动修改名单",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.onCanvasSecondary,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        FilterPillButton(
                                            label = "返回结果",
                                            selected = false,
                                            onClick = { if (!aiRunning) onClearAiResults() },
                                        )
                                        FilterPillButton(
                                            label = "接口设置",
                                            selected = false,
                                            onClick = { if (!aiRunning) onOpenAiSettings() },
                                        )
                                    }
                                }
                                if (aiRunning) DualLinearProgress()
                                if (!aiError.isNullOrBlank()) {
                                    Text(text = aiError, style = MaterialTheme.typography.bodySmall, color = tokens.red)
                                }
                                if (aiResults.isNotEmpty() && !aiRunning) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "已选 ${chosenAi.size} 项",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = tokens.onCanvasSecondary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        FilterPillButton(
                                            label = "全选可选项",
                                            selected = false,
                                            onClick = { selectedAiDomains = selectableAi.map { it.domain }.toSet() },
                                        )
                                        if (chosenAi.isNotEmpty()) {
                                            FilterPillButton(
                                                label = "清空",
                                                selected = false,
                                                onClick = { selectedAiDomains = emptySet() },
                                            )
                                        }
                                    }
                                    aiResults.forEachIndexed { idx, item ->
                                        val canSelect = item.isSelectable(reverse)
                                        val checked = item.domain in selectedAiDomains && canSelect
                                        val (vLabel, vBg, vFg) = aiVerdictBadge(item.verdict, reverse, tokens)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = canSelect) {
                                                    selectedAiDomains = if (checked) selectedAiDomains - item.domain else selectedAiDomains + item.domain
                                                }
                                                .padding(vertical = 6.dp),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            DualCheckbox(
                                                checked = checked,
                                                enabled = canSelect,
                                                onCheckedChange = {
                                                    selectedAiDomains = if (it) selectedAiDomains + item.domain else selectedAiDomains - item.domain
                                                },
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = item.domain,
                                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = tokens.onCanvas,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    StatusPill(text = vLabel, containerColor = vBg, contentColor = vFg)
                                                }
                                                if (item.reason.isNotBlank()) {
                                                    Spacer(Modifier.height(2.dp))
                                                    Text(
                                                        text = item.reason,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = tokens.onCanvasSecondary,
                                                    )
                                                }
                                            }
                                        }
                                        if (idx < aiResults.lastIndex) DualDivider()
                                    }
                                    DualPrimaryButton(
                                        text = if (reverse) "加入个人白名单（${chosenAi.size}）" else "加入个人拦截（${chosenAi.size}）",
                                        enabled = chosenAi.isNotEmpty() && busyAction == null,
                                        onClick = {
                                            recordOriginsForApp(chosenAi, selectedObserveApp)
                                            onBatchImportPersonal(!reverse, chosenAi)
                                            selectedAiDomains = emptySet()
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    } else if (observationResults.isNotEmpty() && !observationRunning) {
                        Spacer(Modifier.height(12.dp))
                        val rankedResults = remember(observationResults) {
                            AppDataParsers.sortObservationDomains(observationResults)
                        }
                        val sdkHints = remember(rankedResults) {
                            buildMap {
                                rankedResults.forEach { item ->
                                    AppDataParsers.matchSdkHint(item.domain)?.let { put(item.domain, it) }
                                }
                            }
                        }
                        val isSuspect: (ObservationDomain) -> Boolean = { !it.isBlocked && !it.isWhitelisted && it.domain in sdkHints }
                        val suspectCount = remember(rankedResults, sdkHints) {
                            rankedResults.count(isSuspect)
                        }
                        val unblockedCount = remember(rankedResults) {
                            rankedResults.count { !it.isBlocked }
                        }
                        val blockedCount = remember(rankedResults) {
                            rankedResults.count { it.isBlocked }
                        }
                        val filteredResults = remember(rankedResults, observationFilter, sdkHints) {
                            when (observationFilter) {
                                ObservationFilter.ALL -> rankedResults
                                ObservationFilter.SUSPECT -> rankedResults.filter(isSuspect)
                                ObservationFilter.ALLOWED -> rankedResults.filter { !it.isBlocked }
                                ObservationFilter.BLOCKED -> rankedResults.filter { it.isBlocked }
                            }
                        }
                        val visibleResults = filteredResults.take(50)
                        val visibleDomainSet = remember(visibleResults) { visibleResults.map { it.domain }.toSet() }
                        val hiddenSelectedCount = remember(selectedObservedDomains, visibleDomainSet) {
                            selectedObservedDomains.count { it !in visibleDomainSet }
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = fieldBg,
                            border = fieldBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "观察结果（共 ${observationResults.size} 个域名）",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = tokens.onCanvas,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (selectedObservedDomains.isNotEmpty()) {
                                        Text(
                                            text = if (hiddenSelectedCount > 0) {
                                                "已选 ${selectedObservedDomains.size}（筛选外 $hiddenSelectedCount）"
                                            } else {
                                                "已选 ${selectedObservedDomains.size}"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = tokens.accent,
                                        )
                                    }
                                }
                                if (observationTruncated) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "本次请求较多，结果已按上限截断，可缩短观察时长获取更精准域名。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.amber,
                                    )
                                }
                                if (suspectCount > 0) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "发现 $suspectCount 个疑似漏拦 SDK 域名，已置顶显示。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.amber,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ObservationFilter.entries.forEach { tab ->
                                        val count = when (tab) {
                                            ObservationFilter.ALL -> rankedResults.size
                                            ObservationFilter.SUSPECT -> suspectCount
                                            ObservationFilter.ALLOWED -> unblockedCount
                                            ObservationFilter.BLOCKED -> blockedCount
                                        }
                                        if (tab != ObservationFilter.SUSPECT || count > 0 || observationFilter == tab) {
                                            FilterPillButton(
                                                label = "${tab.label} ($count)",
                                                selected = observationFilter == tab,
                                                onClick = { observationFilter = tab },
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilterPillButton(
                                        label = if (visibleResults.isNotEmpty() && visibleResults.all { it.domain in selectedObservedDomains }) "取消全选" else "全选 (${visibleResults.size})",
                                        selected = false,
                                        enabled = visibleResults.isNotEmpty(),
                                        onClick = {
                                            selectedObservedDomains = if (visibleResults.isNotEmpty() && visibleResults.all { it.domain in selectedObservedDomains }) {
                                                selectedObservedDomains - visibleDomainSet
                                            } else {
                                                (visibleResults.map { it.domain } + selectedObservedDomains).distinct().take(50).toSet()
                                            }
                                        },
                                    )
                                    if (hiddenSelectedCount > 0) {
                                        FilterPillButton(
                                            label = "清空已选",
                                            selected = false,
                                            onClick = { selectedObservedDomains = emptySet() },
                                        )
                                    }
                                    val selectedBlocked = remember(selectedObservedDomains, rankedResults) {
                                        val blockedSet = rankedResults.filter { it.isBlocked }.map { it.domain }.toSet()
                                        selectedObservedDomains.intersect(blockedSet)
                                    }
                                    val hasBlockedTargets = visibleResults.any { it.isBlocked }
                                    FilterPillButton(
                                        label = "AI 分析 (${selectedObservedDomains.size})",
                                        selected = selectedObservedDomains.isNotEmpty(),
                                        enabled = selectedObservedDomains.isNotEmpty() && !aiRunning,
                                        onClick = {
                                            if (selectedObservedDomains.isNotEmpty() && !aiRunning) {
                                                onRequestAiAnalysis(selectedObservedDomains.toList(), false)
                                            }
                                        },
                                    )
                                    FilterPillButton(
                                        label = "误杀排查",
                                        selected = false,
                                        enabled = !aiRunning && (selectedBlocked.isNotEmpty() || hasBlockedTargets),
                                        onClick = {
                                            val targets = selectedBlocked.ifEmpty {
                                                visibleResults.filter { it.isBlocked }.map { it.domain }.toSet()
                                            }
                                            if (targets.isNotEmpty() && !aiRunning) {
                                                onRequestAiAnalysis(targets.toList(), true)
                                            }
                                        },
                                    )
                                }
                                val orderedSelectedDomains = remember(rankedResults, selectedObservedDomains) {
                                    rankedResults.map { it.domain }.filter { it in selectedObservedDomains }
                                }
                                AnimatedVisibility(visible = orderedSelectedDomains.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Spacer(Modifier.height(2.dp))
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            FilterPillButton(
                                                label = "批量拦截 (${orderedSelectedDomains.size})",
                                                selected = false,
                                                enabled = busyAction == null,
                                                onClick = {
                                                    if (busyAction == null) {
                                                        recordOriginsForApp(orderedSelectedDomains, selectedObserveApp)
                                                        onBatchImportPersonal(true, orderedSelectedDomains)
                                                        selectedObservedDomains = emptySet()
                                                    }
                                                },
                                            )
                                            FilterPillButton(
                                                label = "批量放行 (${orderedSelectedDomains.size})",
                                                selected = false,
                                                enabled = busyAction == null,
                                                onClick = {
                                                    if (busyAction == null) {
                                                        recordOriginsForApp(orderedSelectedDomains, selectedObserveApp)
                                                        onBatchImportPersonal(false, orderedSelectedDomains)
                                                        selectedObservedDomains = emptySet()
                                                    }
                                                },
                                            )
                                            FilterPillButton(
                                                label = "复制域名",
                                                selected = false,
                                                onClick = { copyDomainsToClipboard(orderedSelectedDomains) },
                                            )
                                            FilterPillButton(
                                                label = "分享给外部 AI",
                                                selected = false,
                                                onClick = { shareExternalAiPrompt(orderedSelectedDomains) },
                                            )
                                            FilterPillButton(
                                                label = "复制给外部 AI",
                                                selected = false,
                                                onClick = { copyExternalAiPrompt(orderedSelectedDomains) },
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                if (visibleResults.isEmpty()) {
                                    Text(
                                        text = "当前筛选下暂无域名。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.onCanvasSecondary,
                                        modifier = Modifier.padding(vertical = 8.dp),
                                    )
                                }
                                val normalizedBlacklist = remember(blacklist) { normalizePersonalDomainSet(blacklist) }
                                val normalizedWhitelist = remember(whitelist) { normalizePersonalDomainSet(whitelist) }
                                visibleResults.forEachIndexed { idx, item ->
                                    val checked = item.domain in selectedObservedDomains
                                    TimedObservationRow(
                                        item = item,
                                        sdkHint = sdkHints[item.domain],
                                        selected = checked,
                                        busy = busyAction != null,
                                        personalBlacklist = normalizedBlacklist,
                                        personalWhitelist = normalizedWhitelist,
                                        onToggleSelect = { next ->
                                            selectedObservedDomains = if (next) {
                                                if (selectedObservedDomains.size < 50) selectedObservedDomains + item.domain else selectedObservedDomains
                                            } else {
                                                selectedObservedDomains - item.domain
                                            }
                                        },
                                        onBlock = {
                                            recordOriginsForApp(listOf(item.domain), selectedObserveApp)
                                            onAddPersonalDomain(true, item.domain)
                                        },
                                        onAllow = {
                                            recordOriginsForApp(listOf(item.domain), selectedObserveApp)
                                            onAddPersonalDomain(false, item.domain)
                                        },
                                        onCopyDomain = { copyDomainsToClipboard(listOf(item.domain)) },
                                    )
                                    if (idx < visibleResults.lastIndex) DualDivider()
                                }
                            }
                        }
                    }
                } else {
                    // Live Zero-SU Query Stream inside Observation Card
                    LiveStreamSection(
                        result = queryLogResult,
                        queryLogEnabled = queryLogEnabled,
                        ipv6DnsMode = ipv6DnsMode,
                        loading = queryLoading,
                        selectedApp = selectedLiveApp,
                        appsByUid = appsByUid,
                        search = liveSearch,
                        onSearchChange = { liveSearch = it },
                        verdict = liveVerdict,
                        onVerdictChange = { next ->
                            liveVerdict = next
                            onSelectQueryLogVerdict(next.apiValue, queryLogEnabled != false)
                        },
                        autoRefresh = autoRefresh,
                        onToggleAutoRefresh = { autoRefresh = !autoRefresh },
                        busyAction = busyAction,
                        onOpenAppPicker = { showLiveAppPicker = true },
                        onOpenFalsePositiveWizard = {
                            showFalsePositiveModal = true
                            onSearchQueryLog?.invoke(null, false)
                            onSelectQueryLogVerdict("blocked", queryLogEnabled != false)
                        },
                        onOpenAdLeakWizard = {
                            showAdLeakModal = true
                            onSearchQueryLog?.invoke(null, false)
                            onSelectQueryLogVerdict(null, queryLogEnabled != false)
                        },
                        onRefresh = onRefreshQueryLog,
                        onToggleQueryLogEnabled = onToggleQueryLogEnabled,
                        onClearQueryLog = onClearQueryLog,
                        onQuickBlock = { domain, app ->
                            recordOriginsForApp(listOf(domain), app ?: selectedLiveApp)
                            onAddPersonalDomain(true, domain)
                        },
                        onQuickAllow = { domain, app ->
                            recordOriginsForApp(listOf(domain), app ?: selectedLiveApp)
                            onAddPersonalDomain(false, domain)
                        },
                        onInspectEntry = { detailQueryTarget = it },
                    )
                }
                }
            }
        }

        if (!personalListsError.isNullOrBlank()) {
            item(key = "personal_lists_error") {
                DualCard(
                    containerColor = tokens.redContainer,
                    insidePadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = personalListsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onRedContainer,
                    )
                }
            }
        }

        // 2. 名单概览 (Joined M3 Expressive 2-column count cards)
        item(key = "personal_summary") {
            val style = LocalUiStyle.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DualSectionTitle("名单概览")
                FilterPillButton(
                    label = "导出名单",
                    selected = false,
                    onClick = { if (busyAction == null) onExportPersonalRules() },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (style == UiStyle.MIUIX) 10.dp else 3.dp),
            ) {
                DualCard(
                    modifier = Modifier.weight(1f),
                    shape = if (style == UiStyle.MATERIAL) m3HorizontalJoinedShape(isLeft = true) else null,
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Text(
                        text = numberFmt.format(blacklist.size),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = tokens.onCanvas,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text("拦截域名", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                }
                DualCard(
                    modifier = Modifier.weight(1f),
                    shape = if (style == UiStyle.MATERIAL) m3HorizontalJoinedShape(isLeft = false) else null,
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Text(
                        text = numberFmt.format(whitelist.size),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = tokens.onCanvas,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text("放行域名", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                }
            }
        }

        // 3. 拦截名单 / 放行名单 Segmented Tabs + List
        item(key = "list_tabs") {
            DualSegmentedTabs(
                tabs = listOf("拦截名单 (${blacklist.size})", "放行名单 (${whitelist.size})"),
                selectedIndex = listTab,
                onSelected = {
                    listTab = it
                    listSearch = ""
                },
            )
        }

        item(key = "list_editor") {
            val isBlock = listTab == 0
            DualCard(insidePadding = PaddingValues(14.dp)) {
                Text(
                    text = if (isBlock) "拦截名单 · 拦截指定域名" else "放行名单 · 允许指定域名通过过滤",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = tokens.onCanvasSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val submitPersonalDomain: () -> Unit = {
                        if (newDomain.isNotBlank() && busyAction == null) {
                            val matchedApp = if (!isBlock && onExcludeApp != null) {
                                findInstalledAppByPackageInput(newDomain, installedApps)
                            } else {
                                null
                            }
                            if (matchedApp != null) {
                                packageGuardTarget = matchedApp
                            } else {
                                onAddPersonalDomain(isBlock, newDomain)
                                newDomain = ""
                            }
                        }
                    }
                    DualTextField(
                        value = newDomain,
                        onValueChange = { newDomain = it },
                        placeholder = if (isBlock) "ads.example.com" else "login.example.com（按域名放行）",
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitPersonalDomain() }),
                    )
                    DualPrimaryButton(
                        text = "添加",
                        enabled = newDomain.isNotBlank() && busyAction == null,
                        onClick = submitPersonalDomain,
                    )
                }
                if (currentDomains.size > 4 || listSearch.isNotEmpty() || currentListHasOrigins) {
                    Spacer(Modifier.height(8.dp))
                    DualTextField(
                        value = listSearch,
                        onValueChange = { listSearch = it },
                        placeholder = if (isBlock) "搜索拦截域名或来源应用" else "搜索放行域名或来源应用",
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = if (listSearch.isNotEmpty()) {
                            {
                                IconButton(onClick = { listSearch = "" }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "清除",
                                        tint = tokens.onCanvasSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                    val originFilterApps = remember(currentDomains, domainOrigins) {
                        extractDistinctOriginApps(currentDomains, domainOrigins)
                    }
                    if (originFilterApps.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilterPillButton(
                                label = "全部 (${currentDomains.size})",
                                selected = listSearch.isBlank(),
                                onClick = { listSearch = "" },
                            )
                            originFilterApps.forEach { origin ->
                                val keyword = origin.label.ifBlank { origin.packageName }
                                val active = listSearch.equals(keyword, ignoreCase = true) ||
                                    listSearch.equals(origin.packageName, ignoreCase = true)
                                FilterPillButton(
                                    label = keyword,
                                    selected = active,
                                    onClick = { listSearch = if (active) "" else keyword },
                                )
                            }
                        }
                    }
                }
                if (filteredDomains.isEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (listSearch.isNotBlank()) "没有符合条件的域名" else "暂无域名",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
            }
        }

        if (filteredDomains.isNotEmpty()) {
            val isBlock = listTab == 0
            itemsIndexed(
                items = filteredDomains,
                key = { _, domain -> "personal_${isBlock}_$domain" },
            ) { idx, domain ->
                val sdkHint = listSdkHints[domain]
                val origins = domainOrigins[AppDataParsers.normalizeDomain(domain)].orEmpty()
                val originSummary = formatDomainOriginsSummary(origins)
                VirtualGroupedRow(index = idx, total = filteredDomains.size) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = domain,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.onCanvas,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (originSummary != null) {
                                val filterKeyword = origins.first().label.ifBlank { origins.first().packageName }
                                Text(
                                    text = originSummary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { listSearch = filterKeyword }
                                        .padding(vertical = 1.dp),
                                )
                            }
                            if (isBlock && sdkHint != null) {
                                Text(
                                    text = "疑似 $sdkHint",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                removeOriginIfUnused(isBlock, domain)
                                onRemovePersonalDomain(isBlock, domain)
                            },
                            enabled = busyAction == null,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = tokens.red,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }

        // 3.5 Per-App Scoped DNS Override Rules (always accessible when core supports app_rules)
        if (supportsAppRules || appRules.isNotEmpty()) {
            val flatAppRules = buildList {
                appRules.entries.sortedBy { it.key }.forEach { (uid, lines) ->
                    val label = appsByUid[uid]?.label ?: "UID $uid"
                    lines.forEach { raw ->
                        AppScopedRules.parseRuleEntry(raw)?.let { entry ->
                            add(Triple(uid, label, entry))
                        }
                    }
                }
            }
            if (flatAppRules.isNotEmpty() || supportsAppRules) {
                item(key = "per_app_rules") {
                    DualCard(insidePadding = PaddingValues(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "分应用专属规则 (${flatAppRules.size})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.onCanvas,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "仅对对应应用生效，优先级高于全局订阅，不影响其他应用拦截。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                            if (supportsAppRules) {
                                FilterPillButton(
                                    label = "+ 添加",
                                    selected = true,
                                    onClick = {
                                        if (busyAction == null) showAddAppRuleModal = true
                                    },
                                )
                            }
                        }
                        if (flatAppRules.isEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "暂未配置分应用规则，可点右上角「+ 添加」或在排误杀/查询详情中一键设置。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
                itemsIndexed(
                    items = flatAppRules,
                    key = { _, (uid, _, entry) -> "apprule_${uid}_${entry.domain}" },
                ) { idx, (uid, label, entry) ->
                    VirtualGroupedRow(index = idx, total = flatAppRules.size) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.domain,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$label · ${if (entry.allow) "仅此应用放行" else "仅此应用拦截"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (entry.allow) tokens.green else tokens.red,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (onSetAppScopedRule != null) {
                                IconButton(
                                    onClick = { onSetAppScopedRule(uid, label, entry.domain, null) },
                                    enabled = busyAction == null,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除分应用规则",
                                        tint = tokens.red,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Collapsible Import Rules (1:1 with WebUI paste-import)
        item(key = "import_rules") {
            DualCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { importExpanded = !importExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DualIconWell(icon = Icons.Rounded.Download)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "导入规则（兼容 AdAway / bindhosts）",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvas,
                        )
                        Text(
                            text = "粘贴 Hosts、纯域名、||domain^ 或 @@||domain^",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    Icon(
                        imageVector = if (importExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = tokens.onCanvasSecondary,
                    )
                }
                AnimatedVisibility(
                    visible = importExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column {
                        DualDivider()
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DualSegmentedTabs(
                                tabs = listOf("导入到黑名单", "导入到白名单"),
                                selectedIndex = if (importTargetBlock) 0 else 1,
                                onSelected = { importTargetBlock = it == 0 },
                            )
                            DualTextField(
                                value = importText,
                                onValueChange = { importText = it },
                                placeholder = "0.0.0.0 ads.example.com\n||tracker.example^",
                                singleLine = false,
                            )
                            DualPrimaryButton(
                                text = "导入规则并生效",
                                enabled = importText.isNotBlank() && busyAction == null,
                                onClick = {
                                    onImportPersonalText(importTargetBlock, importText)
                                    importText = ""
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // 5. Shared Captured Rules Library (1:1 with WebUI)
        item(key = "shared_rules") {
            DualCard {
                DualArrowRow(
                    title = "共享抓包规则库",
                    summary = if (sharedRules.isNotEmpty()) "当前 ${sharedRules.size} 条公开抓包规则 · 查看与同步" else "查看与同步公开抓包规则",
                    icon = Icons.Rounded.Language,
                    onClick = {
                        onOpenSharedRules()
                        showSharedDialog = true
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showObserveAppPicker) {
        AppPickerDialog(
            title = "选择要观察的本机应用",
            apps = installedApps,
            allowAllOption = false,
            selectedPkg = selectedObserveApp?.packageName,
            onSelect = { app ->
                showObserveAppPicker = false
                selectedObservePkg = app?.packageName
            },
            onDismiss = { showObserveAppPicker = false },
        )
    }

    if (showLiveAppPicker) {
        AppPickerDialog(
            title = "按应用筛选实时查询",
            apps = installedApps,
            allowAllOption = true,
            selectedPkg = selectedLiveApp?.packageName,
            onSelect = { app ->
                showLiveAppPicker = false
                onSelectUid(app?.uid)
            },
            onDismiss = { showLiveAppPicker = false },
        )
    }

    if (showFalsePositiveModal) {
        FalsePositiveTroubleshootModal(
                result = queryLogResult,
                queryLogEnabled = queryLogEnabled,
                loading = queryLoading,
                selectedApp = selectedLiveApp,
                whitelist = whitelist,
                appScopedRulesForSelected = selectedLiveApp?.uid?.let(appRules::get).orEmpty(),
                subscriptionNames = subscriptionNames,
                busy = busyAction != null,
                onOpenAppPicker = { showFalsePositiveAppPicker = true },
                onClearAppCache = { app -> clearCacheTarget = app },
                onExcludeApp = if (onExcludeApp != null) {
                    { app -> excludeAppTarget = app }
                } else {
                    null
                },
                onAllowDomainForApp = if (supportsAppRules) {
                    { app, domain -> onSetAppScopedRule?.invoke(app.uid, app.label, domain, true) }
                } else {
                    null
                },
                onRevokeDomainForApp = if (supportsAppRules) {
                    { app, domain -> onSetAppScopedRule?.invoke(app.uid, app.label, domain, null) }
                } else {
                    null
                },
                onRefresh = { onSelectQueryLogVerdict("blocked", true) },
                onToggleQueryLogEnabled = onToggleQueryLogEnabled,
                onAllowDomain = { domain ->
                    recordOriginsForApp(listOf(domain), selectedLiveApp)
                    onAddPersonalDomain(false, domain)
                },
                onRevokeAllowDomain = { domain ->
                    removeOriginIfUnused(false, domain)
                    onRemovePersonalDomain(false, domain)
                },
                onAskExternalAi = { domain -> shareExternalAiPrompt(listOf(domain)) },
                onCopyDomain = { domain -> copyDomainsToClipboard(listOf(domain)) },
                onDismiss = { dismissFalsePositiveWizard(true) },
            )
    }

    if (showFalsePositiveAppPicker) {
        AppPickerDialog(
            title = "选择异常应用",
            apps = installedApps,
            allowAllOption = true,
            selectedPkg = selectedLiveApp?.packageName,
            onSelect = { app ->
                showFalsePositiveAppPicker = false
                onSelectQueryLogVerdict("blocked", false)
                onSelectUid(app?.uid)
            },
            onDismiss = { showFalsePositiveAppPicker = false },
        )
    }

    if (showAdLeakModal) {
        AdLeakDiagnosisModal(
            snapshot = snapshot,
            hasIpv6Dns = hasIpv6Dns,
            result = queryLogResult,
            queryLogEnabled = queryLogEnabled,
            loading = queryLoading,
            selectedApp = selectedLiveApp,
            blacklist = blacklist,
            busy = busyAction != null,
            onOpenAppPicker = { showAdLeakAppPicker = true },
            onClearAppCache = { app -> clearCacheTarget = app },
            onRefresh = { onSelectQueryLogVerdict(null, true) },
            onToggleQueryLogEnabled = onToggleQueryLogEnabled,
            onBlockDomain = { domain ->
                recordOriginsForApp(listOf(domain), selectedLiveApp)
                onAddPersonalDomain(true, domain)
            },
            onRevokeBlockDomain = { domain ->
                removeOriginIfUnused(true, domain)
                onRemovePersonalDomain(true, domain)
            },
            onCopyDomain = { domain -> copyDomainsToClipboard(listOf(domain)) },
            onDismiss = { dismissAdLeakWizard(true) },
        )
    }

    if (showAdLeakAppPicker) {
        AppPickerDialog(
            title = "选择漏拦广告的应用",
            apps = installedApps,
            allowAllOption = true,
            selectedPkg = selectedLiveApp?.packageName,
            onSelect = { app ->
                showAdLeakAppPicker = false
                onSelectQueryLogVerdict(null, false)
                onSelectUid(app?.uid)
            },
            onDismiss = { showAdLeakAppPicker = false },
        )
    }

    excludeAppTarget?.let { target ->
        DualConfirmDialog(
            title = "排除「${target.label}」？",
            confirmText = "确认排除",
            onConfirm = {
                excludeAppTarget = null
                onExcludeApp?.invoke(target)
            },
            onDismiss = { excludeAppTarget = null },
        ) {
            Text(
                text = "排除后该应用将完全跳过本模块拦截（含 DNS 53、HTTPDNS、DoH、DoT 与 IPv6 阻断），适合联网游戏或银行/政企应用排障；随时可在「设置 → 分应用过滤」恢复。",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.onCanvasSecondary,
            )
        }
    }

    packageGuardTarget?.let { target ->
        DualConfirmDialog(
            title = "检测到应用包名",
            confirmText = "排除此应用",
            onConfirm = {
                packageGuardTarget = null
                newDomain = ""
                onExcludeApp?.invoke(target)
            },
            onDismiss = { packageGuardTarget = null },
        ) {
            Text(
                text = "「${target.label}」（${target.packageName}）是应用包名而非域名。放行名单仅按域名生效；如需让整个应用跳过过滤（含 DNS / HTTPDNS / DoH / DoT），请直接排除此应用。",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.onCanvasSecondary,
            )
        }
    }

    if (showAddAppRuleModal) {
        val normalizedTargetDomain = remember(addAppRuleDomain) {
            AppDataParsers.normalizeDomain(addAppRuleDomain)
        }
        val targetDomainValid = remember(normalizedTargetDomain) {
            AppDataParsers.isValidDomain(normalizedTargetDomain)
        }
        val matchedPkg = remember(normalizedTargetDomain, installedApps) {
            if (normalizedTargetDomain.isBlank()) null
            else installedApps.firstOrNull { it.packageName.equals(normalizedTargetDomain, ignoreCase = true) }
        }
        DualSheetModal(
            title = "添加分应用专属规则",
            subtitle = "仅对所选应用生效，优先级高于全局订阅与个人名单。",
            onDismiss = { showAddAppRuleModal = false },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showAddAppRulePicker = true },
                shape = RoundedCornerShape(14.dp),
                color = tokens.card,
                border = BorderStroke(1.dp, tokens.cardBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val picked = addAppRuleTarget
                    if (picked != null) {
                        AppIconAvatar(packageName = picked.packageName, label = picked.label, size = 28.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = picked?.label ?: "选择目标应用",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvas,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = picked?.let { "${it.packageName} · UID ${it.uid}" } ?: "点此选择要单独配置规则的应用",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.onCanvasSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = tokens.onCanvasSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            DualSegmentedTabs(
                tabs = listOf("仅此应用放行", "仅此应用拦截"),
                selectedIndex = if (addAppRuleAllow) 0 else 1,
                onSelected = { addAppRuleAllow = (it == 0) },
            )
            Spacer(Modifier.height(10.dp))
            DualTextField(
                value = addAppRuleDomain,
                onValueChange = { addAppRuleDomain = it },
                placeholder = "输入域名，例如 api.example.com",
            )
            if (matchedPkg != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "提示：输入的是「${matchedPkg.label}」的应用包名，请填写要放行或拦截的域名（如需整个应用跳过过滤，请在排误杀向导中排除应用）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.amber,
                )
            } else if (normalizedTargetDomain.isNotEmpty() && !targetDomainValid) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "请输入完整域名（不含协议或规则符号），例如 api.example.com。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.amber,
                )
            }
            Spacer(Modifier.height(12.dp))
            DualPrimaryButton(
                text = if (addAppRuleAllow) "保存为仅此应用放行" else "保存为仅此应用拦截",
                enabled = busyAction == null && addAppRuleTarget != null && targetDomainValid && matchedPkg == null,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val target = addAppRuleTarget ?: return@DualPrimaryButton
                    showAddAppRuleModal = false
                    addAppRuleDomain = ""
                    onSetAppScopedRule?.invoke(target.uid, target.label, normalizedTargetDomain, addAppRuleAllow)
                },
            )
        }
    }

    if (showAddAppRulePicker) {
        AppPickerDialog(
            title = "选择要配置专属规则的应用",
            apps = installedApps,
            allowAllOption = false,
            selectedPkg = addAppRuleTarget?.packageName,
            onSelect = { app ->
                showAddAppRulePicker = false
                if (app != null) addAppRuleTarget = app
            },
            onDismiss = { showAddAppRulePicker = false },
        )
    }

    if (showSharedDialog) {
        SharedRulesDialog(
            rules = sharedRules,
            error = sharedRulesError,
            busy = busyAction != null,
            onSync = onSyncSharedRules,
            onDismiss = { showSharedDialog = false },
        )
    }

    clearCacheTarget?.let { app ->
        DualConfirmDialog(
            title = "清理应用缓存",
            onDismiss = { clearCacheTarget = null },
            confirmText = "确认清理",
            onConfirm = {
                clearCacheTarget = null
                onClearAppCache(app.packageName, app.label)
            },
        ) {
            Text(
                text = "将清空「${app.label}」的本地缓存（保留账号登录与数据）并强制停止，用于清除已预下载的开屏广告素材。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
        }
    }

    detailQueryTarget?.let { entry ->
        val detailApp = appsByUid[entry.clientUid]
        val detailAppVerdict = if (supportsAppRules && entry.clientUid > 0) {
            AppScopedRules.findDomainVerdict(appRules[entry.clientUid].orEmpty(), entry.domain)
        } else {
            null
        }
        QueryDetailModal(
            entry = entry,
            app = detailApp,
            subscriptionName = entry.filterId.takeIf { it > 0L }?.let(subscriptionNames::get),
            aiRunning = aiRunning,
            observationRunning = observationRunning,
            busy = busyAction != null,
            supportsAppScopedRule = supportsAppRules && entry.clientUid > 0,
            appScopedVerdict = detailAppVerdict,
            onCopy = { label, value ->
                onShowMessage("已复制$label：$value")
            },
            onBlock = {
                detailQueryTarget = null
                recordOriginsForApp(listOf(entry.domain), detailApp ?: selectedLiveApp)
                onAddPersonalDomain(true, entry.domain)
            },
            onAllow = {
                detailQueryTarget = null
                recordOriginsForApp(listOf(entry.domain), detailApp ?: selectedLiveApp)
                onAddPersonalDomain(false, entry.domain)
            },
            onSetAppScopedRule = if (supportsAppRules && entry.clientUid > 0) {
                { allow ->
                    detailQueryTarget = null
                    val label = detailApp?.label ?: "UID ${entry.clientUid}"
                    onSetAppScopedRule?.invoke(entry.clientUid, label, entry.domain, allow)
                }
            } else {
                null
            },
            onAiAnalyze = {
                detailQueryTarget = null
                onRequestAiAnalysis(listOf(entry.domain), entry.blocked)
            },
            onShareExternalAi = {
                shareExternalAiPrompt(listOf(entry.domain))
            },
            onCopyExternalAi = {
                copyExternalAiPrompt(listOf(entry.domain))
            },
            onDismiss = { detailQueryTarget = null },
        )
    }
}

private fun aiVerdictBadge(
    verdict: String,
    reverse: Boolean,
    tokens: com.ccmra.adblockpro.ui.theme.AppPaletteTokens,
): Triple<String, androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color> =
    if (reverse) {
        when (verdict) {
            "false_positive" -> Triple("疑似误杀", tokens.amberContainer, tokens.onAmberContainer)
            "likely_normal" -> Triple("可能正常", tokens.amberContainer, tokens.onAmberContainer)
            "keep_blocked" -> Triple("仍应拦截", tokens.greenContainer, tokens.onGreenContainer)
            else -> Triple("无法判断", tokens.cardHigh, tokens.onCanvasSecondary)
        }
    } else {
        when (verdict) {
            "ad" -> Triple("疑似广告/跟踪", tokens.amberContainer, tokens.onAmberContainer)
            "essential" -> Triple("疑似正常服务", tokens.cardHigh, tokens.onCanvasSecondary)
            else -> Triple("无法判断", tokens.cardHigh, tokens.onCanvasSecondary)
        }
    }

internal data class ObservationRowActions(
    val showBlock: Boolean,
    val showAllow: Boolean,
) {
    val hasAny: Boolean get() = showBlock || showAllow
}

internal fun normalizePersonalDomainSet(domains: Collection<String>): Set<String> =
    domains.mapNotNullTo(HashSet(domains.size)) { raw ->
        AppDataParsers.normalizeDomain(raw).takeIf { it.isNotEmpty() }
    }

/**
 * Matches [domain] against a set of normalized personal rule domains using the same
 * exact-or-parent-suffix semantics as WebUI `domainInList`.
 */
internal fun domainMatchesPersonalList(domain: String, normalizedList: Set<String>): Boolean {
    val normalized = AppDataParsers.normalizeDomain(domain)
    if (normalized.isEmpty() || normalizedList.isEmpty()) return false
    var candidate = normalized
    while (true) {
        if (candidate in normalizedList) return true
        val dot = candidate.indexOf('.')
        if (dot < 0 || dot == candidate.lastIndex) return false
        candidate = candidate.substring(dot + 1)
    }
}

/**
 * Determines which quick-action buttons should be shown for a timed observation row:
 * - "拦截" is shown only when the domain is neither blocked nor whitelisted (including personal lists).
 * - "放行" is shown only when the domain is not whitelisted (including personal whitelist).
 */
internal fun observationRowActions(
    item: ObservationDomain,
    personalBlacklist: Set<String> = emptySet(),
    personalWhitelist: Set<String> = emptySet(),
): ObservationRowActions {
    val whitelisted = item.isWhitelisted || domainMatchesPersonalList(item.domain, personalWhitelist)
    val blocked = item.isBlocked || domainMatchesPersonalList(item.domain, personalBlacklist)
    return ObservationRowActions(
        showBlock = !blocked && !whitelisted,
        showAllow = !whitelisted,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimedObservationRow(
    item: ObservationDomain,
    sdkHint: String? = null,
    selected: Boolean,
    busy: Boolean,
    personalBlacklist: Set<String> = emptySet(),
    personalWhitelist: Set<String> = emptySet(),
    onToggleSelect: (Boolean) -> Unit,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
    onCopyDomain: () -> Unit = {},
) {
    val tokens = LocalAppTokens.current
    val sdk = sdkHint
    val actions = observationRowActions(
        item = item,
        personalBlacklist = personalBlacklist,
        personalWhitelist = personalWhitelist,
    )
    val effectiveWhitelisted = !actions.showAllow
    val effectiveBlocked = !effectiveWhitelisted && !actions.showBlock
    val showSniPill = item.source.equals("sni", ignoreCase = true)
    val showSuspectPill = !effectiveBlocked && !effectiveWhitelisted && sdk != null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DualCheckbox(
                checked = selected,
                onCheckedChange = onToggleSelect,
                enabled = !busy,
            )
            Text(
                text = item.domain,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onCanvas,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onCopyDomain),
            )
            val obsLabel = when {
                effectiveWhitelisted -> "白名单"
                effectiveBlocked -> "已拦截"
                else -> "未拦截"
            }
            val obsBg = when {
                effectiveWhitelisted -> tokens.greenContainer
                effectiveBlocked -> tokens.redContainer
                else -> tokens.cardHigh
            }
            val obsFg = when {
                effectiveWhitelisted -> tokens.onGreenContainer
                effectiveBlocked -> tokens.onRedContainer
                else -> tokens.onCanvasSecondary
            }
            StatusPill(
                text = obsLabel,
                containerColor = obsBg,
                contentColor = obsFg,
            )
        }
        if (showSniPill || showSuspectPill) {
            Spacer(Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.padding(start = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (showSniPill) {
                    StatusPill(
                        text = "SNI",
                        containerColor = tokens.accentContainer,
                        contentColor = tokens.onAccentContainer,
                    )
                }
                if (showSuspectPill) {
                    StatusPill(
                        text = "疑似漏拦",
                        containerColor = tokens.amberContainer,
                        contentColor = tokens.onAmberContainer,
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = buildString {
                    append("${item.count} 次请求")
                    if (sdk != null) append(" · 疑似 $sdk")
                    if (item.ruleText.isNotBlank()) append(" · ${item.ruleText}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onCopyDomain),
                shape = RoundedCornerShape(8.dp),
                color = tokens.cardHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "复制域名",
                        tint = tokens.onCanvasSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "复制",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = tokens.onCanvasSecondary,
                    )
                }
            }
        }
        if (actions.hasAny) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (actions.showBlock) {
                    FilterPillButton(
                        label = "拦截",
                        selected = false,
                        enabled = !busy,
                        onClick = { if (!busy) onBlock() },
                    )
                }
                if (actions.showAllow) {
                    FilterPillButton(
                        label = "放行",
                        selected = false,
                        enabled = !busy,
                        onClick = { if (!busy) onAllow() },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveStreamSection(
    result: QueryLogResult?,
    queryLogEnabled: Boolean?,
    ipv6DnsMode: String,
    loading: Boolean,
    selectedApp: InstalledAppInfo?,
    appsByUid: Map<Int, InstalledAppInfo>,
    search: String,
    onSearchChange: (String) -> Unit,
    verdict: VerdictFilter,
    onVerdictChange: (VerdictFilter) -> Unit,
    autoRefresh: Boolean,
    onToggleAutoRefresh: () -> Unit,
    busyAction: String?,
    onOpenAppPicker: () -> Unit,
    onOpenFalsePositiveWizard: () -> Unit,
    onOpenAdLeakWizard: () -> Unit,
    onRefresh: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onClearQueryLog: () -> Unit = {},
    onQuickBlock: (String, InstalledAppInfo?) -> Unit,
    onQuickAllow: (String, InstalledAppInfo?) -> Unit,
    onInspectEntry: (QueryLogEntry) -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val innerSurfaceBg = if (isMiuix) tokens.cardHigh else tokens.card
    val innerSurfaceBorder = if (isMiuix) null else BorderStroke(1.dp, tokens.cardBorder)
    val entries = result?.entries.orEmpty()
    val filtered = remember(entries, search, verdict, appsByUid) {
        val q = search.trim().lowercase()
        entries.filter { e ->
            val okVerdict = when (verdict) {
                VerdictFilter.ALL -> true
                VerdictFilter.BLOCKED -> e.blocked
                VerdictFilter.ALLOWED -> !e.blocked
                VerdictFilter.WHITELISTED -> e.whitelisted
                VerdictFilter.REWRITTEN -> e.rewritten
            }
            if (!okVerdict) return@filter false
            if (q.isEmpty()) return@filter true
            val appName = appsByUid[e.clientUid]?.label.orEmpty().lowercase()
            e.domain.lowercase().contains(q) ||
                e.cname.lowercase().contains(q) ||
                e.rule.lowercase().contains(q) ||
                appName.contains(q)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Prominent status & recording control bar (Pause/Resume clearly visible at top,
        // never buried at the end of a horizontal filter chip scroll row).
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = innerSurfaceBg,
            border = innerSurfaceBorder,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val recording = queryLogEnabled == true
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (recording) tokens.green else tokens.onCanvasSecondary.copy(alpha = 0.45f)),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (queryLogEnabled) {
                            true -> "实时查询流 · 记录中"
                            false -> "实时查询流 · 已暂停"
                            null -> "实时查询流 · 读取状态中"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.onCanvas,
                    )
                    Text(
                        text = "实时查看应用发起的 DNS 域名，点右侧按钮一键拦截或放行",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.onCanvasSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entries.isNotEmpty()) {
                    val isBusy = busyAction != null
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isBusy) { onClearQueryLog() },
                        shape = RoundedCornerShape(999.dp),
                        color = tokens.cardHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "清空记录",
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "清空",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }
                }
                if (queryLogEnabled != null) {
                    val isBusy = busyAction != null
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isBusy) { onToggleQueryLogEnabled(!recording) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (recording) tokens.amberContainer else tokens.accent,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (recording) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (recording) tokens.onAmberContainer else tokens.onAccent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = if (recording) "暂停" else "开启",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (recording) tokens.onAmberContainer else tokens.onAccent,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenAppPicker),
                shape = RoundedCornerShape(14.dp),
                color = innerSurfaceBg,
                border = innerSurfaceBorder,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (selectedApp != null) {
                        AppIconAvatar(
                            packageName = selectedApp.packageName,
                            label = selectedApp.label,
                            size = 24.dp,
                        )
                    } else {
                        Icon(Icons.Rounded.Apps, contentDescription = null, tint = tokens.onCanvasSecondary, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = selectedApp?.label ?: "全部应用",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = tokens.onCanvas,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !loading, onClick = onRefresh),
                shape = RoundedCornerShape(14.dp),
                color = innerSurfaceBg,
                border = innerSurfaceBorder,
            ) {
                Box(modifier = Modifier.padding(11.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = tokens.onCanvas, modifier = Modifier.size(20.dp))
                }
            }
        }

        DualTextField(
            value = search,
            onValueChange = onSearchChange,
            placeholder = "搜索域名、CNAME 或规则",
            leadingIcon = {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = tokens.onCanvasSecondary, modifier = Modifier.size(18.dp))
            },
            trailingIcon = if (search.isNotEmpty()) {
                {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除",
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                null
            },
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val hasRewritten = entries.any { it.rewritten }
            VerdictFilter.entries.forEach { f ->
                if (f == VerdictFilter.REWRITTEN && !hasRewritten && verdict != f) return@forEach
                FilterPillButton(label = f.label, selected = verdict == f, onClick = { onVerdictChange(f) })
            }
            FilterPillButton(
                label = if (autoRefresh) "自动刷新中" else "自动刷新",
                selected = autoRefresh,
                onClick = onToggleAutoRefresh,
            )
            FilterPillButton(
                label = "排误杀",
                selected = false,
                onClick = onOpenFalsePositiveWizard,
            )
            FilterPillButton(
                label = "查漏拦",
                selected = false,
                onClick = onOpenAdLeakWizard,
            )
        }

        when {
            result != null && !result.ok -> {
                Surface(shape = RoundedCornerShape(14.dp), color = tokens.redContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = tokens.onRedContainer)
                        Spacer(Modifier.width(8.dp))
                        Text(result.error, style = MaterialTheme.typography.bodySmall, color = tokens.onRedContainer, modifier = Modifier.weight(1f))
                        FilterPillButton(label = "重试", selected = false, onClick = onRefresh)
                    }
                }
            }
            queryLogEnabled == false && filtered.isEmpty() -> {
                Surface(shape = RoundedCornerShape(14.dp), color = innerSurfaceBg, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("内存实时查询记录未开启", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "默认关闭以节省内存与隐私；开启后仅驻留内存环形缓冲区，不落盘。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        DualPrimaryButton(
                            text = "开启实时查询记录",
                            enabled = busyAction == null,
                            onClick = { onToggleQueryLogEnabled(true) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            filtered.isEmpty() -> {
                if (loading) {
                    DualLoadingCard(message = "正在读取实时 DNS 记录…", skeletonLines = 2)
                } else {
                    Surface(shape = RoundedCornerShape(14.dp), color = innerSurfaceBg, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "当前暂无经过本地核心的 DNS 请求",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = tokens.onCanvas,
                            )
                            Text(
                                text = if (ipv6DnsMode == "off") {
                                    "切到目标应用触发联网后点刷新即可显示。若当前 Wi-Fi / 5G 优先走 IPv6 DNS（导致请求绕过 IPv4 本地核心），请到「设置 → 拦截与缓存策略」开启「IPv6 智能双栈」。"
                                } else {
                                    "切到目标应用触发新的网络请求后点刷新即可显示（命中系统或应用本地缓存的域名不会产生新查询）。"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }
                }
            }
            else -> {
                Surface(shape = RoundedCornerShape(16.dp), color = innerSurfaceBg, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        filtered.take(30).forEachIndexed { idx, entry ->
                            val rowApp = appsByUid[entry.clientUid]
                            LiveQueryCompactRow(
                                entry = entry,
                                appLabel = rowApp?.label,
                                busy = busyAction != null,
                                onBlock = { onQuickBlock(entry.domain, rowApp) },
                                onAllow = { onQuickAllow(entry.domain, rowApp) },
                                onInspect = { onInspectEntry(entry) },
                            )
                            if (idx < minOf(filtered.size, 30) - 1) DualDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveQueryCompactRow(
    entry: QueryLogEntry,
    appLabel: String?,
    busy: Boolean,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
    onInspect: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val sdk = remember(entry.domain) { AppDataParsers.matchSdkHint(entry.domain) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onInspect)
            .padding(vertical = 8.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = entry.domain,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onCanvas,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val pillLabel = when {
                entry.blocked -> "已拦截"
                entry.rewritten -> "已重写"
                entry.whitelisted -> "白名单"
                else -> "已放行"
            }
            val pillBg = when {
                entry.blocked -> tokens.redContainer
                entry.rewritten -> tokens.accentContainer
                else -> tokens.greenContainer
            }
            val pillFg = when {
                entry.blocked -> tokens.onRedContainer
                entry.rewritten -> tokens.onAccentContainer
                else -> tokens.onGreenContainer
            }
            StatusPill(
                text = pillLabel,
                containerColor = pillBg,
                contentColor = pillFg,
            )
        }
        val meta = buildList {
            if (!appLabel.isNullOrBlank()) add(appLabel)
            else if (entry.clientUid > 0) add("UID ${entry.clientUid}")
            if ((entry.rewritten || entry.whitelisted) && entry.rule.isNotBlank()) add(entry.rule)
            if (sdk != null) add("疑似 $sdk")
            if (entry.qtype.isNotBlank()) add(entry.qtype)
            if (entry.elapsedMs.isNotBlank()) add("${entry.elapsedMs} ms")
        }.joinToString(" · ")
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(meta, style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val actionIcon = if (entry.blocked) Icons.Rounded.CheckCircleOutline else Icons.Rounded.Block
            val actionLabel = if (entry.blocked) "放行" else "拦截"
            val tint = if (entry.blocked) tokens.green else tokens.red
            val bg = if (entry.blocked) tokens.greenContainer else tokens.redContainer
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !busy) { if (entry.blocked) onAllow() else onBlock() },
                shape = RoundedCornerShape(10.dp),
                color = bg,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(actionIcon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
                    Text(actionLabel, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = tint)
                }
            }
        }
    }
}

@Composable
private fun QueryDetailModal(
    entry: QueryLogEntry,
    app: InstalledAppInfo?,
    subscriptionName: String?,
    aiRunning: Boolean,
    observationRunning: Boolean,
    busy: Boolean,
    supportsAppScopedRule: Boolean = false,
    appScopedVerdict: Boolean? = null,
    onCopy: (label: String, value: String) -> Unit,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
    onSetAppScopedRule: ((Boolean?) -> Unit)? = null,
    onAiAnalyze: () -> Unit,
    onShareExternalAi: () -> Unit = {},
    onCopyExternalAi: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val clipboard = LocalClipboardManager.current
    val sdk = remember(entry.domain) { AppDataParsers.matchSdkHint(entry.domain) }
    val statusLabel = when {
        entry.blocked -> "已拦截"
        entry.rewritten -> "已重写"
        entry.whitelisted -> "白名单"
        else -> "已放行"
    }
    val statusBg = when {
        entry.blocked -> tokens.redContainer
        entry.rewritten -> tokens.accentContainer
        else -> tokens.greenContainer
    }
    val statusFg = when {
        entry.blocked -> tokens.onRedContainer
        entry.rewritten -> tokens.onAccentContainer
        else -> tokens.onGreenContainer
    }
    val appDisplay = when {
        app != null -> "${app.label}（${app.packageName}）"
        entry.clientUid > 0 -> "UID ${entry.clientUid}"
        else -> "未归属 / 系统"
    }
    val sourceDisplay = when {
        entry.filterId > 0L && !subscriptionName.isNullOrBlank() -> subscriptionName
        entry.filterId > 0L -> "规则表 #${entry.filterId}"
        else -> ""
    }
    val protoDisplay = buildList {
        if (entry.qtype.isNotBlank()) add(entry.qtype)
        if (entry.clientProto.isNotBlank()) add(entry.clientProto.uppercase(Locale.US))
        if (entry.status.isNotBlank()) add(entry.status)
        if (entry.elapsedMs.isNotBlank()) add("${entry.elapsedMs} ms")
    }.joinToString(" · ")
    val timeDisplay = remember(entry.time) { formatQueryTimestamp(entry.time) }

    DualSheetModal(
        title = "查询详情",
        subtitle = entry.domain,
        onDismiss = onDismiss,
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterPillButton(
                        label = "复制域名",
                        selected = false,
                        onClick = {
                            clipboard.setText(AnnotatedString(entry.domain))
                            onCopy("域名", entry.domain)
                        },
                    )
                    if (entry.rule.isNotBlank()) {
                        FilterPillButton(
                            label = "复制规则",
                            selected = false,
                            onClick = {
                                clipboard.setText(AnnotatedString(entry.rule))
                                onCopy("规则", entry.rule)
                            },
                        )
                    }
                    FilterPillButton(
                        label = if (entry.blocked) "AI 误杀排查" else "AI 判定",
                        selected = false,
                        enabled = !aiRunning && !busy && !observationRunning,
                        onClick = onAiAnalyze,
                    )
                    FilterPillButton(
                        label = "分享给外部 AI",
                        selected = false,
                        onClick = onShareExternalAi,
                    )
                    FilterPillButton(
                        label = "复制给外部 AI",
                        selected = false,
                        onClick = onCopyExternalAi,
                    )
                    if (supportsAppScopedRule && onSetAppScopedRule != null) {
                        if (appScopedVerdict != null) {
                            FilterPillButton(
                                label = "撤销本应用规则",
                                selected = false,
                                enabled = !busy,
                                onClick = { onSetAppScopedRule(null) },
                            )
                        } else {
                            FilterPillButton(
                                label = if (entry.blocked) "仅此应用放行" else "仅此应用拦截",
                                selected = true,
                                enabled = !busy,
                                onClick = { onSetAppScopedRule(entry.blocked) },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DualTonalButton(
                        text = "关闭",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    DualPrimaryButton(
                        text = if (entry.blocked) "放行此域名" else "拦截此域名",
                        enabled = !busy,
                        onClick = if (entry.blocked) onAllow else onBlock,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(140.dp, 360.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusPill(text = statusLabel, containerColor = statusBg, contentColor = statusFg)
                if (entry.reason.isNotBlank()) {
                    Text(
                        text = entry.reason,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.onCanvasSecondary,
                    )
                }
            }
            DetailMetaRow(label = "归属应用", value = appDisplay)
            if (sdk != null) {
                DetailMetaRow(label = "SDK 识别", value = "疑似 $sdk")
            }
            if (entry.rule.isNotBlank()) {
                DetailMetaRow(label = "命中规则", value = entry.rule)
            }
            if (sourceDisplay.isNotBlank()) {
                DetailMetaRow(label = "规则来源", value = sourceDisplay)
            }
            if (entry.cname.isNotBlank()) {
                DetailMetaRow(label = "CNAME", value = entry.cname)
            }
            if (protoDisplay.isNotBlank()) {
                DetailMetaRow(label = "查询信息", value = protoDisplay)
            }
            if (entry.upstream.isNotBlank()) {
                DetailMetaRow(label = "解析路径", value = entry.upstream)
            }
            if (entry.source.isNotBlank()) {
                DetailMetaRow(label = "记录来源", value = entry.source)
            }
            if (timeDisplay.isNotBlank()) {
                DetailMetaRow(label = "时间", value = timeDisplay)
            }
        }
    }
}

private fun formatQueryTimestamp(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching {
        java.time.Instant.parse(raw)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US))
    }.getOrElse { raw }
}

internal fun shareTextToExternalApp(
    context: Context,
    text: String,
    chooserTitle: String,
): Boolean = try {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, chooserTitle)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
    true
} catch (_: Exception) {
    false
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    val tokens = LocalAppTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tokens.onCanvasSecondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = tokens.onCanvas,
        )
    }
}

@Composable
internal fun AppIconAvatar(
    packageName: String,
    label: String,
    size: Dp = 38.dp,
) {
    val context = LocalContext.current
    val tokens = LocalAppTokens.current
    val iconBitmap by produceState<ImageBitmap?>(initialValue = AppIconCache.get(packageName), packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { AppIconCache.load(context, packageName) }
        }
    }
    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap!!,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.iconWell),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.firstOrNull()?.uppercase() ?: "A",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onCanvasSecondary,
            )
        }
    }
}

private object AppIconCache {
    private val cache = LruCache<String, ImageBitmap>(120)

    fun get(packageName: String): ImageBitmap? = synchronized(cache) { cache.get(packageName) }

    fun load(context: Context, packageName: String): ImageBitmap? {
        get(packageName)?.let { return it }
        val loaded = try {
            val raw = context.packageManager.getApplicationIcon(packageName)
            val drawable = raw.constantState?.newDrawable()?.mutate() ?: raw
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(Canvas(bitmap))
            bitmap.asImageBitmap()
        } catch (_: Exception) {
            null
        } ?: return null
        synchronized(cache) { cache.put(packageName, loaded) }
        return loaded
    }
}

@Composable
internal fun AppPickerDialog(
    title: String,
    apps: List<InstalledAppInfo>,
    allowAllOption: Boolean,
    selectedPkg: String?,
    onSelect: (InstalledAppInfo?) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    val filtered = remember(apps, query, showSystem) {
        val q = query.trim().lowercase()
        apps.filter { app ->
            (if (showSystem) app.isSystem else !app.isSystem) &&
                (q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q))
        }
    }

    DualSheetModal(
        title = title,
        subtitle = "共 ${filtered.size} 个应用",
        onDismiss = onDismiss,
    ) {
        DualTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜索应用名称或包名",
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = tokens.onCanvasSecondary,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除",
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                null
            },
        )

        DualSegmentedTabs(
            tabs = listOf("用户应用", "系统应用"),
            selectedIndex = if (showSystem) 1 else 0,
            onSelected = { showSystem = it == 1 },
        )

        val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
        val rowBg = tokens.card
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(140.dp, 380.dp)),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (allowAllOption) {
                item(key = "all_apps") {
                    val active = selectedPkg == null
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelect(null) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (active) tokens.accentContainer else rowBg,
                        border = if (isMiuix) null else BorderStroke(1.dp, if (active) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            DualIconWell(icon = Icons.Rounded.Apps, size = 38.dp)
                            Text(
                                text = "全部应用",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (active) tokens.onAccentContainer else tokens.onCanvas,
                                modifier = Modifier.weight(1f),
                            )
                            if (active) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = tokens.onAccentContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
            items(filtered, key = { it.packageName }) { app ->
                val active = selectedPkg == app.packageName
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelect(app) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (active) tokens.accentContainer else rowBg,
                    border = if (isMiuix) null else BorderStroke(1.dp, if (active) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppIconAvatar(
                            packageName = app.packageName,
                            label = app.label,
                            size = 38.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (active) tokens.onAccentContainer else tokens.onCanvas,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (active) tokens.onAccentContainer.copy(alpha = 0.78f) else tokens.onCanvasSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (active) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = tokens.onAccentContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedRulesDialog(
    rules: List<String>,
    error: String?,
    busy: Boolean,
    onSync: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    var search by remember { mutableStateOf("") }
    val filtered = remember(rules, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) rules else rules.filter { it.lowercase().contains(q) }
    }

    DualConfirmDialog(
        title = "共享抓包规则库（${rules.size} 条）",
        onDismiss = onDismiss,
        confirmText = if (busy) "同步中…" else "同步并应用",
        onConfirm = onSync,
        dismissText = "关闭",
        confirmEnabled = !busy,
        dismissable = !busy,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "维护者审核后发布的公开抓包规则；同步不会覆盖个人黑白名单。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.red,
                )
            }
            DualTextField(value = search, onValueChange = { search = it }, placeholder = "搜索共享域名")
            if (filtered.size > 100) {
                Text(
                    text = "仅显示前 100 条（共 ${filtered.size} 条），可输入关键词筛选。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.onCanvasSecondary,
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(140.dp, 240.dp)),
            ) {
                items(filtered.take(100), key = { it }) { d ->
                    val kindLabel = when {
                        d.startsWith("@@") -> "官方误杀放行"
                        d.contains("\$badfilter") -> "官方废止误杀规则"
                        else -> null
                    }
                    Column(modifier = Modifier.padding(vertical = 5.dp)) {
                        Text(
                            text = d,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvas,
                        )
                        if (kindLabel != null) {
                            Text(
                                text = kindLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.accent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FalsePositiveTroubleshootModal(
    result: QueryLogResult?,
    queryLogEnabled: Boolean?,
    loading: Boolean,
    selectedApp: InstalledAppInfo?,
    whitelist: List<String>,
    appScopedRulesForSelected: List<String> = emptyList(),
    subscriptionNames: Map<Long, String>,
    busy: Boolean,
    onOpenAppPicker: () -> Unit,
    onClearAppCache: ((InstalledAppInfo) -> Unit)? = null,
    onExcludeApp: ((InstalledAppInfo) -> Unit)? = null,
    onAllowDomainForApp: ((InstalledAppInfo, String) -> Unit)? = null,
    onRevokeDomainForApp: ((InstalledAppInfo, String) -> Unit)? = null,
    onRefresh: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onAllowDomain: (String) -> Unit,
    onRevokeAllowDomain: (String) -> Unit,
    onAskExternalAi: (String) -> Unit,
    onCopyDomain: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val rowBg = tokens.card
    val rowBorder = if (isMiuix || tokens.cardBorder == Color.Transparent) null else BorderStroke(0.75.dp, tokens.cardBorder)
    var trialAllowedDomains by remember { mutableStateOf(emptySet<String>()) }
    val normalizedWhitelist = remember(whitelist) { normalizePersonalDomainSet(whitelist) }
    val candidates = remember(result?.entries, normalizedWhitelist) {
        aggregateBlockedCandidates(
            entries = result?.entries.orEmpty(),
            personalWhitelist = normalizedWhitelist,
        )
    }

    DualSheetModal(
        title = "App 异常一键排误杀",
        subtitle = selectedApp?.label ?: "全部应用",
        onDismiss = onDismiss,
        footer = {
            DualTonalButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(140.dp, 360.dp)),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "fp_guide") {
                Text(
                    text = "选择异常应用，优先试放行非广告被拦域名并清缓存复测；若仍无效可直接点「撤销放行」回退。联网游戏或登录若受 HTTPDNS/DoH 影响，也可直接点「排除应用」完全绕过本模块。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
            }

            item(key = "fp_app_selector") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenAppPicker),
                            shape = RoundedCornerShape(14.dp),
                            color = rowBg,
                            border = rowBorder,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (selectedApp != null) {
                                    AppIconAvatar(
                                        packageName = selectedApp.packageName,
                                        label = selectedApp.label,
                                        size = 24.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Apps,
                                        contentDescription = null,
                                        tint = tokens.onCanvasSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    text = selectedApp?.label ?: "选择异常应用（当前：全部应用）",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = !loading && queryLogEnabled != false, onClick = onRefresh),
                            shape = RoundedCornerShape(14.dp),
                            color = rowBg,
                            border = rowBorder,
                        ) {
                            Box(modifier = Modifier.padding(10.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新",
                                    tint = tokens.onCanvas,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    if (selectedApp != null && (onClearAppCache != null || onExcludeApp != null)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (selectedApp != null && onClearAppCache != null) {
                                val canClearCache = !busy &&
                                    selectedApp.packageName != "android" &&
                                    selectedApp.packageName != "com.android.systemui"
                                FilterPillButton(
                                    label = "清缓存",
                                    selected = false,
                                    enabled = canClearCache,
                                    onClick = { onClearAppCache(selectedApp) },
                                )
                            }
                            if (selectedApp != null && onExcludeApp != null) {
                                FilterPillButton(
                                    label = "排除应用",
                                    selected = false,
                                    enabled = !busy,
                                    onClick = { onExcludeApp(selectedApp) },
                                )
                            }
                        }
                    }
                }
            }

            if (queryLogEnabled == false) {
                item(key = "fp_querylog_disabled") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = rowBg,
                        border = rowBorder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "实时查询记录未开启",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvas,
                            )
                            Text(
                                text = "开启后切回异常应用复现问题，再点刷新即可按应用汇总被拦截域名。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                            DualPrimaryButton(
                                text = "开启实时查询记录",
                                enabled = !busy,
                                onClick = { onToggleQueryLogEnabled(true) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            if (result != null && !result.ok) {
                item(key = "fp_error") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = tokens.redContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = tokens.onRedContainer,
                            )
                            Text(
                                text = result.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onRedContainer,
                                modifier = Modifier.weight(1f),
                            )
                            FilterPillButton(label = "重试", selected = false, onClick = onRefresh)
                        }
                    }
                }
            } else if (loading && candidates.isEmpty()) {
                item(key = "fp_loading") {
                    DualLoadingCard(message = "正在整理最近被拦截域名…", skeletonLines = 2)
                }
            } else if (candidates.isEmpty() && queryLogEnabled != false) {
                item(key = "fp_empty") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = rowBg,
                        border = rowBorder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "暂未发现该应用的拦截记录",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = tokens.onCanvas,
                            )
                            Text(
                                text = "请先切到目标应用复现打不开或图片空白，再返回点击刷新。",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }
                }
            } else {
                items(candidates, key = { it.domain }) { candidate ->
                    val sourceLabel = candidate.filterListId
                        ?.let(subscriptionNames::get)
                        ?.takeIf { it.isNotBlank() }
                        ?: candidate.ruleText.takeIf { it.isNotBlank() }
                    val subtitleText = if (sourceLabel != null) {
                        "${candidate.hitCount} 次拦截 · $sourceLabel"
                    } else {
                        "${candidate.hitCount} 次拦截"
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = rowBg,
                        border = rowBorder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = candidate.domain,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvas,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val appScopedAllowed = selectedApp != null &&
                                    AppScopedRules.findDomainVerdict(appScopedRulesForSelected, candidate.domain) == true
                                if (appScopedAllowed) {
                                    StatusPill(
                                        text = "仅本应用放行",
                                        containerColor = tokens.greenContainer,
                                        contentColor = tokens.onGreenContainer,
                                    )
                                } else if (candidate.alreadyWhitelisted) {
                                    val isTrial = candidate.domain in trialAllowedDomains
                                    StatusPill(
                                        text = if (isTrial) "已试放行" else "已放行",
                                        containerColor = tokens.greenContainer,
                                        contentColor = tokens.onGreenContainer,
                                    )
                                } else if (candidate.sdkHint == null) {
                                    StatusPill(
                                        text = "疑似误杀",
                                        containerColor = tokens.accentContainer,
                                        contentColor = tokens.onAccentContainer,
                                    )
                                }
                                if (candidate.sdkHint != null) {
                                    StatusPill(
                                        text = "广告 SDK · ${candidate.sdkHint}",
                                        containerColor = tokens.cardHigh,
                                        contentColor = tokens.onCanvasSecondary,
                                    )
                                }
                            }
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val appScopedAllowed = selectedApp != null &&
                                    AppScopedRules.findDomainVerdict(appScopedRulesForSelected, candidate.domain) == true
                                if (selectedApp != null && selectedApp.uid > 0 && onAllowDomainForApp != null && onRevokeDomainForApp != null) {
                                    if (appScopedAllowed) {
                                        FilterPillButton(
                                            label = "撤销本应用放行",
                                            selected = false,
                                            enabled = !busy,
                                            onClick = { onRevokeDomainForApp(selectedApp, candidate.domain) },
                                        )
                                    } else if (!candidate.alreadyWhitelisted) {
                                        FilterPillButton(
                                            label = "仅此应用放行",
                                            selected = true,
                                            enabled = !busy,
                                            onClick = { onAllowDomainForApp(selectedApp, candidate.domain) },
                                        )
                                    }
                                }
                                if (!candidate.alreadyWhitelisted && !appScopedAllowed) {
                                    FilterPillButton(
                                        label = "试放行",
                                        selected = !(selectedApp != null && selectedApp.uid > 0 && onAllowDomainForApp != null),
                                        enabled = !busy,
                                        onClick = {
                                            trialAllowedDomains = trialAllowedDomains + candidate.domain
                                            onAllowDomain(candidate.domain)
                                        },
                                    )
                                } else if (candidate.exactWhitelisted) {
                                    FilterPillButton(
                                        label = "撤销放行",
                                        selected = false,
                                        enabled = !busy,
                                        onClick = {
                                            trialAllowedDomains = trialAllowedDomains - candidate.domain
                                            onRevokeAllowDomain(candidate.domain)
                                        },
                                    )
                                }
                                FilterPillButton(
                                    label = "问 AI",
                                    selected = false,
                                    onClick = { onAskExternalAi(candidate.domain) },
                                )
                                FilterPillButton(
                                    label = "复制",
                                    selected = false,
                                    onClick = { onCopyDomain(candidate.domain) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdLeakDiagnosisModal(
    snapshot: Snapshot?,
    hasIpv6Dns: Boolean,
    result: QueryLogResult?,
    queryLogEnabled: Boolean?,
    loading: Boolean,
    selectedApp: InstalledAppInfo?,
    blacklist: List<String>,
    busy: Boolean,
    onOpenAppPicker: () -> Unit,
    onClearAppCache: ((InstalledAppInfo) -> Unit)? = null,
    onExcludeApp: ((InstalledAppInfo) -> Unit)? = null,
    onRefresh: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onBlockDomain: (String) -> Unit,
    onRevokeBlockDomain: (String) -> Unit,
    onCopyDomain: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val rowBg = tokens.card
    val rowBorder = if (isMiuix || tokens.cardBorder == Color.Transparent) null else BorderStroke(0.75.dp, tokens.cardBorder)
    val normalizedBlacklist = remember(blacklist) { normalizePersonalDomainSet(blacklist) }
    val report = remember(snapshot?.module, snapshot?.core, hasIpv6Dns, result?.entries, selectedApp, normalizedBlacklist) {
        diagnoseAdLeaks(
            module = snapshot?.module,
            core = snapshot?.core,
            hasIpv6Dns = hasIpv6Dns,
            entries = result?.entries.orEmpty(),
            selectedApp = selectedApp,
            personalBlacklist = normalizedBlacklist,
        )
    }

    DualSheetModal(
        title = "广告漏拦根因诊断",
        subtitle = selectedApp?.label ?: "全部应用",
        onDismiss = onDismiss,
        footer = {
            DualTonalButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(160.dp, 400.dp)),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "leak_guide") {
                Text(
                    text = "自动核对网络接管、防绕过开关与近期查询，定位广告漏拦属于环境绕过、规则缺口还是纯 DNS 物理上限。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
            }

            item(key = "leak_app_selector") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenAppPicker),
                            shape = RoundedCornerShape(14.dp),
                            color = rowBg,
                            border = rowBorder,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (selectedApp != null) {
                                    AppIconAvatar(
                                        packageName = selectedApp.packageName,
                                        label = selectedApp.label,
                                        size = 24.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Apps,
                                        contentDescription = null,
                                        tint = tokens.onCanvasSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    text = selectedApp?.label ?: "选择漏拦应用（当前：全部应用）",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = !loading && queryLogEnabled != false, onClick = onRefresh),
                            shape = RoundedCornerShape(14.dp),
                            color = rowBg,
                            border = rowBorder,
                        ) {
                            Box(modifier = Modifier.padding(10.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新",
                                    tint = if (!loading && queryLogEnabled != false) tokens.onCanvas else tokens.onCanvasSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    if (selectedApp != null && (onClearAppCache != null || onExcludeApp != null)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (selectedApp != null && onClearAppCache != null) {
                                val canClearCache = !busy &&
                                    selectedApp.packageName != "android" &&
                                    selectedApp.packageName != "com.android.systemui"
                                FilterPillButton(
                                    label = "清缓存",
                                    selected = false,
                                    enabled = canClearCache,
                                    onClick = { onClearAppCache(selectedApp) },
                                )
                            }
                            if (selectedApp != null && onExcludeApp != null) {
                                FilterPillButton(
                                    label = "排除应用",
                                    selected = false,
                                    enabled = !busy,
                                    onClick = { onExcludeApp(selectedApp) },
                                )
                            }
                        }
                    }
                }
            }

            if (queryLogEnabled == false) {
                item(key = "leak_enable_ql") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = tokens.cardHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "内存实时查询日志未开启，当前仅能检测环境与开关；开启后可进一步识别未拦截的广告 SDK 域名。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                            DualPrimaryButton(
                                text = "开启内存查询日志",
                                enabled = !busy,
                                onClick = { onToggleQueryLogEnabled(true) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            items(report.causes.indices.toList(), key = { idx -> "cause_$idx" }) { idx ->
                val cause = report.causes[idx]
                val cardBg = when (cause.severity) {
                    AdLeakSeverity.BLOCKER -> tokens.redContainer
                    AdLeakSeverity.WARNING -> tokens.cardHigh
                    AdLeakSeverity.INFO -> rowBg
                }
                val titleColor = when (cause.severity) {
                    AdLeakSeverity.BLOCKER -> tokens.onRedContainer
                    AdLeakSeverity.WARNING -> tokens.onCanvas
                    AdLeakSeverity.INFO -> tokens.onCanvas
                }
                val bodyColor = when (cause.severity) {
                    AdLeakSeverity.BLOCKER -> tokens.onRedContainer.copy(alpha = 0.85f)
                    else -> tokens.onCanvasSecondary
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cardBg,
                    border = if (cause.severity == AdLeakSeverity.INFO) rowBorder else null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = cause.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = titleColor,
                        )
                        Text(
                            text = cause.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = bodyColor,
                        )
                    }
                }
            }

            if (report.leakedSdkDomains.isNotEmpty()) {
                item(key = "leak_sdk_header") {
                    Text(
                        text = "未拦截的已知广告 SDK 域名（${report.leakedSdkDomains.size} 个）",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.onCanvas,
                    )
                }
                items(report.leakedSdkDomains, key = { it.domain }) { item ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = rowBg,
                        border = rowBorder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = item.domain,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusPill(
                                    text = item.sdkHint,
                                    containerColor = tokens.cardHigh,
                                    contentColor = tokens.onCanvasSecondary,
                                )
                            }
                            Text(
                                text = "最近放行 ${item.hitCount} 次",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (!item.alreadyBlacklisted) {
                                    FilterPillButton(
                                        label = "试加黑",
                                        selected = true,
                                        enabled = !busy,
                                        onClick = { onBlockDomain(item.domain) },
                                    )
                                } else if (item.exactBlacklisted) {
                                    FilterPillButton(
                                        label = "撤销加黑",
                                        selected = false,
                                        enabled = !busy,
                                        onClick = { onRevokeBlockDomain(item.domain) },
                                    )
                                }
                                FilterPillButton(
                                    label = "复制",
                                    selected = false,
                                    onClick = { onCopyDomain(item.domain) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VirtualGroupedRow(
    index: Int,
    total: Int,
    content: @Composable () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val outer = if (isMiuix) 20.dp else 18.dp
    val inner = 4.dp
    val shape = when {
        total <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index >= total - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
    val border = if (tokens.cardBorder == Color.Transparent) null else BorderStroke(0.75.dp, tokens.cardBorder)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = tokens.card,
        contentColor = tokens.onCanvas,
        border = border,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
            if (isMiuix && index < total - 1) {
                DualDivider()
            }
        }
    }
}
