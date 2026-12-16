package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.QueryLogEntry
import com.ccmra.adblockpro.data.QueryLogResult
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.StatusPill
import kotlinx.coroutines.delay

private enum class VerdictFilter(val label: String) {
    ALL("全部"),
    BLOCKED("已拦截"),
    ALLOWED("未拦截"),
}

@Composable
fun ObserveAndListsScreen(
    queryLogResult: QueryLogResult?,
    queryLogEnabled: Boolean?,
    queryLoading: Boolean,
    selectedUid: Int?,
    installedApps: List<InstalledAppInfo>,
    blacklist: List<String>,
    whitelist: List<String>,
    busyAction: String?,
    onSelectUid: (Int?) -> Unit,
    onRefreshQueryLog: () -> Unit,
    onToggleQueryLogEnabled: (Boolean) -> Unit,
    onAddPersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    onRemovePersonalDomain: (isBlock: Boolean, domain: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var subTab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var verdict by remember { mutableStateOf(VerdictFilter.ALL) }
    var autoRefresh by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }

    LaunchedEffect(subTab, autoRefresh, selectedUid) {
        if (subTab == 0 && autoRefresh) {
            while (true) {
                delay(3_000L)
                onRefreshQueryLog()
            }
        }
    }

    val appsByUid = remember(installedApps) { installedApps.associateBy { it.uid } }
    val selectedApp = selectedUid?.let { appsByUid[it] }

    Column(modifier = modifier) {
        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            DualSegmentedTabs(
                tabs = listOf(
                    "实时查询",
                    "拦截 (${blacklist.size})",
                    "放行 (${whitelist.size})",
                ),
                selectedIndex = subTab,
                onSelected = {
                    subTab = it
                    search = ""
                },
            )
        }

        when (subTab) {
            0 -> LiveQueryTab(
                result = queryLogResult,
                queryLogEnabled = queryLogEnabled,
                loading = queryLoading,
                selectedApp = selectedApp,
                appsByUid = appsByUid,
                search = search,
                onSearchChange = { search = it },
                verdict = verdict,
                onVerdictChange = { verdict = it },
                autoRefresh = autoRefresh,
                onToggleAutoRefresh = { autoRefresh = !autoRefresh },
                busyAction = busyAction,
                onOpenAppPicker = { showAppPicker = true },
                onRefresh = onRefreshQueryLog,
                onToggleQueryLogEnabled = onToggleQueryLogEnabled,
                onQuickBlock = { domain -> onAddPersonalDomain(true, domain) },
                onQuickAllow = { domain -> onAddPersonalDomain(false, domain) },
                modifier = Modifier.weight(1f),
            )
            1 -> DomainListTab(
                isBlock = true,
                domains = blacklist,
                search = search,
                onSearchChange = { search = it },
                busy = busyAction != null,
                onAdd = { onAddPersonalDomain(true, it) },
                onRemove = { onRemovePersonalDomain(true, it) },
                modifier = Modifier.weight(1f),
            )
            else -> DomainListTab(
                isBlock = false,
                domains = whitelist,
                search = search,
                onSearchChange = { search = it },
                busy = busyAction != null,
                onAdd = { onAddPersonalDomain(false, it) },
                onRemove = { onRemovePersonalDomain(false, it) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            apps = installedApps,
            selectedUid = selectedUid,
            onSelect = { uid ->
                showAppPicker = false
                onSelectUid(uid)
            },
            onDismiss = { showAppPicker = false },
        )
    }
}

@Composable
private fun LiveQueryTab(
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
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val entries = result?.entries.orEmpty()
    val filtered = remember(entries, search, verdict, appsByUid) {
        val q = search.trim().lowercase()
        entries.filter { e ->
            val matchVerdict = when (verdict) {
                VerdictFilter.ALL -> true
                VerdictFilter.BLOCKED -> e.blocked
                VerdictFilter.ALLOWED -> !e.blocked
            }
            if (!matchVerdict) return@filter false
            if (q.isEmpty()) return@filter true
            val appName = appsByUid[e.clientUid]?.label.orEmpty().lowercase()
            e.domain.lowercase().contains(q) ||
                e.cname.lowercase().contains(q) ||
                e.rule.lowercase().contains(q) ||
                appName.contains(q)
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "controls") {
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
                            Icon(
                                imageVector = Icons.Rounded.Apps,
                                contentDescription = null,
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = selectedApp?.label ?: "全部应用",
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
                            .clickable(enabled = !loading, onClick = onRefresh),
                        shape = RoundedCornerShape(14.dp),
                        color = tokens.card,
                        border = BorderStroke(1.dp, tokens.cardBorder),
                    ) {
                        Box(
                            modifier = Modifier.padding(11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新",
                                tint = tokens.onCanvas,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                DualTextField(
                    value = search,
                    onValueChange = onSearchChange,
                    placeholder = "搜索域名、CNAME 或规则",
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = if (search.isNotEmpty()) {
                        {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清除",
                                    modifier = Modifier.size(18.dp),
                                )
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
                        FilterPillButton(
                            label = f.label,
                            selected = verdict == f,
                            onClick = { onVerdictChange(f) },
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onToggleAutoRefresh),
                        shape = RoundedCornerShape(999.dp),
                        color = if (autoRefresh) tokens.greenContainer else tokens.card,
                        border = BorderStroke(
                            1.dp,
                            if (autoRefresh) tokens.green.copy(alpha = 0.25f) else tokens.cardBorder,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (autoRefresh) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (autoRefresh) tokens.onGreenContainer else tokens.onCanvasSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = if (autoRefresh) "自动刷新中" else "自动刷新",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (autoRefresh) tokens.onGreenContainer else tokens.onCanvasSecondary,
                            )
                        }
                    }
                    if (queryLogEnabled == true) {
                        FilterPillButton(
                            label = "暂停记录",
                            selected = false,
                            onClick = { if (busyAction == null) onToggleQueryLogEnabled(false) },
                        )
                    }
                }
            }
        }

        if (result != null && !result.ok) {
            item(key = "query_error") {
                DualCard(
                    containerColor = tokens.redContainer,
                    borderColor = tokens.red.copy(alpha = 0.25f),
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = tokens.onRedContainer,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = result.error.ifBlank { "暂时无法读取实时查询记录" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.onRedContainer,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        DualTonalButton(text = "重试", onClick = onRefresh)
                    }
                }
            }
        } else if (queryLogEnabled == false && filtered.isEmpty()) {
            item(key = "query_disabled") {
                DualCard(insidePadding = PaddingValues(22.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "内存实时查询记录未开启",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "默认关闭以节省内存与隐私；开启后仅驻留内存环形缓冲区，不落盘，随时可关闭。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                        Spacer(Modifier.height(14.dp))
                        DualPrimaryButton(
                            text = "开启实时查询记录",
                            enabled = busyAction == null,
                            onClick = { onToggleQueryLogEnabled(true) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item(key = "query_empty") {
                DualCard(insidePadding = PaddingValues(24.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (loading) "正在读取实时 DNS 记录…" else "暂无匹配的查询记录",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "切到目标应用触发网络请求后，回来点右上角刷新或开启自动刷新即可查看。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
            }
        } else {
            items(
                items = filtered.take(150),
                key = { e -> "${e.time}|${e.domain}|${e.clientUid}|${e.qtype}|${e.reason}" },
            ) { entry ->
                QueryLogRowCard(
                    entry = entry,
                    appLabel = appsByUid[entry.clientUid]?.label,
                    busy = busyAction != null,
                    onBlock = { onQuickBlock(entry.domain) },
                    onAllow = { onQuickAllow(entry.domain) },
                )
            }
        }

        item(key = "query_bottom") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun QueryLogRowCard(
    entry: QueryLogEntry,
    appLabel: String?,
    busy: Boolean,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    DualCard(insidePadding = PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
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

        val metaParts = buildList {
            if (!appLabel.isNullOrBlank()) add(appLabel)
            else if (entry.clientUid > 0) add("UID ${entry.clientUid}")
            if (entry.qtype.isNotBlank()) add(entry.qtype)
            if (entry.elapsedMs.isNotBlank()) add("${entry.elapsedMs} ms")
            if (entry.time.length >= 19) add(entry.time.substring(11, 19))
        }
        if (metaParts.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (entry.rule.isNotBlank() || entry.cname.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = buildString {
                    if (entry.rule.isNotBlank()) append("规则：${entry.rule}")
                    if (entry.cname.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append("CNAME：${entry.cname}")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val actionColor = if (entry.blocked) tokens.green else tokens.red
            val actionBg = if (entry.blocked) tokens.greenContainer else tokens.redContainer
            val actionText = if (entry.blocked) "放行此域名" else "拦截此域名"
            val actionIcon = if (entry.blocked) Icons.Rounded.CheckCircleOutline else Icons.Rounded.Block
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(enabled = !busy) {
                        if (entry.blocked) onAllow() else onBlock()
                    },
                shape = RoundedCornerShape(999.dp),
                color = actionBg,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = null,
                        tint = actionColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = actionText,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = actionColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun DomainListTab(
    isBlock: Boolean,
    domains: List<String>,
    search: String,
    onSearchChange: (String) -> Unit,
    busy: Boolean,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    var newDomain by remember { mutableStateOf("") }
    val filtered = remember(domains, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) domains else domains.filter { it.lowercase().contains(q) }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "add_domain") {
            DualCard(insidePadding = PaddingValues(14.dp)) {
                Text(
                    text = if (isBlock) "添加个人拦截域名" else "添加个人放行域名",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.onCanvas,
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
                        placeholder = "例如 ad.example.com",
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (newDomain.isNotBlank() && !busy) {
                                    onAdd(newDomain)
                                    newDomain = ""
                                }
                            },
                        ),
                    )
                    DualPrimaryButton(
                        text = "添加",
                        enabled = newDomain.isNotBlank() && !busy,
                        onClick = {
                            onAdd(newDomain)
                            newDomain = ""
                        },
                    )
                }
            }
        }

        if (domains.size > 4) {
            item(key = "filter_domains") {
                DualTextField(
                    value = search,
                    onValueChange = onSearchChange,
                    placeholder = "筛选已保存域名…",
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
        }

        if (filtered.isEmpty()) {
            item(key = "empty_list") {
                DualCard(insidePadding = PaddingValues(24.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (isBlock) "暂无个人拦截域名" else "暂无个人放行域名",
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "可在上方直接输入域名，或在「实时查询」里一键加入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
            }
        } else {
            item(key = "domain_items") {
                DualCard {
                    filtered.forEachIndexed { idx, domain ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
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
                                onClick = { onRemove(domain) },
                                enabled = !busy,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除",
                                    tint = tokens.red,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        if (idx < filtered.lastIndex) DualDivider()
                    }
                }
            }
        }

        item(key = "list_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<InstalledAppInfo>,
    selectedUid: Int?,
    onSelect: (Int?) -> Unit,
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("按应用筛选实时查询", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DualTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索应用名或包名",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPillButton(
                        label = "用户应用",
                        selected = !showSystem,
                        onClick = { showSystem = false },
                    )
                    FilterPillButton(
                        label = "包含系统应用",
                        selected = showSystem,
                        onClick = { showSystem = true },
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    item(key = "all_apps") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selectedUid == null) tokens.accentContainer else tokens.card)
                                .clickable { onSelect(null) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "全部应用",
                                fontWeight = if (selectedUid == null) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selectedUid == null) tokens.onAccentContainer else tokens.onCanvas,
                            )
                        }
                    }
                    items(filtered, key = { it.uid }) { app ->
                        val active = selectedUid == app.uid
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) tokens.accentContainer else tokens.card)
                                .clickable { onSelect(app.uid) }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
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
                                text = "${app.packageName} · UID ${app.uid}",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
