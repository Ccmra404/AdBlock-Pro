package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.data.BundledCompanionUpdate
import com.ccmra.adblockpro.data.DnsPolicyInfo
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.AccentPalette
import com.ccmra.adblockpro.ui.FontScaleOption
import com.ccmra.adblockpro.ui.ThemeMode
import com.ccmra.adblockpro.ui.UiPreferencesState
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.WebToolSection
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDropdownRow
import com.ccmra.adblockpro.ui.theme.DualGroupedSection
import com.ccmra.adblockpro.ui.theme.DualLoadingCard
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSwitchRow
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset

private val BLOCK_MODES = listOf("ip" to "0.0.0.0", "nxdomain" to "NXDOMAIN", "refused" to "REFUSED")
private val IPV6_MODES = listOf("off" to "关闭", "redirect" to "智能双栈", "block" to "阻断回退")
private val AAAA_POLICIES = listOf("off" to "关闭", "ipv4_preferred" to "优先 IPv4", "nodata_all" to "全部抑制")

@Composable
fun SettingsScreen(
    snapshot: Snapshot?,
    prefs: UiPreferencesState,
    statusNotificationEnabled: Boolean,
    dnsPolicy: DnsPolicyInfo?,
    dnsPolicyLoading: Boolean,
    busyAction: String?,
    availableRemoteVersion: String = "",
    bundledCompanionUpdate: BundledCompanionUpdate? = null,
    unreadFeedbackReplies: Int = 0,
    supportsSelfCheck: Boolean = false,
    isWide: Boolean = false,
    onChangeStyle: (UiStyle) -> Unit,
    onChangeThemeMode: (ThemeMode) -> Unit,
    onChangeAccent: (AccentPalette) -> Unit,
    onChangeFontScale: (FontScaleOption) -> Unit,
    onToggleTakeover: (Boolean) -> Unit,
    onToggleVpnCompat: (Boolean) -> Unit,
    onToggleAutostart: (Boolean) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onToggleStatusNotification: (Boolean) -> Unit,
    onOpenDnsPolicy: () -> Unit,
    onSaveDnsPolicy: (DnsPolicyInfo, DnsPolicyInfo) -> Unit,
    onRunSelfCheck: () -> Unit = {},
    onRunDiagnose: () -> Unit,
    onRestartCore: () -> Unit,
    onEmergencyDisableTakeover: () -> Unit,
    onCheckUpdate: () -> Unit,
    onInstallBundledCompanion: () -> Unit = {},
    onOpenExternalUrl: (String) -> Unit,
    onOpenWebTool: (WebToolSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val configuration = LocalConfiguration.current
    val stackDonateButtons = configuration.screenWidthDp < 360 || configuration.fontScale >= 1.15f
    val twoColumn = isWide && configuration.screenWidthDp >= 720
    val module = snapshot?.module
    val idle = busyAction == null
    val moduleIdle = idle && module != null

    var showPolicyDialog by remember { mutableStateOf(false) }
    var confirmEmergency by remember { mutableStateOf(false) }

    val secRuntime: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("运行与接管")
            DualGroupedSection(
                items = listOf(
                    {
                        DualSwitchRow(
                            title = "DNS 接管",
                            summary = "让模块处理系统 DNS 请求",
                            checked = module?.takeoverOn ?: false,
                            onCheckedChange = onToggleTakeover,
                            icon = Icons.Rounded.Dns,
                            enabled = moduleIdle,
                        )
                    },
                    {
                        DualSwitchRow(
                            title = "VPN/TUN 自动兼容",
                            summary = "检测到 VPN、NetProxy TUN 或非 Direct 模式时暂停接管",
                            checked = module?.vpnCompat == "on",
                            onCheckedChange = onToggleVpnCompat,
                            icon = Icons.Rounded.Shield,
                            enabled = moduleIdle,
                        )
                    },
                    {
                        DualArrowRow(
                            title = "信任 Wi-Fi",
                            summary = "连接信任的 Wi-Fi 时自动暂停接管",
                            icon = Icons.Rounded.Wifi,
                            onClick = { onOpenWebTool(WebToolSection.TRUSTED_WIFI) },
                        )
                    },
                    {
                        DualSwitchRow(
                            title = "开机启动 DNS 核心",
                            checked = module?.autostart ?: true,
                            onCheckedChange = onToggleAutostart,
                            icon = Icons.Rounded.PowerSettingsNew,
                            enabled = moduleIdle,
                        )
                    },
                    {
                        DualSwitchRow(
                            title = "每日更新规则",
                            summary = "下载已启用的规则，失败时重试",
                            checked = module?.autoUpdate ?: true,
                            onCheckedChange = onToggleAutoUpdate,
                            icon = Icons.Rounded.Refresh,
                            enabled = moduleIdle,
                        )
                    },
                    {
                        DualSwitchRow(
                            title = "通知栏状态卡片",
                            summary = "可选，事件驱动零后台耗电",
                            checked = statusNotificationEnabled,
                            onCheckedChange = onToggleStatusNotification,
                            icon = Icons.Rounded.NotificationsActive,
                        )
                    },
                ),
            )
            if (module != null && module.vpnCompat != "on") {
                Spacer(Modifier.height(8.dp))
                DualCard(
                    containerColor = tokens.amberContainer,
                    borderColor = tokens.amber.copy(alpha = 0.2f),
                    insidePadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = tokens.onAmberContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "已关闭 VPN/TUN 自动兼容，开启代理时可能影响联网。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onAmberContainer,
                        )
                    }
                }
            }
        }
    }

    val secDns: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("DNS 与分流")
            DualGroupedSection(
                items = listOf(
                    {
                        DualArrowRow(
                            title = "选择应用",
                            summary = if (module?.perAppTproxy == true) "分应用 TPROXY 接管已开启 · 管理排除列表" else "选择需要过滤或排除的应用",
                            icon = Icons.Rounded.Apps,
                            onClick = { onOpenWebTool(WebToolSection.APP_FILTER) },
                        )
                    },
                    {
                        val healthList = snapshot?.core?.upstreamHealth.orEmpty()
                        val penalizedCount = snapshot?.core?.penalizedUpstreamCount ?: 0
                        val minAvgMs = healthList.asSequence().filter { it.avgMs > 0L && !it.penalized }.minOfOrNull { it.avgMs }
                        val dnsSummary = when {
                            penalizedCount > 0 -> "$penalizedCount 个上游异常降权，点击查看或切换"
                            minAvgMs != null -> "上游健康 · 均延 ${minAvgMs}ms · 设置上游与缓存"
                            else -> "设置上游、备用、引导 DNS 与清理缓存"
                        }
                        DualArrowRow(
                            title = "DNS 上游设置",
                            summary = dnsSummary,
                            icon = Icons.Rounded.Dns,
                            onClick = { onOpenWebTool(WebToolSection.DNS_UPSTREAM) },
                        )
                    },
                    {
                        DualArrowRow(
                            title = "拦截与缓存策略",
                            summary = buildString {
                                append("响应模式 · 乐观缓存 · DoH/DoT 853")
                                if (module?.httpdnsBlocked == true) append(" · HTTPDNS 降级")
                                when (module?.ipv6DnsMode) {
                                    "redirect" -> append(" · IPv6 智能双栈")
                                    "block" -> append(" · IPv6 阻断回退")
                                }
                            },
                            icon = Icons.Rounded.Security,
                            onClick = {
                                onOpenDnsPolicy()
                                showPolicyDialog = true
                            },
                        )
                    },
                ),
            )
        }
    }

    val secAppearance: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("外观与个性化")
            DualGroupedSection(
                items = listOf(
                    {
                        DualDropdownRow(
                            title = "界面风格",
                            summary = prefs.style.subtitle,
                            items = UiStyle.entries.map { it.label },
                            selectedIndex = UiStyle.entries.indexOf(prefs.style),
                            icon = Icons.Rounded.Style,
                            onSelected = { idx -> UiStyle.entries.getOrNull(idx)?.let(onChangeStyle) },
                        )
                    },
                    {
                        DualDropdownRow(
                            title = "外观模式",
                            summary = "浅色、深色或跟随系统",
                            items = ThemeMode.entries.map { it.label },
                            selectedIndex = ThemeMode.entries.indexOf(prefs.themeMode),
                            icon = Icons.Rounded.DarkMode,
                            onSelected = { idx -> ThemeMode.entries.getOrNull(idx)?.let(onChangeThemeMode) },
                        )
                    },
                    {
                        val availableAccents = AccentPalette.availableFor(prefs.style)
                        val activeAccent = prefs.accent.coerceFor(prefs.style)
                        DualDropdownRow(
                            title = "主题色",
                            summary = if (prefs.style == UiStyle.MATERIAL) "纯正 Material 莫奈色盘" else "自定义界面强调色",
                            items = availableAccents.map { it.label },
                            selectedIndex = availableAccents.indexOf(activeAccent).coerceAtLeast(0),
                            icon = Icons.Rounded.Palette,
                            onSelected = { idx -> availableAccents.getOrNull(idx)?.let(onChangeAccent) },
                        )
                    },
                    {
                        DualDropdownRow(
                            title = "字号大小",
                            summary = "调整界面文字显示尺寸",
                            items = FontScaleOption.entries.map { it.label },
                            selectedIndex = FontScaleOption.entries.indexOf(prefs.fontScale),
                            icon = Icons.Rounded.FormatSize,
                            onSelected = { idx -> FontScaleOption.entries.getOrNull(idx)?.let(onChangeFontScale) },
                        )
                    },
                ),
            )
        }
    }

    val secDiag: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("诊断与反馈")
            DualGroupedSection(
                items = buildList {
                    if (supportsSelfCheck) {
                        add {
                            DualArrowRow(
                                title = "链路自检",
                                summary = "秒级实测本地监听、引导与上游连通性",
                                icon = Icons.Rounded.VerifiedUser,
                                enabled = idle,
                                onClick = onRunSelfCheck,
                            )
                        }
                    }
                    add {
                        DualArrowRow(
                            title = "运行诊断",
                            summary = "检查 DNS 服务和当前接管",
                            icon = Icons.Rounded.HealthAndSafety,
                            enabled = idle,
                            onClick = onRunDiagnose,
                        )
                    }
                    add {
                        DualArrowRow(
                            title = "问题反馈",
                            summary = if (unreadFeedbackReplies > 0) {
                                "收到 $unreadFeedbackReplies 条开发者新回复，点击查看"
                            } else {
                                "反馈漏拦、误杀或断网问题，自动附带脱敏日志"
                            },
                            trailingBadge = if (unreadFeedbackReplies > 0) "$unreadFeedbackReplies 未读" else null,
                            icon = Icons.Rounded.Feedback,
                            onClick = { onOpenWebTool(WebToolSection.FEEDBACK) },
                        )
                    }
                },
            )
        }
    }

    val secMaintenance: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("维护与工具")
            DualGroupedSection(
                items = listOf(
                    {
                        DualArrowRow(
                            title = "备份与恢复",
                            summary = "导出、恢复与恢复默认设置",
                            icon = Icons.Rounded.Backup,
                            onClick = { onOpenWebTool(WebToolSection.BACKUP) },
                        )
                    },
                    {
                        DualArrowRow(
                            title = "AI 域名分析",
                            summary = "DeepSeek 或自定义兼容接口",
                            icon = Icons.Rounded.AutoAwesome,
                            onClick = { onOpenWebTool(WebToolSection.AI_SETTINGS) },
                        )
                    },
                    {
                        DualArrowRow(
                            title = "重启 DNS 核心",
                            summary = "重新启动本机过滤服务",
                            icon = Icons.Rounded.RestartAlt,
                            enabled = idle,
                            onClick = onRestartCore,
                        )
                    },
                    {
                        DualArrowRow(
                            title = "紧急解除接管",
                            summary = "让系统 DNS 恢复原有路径",
                            icon = Icons.Rounded.PowerSettingsNew,
                            danger = true,
                            enabled = idle,
                            onClick = { confirmEmergency = true },
                        )
                    },
                ),
            )
        }
    }

    val secAbout: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            DualSectionTitle("关于")
            DualGroupedSection(
                items = buildList {
                    add {
                        DualArrowRow(
                            title = "AdBlock Pro 项目",
                            summary = "作者 Ccmra404 · ${module?.moduleVersion?.ifBlank { "GitHub 仓库" } ?: "GitHub 仓库"}",
                            icon = Icons.Rounded.Info,
                            onClick = { onOpenExternalUrl("https://github.com/Ccmra404/AdBlock-Pro") },
                        )
                    }
                    if (bundledCompanionUpdate?.hasUpdate == true) {
                        add {
                            DualArrowRow(
                                title = "更新伴侣 App",
                                summary = "检测到模块内置新版 APK，无需代理一键覆盖升级",
                                trailingText = "一键更新",
                                trailingColor = tokens.accent,
                                icon = Icons.Rounded.SystemUpdate,
                                enabled = idle,
                                onClick = onInstallBundledCompanion,
                            )
                        }
                    }
                    add {
                        val hasNew = availableRemoteVersion.isNotBlank() &&
                            availableRemoteVersion != module?.moduleVersion
                        DualArrowRow(
                            title = "检查模块更新",
                            summary = if (hasNew) {
                                "发现新版本 $availableRemoteVersion · 当前 ${module?.moduleVersion?.ifBlank { "已安装" } ?: "已安装"}"
                            } else {
                                "当前版本 ${module?.moduleVersion?.ifBlank { "已安装" } ?: "读取中"}"
                            },
                            trailingText = if (hasNew) "有新版 ●" else "检查",
                            trailingColor = if (hasNew) tokens.red else tokens.accent,
                            icon = Icons.Rounded.SystemUpdate,
                            enabled = idle,
                            onClick = onCheckUpdate,
                        )
                    }
                },
            )
            Spacer(Modifier.height(10.dp))
            DualCard(insidePadding = PaddingValues(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(tokens.amberContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = tokens.amber,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "喜欢这个项目？",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "开源免费、持续维护，欢迎点亮 Star 或支持项目。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (stackDonateButtons) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DualPrimaryButton(
                            text = "GitHub Star",
                            leadingIcon = Icons.Rounded.Star,
                            onClick = { onOpenExternalUrl("https://github.com/Ccmra404/AdBlock-Pro") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DualTonalButton(
                            text = "支持维护",
                            leadingIcon = Icons.Rounded.Favorite,
                            onClick = { onOpenExternalUrl("https://github.com/Ccmra404/AdBlock-Pro#%E6%94%AF%E6%8C%81%E9%A1%B9%E7%9B%AE") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DualPrimaryButton(
                            text = "GitHub Star",
                            leadingIcon = Icons.Rounded.Star,
                            onClick = { onOpenExternalUrl("https://github.com/Ccmra404/AdBlock-Pro") },
                            modifier = Modifier.weight(1f),
                        )
                        DualTonalButton(
                            text = "支持维护",
                            leadingIcon = Icons.Rounded.Favorite,
                            onClick = { onOpenExternalUrl("https://github.com/Ccmra404/AdBlock-Pro#%E6%94%AF%E6%8C%81%E9%A1%B9%E7%9B%AE") },
                        )
                    }
                }
            }
        }
    }

    val bottomInset = LocalFloatingBottomInset.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "settings_heading") {
            EditorialPageHeading("设置")
        }

        if (twoColumn) {
            item(key = "settings_two_column") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        secRuntime()
                        secDns()
                        secMaintenance()
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        secAppearance()
                        secDiag()
                        secAbout()
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        } else {
            item(key = "sec_runtime") { secRuntime() }
            item(key = "sec_dns") { secDns() }
            item(key = "sec_appearance") { secAppearance() }
            item(key = "sec_diag") { secDiag() }
            item(key = "sec_maintenance") { secMaintenance() }
            item(key = "sec_about") {
                secAbout()
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    if (showPolicyDialog) {
        val policyInitial = dnsPolicy ?: DnsPolicyInfo(
            available = false,
            blockHttpDns = module?.httpdnsBlocked ?: false,
            ipv6DnsMode = module?.ipv6DnsMode ?: "off",
            sniBlock = module?.sniBlockEnabled ?: false,
            supportsSniBlock = module?.sniBlockSupported == true,
        )
        DnsPolicyDialog(
            initial = policyInitial,
            loading = dnsPolicyLoading,
            saving = !idle,
            onRetry = onOpenDnsPolicy,
            onSave = { updated ->
                showPolicyDialog = false
                onSaveDnsPolicy(updated, policyInitial)
            },
            onDismiss = { showPolicyDialog = false },
        )
    }

    if (confirmEmergency) {
        DualConfirmDialog(
            title = "紧急解除 DNS 接管",
            onDismiss = { confirmEmergency = false },
            confirmText = "立即解除",
            onConfirm = {
                confirmEmergency = false
                onEmergencyDisableTakeover()
            },
        ) {
            Text("将立即撤销系统 DNS 重定向规则，让系统恢复原有解析路径。需要时可在设置中重新开启。")
        }
    }
}

@Composable
private fun DnsPolicyDialog(
    initial: DnsPolicyInfo,
    loading: Boolean,
    saving: Boolean,
    onRetry: () -> Unit,
    onSave: (DnsPolicyInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    var draft by remember(initial) { mutableStateOf(initial) }
    val modeIdx = BLOCK_MODES.indexOfFirst { it.first == draft.blockMode }.coerceAtLeast(0)
    val ipv6Idx = IPV6_MODES.indexOfFirst { it.first == draft.ipv6DnsMode }.coerceAtLeast(0)
    val aaaaIdx = AAAA_POLICIES.indexOfFirst { it.first == draft.aaaaPolicy }.coerceAtLeast(0)
    val canSave = !loading && !saving && initial.available

    DualSheetModal(
        title = "拦截与缓存策略",
        subtitle = "调整响应模式、乐观缓存与加密 DNS 拦截策略",
        onDismiss = onDismiss,
        dismissable = !saving,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DualTonalButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
                DualPrimaryButton(
                    text = if (saving) "保存中…" else "保存并生效",
                    onClick = { onSave(draft) },
                    enabled = canSave,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        if (loading) {
            DualLoadingCard(
                message = "正在读取当前 DNS 引擎策略…",
                subtitle = "加载完成后可调整响应模式、缓存与防绕过设置",
                skeletonLines = 3,
            )
        } else if (!initial.available) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DualCard(
                    containerColor = tokens.redContainer,
                    insidePadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = "当前无法读取 DNS 引擎策略，请确认模块与 DNS 核心运行正常后重试，避免误覆盖现有配置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onRedContainer,
                    )
                }
                DualTonalButton(
                    text = "重新读取",
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 420.dp))
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DualGroupedSection(
                    dividerStartInset = 18.dp,
                    items = buildList {
                        add {
                            DualDropdownRow(
                                title = "拦截返回模式",
                                summary = "命中拦截规则时返回的 DNS 响应类型",
                                items = BLOCK_MODES.map { it.second },
                                selectedIndex = modeIdx,
                                onSelected = { idx ->
                                    if (!saving) {
                                        BLOCK_MODES.getOrNull(idx)?.let { (key, _) ->
                                            draft = draft.copy(blockMode = key)
                                        }
                                    }
                                },
                            )
                        }
                        add {
                            DualDropdownRow(
                                title = "IPv6 DNS 双栈接管",
                                summary = when (draft.ipv6DnsMode) {
                                    "redirect" -> "支持 IPv6 NAT 时重定向，纯 IPv6 自动放行不断网"
                                    "block" -> "拒绝 IPv6 53 端口强制回退 IPv4，纯 IPv6 勿用"
                                    else -> "保持系统 IPv6 原样；双栈漏拦时建议选智能双栈"
                                },
                                items = IPV6_MODES.map { it.second },
                                selectedIndex = ipv6Idx,
                                onSelected = { idx ->
                                    if (!saving) {
                                        IPV6_MODES.getOrNull(idx)?.let { (key, _) ->
                                            draft = draft.copy(ipv6DnsMode = key)
                                        }
                                    }
                                },
                            )
                        }
                        add {
                            DualSwitchRow(
                                title = "乐观缓存",
                                summary = "命中过期缓存时先返回再异步刷新，降低解析延迟",
                                checked = draft.optimisticCache,
                                onCheckedChange = { draft = draft.copy(optimisticCache = it) },
                            )
                        }
                        add {
                            DualSwitchRow(
                                title = "拦截 DoH Canary / DDR",
                                summary = "阻止浏览器与应用探测并自动升级到内置 DoH",
                                checked = draft.blockDohCanary,
                                onCheckedChange = { draft = draft.copy(blockDohCanary = it) },
                            )
                        }
                        add {
                            DualSwitchRow(
                                title = "阻断 DoT 853 端口",
                                summary = "防止应用绕过本地 DNS 直连外部 853 端口",
                                checked = draft.blockDot853,
                                onCheckedChange = { draft = draft.copy(blockDot853 = it) },
                            )
                        }
                        add {
                            DualSwitchRow(
                                title = "HTTPDNS 快速降级",
                                summary = "阻断阿里/腾讯/百度/火山 IPv4 & IPv6 HTTPDNS，回退标准 DNS",
                                checked = draft.blockHttpDns,
                                onCheckedChange = { draft = draft.copy(blockHttpDns = it) },
                            )
                        }
                        if (draft.aaaaPolicySupported) {
                            add {
                                DualDropdownRow(
                                    title = "纯 DNS 抑制 AAAA",
                                    summary = when (draft.aaaaPolicy) {
                                        "ipv4_preferred" -> "仅在域名有 A 记录时抑制 AAAA，兼顾第三方代理共存与纯 IPv6 站点"
                                        "nodata_all" -> "无条件返回空 AAAA（零 ip6tables 干扰），可能影响纯 IPv6 站点"
                                        else -> "关闭；与第三方代理共存且遇 IPv6 漏拦时建议选「优先 IPv4」"
                                    },
                                    items = AAAA_POLICIES.map { it.second },
                                    selectedIndex = aaaaIdx,
                                    onSelected = { idx ->
                                        if (!saving) {
                                            AAAA_POLICIES.getOrNull(idx)?.let { (key, _) ->
                                                draft = draft.copy(aaaaPolicy = key)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                        if (draft.supportsBlockDoh) {
                            add {
                                DualSwitchRow(
                                    title = "阻断公共 DoH（443）",
                                    summary = "默认关闭；开启后快速拒绝主流公共 DoH 节点 443 端口（豁免本模块自身上游），促使应用回退到本地 DNS。",
                                    checked = draft.blockDoh,
                                    enabled = !saving,
                                    onCheckedChange = { draft = draft.copy(blockDoh = it) },
                                )
                            }
                        }
                        if (draft.supportsSniBlock) {
                            add {
                                DualSwitchRow(
                                    title = "零 MitM SNI/QUIC 防绕过（实验）",
                                    summary = "默认关闭；仅检查 443 首包 TLS/QUIC SNI 并瞬断命中广告规则的直连，无需证书、不解密流量、VPN 自动避让。",
                                    checked = draft.sniBlock,
                                    enabled = !saving,
                                    onCheckedChange = { draft = draft.copy(sniBlock = it) },
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}
