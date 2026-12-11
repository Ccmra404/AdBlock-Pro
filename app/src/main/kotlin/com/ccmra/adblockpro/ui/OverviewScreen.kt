package com.ccmra.adblockpro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * The single overview page: status, system health and the two independent
 * switches. Labels stay inline on purpose - this MVP ships one language.
 */
@Composable
fun OverviewScreen(
    state: OverviewState,
    onRefresh: () -> Unit,
    onTakeover: (Boolean) -> Unit,
    onFiltering: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onRestart: () -> Unit,
    onDisablePrivateDns: () -> Unit,
) {
    Scaffold { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AdBlock Pro",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "配套 App · 本地模块控制",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onRefresh, enabled = !state.refreshing) {
                    Text(if (state.refreshing) "刷新中…" else "刷新")
                }
            }

            PullToRefresh(refreshing = state.refreshing, onRefresh = onRefresh) {
                state.error?.let { Message(it, isError = true) }
                state.message?.let { Message(it, isError = false) }
                StatusCard(state)
                HealthCard(state = state, onDisablePrivateDns = onDisablePrivateDns)
                ControlCard(
                    state = state,
                    onTakeover = onTakeover,
                    onFiltering = onFiltering,
                    onClearCache = onClearCache,
                    onRestart = onRestart,
                )
            }
        }
    }
}

/** Pull-to-refresh with the stable nested-scroll API (no experimental widget). */
@Composable
private fun PullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pull = remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val scrollState = rememberScrollState()
    val connection = remember(refreshing, threshold) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull.floatValue > 0f && available.y < 0f) {
                    val consumed = available.y.coerceAtLeast(-pull.floatValue)
                    pull.floatValue += consumed
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!refreshing && available.y > 0f) {
                    pull.floatValue = (pull.floatValue + available.y).coerceAtMost(threshold * 2f)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val shouldRefresh = !refreshing && pull.floatValue >= threshold
                pull.floatValue = 0f
                if (shouldRefresh) onRefresh()
                return Velocity.Zero
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().nestedScroll(connection)) {
        if (refreshing) {
            Hint("正在刷新…")
        } else if (pull.floatValue > 0f) {
            Hint(if (pull.floatValue >= threshold) "释放刷新" else "下拉刷新")
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
            Text(
                text = "需要 Root 授权（KernelSU / Magisk / APatch）并已安装 AdBlock Pro 模块。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

@Composable
private fun Message(text: String, isError: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun StatusCard(state: OverviewState) {
    val core = state.core
    val module = state.module
    SectionCard(title = "运行状态") {
        InfoRow("模块状态", module?.stateLabel ?: "读取失败")
        InfoRow("模块版本", module?.moduleVersion.orDash())
        InfoRow("DNS 核心", core?.displayName.orDash())
        InfoRow("核心版本", core?.version.orDash())
        InfoRow("规则数", core?.rules?.toString() ?: "—")
        InfoRow("实时查询", core?.let { "${it.queriesTotal} 次" } ?: "—")
        InfoRow("已拦截", core?.let { "${it.queriesBlocked} 次" } ?: "—")
        InfoRow("拦截率", core?.let { percent(it.blockRate) } ?: "—")
        InfoRow("平均耗时", core?.let { String.format(Locale.US, "%.1f ms", it.avgDurationMs) } ?: "—")
        InfoRow("DNS 缓存", core?.let { "${it.cacheEntries} 条" } ?: "—")
        InfoRow("常驻内存", core?.let { String.format(Locale.US, "%.1f MB", it.rssMegabytes) } ?: "—")
    }
}

@Composable
private fun HealthCard(state: OverviewState, onDisablePrivateDns: () -> Unit) {
    val module = state.module
    SectionCard(title = "系统体检") {
        if (module == null) {
            Text("无法读取模块状态，请确认已安装模块并授予 Root。")
            return@SectionCard
        }
        val busy = state.busyAction != null
        InfoRow("系统私人 DNS", module.privateDnsMode.orDash())
        if (module.privateDnsConflict) {
            Text(
                text = "系统私人 DNS（${module.privateDnsMode}）会绕过模块解析。",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onDisablePrivateDns, enabled = !busy) {
                Text("一键关闭系统私人 DNS")
            }
        }
        InfoRow("IPv4 接管", if (module.takeoverOn) "已开启" else "已关闭")
        InfoRow("IPv6 接管", module.ipv6Label)
        InfoRow("VPN 避让", module.vpnLabel)
    }
}

@Composable
private fun ControlCard(
    state: OverviewState,
    onTakeover: (Boolean) -> Unit,
    onFiltering: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onRestart: () -> Unit,
) {
    val busy = state.busyAction != null
    SectionCard(title = "核心控制") {
        SwitchRow(
            title = "DNS 接管",
            subtitle = if (state.module == null) "状态未知" else "把系统 IPv4 DNS 重定向到模块",
            checked = state.module?.takeoverOn == true,
            enabled = state.module != null && !busy,
            onCheckedChange = onTakeover,
        )
        SwitchRow(
            title = "广告过滤",
            subtitle = when (state.core?.filteringEnabled) {
                null -> "状态未知"
                true -> "过滤规则生效中"
                false -> "仅转发，不过滤"
            },
            checked = state.core?.filteringEnabled == true,
            enabled = state.core?.filteringEnabled != null && !busy,
            onCheckedChange = onFiltering,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onClearCache, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("清理 DNS 缓存")
            }
            OutlinedButton(onClick = onRestart, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("重启核心")
            }
        }
        if (state.busyAction != null) {
            Text("正在执行…", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun percent(value: Double): String = String.format(Locale.US, "%.1f%%", value * 100)

private fun String?.orDash(): String = this?.takeIf { it.isNotBlank() } ?: "—"
