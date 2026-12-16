package com.ccmra.adblockpro.ui.screens

import android.content.Context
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ObservationDomain
import com.ccmra.adblockpro.data.QueryLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualIconWell
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSheenCard
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.ui.theme.m3HorizontalJoinedShape
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale

private val OBSERVE_DURATIONS = listOf(5, 10, 15, 30)

private enum class VerdictFilter(val label: String) {
    ALL("全部"),
    BLOCKED("已拦截"),
    ALLOWED("未拦截"),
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
@Composable
fun ObserveAndListsScreen(
    sniSupported: Boolean,
    queryLogResult: QueryLogResult?,
    queryLogEnabled: Boolean?,
    queryLoading: Boolean,
    selectedUid: Int?,
    installedApps: List<InstalledAppInfo>,
    observationRunning: Boolean,
    observationStatus: String,
    observationResults: List<ObservationDomain>,
    observationError: String?,
    blacklist: List<String>,
    whitelist: List<String>,
    sharedRules: List<String>,
    busyAction: String?,
    onRefreshApps: () -> Unit,
    onStartTimedObservation: (pkg: String, durationSec: Int, sni: Boolean) -> Unit,
    onSelectUid: (Int?) -> Unit,
    onRefreshQueryLog: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onAddPersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    onRemovePersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    onImportPersonalText: (targetBlock: Boolean, text: String) -> Unit,
    onExportPersonalRules: () -> Unit,
    onOpenSharedRules: () -> Unit,
    onSyncSharedRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val numberFmt = NumberFormat.getIntegerInstance(Locale.CHINA)

    var observeMode by remember { mutableIntStateOf(0) } // 0 = 定时观察, 1 = 实时查询流
    var listTab by remember { mutableIntStateOf(0) } // 0 = 拦截名单, 1 = 放行名单
    var selectedObserveApp by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var observeDurationIdx by remember { mutableIntStateOf(1) } // default 10s
    var sniChecked by remember { mutableStateOf(false) }
    var showObserveAppPicker by remember { mutableStateOf(false) }
    var showLiveAppPicker by remember { mutableStateOf(false) }

    var liveSearch by remember { mutableStateOf("") }
    var liveVerdict by remember { mutableStateOf(VerdictFilter.ALL) }
    var autoRefresh by remember { mutableStateOf(false) }

    var newDomain by remember { mutableStateOf("") }
    var listSearch by remember { mutableStateOf("") }
    var importExpanded by remember { mutableStateOf(false) }
    var importTargetBlock by remember { mutableStateOf(true) }
    var importText by remember { mutableStateOf("") }
    var showSharedDialog by remember { mutableStateOf(false) }

    LaunchedEffect(observeMode, autoRefresh, selectedUid) {
        if (observeMode == 1 && autoRefresh) {
            while (true) {
                delay(3_000L)
                onRefreshQueryLog()
            }
        }
    }

    val appsByUid = remember(installedApps) { installedApps.associateBy { it.uid } }
    val selectedLiveApp = selectedUid?.let { appsByUid[it] }
    val currentDomains = if (listTab == 0) blacklist else whitelist
    val filteredDomains = remember(currentDomains, listSearch) {
        val q = listSearch.trim().lowercase()
        if (q.isEmpty()) currentDomains else currentDomains.filter { it.lowercase().contains(q) }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "lists_heading") {
            EditorialPageHeading("个人规则")
        }

        // 1. Prominent Domain Observation Card (clean sheen surface, no watermark clutter)
        item(key = "observation_card") {
            DualSheenCard(
                containerColor = tokens.heroBg,
                borderColor = tokens.heroBorder,
                insidePadding = PaddingValues(18.dp),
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
                            color = tokens.onCanvas,
                        )
                        Text(
                            text = if (observeMode == 0) "开始时会重开应用并聚合抓取域名" else "零 Root 实时查看本机 DNS 请求",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    FilterPillButton(
                        label = "刷新应用",
                        selected = false,
                        onClick = onRefreshApps,
                    )
                }

                Spacer(Modifier.height(12.dp))
                DualSegmentedTabs(
                    tabs = listOf("定时抓包观察", "实时查询流"),
                    selectedIndex = observeMode,
                    onSelected = {
                        observeMode = it
                        if (it == 1) onRefreshQueryLog()
                    },
                )
                Spacer(Modifier.height(12.dp))

                if (observeMode == 0) {
                    // Timed Observation — clean 2-column control row matching WebUI .observe-controls
                    var durationMenuOpen by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "本机应用",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onAccentContainer,
                            )
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !observationRunning) { showObserveAppPicker = true },
                                shape = RoundedCornerShape(14.dp),
                                color = tokens.card,
                                border = BorderStroke(1.dp, tokens.cardBorder),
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
                                color = tokens.onAccentContainer,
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
                                    color = tokens.card,
                                    border = BorderStroke(1.dp, tokens.cardBorder),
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
                                DropdownMenu(
                                    expanded = durationMenuOpen,
                                    onDismissRequest = { durationMenuOpen = false },
                                ) {
                                    OBSERVE_DURATIONS.forEachIndexed { idx, sec ->
                                        DropdownMenuItem(
                                            text = { Text("$sec 秒") },
                                            onClick = {
                                                durationMenuOpen = false
                                                observeDurationIdx = idx
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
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
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = sniSupported && !observationRunning) { sniChecked = !sniChecked },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = sniChecked && sniSupported,
                            onCheckedChange = { if (sniSupported && !observationRunning) sniChecked = it },
                            enabled = sniSupported && !observationRunning,
                        )
                        Column {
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
                    }

                    if (observationRunning) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = tokens.accent,
                            trackColor = tokens.card,
                        )
                        if (observationStatus.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = observationStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }

                    if (!observationError.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = observationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.red,
                        )
                    }

                    if (observationResults.isNotEmpty() && !observationRunning) {
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = tokens.card,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "观察结果（共 ${observationResults.size} 个域名）",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.onCanvas,
                                )
                                Spacer(Modifier.height(8.dp))
                                observationResults.take(40).forEachIndexed { idx, item ->
                                    TimedObservationRow(
                                        item = item,
                                        busy = busyAction != null,
                                        onBlock = { onAddPersonalDomain(true, item.domain) },
                                        onAllow = { onAddPersonalDomain(false, item.domain) },
                                    )
                                    if (idx < minOf(observationResults.size, 40) - 1) DualDivider()
                                }
                            }
                        }
                    }
                } else {
                    // Live Zero-SU Query Stream inside Observation Card
                    LiveStreamSection(
                        result = queryLogResult,
                        queryLogEnabled = queryLogEnabled,
                        loading = queryLoading,
                        selectedApp = selectedLiveApp,
                        appsByUid = appsByUid,
                        search = liveSearch,
                        onSearchChange = { liveSearch = it },
                        verdict = liveVerdict,
                        onVerdictChange = { liveVerdict = it },
                        autoRefresh = autoRefresh,
                        onToggleAutoRefresh = { autoRefresh = !autoRefresh },
                        busyAction = busyAction,
                        onOpenAppPicker = { showLiveAppPicker = true },
                        onRefresh = onRefreshQueryLog,
                        onToggleQueryLogEnabled = onToggleQueryLogEnabled,
                        onQuickBlock = { onAddPersonalDomain(true, it) },
                        onQuickAllow = { onAddPersonalDomain(false, it) },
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
                    DualTextField(
                        value = newDomain,
                        onValueChange = { newDomain = it },
                        placeholder = if (isBlock) "ads.example.com" else "login.example.com",
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (newDomain.isNotBlank() && busyAction == null) {
                                    onAddPersonalDomain(isBlock, newDomain)
                                    newDomain = ""
                                }
                            },
                        ),
                    )
                    DualPrimaryButton(
                        text = "添加",
                        enabled = newDomain.isNotBlank() && busyAction == null,
                        onClick = {
                            onAddPersonalDomain(isBlock, newDomain)
                            newDomain = ""
                        },
                    )
                }
                if (currentDomains.size > 4) {
                    Spacer(Modifier.height(8.dp))
                    DualTextField(
                        value = listSearch,
                        onValueChange = { listSearch = it },
                        placeholder = if (isBlock) "搜索拦截名单" else "搜索放行名单",
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (filteredDomains.isEmpty()) {
                    Text(
                        text = if (listSearch.isNotBlank()) "没有符合条件的域名" else "暂无域名",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                } else {
                    filteredDomains.forEachIndexed { idx, domain ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = domain,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.onCanvas,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { onRemovePersonalDomain(isBlock, domain) },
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
                        if (idx < filteredDomains.lastIndex) DualDivider()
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
                                tabs = listOf("导入到拦截黑名单", "导入到放行白名单"),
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
                selectedObserveApp = app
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

    if (showSharedDialog) {
        SharedRulesDialog(
            rules = sharedRules,
            busy = busyAction != null,
            onSync = onSyncSharedRules,
            onDismiss = { showSharedDialog = false },
        )
    }
}

@Composable
private fun TimedObservationRow(
    item: ObservationDomain,
    busy: Boolean,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val sdk = remember(item.domain) { AppDataParsers.matchSdkHint(item.domain) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.domain,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onCanvas,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            StatusPill(
                text = if (item.isBlocked) "已拦截" else "未拦截",
                containerColor = if (item.isBlocked) tokens.greenContainer else tokens.cardHigh,
                contentColor = if (item.isBlocked) tokens.onGreenContainer else tokens.onCanvasSecondary,
            )
        }
        Spacer(Modifier.height(3.dp))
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
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            FilterPillButton(
                label = "拦截",
                selected = false,
                onClick = { if (!busy) onBlock() },
            )
            FilterPillButton(
                label = "放行",
                selected = false,
                onClick = { if (!busy) onAllow() },
            )
        }
    }
}

@Composable
private fun LiveStreamSection(
    result: QueryLogResult?,
    queryLogEnabled: Boolean?,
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
    onRefresh: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onQuickBlock: (String) -> Unit,
    onQuickAllow: (String) -> Unit,
) {
    val tokens = LocalAppTokens.current
    val entries = result?.entries.orEmpty()
    val filtered = remember(entries, search, verdict, appsByUid) {
        val q = search.trim().lowercase()
        entries.filter { e ->
            val okVerdict = when (verdict) {
                VerdictFilter.ALL -> true
                VerdictFilter.BLOCKED -> e.blocked
                VerdictFilter.ALLOWED -> !e.blocked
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
                color = tokens.card,
                border = BorderStroke(1.dp, tokens.cardBorder),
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
                color = tokens.card,
                border = BorderStroke(1.dp, tokens.cardBorder),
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
                        Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(18.dp))
                    }
                }
            } else {
                null
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VerdictFilter.entries.forEach { f ->
                FilterPillButton(label = f.label, selected = verdict == f, onClick = { onVerdictChange(f) })
            }
            FilterPillButton(
                label = if (autoRefresh) "自动刷新中" else "自动刷新",
                selected = autoRefresh,
                onClick = onToggleAutoRefresh,
            )
            if (queryLogEnabled == true) {
                FilterPillButton(
                    label = "暂停记录",
                    selected = false,
                    onClick = { if (busyAction == null) onToggleQueryLogEnabled(false) },
                )
            }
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
                Surface(shape = RoundedCornerShape(14.dp), color = tokens.card, modifier = Modifier.fillMaxWidth()) {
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
                Surface(shape = RoundedCornerShape(14.dp), color = tokens.card, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (loading) "正在读取实时 DNS 记录…" else "暂无匹配的查询记录，切到目标应用触发网络请求后点刷新即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            else -> {
                Surface(shape = RoundedCornerShape(16.dp), color = tokens.card, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        filtered.take(30).forEachIndexed { idx, entry ->
                            LiveQueryCompactRow(
                                entry = entry,
                                appLabel = appsByUid[entry.clientUid]?.label,
                                busy = busyAction != null,
                                onBlock = { onQuickBlock(entry.domain) },
                                onAllow = { onQuickAllow(entry.domain) },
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
) {
    val tokens = LocalAppTokens.current
    val sdk = remember(entry.domain) { AppDataParsers.matchSdkHint(entry.domain) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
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
            StatusPill(
                text = if (entry.blocked) "已拦截" else "已放行",
                containerColor = if (entry.blocked) tokens.redContainer else tokens.greenContainer,
                contentColor = if (entry.blocked) tokens.onRedContainer else tokens.onGreenContainer,
            )
        }
        val meta = buildList {
            if (!appLabel.isNullOrBlank()) add(appLabel)
            else if (entry.clientUid > 0) add("UID ${entry.clientUid}")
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
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(enabled = !busy) { if (entry.blocked) onAllow() else onBlock() },
                shape = RoundedCornerShape(999.dp),
                color = bg,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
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
private fun AppIconAvatar(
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
private fun AppPickerDialog(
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
            (showSystem || !app.isSystem) &&
                (q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 600.dp),
            shape = RoundedCornerShape(28.dp),
            color = tokens.canvas,
            border = BorderStroke(1.dp, tokens.cardBorder),
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = tokens.onCanvas,
                        )
                        Text(
                            text = "共 ${filtered.size} 个应用",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = tokens.onCanvasSecondary,
                        )
                    }
                }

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
                                Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(18.dp))
                            }
                        }
                    } else {
                        null
                    },
                )

                DualSegmentedTabs(
                    tabs = listOf("用户应用", "包含系统应用"),
                    selectedIndex = if (showSystem) 1 else 0,
                    onSelected = { showSystem = it == 1 },
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (allowAllOption) {
                        item(key = "all_apps") {
                            val active = selectedPkg == null
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onSelect(null) },
                                shape = RoundedCornerShape(16.dp),
                                color = if (active) tokens.accentContainer else tokens.card,
                                border = BorderStroke(1.dp, if (active) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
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
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onSelect(app) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (active) tokens.accentContainer else tokens.card,
                            border = BorderStroke(1.dp, if (active) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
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
    }
}

@Composable
private fun SharedRulesDialog(
    rules: List<String>,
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("共享抓包规则库（${rules.size} 条）", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "维护者审核后发布的公开抓包规则；同步不会覆盖个人黑白名单。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                DualTextField(value = search, onValueChange = { search = it }, placeholder = "搜索共享域名")
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(filtered.take(100), key = { it }) { d ->
                        Text(
                            text = d,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvas,
                            modifier = Modifier.padding(vertical = 5.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSync, enabled = !busy) { Text("同步并应用", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
