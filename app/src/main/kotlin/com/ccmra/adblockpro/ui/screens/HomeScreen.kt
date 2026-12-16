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
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Update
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
import com.ccmra.adblockpro.data.ModuleStatus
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

/**
 * 1:1 feature-aligned Overview page matching `webroot/app.js` `homePage()`:
 * - Hero card (status badge, filtering switch, weekly blocked count, 3 chips)
 * - Private DNS warning banner (only when active)
 * - 2-column metrics (DNS 查询统计 / 本周累计 DNS 解析请求; DNS 核心内存 / 采样说明)
 * - 快捷操作 (3 items: 规则订阅 / 域名观察 / 环境诊断)
 * - 服务状态 (3 rows: AdBlockPro DNS / 系统 DNS 接管 / 最近规则更新)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    snapshot: Snapshot?,
    busyAction: String?,
    isWide: Boolean,
    onRefresh: () -> Unit,
    onToggleFiltering: (Boolean) -> Unit,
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
    val blockedCount = core?.queriesBlocked ?: module?.statsQueriesBlocked ?: 0L
    val totalQueries = core?.queriesTotal ?: module?.statsQueriesTotal
    val avgMs = core?.avgDurationMs?.takeIf { it > 0.0 } ?: module?.statsAvgMs ?: 0.0
    val (memValue, memFoot) = formatMemoryView(core?.rssBytes ?: 0L, module)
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

        // Hero Protection Card (1:1 with WebUI homePage)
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
                        !running -> "本地 DNS 核心暂未运行，请运行环境诊断或在设置中重启核心。"
                        takeoverOn && filteringOn -> "广告过滤和系统 DNS 接管均已启用。"
                        takeoverOn -> "系统 DNS 接管已开启，广告过滤已暂停。"
                        else -> "DNS 核心已就绪，尚未接管系统 DNS。"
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
                    HeroMetaChip(if (module?.dnsRedirect == true || takeoverOn) "DNS 已接管" else "未接管")
                    HeroMetaChip(
                        when {
                            avgMs > 0.0 && avgMs < 1.0 -> "响应 < 1 ms"
                            avgMs >= 1.0 -> String.format(Locale.US, "响应 %.1f ms", avgMs)
                            else -> "响应 < 1 ms"
                        },
                    )
                }
            }
        }

        // 2-Column Metrics (1:1 copy with WebUI: no invented 拦截率 / cache count)
        item(key = "metrics") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricTile(
                    icon = Icons.Rounded.Public,
                    title = "DNS 查询统计",
                    value = if (totalQueries == null) "—" else numberFmt.format(totalQueries),
                    subtitle = if (totalQueries == null || totalQueries <= 0L) "等待查询统计" else "本周累计 DNS 解析请求",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    icon = Icons.Rounded.Memory,
                    title = "DNS 核心内存",
                    value = if (memValue == "—") "—" else "$memValue MB",
                    subtitle = memFoot,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item(key = "shortcuts_and_status") {
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        QuickActionsBlock(busyAction, onNavigateTab, onRunDiagnose)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ServiceStatusBlock(snapshot, onRefresh)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    QuickActionsBlock(busyAction, onNavigateTab, onRunDiagnose)
                    ServiceStatusBlock(snapshot, onRefresh)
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
    onRunDiagnose: () -> Unit,
) {
    DualSectionTitle("快捷操作")
    DualCard {
        DualArrowRow(
            title = "规则订阅",
            summary = "管理来源与更新",
            icon = Icons.Rounded.FilterList,
            onClick = { onNavigateTab(MainTab.RULES) },
        )
        DualDivider()
        DualArrowRow(
            title = "域名观察",
            summary = "选择应用并记录请求",
            icon = Icons.Rounded.Language,
            onClick = { onNavigateTab(MainTab.LISTS) },
        )
        DualDivider()
        DualArrowRow(
            title = "环境诊断",
            summary = "检查 DNS 与接管",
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
) {
    val tokens = LocalAppTokens.current
    val core = snapshot?.core
    val module = snapshot?.module
    val running = module?.state == "active" || core != null

    DualSectionTitle("服务状态")
    DualCard {
        DualArrowRow(
            title = core?.displayName?.ifBlank { "AdBlockPro DNS" } ?: "AdBlockPro DNS",
            summary = "本地 DNS 过滤核心",
            trailingText = if (running) "运行中" else if (module != null) "已停止" else "未知",
            trailingColor = if (running) tokens.accent else tokens.amber,
            icon = Icons.Rounded.Shield,
            showArrow = false,
            onClick = onRefresh,
        )
        DualDivider()
        DualArrowRow(
            title = "系统 DNS 接管",
            summary = module?.takeoverModeSubtitle ?: "读取中",
            trailingText = module?.takeoverStatusTag ?: "读取中",
            trailingColor = if (module?.dnsRedirect == true) tokens.accent else tokens.amber,
            icon = Icons.Rounded.Dns,
            showArrow = false,
        )
        DualDivider()
        DualArrowRow(
            title = "最近规则更新",
            trailingText = formatFullUpdateTime(module?.lastUpdateEpoch ?: 0L),
            trailingColor = tokens.onCanvasSecondary,
            icon = Icons.Rounded.Update,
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

private fun formatMemoryView(coreRssBytes: Long, module: ModuleStatus?): Pair<String, String> {
    val rssKb = when {
        module != null && module.dnsRssKb > 0L -> module.dnsRssKb
        coreRssBytes > 0L -> coreRssBytes / 1024L
        else -> 0L
    }
    if (rssKb <= 0L) return "—" to "RSS 无法读取 · 可尝试环境检测"
    val value = String.format(Locale.US, "%.1f", rssKb / 1024.0)
    val sampled = module?.dnsMemSource in setOf("rollup_sample", "smaps_rollup")
    if (!sampled) return value to "RSS 估计 · 环境检测可精确采样"
    val clock = if ((module?.dnsMemSampledAt ?: 0L) > 0L) {
        try {
            " · " + SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(module!!.dnsMemSampledAt * 1000L)) + " 采样"
        } catch (_: Exception) {
            ""
        }
    } else {
        ""
    }
    val pssKb = module?.dnsPssKb ?: 0L
    val label = if (pssKb > 0L) {
        String.format(Locale.US, "PSS %.1f MB%s", pssKb / 1024.0, clock)
    } else {
        "RSS 采样$clock"
    }
    return value to label
}

private fun formatFullUpdateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "尚未更新"
    return try {
        SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.CHINA).format(Date(epochSec * 1000L))
    } catch (_: Exception) {
        "已更新"
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
