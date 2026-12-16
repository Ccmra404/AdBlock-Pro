package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.MainTab
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.StatusPill
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    snapshot: Snapshot?,
    isLoading: Boolean,
    busyAction: String?,
    isWide: Boolean,
    onRefresh: () -> Unit,
    onToggleFiltering: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onDisablePrivateDns: () -> Unit,
    onRunDiagnose: () -> Unit,
    onNavigateTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val core = snapshot?.core
    val module = snapshot?.module
    val filteringOn = core?.filteringEnabled ?: module?.filteringEnabled ?: true
    val takeoverOn = module?.takeoverOn ?: false
    val running = module?.state == "active" || core != null
    val activeRules = core?.rules?.takeIf { it > 0 } ?: module?.blockedRules ?: 0
    val blockedCount = core?.queriesBlocked ?: 0L
    val totalQueries = core?.queriesTotal ?: 0L
    val blockRate = if (totalQueries > 0L) (blockedCount * 100.0 / totalQueries) else 0.0
    val rssMb = when {
        core != null && core.rssBytes > 0L -> core.rssMegabytes
        module != null && module.dnsRssKb > 0L -> module.dnsRssKb / 1024.0
        else -> 0.0
    }
    val cacheEntries = core?.cacheEntries?.takeIf { it >= 0 } ?: module?.dnsCacheEntries ?: 0
    val numberFmt = NumberFormat.getIntegerInstance(Locale.CHINA)

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (snapshot?.error != null) {
            item(key = "error") {
                DualCard(
                    containerColor = tokens.redContainer,
                    borderColor = tokens.red.copy(alpha = 0.25f),
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = tokens.onRedContainer,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = snapshot.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.onRedContainer,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        DualTonalButton(text = "重试", onClick = onRefresh)
                    }
                }
            }
        }

        // Private DNS conflict banner (shown only when actually conflicting)
        if (module?.privateDnsConflict == true) {
            item(key = "private_dns") {
                DualCard(
                    containerColor = tokens.amberContainer,
                    borderColor = tokens.amber.copy(alpha = 0.25f),
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = tokens.onAmberContainer,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "检测到系统私人 DNS（${module.privateDnsMode}）",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onAmberContainer,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "私人 DNS 会绕过本地规则过滤，建议关闭以恢复广告拦截。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onAmberContainer.copy(alpha = 0.88f),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    DualPrimaryButton(
                        text = "一键关闭系统私人 DNS",
                        onClick = onDisablePrivateDns,
                        enabled = busyAction == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Hero Protection Card
        item(key = "hero") {
            DualCard(
                containerColor = tokens.heroBg,
                borderColor = tokens.heroBorder,
                insidePadding = PaddingValues(20.dp),
                cornerRadius = if (LocalUiStyle.current == UiStyle.MIUIX) 22.dp else 28.dp,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (statusText, pillBg, pillFg, dotColor) = when {
                        !running -> Quadruple("核心未运行", tokens.redContainer, tokens.onRedContainer, tokens.red)
                        !takeoverOn -> Quadruple("DNS 未接管", tokens.amberContainer, tokens.onAmberContainer, tokens.amber)
                        !filteringOn -> Quadruple("过滤已暂停", tokens.amberContainer, tokens.onAmberContainer, tokens.amber)
                        else -> Quadruple("防护运行中", tokens.greenContainer, tokens.onGreenContainer, tokens.green)
                    }
                    StatusPill(
                        text = statusText,
                        containerColor = pillBg,
                        contentColor = pillFg,
                        leadingDotColor = dotColor,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "广告过滤",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = tokens.onCanvasSecondary,
                        )
                        DualSwitch(
                            checked = filteringOn,
                            onCheckedChange = onToggleFiltering,
                            enabled = busyAction == null,
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = numberFmt.format(blockedCount),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.8).sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = tokens.onCanvas,
                    )
                    Text(
                        text = "本周已拦截广告",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        !running -> "本地 DNS 核心暂未运行，请前往设置重启核心或执行环境诊断。"
                        takeoverOn && filteringOn -> "广告过滤与系统 DNS 接管均已生效。"
                        takeoverOn -> "DNS 接管已开启，当前仅解析不拦截广告。"
                        else -> "规则核心已就绪，开启 DNS 接管后即可全机生效。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )

                Spacer(Modifier.height(14.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HeroMetaChip("${numberFmt.format(activeRules)} 条规则")
                    HeroMetaChip(module?.takeoverDetailLabel ?: if (takeoverOn) "DNS 已接管" else "未接管")
                    val latency = core?.avgDurationMs ?: 0.0
                    HeroMetaChip(
                        if (latency > 0.0 && latency < 1.0) "响应 < 1 ms"
                        else if (latency >= 1.0) String.format(Locale.US, "响应 %.1f ms", latency)
                        else "本地解析",
                    )
                    if (snapshot?.loopbackConnected == true) {
                        HeroMetaChip("Loopback 直连")
                    }
                }
            }
        }

        // Balanced 2-Column Metric Grid (zero orphan cards!)
        item(key = "metrics") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricTile(
                    icon = Icons.Rounded.Public,
                    title = "DNS 查询统计",
                    value = numberFmt.format(totalQueries),
                    subtitle = String.format(Locale.US, "拦截率 %.1f%% · 本周累计", blockRate),
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    icon = Icons.Rounded.Memory,
                    title = "DNS 核心内存",
                    value = if (rssMb > 0.0) String.format(Locale.US, "%.1f MB", rssMb) else "--",
                    subtitle = "缓存 $cacheEntries 条 · ${if (core != null) "实时采样" else "估算"}",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Quick Actions + Service Status (side-by-side on wide screens / tablets!)
        item(key = "actions_and_status") {
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        QuickActionsBlock(busyAction, onNavigateTab, onClearCache, onRunDiagnose)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ServiceStatusBlock(snapshot, onRefresh, isLoading)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    QuickActionsBlock(busyAction, onNavigateTab, onClearCache, onRunDiagnose)
                    ServiceStatusBlock(snapshot, onRefresh, isLoading)
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun QuickActionsBlock(
    busyAction: String?,
    onNavigateTab: (MainTab) -> Unit,
    onClearCache: () -> Unit,
    onRunDiagnose: () -> Unit,
) {
    DualSectionTitle("快捷操作")
    DualCard {
        DualArrowRow(
            title = "规则订阅与更新",
            summary = "管理规则源、切换拦截强度并更新",
            icon = Icons.Rounded.FilterList,
            onClick = { onNavigateTab(MainTab.RULES) },
        )
        DualDivider()
        DualArrowRow(
            title = "实时查询与域名观察",
            summary = "按应用查看实时 DNS 解析并一键拦截/放行",
            icon = Icons.Rounded.Radar,
            onClick = { onNavigateTab(MainTab.OBSERVE) },
        )
        DualDivider()
        DualArrowRow(
            title = "清理 DNS 缓存",
            summary = "立即刷新本地解析缓存（零 Root 开销）",
            icon = Icons.Rounded.CleaningServices,
            enabled = busyAction == null,
            onClick = onClearCache,
        )
        DualDivider()
        DualArrowRow(
            title = "环境诊断",
            summary = "检查 DNS 监听、接管链路、内存与网络状态",
            icon = Icons.Rounded.HealthAndSafety,
            enabled = busyAction == null,
            onClick = onRunDiagnose,
        )
    }
}

@Composable
private fun ServiceStatusBlock(
    snapshot: Snapshot?,
    onRefresh: () -> Unit,
    isLoading: Boolean,
) {
    val tokens = LocalAppTokens.current
    val core = snapshot?.core
    val module = snapshot?.module

    DualSectionTitle("服务状态")
    DualCard {
        DualArrowRow(
            title = core?.displayName?.ifBlank { "AdBlockPro DNS" } ?: "AdBlockPro DNS",
            summary = module?.moduleVersion?.ifBlank { "本地 DNS 过滤核心" } ?: "本地 DNS 过滤核心",
            trailingText = module?.stateLabel ?: if (core != null) "运行中" else "检查中",
            trailingColor = if (module?.state == "active" || core != null) tokens.green else tokens.amber,
            icon = Icons.Rounded.Shield,
            showArrow = false,
            onClick = onRefresh,
        )
        DualDivider()
        DualArrowRow(
            title = "系统 DNS 接管",
            summary = module?.ipv6Label ?: "IPv4 DNS 流量接管",
            trailingText = module?.takeoverDetailLabel ?: "--",
            trailingColor = if (module?.takeoverOn == true) tokens.accent else tokens.amber,
            icon = Icons.Rounded.Dns,
            showArrow = false,
        )
        DualDivider()
        DualArrowRow(
            title = "VPN 代理避让",
            summary = module?.vpnLabel ?: "自动检测代理状态",
            trailingText = if (module?.vpnCompat == "on") "已启用" else "未启用",
            trailingColor = tokens.onCanvasSecondary,
            icon = Icons.Rounded.VpnKey,
            showArrow = false,
        )
        DualDivider()
        val lastUpdateText = formatEpoch(module?.lastUpdateEpoch ?: 0L)
        DualArrowRow(
            title = "最近规则更新",
            summary = if (module?.autoUpdate == true) "自动更新已开启" else "手动更新模式",
            trailingText = lastUpdateText,
            trailingColor = tokens.onCanvasSecondary,
            icon = if (isLoading) Icons.Rounded.Refresh else Icons.Rounded.Update,
            showArrow = false,
        )
    }
}

@Composable
private fun HeroMetaChip(text: String) {
    val tokens = LocalAppTokens.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tokens.cardHigh)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = tokens.onCanvasSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun MetricTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    DualCard(
        modifier = modifier,
        insidePadding = PaddingValues(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tokens.onCanvasSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.onCanvasSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            color = tokens.onCanvas,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.onCanvasSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatEpoch(epochSec: Long): String {
    if (epochSec <= 0L) return "尚未记录"
    return try {
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA)
        fmt.format(Date(epochSec * 1000L))
    } catch (_: Exception) {
        "已更新"
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
