package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.OperationLogEntry
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.StatusPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("全部"),
    SUCCESS("成功"),
    FAILURE("失败"),
}

@Composable
fun LogsScreen(
    logs: List<OperationLogEntry>,
    loading: Boolean,
    selectedDetailTitle: String?,
    selectedDetailBody: String?,
    onRefresh: () -> Unit,
    onOpenDetail: (OperationLogEntry) -> Unit,
    onDismissDetail: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var confirmClear by remember { mutableStateOf(false) }

    val filtered = remember(logs, filter) {
        when (filter) {
            LogFilter.ALL -> logs
            LogFilter.SUCCESS -> logs.filter { it.isSuccess }
            LogFilter.FAILURE -> logs.filter { it.isFailure }
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "logs_toolbar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LogFilter.entries.forEach { f ->
                        FilterPillButton(
                            label = f.label,
                            selected = filter == f,
                            onClick = { filter = f },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPillButton(
                        label = "刷新",
                        selected = false,
                        onClick = { if (!loading) onRefresh() },
                    )
                    if (logs.isNotEmpty()) {
                        FilterPillButton(
                            label = "清空",
                            selected = false,
                            onClick = { if (!loading) confirmClear = true },
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "logs_empty") {
                DualCard(insidePadding = PaddingValues(24.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (loading) "正在读取运行日志…" else "暂无匹配的操作记录",
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "规则更新、环境诊断、开关切换等操作会按时间自动记录于此。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
            }
        } else {
            item(key = "logs_card") {
                DualCard {
                    filtered.forEachIndexed { idx, entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenDetail(entry) }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                        ) {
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
                                Spacer(Modifier.width(8.dp))
                                val (statusLabel, bg, fg) = when {
                                    entry.isSuccess -> Triple("成功", tokens.greenContainer, tokens.onGreenContainer)
                                    entry.isFailure -> Triple("失败", tokens.redContainer, tokens.onRedContainer)
                                    else -> Triple("进行中", tokens.amberContainer, tokens.onAmberContainer)
                                }
                                StatusPill(text = statusLabel, containerColor = bg, contentColor = fg)
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = entry.summary.ifBlank { entry.argument.ifBlank { "点击查看命令输出" } },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = formatJobIdTime(entry.id),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                        }
                        if (idx < filtered.lastIndex) DualDivider()
                    }
                }
            }
        }

        item(key = "logs_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }

    if (selectedDetailTitle != null && selectedDetailBody != null) {
        AlertDialog(
            onDismissRequest = onDismissDetail,
            title = { Text(selectedDetailTitle, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = selectedDetailBody.ifBlank { "无详细输出" },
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
                TextButton(onClick = onDismissDetail) { Text("关闭") }
            },
        )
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

private fun formatJobIdTime(id: String): String {
    val ms = id.toLongOrNull() ?: return id
    return try {
        val epochMs = if (ms < 10_000_000_000L) ms * 1000L else ms
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(epochMs))
    } catch (_: Exception) {
        id
    }
}
