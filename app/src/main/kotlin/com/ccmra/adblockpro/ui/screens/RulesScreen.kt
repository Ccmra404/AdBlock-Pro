package com.ccmra.adblockpro.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.ActiveSubscription
import com.ccmra.adblockpro.data.CatalogItem
import com.ccmra.adblockpro.data.DomainCheckResult
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.RuleCatalog
import com.ccmra.adblockpro.data.RuleHistoryEntry
import com.ccmra.adblockpro.data.RuleSourcesSnapshot
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.AnimatedCounterText
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualGroupedSection
import com.ccmra.adblockpro.ui.theme.DualLinearProgress
import com.ccmra.adblockpro.ui.theme.DualLoadingCard
import com.ccmra.adblockpro.ui.theme.DualMenuOption
import com.ccmra.adblockpro.ui.theme.DualPopupMenu
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSheenCard
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.StatusPill
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class RulesMoreTool { NONE, HISTORY, DOMAIN_CHECK }

/**
 * 1:1 feature-aligned Rules Management page matching `webroot/app.js` `rulesPage()`:
 * - Summary card: 已加载规则条目 + 已启用 X / Y 个订阅 · 更新于 ... + [+ 添加] [全部更新] [更多]
 * - Add panel: Online 推荐规则 (`rule-catalog` + `刷新目录` + brand highlight) & 自定义 HTTPS
 * - 我的订阅: real active subscriptions from `dns_filter_json` with rule count, toggle & manage menu
 * - 更多工具: 历史回滚 (`history`) + 域名检查 (`--check-domain`) + 自动更新状态
 */
@Composable
fun RulesScreen(
    snapshot: Snapshot?,
    sourcesSnapshot: RuleSourcesSnapshot,
    filterHits: Map<String, Long> = emptyMap(),
    catalog: RuleCatalog?,
    catalogLoading: Boolean,
    catalogError: String?,
    updatingRules: Boolean,
    updateProgressLog: String,
    domainCheckResult: DomainCheckResult?,
    domainCheckLoading: Boolean,
    installedApps: List<InstalledAppInfo> = emptyList(),
    busyAction: String?,
    isWide: Boolean = false,
    onOpenCatalog: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onAddCustomSource: (url: String, name: String, listType: String) -> Unit,
    onToggleSubscription: (ActiveSubscription, Boolean) -> Unit,
    onRenameSubscription: (ActiveSubscription, String) -> Unit,
    onEditSubscriptionUrl: (oldUrl: String, newUrl: String) -> Unit,
    onRemoveSubscription: (ActiveSubscription) -> Unit,
    onUpdateRules: () -> Unit,
    onCheckDomain: (String, Int?) -> Unit,
    onEnsureInstalledApps: () -> Unit = {},
    onQuickBlockDomain: (String) -> Unit,
    onQuickAllowDomain: (String) -> Unit,
    onRollbackHistory: (RuleHistoryEntry) -> Unit,
    onCancelPendingAdd: (String) -> Unit,
    onCleanupPendingRemove: (String) -> Unit,
    onOpenSharedRules: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val clipboard = LocalClipboardManager.current
    val configuration = LocalConfiguration.current
    val compactActionBar = configuration.screenWidthDp < 360 || configuration.fontScale >= 1.15f
    val twoColumn = isWide && configuration.screenWidthDp >= 720
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.CHINA) }
    val module = snapshot?.module
    val activeRules = snapshot?.core?.rules?.takeIf { it > 0 } ?: module?.blockedRules ?: 0
    val subscriptions = module?.subscriptions.orEmpty()
    val enabledCount = subscriptions.count { it.enabled }
    val knownUrls = remember(subscriptions, sourcesSnapshot.pendingAdds) {
        buildSet {
            subscriptions.forEach {
                add(it.url)
                if (it.sourceUrl.isNotBlank()) add(it.sourceUrl)
            }
            sourcesSnapshot.pendingAdds.forEach { add(it) }
        }
    }

    var addPanelOpen by rememberSaveable { mutableStateOf(false) }
    var addModeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = 推荐规则, 1 = 自定义 HTTPS
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var activeTool by remember { mutableStateOf(RulesMoreTool.NONE) }

    var customName by rememberSaveable { mutableStateOf("") }
    var customUrl by rememberSaveable { mutableStateOf("") }
    var checkTargetApp by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var showCheckAppPicker by remember { mutableStateOf(false) }
    val supportsAppRules = snapshot?.core?.hasCapability("app_rules") == true
    var customListType by rememberSaveable { mutableStateOf("block") }
    var checkInput by rememberSaveable { mutableStateOf("") }

    var renameTarget by remember { mutableStateOf<ActiveSubscription?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var editUrlOld by remember { mutableStateOf<String?>(null) }
    var editUrlDraft by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ActiveSubscription?>(null) }
    val pendingReplaceByOld = remember(sourcesSnapshot.pendingReplaces) {
        sourcesSnapshot.pendingReplaces.toMap()
    }
    var detailTarget by remember { mutableStateOf<ActiveSubscription?>(null) }
    var rollbackTarget by remember { mutableStateOf<RuleHistoryEntry?>(null) }

    LaunchedEffect(addPanelOpen, addModeTab) {
        if (addPanelOpen && addModeTab == 0) {
            onOpenCatalog()
        }
    }

    val deviceBrand = module?.deviceBrand.orEmpty()
    val healthFindings = remember(subscriptions, filterHits) {
        auditRuleHealth(subscriptions, filterHits)
    }
    val sortedCatalogItems = remember(catalog, deviceBrand) {
        val items = catalog?.items.orEmpty()
        if (deviceBrand.isBlank()) items
        else items.sortedByDescending { item -> item.brands.any { it.equals(deviceBrand, ignoreCase = true) } }
    }

    val hasPendingChanges = sourcesSnapshot.pendingAdds.isNotEmpty() ||
        sourcesSnapshot.pendingRemoves.isNotEmpty() ||
        sourcesSnapshot.pendingReplaces.isNotEmpty()

    val summaryHeroCard: @Composable () -> Unit = {
            val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
            val summaryFg = if (isMiuix) tokens.onCanvas else tokens.onAccentContainer
            val pillBg = if (isMiuix) tokens.accentContainer.copy(alpha = 0.72f) else tokens.card.copy(alpha = 0.72f)
            val pillFg = if (isMiuix) tokens.onAccentContainer else tokens.onCanvas
            val heroSecondaryBtnBg = if (isMiuix) tokens.cardHigh else tokens.card.copy(alpha = 0.78f)
            val updatedClock = formatShortClock(module?.lastUpdateEpoch ?: 0L)
            DualSheenCard(
                containerColor = tokens.heroBg,
                borderColor = tokens.heroBorder,
                insidePadding = PaddingValues(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "已加载规则条目",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = summaryFg.copy(alpha = 0.76f),
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = pillBg,
                    ) {
                        Text(
                            text = "已启用 $enabledCount / ${subscriptions.size}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = pillFg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AnimatedCounterText(
                        targetValue = activeRules.toLong(),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = summaryFg,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Text(
                        text = "条",
                        style = MaterialTheme.typography.labelLarge,
                        color = summaryFg.copy(alpha = 0.62f),
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                val duplicateRules = snapshot?.core?.duplicateRules ?: 0
                val summarySubtitle = buildString {
                    append(if (updatedClock.isNotEmpty()) "更新于 $updatedClock" else "点击全部更新拉取最新规则")
                    if (duplicateRules > 0) append(" · 已自动去重 $duplicateRules 条")
                }
                Text(
                    text = summarySubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = summaryFg.copy(alpha = 0.70f),
                )

                Spacer(Modifier.height(16.dp))
                val addButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    DualTonalButton(
                        text = if (addPanelOpen) "收起" else "添加",
                        leadingIcon = if (addPanelOpen) Icons.Rounded.Close else Icons.Rounded.Add,
                        onClick = {
                            val next = !addPanelOpen
                            addPanelOpen = next
                            if (next) activeTool = RulesMoreTool.NONE
                        },
                        enabled = !updatingRules,
                        containerColor = heroSecondaryBtnBg,
                        modifier = buttonModifier,
                    )
                }
                val updateButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    DualPrimaryButton(
                        text = if (updatingRules) "更新中…" else "全部更新",
                        leadingIcon = Icons.Rounded.Refresh,
                        onClick = onUpdateRules,
                        enabled = !updatingRules && busyAction == null,
                        modifier = buttonModifier,
                    )
                }
                val moreButton: @Composable (Modifier) -> Unit = { boxModifier ->
                    Box(modifier = boxModifier) {
                        DualTonalButton(
                            text = "更多",
                            trailingIcon = Icons.Rounded.KeyboardArrowDown,
                            onClick = { moreMenuExpanded = true },
                            enabled = !updatingRules,
                            containerColor = heroSecondaryBtnBg,
                            modifier = if (compactActionBar) Modifier.fillMaxWidth() else Modifier,
                        )
                        DualPopupMenu(
                            expanded = moreMenuExpanded,
                            onDismiss = { moreMenuExpanded = false },
                            items = listOf(
                                DualMenuOption(
                                    label = "历史回滚",
                                    selected = activeTool == RulesMoreTool.HISTORY,
                                    onClick = {
                                        addPanelOpen = false
                                        activeTool = if (activeTool == RulesMoreTool.HISTORY) RulesMoreTool.NONE else RulesMoreTool.HISTORY
                                    },
                                ),
                                DualMenuOption(
                                    label = "域名检查",
                                    selected = activeTool == RulesMoreTool.DOMAIN_CHECK,
                                    onClick = {
                                        addPanelOpen = false
                                        activeTool = if (activeTool == RulesMoreTool.DOMAIN_CHECK) RulesMoreTool.NONE else RulesMoreTool.DOMAIN_CHECK
                                    },
                                ),
                            ),
                        )
                    }
                }
                if (compactActionBar) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        updateButton(Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            addButton(Modifier.weight(1f))
                            moreButton(Modifier.weight(1f))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        addButton(Modifier)
                        updateButton(Modifier.weight(1f))
                        moreButton(Modifier)
                    }
                }

                if (updatingRules || updateProgressLog.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    if (updatingRules) {
                        DualLinearProgress()
                        Spacer(Modifier.height(8.dp))
                    }
                    if (updateProgressLog.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = tokens.cardHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = updateProgressLog.takeLast(800),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = tokens.onCanvasSecondary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }

    val addPanelBlock: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = addPanelOpen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                DualCard(insidePadding = PaddingValues(16.dp)) {
                    DualSegmentedTabs(
                        tabs = listOf("推荐规则", "自定义 HTTPS"),
                        selectedIndex = addModeTab,
                        onSelected = { addModeTab = it },
                    )
                    Spacer(Modifier.height(12.dp))

                    if (addModeTab == 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (catalog != null) {
                                    "推荐目录修订 ${catalog.revision} · 在线动态获取"
                                } else {
                                    "正在加载在线推荐规则目录…"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            FilterPillButton(
                                label = if (catalogLoading) "刷新中…" else "刷新目录",
                                selected = false,
                                onClick = { if (!catalogLoading) onRefreshCatalog() },
                            )
                        }

                        if (!catalogError.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = catalogError,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.red,
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        if (sortedCatalogItems.isEmpty()) {
                            if (catalogLoading) {
                                DualLoadingCard(
                                    message = "正在加载在线推荐规则目录…",
                                    subtitle = "首次拉取在线清单可能需要 1–3 秒",
                                    skeletonLines = 2,
                                )
                            } else {
                                Text(
                                    text = "暂无可用推荐规则，可点上方「刷新目录」重试。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            }
                        } else {
                            sortedCatalogItems.forEachIndexed { idx, item ->
                                val alreadyAdded = item.url in knownUrls
                                val brandMatched = deviceBrand.isNotBlank() &&
                                    item.brands.any { it.equals(deviceBrand, ignoreCase = true) }
                                CatalogItemRow(
                                    item = item,
                                    alreadyAdded = alreadyAdded,
                                    brandMatched = brandMatched,
                                    busy = busyAction != null,
                                    onAdd = {
                                        if (item.isShared) onOpenSharedRules()
                                        else onAddCustomSource(item.url, item.name, "block")
                                    },
                                )
                                if (idx < sortedCatalogItems.lastIndex) {
                                    DualDivider(modifier = Modifier.padding(vertical = 6.dp))
                                }
                            }
                        }
                    } else {
                        DualSegmentedTabs(
                            tabs = listOf("拦截规则", "DNS 映射 (hosts)"),
                            selectedIndex = if (customListType == "rewrite") 1 else 0,
                            onSelected = { customListType = if (it == 1) "rewrite" else "block" },
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (customListType == "rewrite") {
                                "支持标准 hosts 格式（IP + 域名），用于将域名重写到自定义 IP；拦截规则优先于映射，加入后点击「全部更新」生效。"
                            } else {
                                "支持 HTTPS 广告拦截订阅；加入后点击「全部更新」下载并生效。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        DualTextField(
                            value = customName,
                            onValueChange = { customName = it },
                            placeholder = if (customListType == "rewrite") "订阅名称（如：GitHub Hosts）" else "订阅名称（如：自定义广告规则）",
                        )
                        Spacer(Modifier.height(8.dp))
                        DualTextField(
                            value = customUrl,
                            onValueChange = { customUrl = it },
                            placeholder = if (customListType == "rewrite") "https://example.com/hosts" else "https://example.com/rules.txt",
                        )
                        Spacer(Modifier.height(12.dp))
                        DualPrimaryButton(
                            text = "添加到订阅列表",
                            enabled = customName.isNotBlank() && customUrl.trim().startsWith("https://") && busyAction == null,
                            onClick = {
                                onAddCustomSource(customUrl.trim(), customName.trim(), customListType)
                                customName = ""
                                customUrl = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

    val toolHistoryBlock: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = activeTool == RulesMoreTool.HISTORY,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val history = module?.history.orEmpty()
                DualCard(insidePadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("历史回滚", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        TextButton(onClick = { activeTool = RulesMoreTool.NONE }) { Text("收起") }
                    }
                    Text(
                        text = "恢复历史快照会同时回滚规则来源、缓存与订阅配置，并重启 DNS 核心。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (history.isEmpty()) {
                        Text("暂无可恢复的历史版本。", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                    } else {
                        history.forEachIndexed { idx, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.id, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                                    Text("${numberFmt.format(entry.count)} 条规则", style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                                }
                                FilterPillButton(
                                    label = "恢复",
                                    selected = false,
                                    onClick = { if (busyAction == null) rollbackTarget = entry },
                                )
                            }
                            if (idx < history.lastIndex) DualDivider()
                        }
                    }
                }
            }
        }
    val toolDomainCheckBlock: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = activeTool == RulesMoreTool.DOMAIN_CHECK,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                DualCard(insidePadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("域名检查", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        TextButton(onClick = { activeTool = RulesMoreTool.NONE }) { Text("收起") }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DualTextField(
                            value = checkInput,
                            onValueChange = { checkInput = it },
                            placeholder = "例如 ads.example.com",
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    if (checkInput.isNotBlank() && !domainCheckLoading && busyAction == null) {
                                        onCheckDomain(checkInput, if (supportsAppRules) checkTargetApp?.uid else null)
                                    }
                                },
                            ),
                        )
                        DualPrimaryButton(
                            text = if (domainCheckLoading) "检查中" else "检查",
                            enabled = checkInput.isNotBlank() && !domainCheckLoading && busyAction == null,
                            onClick = { onCheckDomain(checkInput, if (supportsAppRules) checkTargetApp?.uid else null) },
                        )
                    }
                    if (supportsAppRules) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "模拟应用",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                            FilterPillButton(
                                label = checkTargetApp?.label ?: "全局（全部应用）",
                                selected = checkTargetApp != null,
                                onClick = {
                                    onEnsureInstalledApps()
                                    showCheckAppPicker = true
                                },
                            )
                            if (checkTargetApp != null) {
                                TextButton(onClick = { checkTargetApp = null }) { Text("清除") }
                            }
                        }
                    }
                    domainCheckResult?.let { res ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "${res.domain} · ${res.verdictTitle}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = when {
                                res.isBlocked -> tokens.amber
                                res.isRewritten -> tokens.accent
                                res.ok -> tokens.green
                                else -> tokens.red
                            },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(res.detail, style = MaterialTheme.typography.bodySmall, color = tokens.onCanvasSecondary)
                        if (res.matchedRule.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "命中规则：${res.matchedRule}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = tokens.onCanvas,
                            )
                        }
                        if (res.isBlocked) {
                            Spacer(Modifier.height(8.dp))
                            DualTonalButton(
                                text = "尝试加入个人放行名单",
                                enabled = busyAction == null,
                                onClick = { onQuickAllowDomain(res.domain) },
                            )
                        } else if (res.isNotFound) {
                            Spacer(Modifier.height(8.dp))
                            DualTonalButton(
                                text = "加入个人拦截名单",
                                enabled = busyAction == null,
                                onClick = { onQuickBlockDomain(res.domain) },
                            )
                        }
                    }
                }
            }
        }

    val ruleHealthBlock: @Composable () -> Unit = {
        if (healthFindings.isNotEmpty()) {
            RuleHealthCard(
                findings = healthFindings,
                enabled = !updatingRules && busyAction == null,
                onDisable = { sub -> onToggleSubscription(sub, false) },
            )
        }
    }

    val pendingAndErrorsBlock: @Composable () -> Unit = {
        if (!sourcesSnapshot.loadError.isNullOrBlank()) {
            DualCard(
                containerColor = tokens.redContainer,
                insidePadding = PaddingValues(14.dp),
            ) {
                Text(
                    text = sourcesSnapshot.loadError,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onRedContainer,
                )
            }
        }

        if (hasPendingChanges) {
            DualCard(
                containerColor = tokens.amberContainer,
                insidePadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "待生效订阅变更（点击「全部更新」可自动同步）",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.onAmberContainer,
                    )
                    val sourceByUrl = sourcesSnapshot.sources.associateBy { it.url }
                    sourcesSnapshot.pendingAdds.forEach { url ->
                        val pendingTag = if (sourceByUrl[url]?.isRewrite == true) "待下载（DNS 映射）" else "待下载"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "$pendingTag：$url",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onAmberContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            FilterPillButton(
                                label = "取消",
                                selected = false,
                                onClick = { if (busyAction == null && !updatingRules) onCancelPendingAdd(url) },
                            )
                        }
                    }
                    sourcesSnapshot.pendingRemoves.forEach { url ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "待清理：$url",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onAmberContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            FilterPillButton(
                                label = "重试清理",
                                selected = false,
                                onClick = { if (busyAction == null && !updatingRules) onCleanupPendingRemove(url) },
                            )
                        }
                    }
                    sourcesSnapshot.pendingReplaces.forEach { (oldUrl, newUrl) ->
                        Text(
                            text = "待替换：$oldUrl → $newUrl",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onAmberContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    val subscriptionsBlock: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("我的订阅（${subscriptions.size} 项）")
            if (subscriptions.isEmpty()) {
                DualCard(insidePadding = PaddingValues(20.dp)) {
                    Text(
                        text = "暂无已加载的规则订阅，点击上方「+ 添加」可从在线推荐目录或自定义 HTTPS 链接加入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                    )
                }
            } else {
                DualGroupedSection(
                    items = subscriptions.map { sub ->
                        {
                            SubscriptionRow(
                                sub = sub,
                                weeklyHits = filterHits[sub.id.toString()],
                                hasHitStats = filterHits.isNotEmpty(),
                                numberFmt = numberFmt,
                                enabled = !updatingRules && busyAction == null,
                                onToggle = { checked -> onToggleSubscription(sub, checked) },
                                onShowDetail = { detailTarget = sub },
                                onRename = {
                                    renameTarget = sub
                                    renameDraft = sub.name
                                },
                                onEditUrl = if (sub.sourceUrl.startsWith("https://")) {
                                    {
                                        // Follow chained pending replaces (A -> B -> C) before --update runs.
                                        val currentUrl = pendingReplaceByOld[sub.sourceUrl] ?: sub.sourceUrl
                                        editUrlOld = currentUrl
                                        editUrlDraft = currentUrl
                                    }
                                } else {
                                    null
                                },
                                onCopyUrl = {
                                    clipboard.setText(AnnotatedString(sub.rawAddress))
                                    onShowMessage("已复制原始地址")
                                },
                                onRemove = { deleteTarget = sub },
                            )
                        }
                    },
                )
            }
        }
    }

    val bottomInset = LocalFloatingBottomInset.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "rules_heading") {
            EditorialPageHeading("规则管理")
        }

        if (twoColumn) {
            item(key = "rules_two_column") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        summaryHeroCard()
                        addPanelBlock()
                        toolHistoryBlock()
                        toolDomainCheckBlock()
                        pendingAndErrorsBlock()
                    }
                    Column(
                        modifier = Modifier.weight(1.2f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ruleHealthBlock()
                        subscriptionsBlock()
                    }
                }
            }
        } else {
            item(key = "rules_summary") { summaryHeroCard() }
            item(key = "add_panel") { addPanelBlock() }
            item(key = "tool_history") { toolHistoryBlock() }
            item(key = "tool_domain_check") { toolDomainCheckBlock() }
            if (healthFindings.isNotEmpty()) {
                item(key = "rule_health") { ruleHealthBlock() }
            }
            if (!sourcesSnapshot.loadError.isNullOrBlank() || hasPendingChanges) {
                item(key = "pending_changes") { pendingAndErrorsBlock() }
            }
            item(key = "subs_list") { subscriptionsBlock() }
        }

        item(key = "rules_footer_hint") {
            Text(
                text = "个人黑白名单与共享抓包规则在「名单」页单独管理。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showCheckAppPicker) {
        AppPickerDialog(
            title = "选择要模拟检查的应用",
            apps = installedApps,
            allowAllOption = true,
            selectedPkg = checkTargetApp?.packageName,
            onSelect = { picked ->
                checkTargetApp = picked
                showCheckAppPicker = false
            },
            onDismiss = { showCheckAppPicker = false },
        )
    }

    renameTarget?.let { sub ->
        DualConfirmDialog(
            title = "重命名订阅",
            onDismiss = { renameTarget = null },
            confirmText = "保存",
            confirmEnabled = renameDraft.isNotBlank(),
            onConfirm = {
                val next = renameDraft.trim()
                renameTarget = null
                onRenameSubscription(sub, next)
            },
        ) {
            DualTextField(
                value = renameDraft,
                onValueChange = { renameDraft = it },
                placeholder = "输入新名称",
            )
        }
    }

    editUrlOld?.let { oldUrl ->
        val trimmedUrl = editUrlDraft.trim()
        val authority = trimmedUrl.removePrefix("https://").substringBefore('/').substringBefore('?').substringBefore('#')
        val canSave = trimmedUrl.startsWith("https://") &&
            trimmedUrl.length in 12..2048 &&
            authority.isNotEmpty() &&
            !authority.contains('@') &&
            trimmedUrl.none { it.isWhitespace() || it.code < 0x20 || it in "|\"'`" } &&
            !trimmedUrl.contains("$(") &&
            trimmedUrl != oldUrl
        DualConfirmDialog(
            title = "修改订阅链接",
            onDismiss = { editUrlOld = null },
            confirmText = "保存",
            confirmEnabled = canSave,
            onConfirm = {
                editUrlOld = null
                onEditSubscriptionUrl(oldUrl, trimmedUrl)
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "仅支持 HTTPS 订阅链接；保存后点击「全部更新」下载并替换生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                DualTextField(
                    value = editUrlDraft,
                    onValueChange = { editUrlDraft = it.replace("\r", "").replace("\n", "") },
                    placeholder = "https://example.com/rules.txt",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                )
            }
        }
    }

    detailTarget?.let { sub ->
        DualConfirmDialog(
            title = sub.name,
            onDismiss = { detailTarget = null },
            confirmText = "复制地址",
            onConfirm = {
                clipboard.setText(AnnotatedString(sub.rawAddress))
                detailTarget = null
                onShowMessage("已复制原始地址")
            },
            dismissText = "关闭",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val detailType = when (sub.listType) {
                    "allow" -> "放行订阅"
                    "rewrite" -> "DNS 映射"
                    else -> "拦截订阅"
                }
                val countUnit = if (sub.isRewrite) "条映射" else "条规则"
                val detailHits = filterHits[sub.id.toString()]
                val detailHitSuffix = when {
                    detailHits != null && detailHits > 0L -> " · 本周命中 ${numberFmt.format(detailHits)} 次"
                    sub.enabled && sub.listType == "block" && filterHits.isNotEmpty() -> " · 本周未命中"
                    else -> ""
                }
                val detailDupSuffix = if (sub.enabled && sub.duplicateRules > 0) {
                    " · 已去重 ${numberFmt.format(sub.duplicateRules)} 条"
                } else {
                    ""
                }
                Text(
                    text = "类型：$detailType · ${sub.rulesCount?.let { "${numberFmt.format(it)} $countUnit" } ?: "待更新"}$detailDupSuffix$detailHitSuffix",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "原始地址：\n${sub.rawAddress}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = tokens.onCanvasSecondary,
                )
            }
        }
    }

    deleteTarget?.let { sub ->
        DualConfirmDialog(
            title = "删除订阅",
            onDismiss = { deleteTarget = null },
            confirmText = "删除",
            onConfirm = {
                deleteTarget = null
                onRemoveSubscription(sub)
            },
        ) {
            Text("确定移除订阅「${sub.name}」吗？")
        }
    }

    rollbackTarget?.let { entry ->
        DualConfirmDialog(
            title = "恢复历史规则快照？",
            onDismiss = { rollbackTarget = null },
            confirmText = "立即恢复",
            onConfirm = {
                rollbackTarget = null
                onRollbackHistory(entry)
            },
        ) {
            Text("将把规则恢复至快照 ${entry.id}（${numberFmt.format(entry.count)} 条规则）并重启本地 DNS 核心。")
        }
    }
}

@Composable
private fun CatalogItemRow(
    item: CatalogItem,
    alreadyAdded: Boolean,
    brandMatched: Boolean,
    busy: Boolean,
    onAdd: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.onCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.category.isNotBlank()) {
                    StatusPill(
                        text = item.category,
                        containerColor = tokens.cardHigh,
                        contentColor = tokens.onCanvasSecondary,
                    )
                }
                if (brandMatched) {
                    StatusPill(
                        text = "适配本机",
                        containerColor = tokens.accentContainer,
                        contentColor = tokens.onAccentContainer,
                    )
                }
            }
            if (item.description.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        FilterPillButton(
            label = when {
                item.isShared -> "前往"
                alreadyAdded -> "已添加"
                else -> "添加"
            },
            selected = !alreadyAdded && !item.isShared,
            onClick = { if (!busy && (!alreadyAdded || item.isShared)) onAdd() },
        )
    }
}

@Composable
private fun RuleHealthCard(
    findings: List<RuleHealthFinding>,
    enabled: Boolean,
    onDisable: (ActiveSubscription) -> Unit,
) {
    val tokens = LocalAppTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasBroken = findings.any { it.kind == RuleHealthKind.BROKEN }

    DualCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "规则体检 · 发现 ${findings.size} 项可优化",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hasBroken) tokens.red else tokens.onCanvas,
                )
                Text(
                    text = findings.first().title + if (findings.size > 1) " 等 ${findings.size} 项" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = tokens.onCanvasSecondary,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column {
                DualDivider()
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    findings.forEachIndexed { idx, item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = if (item.kind == RuleHealthKind.BROKEN) tokens.red else tokens.onCanvas,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                            val disableTarget = item.subscription
                            if (item.canDisable && disableTarget != null) {
                                FilterPillButton(
                                    label = "停用",
                                    selected = false,
                                    enabled = enabled,
                                    onClick = { onDisable(disableTarget) },
                                )
                            }
                        }
                        if (idx < findings.lastIndex) DualDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionRow(
    sub: ActiveSubscription,
    weeklyHits: Long? = null,
    hasHitStats: Boolean = false,
    numberFmt: NumberFormat,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onShowDetail: () -> Unit,
    onRename: () -> Unit,
    onEditUrl: (() -> Unit)?,
    onCopyUrl: () -> Unit,
    onRemove: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    var menuOpen by remember { mutableStateOf(false) }

    val meta = buildList {
        add(
            when (sub.listType) {
                "allow" -> "放行订阅"
                "rewrite" -> "DNS 映射"
                else -> "拦截订阅"
            },
        )
        when (sub.status) {
            "cache_missing" -> add("缓存缺失，待更新")
            "parse_error" -> add("解析失败，请更新")
            else -> sub.rulesCount?.let {
                val unit = if (sub.isRewrite) "条映射" else "条规则"
                add("${numberFmt.format(it)} $unit")
            }
        }
        if (sub.enabled && sub.duplicateRules > 0) {
            add("已去重 ${numberFmt.format(sub.duplicateRules)} 条")
        }
        when {
            weeklyHits != null && weeklyHits > 0L -> add("本周命中 ${numberFmt.format(weeklyHits)} 次")
            sub.enabled && sub.listType == "block" && hasHitStats -> add("本周未命中")
        }
        if (sub.lastUpdated.length >= 16) {
            add(sub.lastUpdated.substring(5, 16).replace('T', ' '))
        }
    }.joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = sub.name,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = tokens.onCanvas,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.onCanvasSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Text(
                    text = "管理",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (enabled) tokens.onCanvas else tokens.onCanvasSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = enabled) { menuOpen = true }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                )
                DualPopupMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    alignEnd = false,
                    items = buildList {
                        add(DualMenuOption(label = "查看详情", onClick = onShowDetail))
                        add(DualMenuOption(label = "改名", onClick = onRename))
                        if (onEditUrl != null) {
                            add(DualMenuOption(label = "修改链接", onClick = onEditUrl))
                        }
                        add(DualMenuOption(label = "复制原始地址", onClick = onCopyUrl))
                        add(DualMenuOption(label = "删除", danger = true, onClick = onRemove))
                    },
                )
            }
            DualSwitch(
                checked = sub.enabled,
                onCheckedChange = onToggle,
                enabled = enabled,
            )
        }
    }
}

private fun formatShortClock(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    return try {
        SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(epochSec * 1000L))
    } catch (_: Exception) {
        ""
    }
}
