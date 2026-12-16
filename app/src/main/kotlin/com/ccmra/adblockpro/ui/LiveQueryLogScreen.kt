package com.ccmra.adblockpro.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.data.AppControlClient
import com.ccmra.adblockpro.data.QueryLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class InstalledAppInfo(
    val uid: Int,
    val packageName: String,
    val label: String,
)

data class InstalledAppsCatalog(
    val userApps: List<InstalledAppInfo> = emptyList(),
    val uidLabels: Map<Int, String> = emptyMap(),
    val loaded: Boolean = false,
)

enum class QueryVerdictFilter(val label: String) {
    All("全部"),
    Blocked("已拦截"),
    Allowed("未拦截"),
}

internal suspend fun loadInstalledAppsCatalog(context: Context): InstalledAppsCatalog =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val all = try {
            pm.getInstalledApplications(0)
        } catch (_: Exception) {
            return@withContext InstalledAppsCatalog(loaded = true)
        }

        val userApps = ArrayList<InstalledAppInfo>()
        val uidLabels = LinkedHashMap<Int, String>()

        for (info in all) {
            if (info.packageName == selfPkg) continue
            val isPreloaded = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val label = try {
                pm.getApplicationLabel(info).toString().trim()
            } catch (_: Exception) {
                ""
            }.ifEmpty { info.packageName }.take(80)

            if (!isPreloaded) {
                userApps.add(InstalledAppInfo(info.uid, info.packageName, label))
                // Prefer user-installed app label when multiple packages share a UID.
                uidLabels[info.uid] = label
            } else if (info.uid !in uidLabels) {
                uidLabels[info.uid] = label
            }
        }

        userApps.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        InstalledAppsCatalog(
            userApps = userApps,
            uidLabels = uidLabels,
            loaded = true,
        )
    }

@Composable
fun LiveQueryLogScreen(
    appControl: AppControlClient,
    appsCatalog: InstalledAppsCatalog,
    selectedUid: Int?,
    onSelectUid: (Int?) -> Unit,
    isForeground: Boolean,
    modifier: Modifier = Modifier,
) {
    var entries by remember { mutableStateOf<List<QueryLogEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var verdictFilter by remember { mutableStateOf(QueryVerdictFilter.All) }
    var searchText by remember { mutableStateOf("") }
    var autoRefresh by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }
    var requestGen by remember { mutableIntStateOf(0) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    // Fetch on entry, app switch, manual refresh, or auto-refresh tick.
    LaunchedEffect(selectedUid, isForeground, reloadNonce) {
        if (!isForeground) return@LaunchedEffect
        val gen = ++requestGen
        isLoading = true
        try {
            val result = withContext(Dispatchers.IO) {
                appControl.fetchQueryLog(uid = selectedUid, limit = QUERY_LOG_LIMIT)
            }
            if (gen != requestGen) return@LaunchedEffect
            if (result.ok) {
                entries = result.entries
                errorMessage = null
            } else {
                errorMessage = result.error.ifBlank { "读取查询日志失败" }
            }
        } finally {
            if (gen == requestGen) {
                isLoading = false
            }
        }
    }

    // Poll every 3 s ONLY when autoRefresh is toggled on AND the page/app is visible.
    LaunchedEffect(autoRefresh, selectedUid, isForeground) {
        if (!autoRefresh || !isForeground) return@LaunchedEffect
        while (isActive) {
            delay(AUTO_REFRESH_INTERVAL_MS)
            reloadNonce++
        }
    }

    val selectedApp = remember(selectedUid, appsCatalog.userApps) {
        selectedUid?.let { uid -> appsCatalog.userApps.firstOrNull { it.uid == uid } }
    }
    val selectedAppDisplay = when {
        selectedUid == null -> "全部应用"
        selectedApp != null -> "${selectedApp.label} (UID ${selectedApp.uid})"
        else -> appsCatalog.uidLabels[selectedUid]?.let { "$it (UID $selectedUid)" } ?: "UID $selectedUid"
    }

    val filteredEntries = remember(entries, verdictFilter, searchText, appsCatalog.uidLabels) {
        val needle = searchText.trim().lowercase(Locale.ROOT)
        entries.filter { entry ->
            val verdictMatches = when (verdictFilter) {
                QueryVerdictFilter.All -> true
                QueryVerdictFilter.Blocked -> entry.blocked
                QueryVerdictFilter.Allowed -> !entry.blocked
            }
            if (!verdictMatches) return@filter false
            if (needle.isEmpty()) return@filter true
            val appName = appsCatalog.uidLabels[entry.clientUid].orEmpty()
            entry.domain.lowercase(Locale.ROOT).contains(needle) ||
                entry.cname.lowercase(Locale.ROOT).contains(needle) ||
                entry.rule.lowercase(Locale.ROOT).contains(needle) ||
                entry.qtype.lowercase(Locale.ROOT).contains(needle) ||
                appName.lowercase(Locale.ROOT).contains(needle)
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            apps = appsCatalog.userApps,
            loaded = appsCatalog.loaded,
            selectedUid = selectedUid,
            onSelect = { uid ->
                showAppPicker = false
                onSelectUid(uid)
            },
            onDismiss = { showAppPicker = false },
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val horizontalPadding = if (maxWidth >= 600.dp) 24.dp else 16.dp

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 1040.dp)
                    .padding(horizontal = horizontalPadding),
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                // Top bar: App filter selector + manual refresh
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedCard(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showAppPicker = true },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Menu,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = selectedAppDisplay,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selectedUid != null) {
                                IconButton(
                                    onClick = { onSelectUid(null) },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "清除应用筛选",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = { reloadNonce++ },
                        enabled = !isLoading,
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新查询流",
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Domain keyword search
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text(text = "搜索域名、CNAME、规则或应用…") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (searchText.isNotEmpty()) {
                            IconButton(onClick = { searchText = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空搜索",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Verdict filter chips + auto-refresh toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (option in QueryVerdictFilter.entries) {
                        FilterChip(
                            selected = verdictFilter == option,
                            onClick = { verdictFilter = option },
                            label = { Text(text = option.label) },
                            leadingIcon = if (verdictFilter == option) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }

                    FilterChip(
                        selected = autoRefresh,
                        onClick = { autoRefresh = !autoRefresh },
                        label = { Text(text = if (autoRefresh) "自动 3s 中" else "自动刷新") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (!errorMessage.isNullOrBlank()) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { reloadNonce++ }) {
                                Text(text = "重试")
                            }
                        }
                    }
                }

                if (!isLoading && filteredEntries.isEmpty() && errorMessage.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        OutlinedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 420.dp),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.outlinedCardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(28.dp),
                                )
                                Text(
                                    text = if (entries.isEmpty()) {
                                        "当前无内存记录（可先在完整面板开启查询日志或切换目标应用后刷新）"
                                    } else {
                                        "没有符合当前筛选条件的查询记录"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (entries.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            verdictFilter = QueryVerdictFilter.All
                                            searchText = ""
                                        },
                                    ) {
                                        Text(text = "清除筛选")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(
                            items = filteredEntries,
                            key = { index, item -> "$index-${item.time}-${item.domain}-${item.qtype}" },
                        ) { _, entry ->
                            QueryLogEntryCard(
                                entry = entry,
                                appLabel = resolveAppLabel(entry.clientUid, appsCatalog.uidLabels),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueryLogEntryCard(
    entry: QueryLogEntry,
    appLabel: String?,
) {
    val isSni = entry.source.equals("sni", ignoreCase = true) || entry.reason == "SNI"
    val badgeBg = when {
        entry.blocked -> MaterialTheme.colorScheme.errorContainer
        isSni -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeFg = when {
        entry.blocked -> MaterialTheme.colorScheme.onErrorContainer
        isSni -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val badgeLabel = when {
        entry.blocked -> "已拦截"
        isSni -> "SNI 观察"
        else -> "放行"
    }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = badgeBg,
                    contentColor = badgeFg,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }

                if (entry.qtype.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = entry.qtype,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                if (!appLabel.isNullOrBlank()) {
                    Text(
                        text = appLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                val meta = buildList {
                    val shortTime = formatShortTime(entry.time)
                    if (shortTime.isNotEmpty()) add(shortTime)
                    if (entry.elapsedMs.isNotBlank()) add("${entry.elapsedMs} ms")
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Text(
                text = entry.domain,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (entry.cname.isNotBlank()) {
                Text(
                    text = "CNAME → ${entry.cname}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (entry.rule.isNotBlank()) {
                Text(
                    text = "规则：${entry.rule}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.blocked) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<InstalledAppInfo>,
    loaded: Boolean,
    selectedUid: Int?,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by remember { mutableStateOf("") }
    val filteredApps = remember(apps, filter) {
        val needle = filter.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) {
            apps
        } else {
            apps.filter { app ->
                app.label.lowercase(Locale.ROOT).contains(needle) ||
                    app.packageName.lowercase(Locale.ROOT).contains(needle) ||
                    app.uid.toString().contains(needle)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "按应用筛选查询") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text(text = "搜索应用名、包名或 UID…") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (filter.isNotEmpty()) {
                            IconButton(onClick = { filter = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                )

                if (!loaded) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                    ) {
                        item(key = "all-apps") {
                            AppPickerRow(
                                title = "全部应用",
                                subtitle = "展示内存中的所有 DNS / SNI 查询",
                                selected = selectedUid == null,
                                onClick = { onSelect(null) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        items(
                            items = filteredApps,
                            key = { "${it.uid}-${it.packageName}" },
                        ) { app ->
                            AppPickerRow(
                                title = app.label,
                                subtitle = "${app.packageName} · UID ${app.uid}",
                                selected = selectedUid == app.uid,
                                onClick = { onSelect(app.uid) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "关闭")
            }
        },
    )
}

@Composable
private fun AppPickerRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun resolveAppLabel(uid: Int, uidLabels: Map<Int, String>): String? {
    if (uid <= 0) return null
    return uidLabels[uid] ?: "UID $uid"
}

private fun formatShortTime(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching {
        Instant.parse(raw).atZone(ZoneId.systemDefault()).format(TIME_FORMATTER)
    }.getOrElse {
        raw.substringAfter('T', raw).take(8)
    }
}

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
private const val QUERY_LOG_LIMIT = 200
private const val AUTO_REFRESH_INTERVAL_MS = 3_000L
