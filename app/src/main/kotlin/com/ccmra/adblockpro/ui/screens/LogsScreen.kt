package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.OperationLogEntry
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualLinearProgress
import com.ccmra.adblockpro.ui.theme.DualLoadingCard
import com.ccmra.adblockpro.ui.theme.DualGroupedSection
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset
import com.ccmra.adblockpro.ui.theme.StatusPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LOG_FILTERS = listOf("all" to "全部", "running" to "进行中", "failure" to "提醒", "success" to "成功")

/**
 * 1:1 feature-aligned Operation Logs page matching `webroot/app.js` `logsPage()`:
 * - Search bar (`搜索操作日志`)
 * - 4-segment status bar (`全部` | `进行中` | `提醒` | `成功`)
 * - Section header `操作记录` + compact icon buttons (刷新 / 复制日志 / 清空)
 * - Retention caption `仅保留最近 120 条操作，不含 DNS 请求详情。`
 * - Grouped by day, with status icon badge (`✓`/`!`/`i`), humanized Chinese summary & expandable detail dialog
 */
@Composable
fun LogsScreen(
    logs: List<OperationLogEntry>,
    loading: Boolean,
    logsError: String? = null,
    busyAction: String? = null,
    selectedDetailTitle: String?,
    selectedDetailBody: String?,
    onRefresh: () -> Unit,
    onCopyAllLogs: () -> Unit,
    onExportLogs: () -> Unit,
    onOpenDetail: (OperationLogEntry) -> Unit,
    onDismissDetail: () -> Unit,
    onClearLogs: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val clipboard = LocalClipboardManager.current
    var search by rememberSaveable { mutableStateOf("") }
    var filterIdx by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    val filterKey = LOG_FILTERS[filterIdx].first
    val groupedByDay = remember(logs, filterKey, search) {
        val q = search.trim().lowercase()
        val matched = logs.filter { entry ->
            val okStatus = filterKey == "all" || entry.status == filterKey
            if (!okStatus) return@filter false
            if (q.isEmpty()) return@filter true
            val title = AppDataParsers.humanActionTitle(entry.action, entry.argument).lowercase()
            val summary = AppDataParsers.humanizeLogSummary(entry).lowercase()
            title.contains(q) || summary.contains(q) || entry.argument.lowercase().contains(q)
        }
        val groups = LinkedHashMap<String, MutableList<OperationLogEntry>>()
        for (entry in matched) {
            val day = formatDayLabel(entry.id)
            groups.getOrPut(day) { ArrayList() }.add(entry)
        }
        groups.entries.toList()
    }

    val bottomInset = LocalFloatingBottomInset.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "logs_heading") {
            EditorialPageHeading("运行日志")
        }

        item(key = "logs_search_and_filter") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DualTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = "搜索操作日志",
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
                            IconButton(onClick = { search = "" }) {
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
                    tabs = LOG_FILTERS.map { it.second },
                    selectedIndex = filterIdx,
                    onSelected = { filterIdx = it },
                )
            }
        }

        item(key = "logs_head") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DualSectionTitle("操作记录")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onRefresh, enabled = !loading, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = tokens.onCanvas, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = onCopyAllLogs, enabled = logs.isNotEmpty() && busyAction == null, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "复制日志", tint = tokens.onCanvas, modifier = Modifier.size(19.dp))
                        }
                        IconButton(onClick = onExportLogs, enabled = logs.isNotEmpty() && busyAction == null, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Rounded.Download, contentDescription = "导出日志", tint = tokens.onCanvas, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { confirmClear = true }, enabled = logs.isNotEmpty() && !loading && busyAction == null, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "清空日志", tint = tokens.red, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Text(
                    text = "仅保留最近 120 条操作，不含 DNS 请求详情。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }

        if (!logsError.isNullOrBlank()) {
            item(key = "logs_error") {
                DualCard(
                    containerColor = tokens.redContainer,
                    insidePadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = logsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onRedContainer,
                    )
                }
            }
        }

        if (groupedByDay.isEmpty()) {
            item(key = "logs_empty") {
                if (loading) {
                    DualLoadingCard(message = "正在读取运行日志…", skeletonLines = 3)
                } else {
                    DualCard(insidePadding = PaddingValues(24.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (logs.isEmpty()) "暂无操作记录" else "没有符合条件的日志",
                                style = MaterialTheme.typography.titleSmall,
                                color = tokens.onCanvas,
                            )
                        }
                    }
                }
            }
        } else {
            if (loading) {
                item(key = "logs_refreshing") { DualLinearProgress() }
            }
            groupedByDay.forEach { (day, entries) ->
                item(key = "day_$day") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = day,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvasSecondary,
                            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
                        )
                        DualGroupedSection(
                            items = entries.map { entry ->
                                { LogEventRow(entry = entry, onClick = { onOpenDetail(entry) }) }
                            },
                        )
                    }
                }
            }
        }

        item(key = "logs_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }

    if (selectedDetailTitle != null && selectedDetailBody != null) {
        DualConfirmDialog(
            title = selectedDetailTitle,
            onDismiss = onDismissDetail,
            confirmText = "复制输出",
            confirmEnabled = !(selectedDetailBody.isBlank() || selectedDetailBody == "正在读取日志输出…"),
            onConfirm = {
                clipboard.setText(AnnotatedString(selectedDetailBody))
                onShowMessage("已复制命令输出")
            },
            dismissText = "关闭",
        ) {
            Text(
                text = selectedDetailBody.ifBlank { "无详细输出" },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                ),
                color = tokens.onCanvas,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(140.dp, 320.dp))
                    .verticalScroll(rememberScrollState()),
            )
        }
    }

    if (confirmClear) {
        DualConfirmDialog(
            title = "清空已完成日志",
            onDismiss = { confirmClear = false },
            confirmText = "清空",
            onConfirm = {
                confirmClear = false
                onClearLogs()
            },
        ) {
            Text("仅清除已完成的历史操作记录，不影响当前规则与运行中的任务。")
        }
    }
}

@Composable
private fun LogEventRow(
    entry: OperationLogEntry,
    onClick: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val (icon, iconBg, iconTint) = when {
        entry.isSuccess -> Triple(Icons.Rounded.Check, tokens.greenContainer, tokens.onGreenContainer)
        entry.isFailure -> Triple(Icons.Rounded.PriorityHigh, tokens.redContainer, tokens.onRedContainer)
        else -> Triple(Icons.Rounded.Info, tokens.cardHigh, tokens.onCanvasSecondary)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = AppDataParsers.humanActionTitle(entry.action, entry.argument),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = tokens.onCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (entry.isFailure || entry.isRunning) {
                    Spacer(Modifier.width(6.dp))
                    StatusPill(
                        text = if (entry.isFailure) "提醒" else "进行中",
                        containerColor = if (entry.isFailure) tokens.redContainer else tokens.amberContainer,
                        contentColor = if (entry.isFailure) tokens.onRedContainer else tokens.onAmberContainer,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatTimeLabel(entry.id),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = tokens.onCanvasSecondary,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = AppDataParsers.humanizeLogSummary(entry),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatDayLabel(id: String): String {
    val ms = id.toLongOrNull() ?: return "日期未知"
    val epochMs = if (ms < 10_000_000_000L) ms * 1000L else ms
    return try {
        SimpleDateFormat("yyyy/M/d", Locale.CHINA).format(Date(epochMs))
    } catch (_: Exception) {
        "日期未知"
    }
}

private fun formatTimeLabel(id: String): String {
    val ms = id.toLongOrNull() ?: return ""
    val epochMs = if (ms < 10_000_000_000L) ms * 1000L else ms
    return try {
        SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date(epochMs))
    } catch (_: Exception) {
        ""
    }
}
