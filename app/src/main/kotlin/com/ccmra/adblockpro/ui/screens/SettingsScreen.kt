package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.AccentPalette
import com.ccmra.adblockpro.ui.ThemeMode
import com.ccmra.adblockpro.ui.UiPreferencesState
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualDropdownRow
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSwitchRow
import com.ccmra.adblockpro.ui.theme.LocalAppTokens

@Composable
fun SettingsScreen(
    snapshot: Snapshot?,
    prefs: UiPreferencesState,
    statusNotificationEnabled: Boolean,
    busyAction: String?,
    onChangeStyle: (UiStyle) -> Unit,
    onChangeThemeMode: (ThemeMode) -> Unit,
    onChangeAccent: (AccentPalette) -> Unit,
    onToggleTakeover: (Boolean) -> Unit,
    onTogglePerAppTproxy: (Boolean) -> Unit,
    onToggleHttpDns: (Boolean) -> Unit,
    onToggleVpnCompat: (Boolean) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onToggleAutostart: (Boolean) -> Unit,
    onToggleNoticeChannel: (Boolean) -> Unit,
    onToggleStatusNotification: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onClearCache: () -> Unit,
    onRestartCore: () -> Unit,
    onRunDiagnose: () -> Unit,
    onOpenAdvancedToolbox: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val module = snapshot?.module
    val idle = busyAction == null

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(key = "sec_appearance") {
            DualSectionTitle("外观与界面")
            DualCard {
                DualDropdownRow(
                    title = "界面风格",
                    summary = prefs.style.subtitle,
                    items = UiStyle.entries.map { it.label },
                    selectedIndex = UiStyle.entries.indexOf(prefs.style),
                    icon = Icons.Rounded.Style,
                    onSelected = { idx -> UiStyle.entries.getOrNull(idx)?.let(onChangeStyle) },
                )
                DualDivider()
                DualDropdownRow(
                    title = "深浅模式",
                    items = ThemeMode.entries.map { it.label },
                    selectedIndex = ThemeMode.entries.indexOf(prefs.themeMode),
                    icon = Icons.Rounded.DarkMode,
                    onSelected = { idx -> ThemeMode.entries.getOrNull(idx)?.let(onChangeThemeMode) },
                )
                DualDivider()
                DualDropdownRow(
                    title = "主题强调色",
                    summary = "默认极简黑白高对比，支持自选或系统动态取色",
                    items = AccentPalette.entries.map { it.label },
                    selectedIndex = AccentPalette.entries.indexOf(prefs.accent),
                    icon = Icons.Rounded.Palette,
                    onSelected = { idx -> AccentPalette.entries.getOrNull(idx)?.let(onChangeAccent) },
                )
            }
        }

        item(key = "sec_network") {
            DualSectionTitle("接管与过滤策略")
            DualCard {
                DualSwitchRow(
                    title = "系统 DNS 接管",
                    summary = "将设备 DNS 流量透明重定向到本地 AdBlockPro DNS",
                    checked = module?.takeoverOn ?: false,
                    onCheckedChange = onToggleTakeover,
                    icon = Icons.Rounded.Dns,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "分应用 TPROXY 接管",
                    summary = if (module?.tproxySupported == true) {
                        "启用后支持按应用归因实时查询与分应用排除"
                    } else {
                        "当前内核或接管方式会自动回退全局重定向"
                    },
                    checked = module?.perAppTproxy ?: false,
                    onCheckedChange = onTogglePerAppTproxy,
                    icon = Icons.Rounded.Apps,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "HTTPDNS 快速降级",
                    summary = "阻断主流阿里/腾讯/百度 HTTPDNS 通道，促使其回退至标准 DNS",
                    checked = module?.httpdnsBlocked ?: false,
                    onCheckedChange = onToggleHttpDns,
                    icon = Icons.Rounded.Security,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "VPN 代理自动避让",
                    summary = "检测到代理/VPN 连接时自动避让，断开后自动恢复",
                    checked = module?.vpnCompat == "on",
                    onCheckedChange = onToggleVpnCompat,
                    icon = Icons.Rounded.VpnKey,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "规则自动更新",
                    summary = "后台定期检查并同步已启用的广告拦截规则源",
                    checked = module?.autoUpdate ?: false,
                    onCheckedChange = onToggleAutoUpdate,
                    icon = Icons.Rounded.AutoMode,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "开机自启防护",
                    summary = "系统启动后自动拉起本地 DNS 核心与接管规则",
                    checked = module?.autostart ?: true,
                    onCheckedChange = onToggleAutostart,
                    icon = Icons.Rounded.PowerSettingsNew,
                    enabled = idle,
                )
            }
        }

        item(key = "sec_notifications") {
            DualSectionTitle("通知与更新")
            DualCard {
                DualSwitchRow(
                    title = "维护公告频道",
                    summary = "接收规则源维护与重要兼容公告（显示在总览右上角铃铛）",
                    checked = module?.noticeEnabled ?: true,
                    onCheckedChange = onToggleNoticeChannel,
                    icon = Icons.Rounded.Campaign,
                    enabled = idle,
                )
                DualDivider()
                DualSwitchRow(
                    title = "通知栏状态卡片",
                    summary = "可选的本地静默状态通知，默认关闭，不含广告与后台轮询",
                    checked = statusNotificationEnabled,
                    onCheckedChange = onToggleStatusNotification,
                    icon = Icons.Rounded.NotificationsActive,
                )
                DualDivider()
                DualArrowRow(
                    title = "检查模块与规则更新",
                    summary = "当前模块：${module?.moduleVersion?.ifBlank { "已安装" } ?: "读取中"}",
                    trailingText = "检查",
                    trailingColor = tokens.accent,
                    icon = Icons.Rounded.SystemUpdate,
                    enabled = idle,
                    onClick = onCheckUpdate,
                )
            }
        }

        item(key = "sec_maintenance") {
            DualSectionTitle("高级工具与维护")
            DualCard {
                DualArrowRow(
                    title = "完整高级工具箱",
                    summary = "上游 DNS 配置 · AI 域名分析 · 分应用排除 · 配置备份 · 问题反馈",
                    icon = Icons.Rounded.Build,
                    onClick = onOpenAdvancedToolbox,
                )
                DualDivider()
                DualArrowRow(
                    title = "运行环境诊断",
                    summary = "检查监听端口、TPROXY 规则、内存与私人 DNS 状态",
                    icon = Icons.Rounded.HealthAndSafety,
                    enabled = idle,
                    onClick = onRunDiagnose,
                )
                DualDivider()
                DualArrowRow(
                    title = "清理 DNS 缓存",
                    summary = "立即清空内存解析缓存",
                    icon = Icons.Rounded.CleaningServices,
                    enabled = idle,
                    onClick = onClearCache,
                )
                DualDivider()
                DualArrowRow(
                    title = "重启 DNS 核心",
                    summary = "重新加载 abp-dns 与接管规则",
                    icon = Icons.Rounded.RestartAlt,
                    enabled = idle,
                    onClick = onRestartCore,
                )
            }
        }

        item(key = "settings_spacer") {
            Spacer(Modifier.height(14.dp))
        }
    }
}
