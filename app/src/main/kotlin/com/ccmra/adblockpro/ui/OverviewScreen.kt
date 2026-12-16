package com.ccmra.adblockpro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.data.CoreStatus
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.Snapshot
import java.util.Locale

data class PrivateDnsState(
    val active: Boolean = false,
    val mode: String = "off",
    val server: String = "",
)

@Composable
fun OverviewScreen(
    snapshot: Snapshot?,
    isLoading: Boolean,
    busyAction: String?,
    privateDnsState: PrivateDnsState,
    onRefresh: () -> Unit,
    onToggleTakeover: (Boolean) -> Unit,
    onToggleFiltering: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onRestartCore: () -> Unit,
    onDisablePrivateDns: () -> Unit,
    onOpenWebUi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val horizontalPadding = if (maxWidth >= 600.dp) 24.dp else 16.dp
        val isWide = maxWidth >= 840.dp
        val contentWidth = (maxWidth - horizontalPadding * 2).coerceAtMost(1040.dp)
        val metricColumns = when {
            contentWidth < 340.dp -> 1
            contentWidth < 680.dp -> 2
            else -> 3
        }

        val module = snapshot?.module
        val core = snapshot?.core
        val showPrivateDnsWarning = privateDnsState.active || module?.privateDnsConflict == true

        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 1040.dp)
                    .padding(horizontal = horizontalPadding, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (showPrivateDnsWarning) {
                    PrivateDnsWarningCard(
                        privateDnsState = privateDnsState,
                        moduleMode = module?.privateDnsMode.orEmpty(),
                        busy = busyAction != null,
                        onDisablePrivateDns = onDisablePrivateDns,
                    )
                }

                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        StatusHeroCard(
                            snapshot = snapshot,
                            isLoading = isLoading,
                            busyAction = busyAction,
                            onRefresh = onRefresh,
                            onToggleTakeover = onToggleTakeover,
                            onToggleFiltering = onToggleFiltering,
                            modifier = Modifier.weight(1.35f),
                        )
                        QuickActionsCard(
                            busyAction = busyAction,
                            onClearCache = onClearCache,
                            onRestartCore = onRestartCore,
                            onOpenWebUi = onOpenWebUi,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    StatusHeroCard(
                        snapshot = snapshot,
                        isLoading = isLoading,
                        busyAction = busyAction,
                        onRefresh = onRefresh,
                        onToggleTakeover = onToggleTakeover,
                        onToggleFiltering = onToggleFiltering,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                MetricsGrid(
                    core = core,
                    columns = metricColumns,
                )

                if (!isWide) {
                    QuickActionsCard(
                        busyAction = busyAction,
                        onClearCache = onClearCache,
                        onRestartCore = onRestartCore,
                        onOpenWebUi = onOpenWebUi,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (module != null) {
                    EnvironmentInfoCard(module = module)
                }
            }
        }
    }
}

private enum class OverviewStatusKind {
    Running,
    Paused,
    Unknown,
}

private fun resolveStatus(module: ModuleStatus?, core: CoreStatus?): Pair<OverviewStatusKind, String> = when {
    module?.state == "active" -> OverviewStatusKind.Running to "运行中"
    module?.state == "paused" -> OverviewStatusKind.Paused to "已暂停"
    module?.state == "bypassed" -> OverviewStatusKind.Paused to "已暂停（未接管）"
    module?.state == "degraded" -> OverviewStatusKind.Unknown to "状态异常"
    module == null && core != null -> OverviewStatusKind.Running to "运行中"
    else -> OverviewStatusKind.Unknown to "状态未知"
}

@Composable
private fun StatusHeroCard(
    snapshot: Snapshot?,
    isLoading: Boolean,
    busyAction: String?,
    onRefresh: () -> Unit,
    onToggleTakeover: (Boolean) -> Unit,
    onToggleFiltering: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val module = snapshot?.module
    val core = snapshot?.core
    val (kind, statusText) = resolveStatus(module, core)

    val badgeBg: Color
    val badgeFg: Color
    when (kind) {
        OverviewStatusKind.Running -> {
            badgeBg = MaterialTheme.colorScheme.primaryContainer
            badgeFg = MaterialTheme.colorScheme.onPrimaryContainer
        }
        OverviewStatusKind.Paused -> {
            badgeBg = MaterialTheme.colorScheme.secondaryContainer
            badgeFg = MaterialTheme.colorScheme.onSecondaryContainer
        }
        OverviewStatusKind.Unknown -> {
            badgeBg = MaterialTheme.colorScheme.errorContainer
            badgeFg = MaterialTheme.colorScheme.onErrorContainer
        }
    }

    val versionSubtitle = buildList {
        module?.moduleVersion?.takeIf { it.isNotBlank() }?.let { add("模块 $it") }
        val coreLabel = core?.let {
            if (it.version.isNotBlank()) "${it.displayName} ${it.version}" else it.displayName
        } ?: module?.coreVersion?.takeIf { it.isNotBlank() }
        if (!coreLabel.isNullOrBlank()) add(coreLabel)
    }.joinToString(" · ")

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "AdBlock Pro",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            color = badgeBg,
                            contentColor = badgeFg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Text(
                        text = versionSubtitle.ifBlank {
                            if (isLoading) "正在读取模块与 DNS 核心状态…" else "点击刷新获取模块状态"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = onRefresh,
                    enabled = !isLoading && busyAction == null,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新状态",
                        )
                    }
                }
            }

            if (!snapshot?.error.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = snapshot?.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SwitchControlRow(
                title = "DNS 接管",
                subtitle = when {
                    module == null -> "未读取到模块接管状态"
                    module.takeoverOn -> "已接管系统 DNS 流量"
                    else -> "接管已关闭，查询直连系统默认 DNS"
                },
                checked = module?.takeoverOn == true,
                enabled = module != null && busyAction == null,
                onCheckedChange = onToggleTakeover,
            )

            SwitchControlRow(
                title = "广告过滤",
                subtitle = when (core?.filteringEnabled) {
                    true -> "规则拦截生效中（Loopback 直连）"
                    false -> "规则拦截已暂停，仅保留 DNS 转发"
                    null -> "DNS 核心状态暂不可用"
                },
                checked = core?.filteringEnabled == true,
                enabled = core?.filteringEnabled != null && busyAction == null,
                onCheckedChange = onToggleFiltering,
            )
        }
    }
}

@Composable
private fun SwitchControlRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun PrivateDnsWarningCard(
    privateDnsState: PrivateDnsState,
    moduleMode: String,
    busy: Boolean,
    onDisablePrivateDns: () -> Unit,
) {
    val detail = buildString {
        val mode = if (privateDnsState.active) privateDnsState.mode else moduleMode
        append("系统私人 DNS 会绕过本机 DNS 拦截")
        if (privateDnsState.server.isNotBlank()) {
            append("（当前：").append(privateDnsState.server).append('）')
        } else if (mode.isNotBlank() && mode != "off") {
            append("（模式：").append(mode).append('）')
        }
        append("。")
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "检测到系统私人 DNS 已开启",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = onDisablePrivateDns,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(text = "一键关闭私人 DNS")
            }
        }
    }
}

private data class MetricItem(
    val label: String,
    val value: String,
    val caption: String,
)

@Composable
private fun MetricsGrid(
    core: CoreStatus?,
    columns: Int,
) {
    val metrics = listOf(
        MetricItem(
            label = "本周拦截",
            value = formatCount(core?.queriesBlocked),
            caption = core?.let { String.format(Locale.US, "拦截率 %.1f%%", it.blockRate * 100.0) }
                ?: "暂无统计",
        ),
        MetricItem(
            label = "总查询",
            value = formatCount(core?.queriesTotal),
            caption = core?.let { String.format(Locale.US, "平均 %.1f ms", it.avgDurationMs) }
                ?: "暂无统计",
        ),
        MetricItem(
            label = "规则数",
            value = formatCount(core?.rules?.toLong()),
            caption = "已加载拦截规则",
        ),
        MetricItem(
            label = "核心内存",
            value = core?.let { String.format(Locale.US, "%.1f MB", it.rssMegabytes) } ?: "--",
            caption = "abp-dns RSS",
        ),
        MetricItem(
            label = "缓存条数",
            value = formatCount(core?.cacheEntries?.toLong()),
            caption = "DNS 内存缓存",
        ),
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (rowItems in metrics.chunked(columns)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (item in rowItems) {
                    MetricCard(
                        item = item,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MetricCard(
    item: MetricItem,
    modifier: Modifier = Modifier,
) {
    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QuickActionsCard(
    busyAction: String?,
    onClearCache: () -> Unit,
    onRestartCore: () -> Unit,
    onOpenWebUi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "快捷操作",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (busyAction != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = busyAction,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            FilledTonalButton(
                onClick = onClearCache,
                enabled = busyAction == null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "清理 DNS 缓存")
            }

            OutlinedButton(
                onClick = onRestartCore,
                enabled = busyAction == null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "重启 DNS 核心")
            }

            OutlinedButton(
                onClick = onOpenWebUi,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "前往完整面板")
            }
        }
    }
}

@Composable
private fun EnvironmentInfoCard(
    module: ModuleStatus,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "网络与兼容状态",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "${module.vpnLabel} · ${module.ipv6Label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatCount(value: Long?): String =
    value?.let { String.format(Locale.US, "%,d", it) } ?: "--"
