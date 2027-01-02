package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ccmra.adblockpro.ui.UiPreferencesStore
import com.ccmra.adblockpro.ui.pruneDismissedStormKeys
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.BundledCompanionUpdate
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.RetryStormStat
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.data.TopDomainStat
import com.ccmra.adblockpro.data.TopUidStat
import com.ccmra.adblockpro.ui.MainTab
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.AnimatedCounterText
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualGroupedSection
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSheenCard
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.EditorialPageHeading
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.HeroCrestKind
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalFloatingBottomInset
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.ModalPresentation
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.ui.theme.SquircleShape
import com.ccmra.adblockpro.ui.theme.m3HorizontalJoinedShape
import com.ccmra.adblockpro.ui.theme.springClickable
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    snapshot: Snapshot?,
    overviewLoading: Boolean = false,
    hasIpv6Dns: Boolean = false,
    topBlocked: List<TopDomainStat> = emptyList(),
    topBlockedUids: List<TopUidStat> = emptyList(),
    retryStorms: List<RetryStormStat> = emptyList(),
    installedApps: List<InstalledAppInfo> = emptyList(),
    bundledCompanionUpdate: BundledCompanionUpdate? = null,
    busyAction: String?,
    isWide: Boolean,
    onRefresh: () -> Unit,
    onToggleFiltering: (Boolean) -> Unit,
    onDisablePrivateDns: () -> Unit,
    onEnableIpv6Smart: () -> Unit = {},
    onInstallBundledCompanion: () -> Unit = {},
    onQuickAllowDomain: (String) -> Unit = {},
    onAllowDomainForApp: ((Int, String, String) -> Unit)? = null,
    onInspectDomainInQueryLog: (String) -> Unit = {},
    onInspectUidInQueryLog: (Int) -> Unit = {},
    onEnsureInstalledApps: () -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    supportsSelfCheck: Boolean = false,
    onRunSelfCheck: () -> Unit = {},
    onRunDiagnose: () -> Unit,
    onNavigateTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val style = LocalUiStyle.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val stackMetricTiles = configuration.screenWidthDp < 340 || configuration.fontScale >= 1.25f
    val sideBySideSections = isWide && configuration.screenWidthDp >= 720
    var showTopBlockedModal by remember { mutableStateOf(false) }
    var dismissedStormKeys by remember(context) {
        mutableStateOf(UiPreferencesStore.readDismissedStormKeys(context))
    }
    LaunchedEffect(retryStorms, overviewLoading, snapshot?.core) {
        if (!overviewLoading && snapshot?.core != null) {
            val liveKeys = retryStorms.map { "${it.uid}:${it.domain}" }.toSet()
            val pruned = pruneDismissedStormKeys(dismissedStormKeys, liveKeys)
            if (pruned != dismissedStormKeys) {
                dismissedStormKeys = pruned
                UiPreferencesStore.writeDismissedStormKeys(context, pruned)
            }
        }
    }
    val visibleRetryStorms = remember(retryStorms, dismissedStormKeys) {
        retryStorms.filter { "${it.uid}:${it.domain}" !in dismissedStormKeys }
    }
    val core = snapshot?.core
    val module = snapshot?.module
    val canToggleFilter = busyAction == null && (core != null || module != null)
    val filteringOn = core?.filteringEnabled ?: module?.filteringEnabled ?: true
    val activeRules = core?.rules?.takeIf { it > 0 } ?: module?.blockedRules ?: 0
    val blockedCount = core?.queriesBlocked ?: module?.statsQueriesBlocked
    val totalQueries = core?.queriesTotal ?: module?.statsQueriesTotal
    val (memValue, memFoot) = formatMemoryView(core?.rssBytes ?: 0L, module)
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.CHINA) }

    val heroSummary = resolveHeroSummary(snapshot, filteringOn, loading = overviewLoading)
    val heroTone = when (heroSummary.tone) {
        HeroStateTone.ACTIVE -> HeroTone(
            badge = heroSummary.badge,
            bg = tokens.heroBg,
            fg = if (style == UiStyle.MIUIX) tokens.onCanvas else tokens.onAccentContainer,
            dot = tokens.green,
            watermark = tokens.accent,
            crest = HeroCrestKind.SHIELD,
            pulsing = true,
            border = tokens.heroBorder,
        )
        HeroStateTone.BYPASS -> HeroTone(
            badge = heroSummary.badge,
            bg = tokens.amberContainer,
            fg = tokens.onAmberContainer,
            dot = tokens.amber,
            watermark = tokens.amber,
            crest = HeroCrestKind.GLOBE,
            pulsing = false,
            border = if (style == UiStyle.MIUIX) tokens.amber.copy(alpha = 0.25f) else androidx.compose.ui.graphics.Color.Transparent,
        )
        HeroStateTone.OFF -> HeroTone(
            badge = heroSummary.badge,
            bg = tokens.redContainer,
            fg = tokens.onRedContainer,
            dot = tokens.red,
            watermark = tokens.red,
            crest = HeroCrestKind.POWER,
            pulsing = false,
            border = if (style == UiStyle.MIUIX) tokens.red.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent,
        )
        HeroStateTone.ERROR -> HeroTone(
            badge = heroSummary.badge,
            bg = tokens.redContainer,
            fg = tokens.onRedContainer,
            dot = tokens.red,
            watermark = tokens.red,
            crest = HeroCrestKind.ACTIVITY,
            pulsing = false,
            border = if (style == UiStyle.MIUIX) tokens.red.copy(alpha = 0.26f) else androidx.compose.ui.graphics.Color.Transparent,
        )
        HeroStateTone.PENDING -> HeroTone(
            badge = heroSummary.badge,
            bg = tokens.cardHigh,
            fg = tokens.onCanvas,
            dot = tokens.onCanvasSecondary,
            watermark = tokens.onCanvasSecondary,
            crest = HeroCrestKind.INFO,
            pulsing = false,
            border = tokens.cardBorder,
        )
    }
    val showBlockedCounter = heroSummary.tone == HeroStateTone.ACTIVE && blockedCount != null

    val bottomInset = LocalFloatingBottomInset.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "heading") {
            EditorialPageHeading("总览")
        }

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
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = tokens.onRedContainer)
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
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = tokens.onAmberContainer)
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

        val showIpv6BypassHint = hasIpv6Dns &&
            module != null &&
            heroSummary.tone == HeroStateTone.ACTIVE &&
            filteringOn &&
            module.dnsRedirect &&
            !module.privateDnsConflict &&
            module.ipv6DnsMode == "off"
        if (showIpv6BypassHint) {
            item(key = "ipv6_bypass_hint") {
                DualCard(
                    containerColor = tokens.amberContainer,
                    borderColor = tokens.amber.copy(alpha = 0.22f),
                    insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            tint = tokens.onAmberContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "当前网络检测到 IPv6 DNS",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onAmberContainer,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "IPv6 接管未开启，系统查询可能直接绕过本地过滤。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onAmberContainer.copy(alpha = 0.86f),
                            )
                        }
                        FilterPillButton(
                            label = "开启双栈",
                            selected = true,
                            enabled = busyAction == null,
                            onClick = onEnableIpv6Smart,
                        )
                    }
                }
            }
        }

        // Hero Card: Miuix keeps fused radar crest + live ripples + generous proportions; Material 3 stays clean AOSP tonal block.
        item(key = "hero") {
            val isMiuix = style == UiStyle.MIUIX
            DualSheenCard(
                containerColor = heroTone.bg,
                borderColor = heroTone.border,
                insidePadding = PaddingValues(horizontal = 20.dp, vertical = if (isMiuix) 20.dp else 18.dp),
                watermarkTint = heroTone.watermark,
                watermarkKind = heroTone.crest,
                pulsing = heroTone.pulsing,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = heroTone.badge,
                        containerColor = if (isMiuix && heroSummary.tone == HeroStateTone.ACTIVE) {
                            tokens.greenContainer
                        } else {
                            tokens.card.copy(alpha = 0.72f)
                        },
                        contentColor = if (isMiuix && heroSummary.tone == HeroStateTone.ACTIVE) {
                            tokens.onGreenContainer
                        } else {
                            heroTone.fg
                        },
                        leadingDotColor = heroTone.dot,
                        pulsing = heroTone.pulsing && isMiuix,
                    )

                    if (isMiuix) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "广告过滤",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                color = heroTone.fg.copy(alpha = 0.8f),
                            )
                            DualSwitch(
                                checked = filteringOn,
                                onCheckedChange = onToggleFiltering,
                                enabled = canToggleFilter,
                            )
                        }
                    } else {
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            DualSwitch(
                                checked = filteringOn,
                                onCheckedChange = onToggleFiltering,
                                enabled = canToggleFilter,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(if (isMiuix) 16.dp else 14.dp))

                if (showBlockedCounter) {
                    FlowRow(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .then(
                                if (topBlocked.isNotEmpty() || topBlockedUids.isNotEmpty()) Modifier.clickable { showTopBlockedModal = true }
                                else Modifier,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AnimatedCounterText(
                            targetValue = blockedCount ?: 0L,
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = if (isMiuix) 42.sp else 38.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-1.0).sp,
                                lineHeight = if (isMiuix) 44.sp else 40.sp,
                            ),
                            color = heroTone.fg,
                            modifier = Modifier.alignByBaseline(),
                        )
                        Text(
                            text = "本周已拦截广告",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = heroTone.fg.copy(alpha = 0.78f),
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                } else {
                    Text(
                        text = heroSummary.title,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                            lineHeight = 28.sp,
                        ),
                        color = heroTone.fg,
                    )
                }

                if (heroSummary.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = heroSummary.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = heroTone.fg.copy(alpha = 0.80f),
                    )
                }

                Spacer(Modifier.height(if (isMiuix) 15.dp else 13.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (activeRules > 0) {
                        HeroMetaChip("${numberFmt.format(activeRules)} 条规则", heroTone.fg, heroSummary.tone)
                    }
                    if (module != null) {
                        HeroMetaChip(
                            if (module.dnsRedirect) "DNS 已接管" else module.takeoverStatusTag,
                            heroTone.fg,
                            heroSummary.tone,
                        )
                    }
                    if (topBlocked.isNotEmpty() || topBlockedUids.isNotEmpty()) {
                        HeroActionPill(
                            text = "拦截排行 ›",
                            icon = Icons.Rounded.BarChart,
                            onClick = { showTopBlockedModal = true },
                        )
                    }
                }
            }
        }

        if (visibleRetryStorms.isNotEmpty()) {
            item(key = "retry_storm_alert") {
                val topStorm = visibleRetryStorms.first()
                val stormApp = remember(installedApps, topStorm.uid) {
                    if (topStorm.uid > 0) installedApps.firstOrNull { it.uid == topStorm.uid } else null
                }
                val stormSdkHint = remember(topStorm.domain) { AppDataParsers.matchSdkHint(topStorm.domain) }
                val stormKey = "${topStorm.uid}:${topStorm.domain}"
                val subject = stormApp?.label ?: if (topStorm.uid > 0) "UID ${topStorm.uid}" else "某应用"
                val extraCount = visibleRetryStorms.size - 1
                DualCard(
                    containerColor = tokens.amberContainer,
                    borderColor = tokens.amber.copy(alpha = 0.28f),
                    insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = tokens.onAmberContainer,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "检测到高频重试（可能增加耗电）",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.onAmberContainer,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = buildString {
                                        append(subject)
                                        append(" 近 ")
                                        append(topStorm.windowSeconds)
                                        append(" 秒重复请求被拦域名 ")
                                        append(topStorm.domain)
                                        if (!stormSdkHint.isNullOrBlank()) {
                                            append("（")
                                            append(stormSdkHint)
                                            append("）")
                                        }
                                        append(" 共 ")
                                        append(numberFmt.format(topStorm.count))
                                        append(" 次")
                                        if (extraCount > 0) {
                                            append("（另有 ")
                                            append(extraCount)
                                            append(" 项）")
                                        }
                                        append(
                                            if (!stormSdkHint.isNullOrBlank()) {
                                                "。属常见广告/统计 SDK 被拦后重试，通常无需放行；若感觉耗电可在设置切换响应模式（如 NXDOMAIN）。"
                                            } else {
                                                "。可到设置切换拦截响应模式（如 NXDOMAIN）或排查日志。"
                                            },
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onAmberContainer.copy(alpha = 0.88f),
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterPillButton(
                                label = "查日志",
                                selected = true,
                                onClick = { onInspectDomainInQueryLog(topStorm.domain) },
                            )
                            if (stormSdkHint == null && core?.hasCapability("app_rules") == true && topStorm.uid > 0 && onAllowDomainForApp != null) {
                                FilterPillButton(
                                    label = "仅此应用放行",
                                    selected = false,
                                    onClick = {
                                        if (busyAction == null) {
                                            onAllowDomainForApp(topStorm.uid, subject, topStorm.domain)
                                        }
                                    },
                                )
                            }
                            FilterPillButton(
                                label = "调响应模式",
                                selected = false,
                                onClick = { onNavigateTab(MainTab.SETTINGS) },
                            )
                            FilterPillButton(
                                label = "暂不提醒",
                                selected = false,
                                onClick = {
                                    if (stormKey !in dismissedStormKeys) {
                                        val next = dismissedStormKeys + stormKey
                                        dismissedStormKeys = next
                                        UiPreferencesStore.writeDismissedStormKeys(context, next)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (bundledCompanionUpdate?.hasUpdate == true) {
            item(key = "bundled_companion_update") {
                DualCard(
                    containerColor = tokens.accentContainer,
                    borderColor = tokens.accent.copy(alpha = 0.24f),
                    insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Update,
                            contentDescription = null,
                            tint = tokens.onAccentContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "伴侣 App 有内置新版",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onAccentContainer,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "模块内已打包新版伴侣 APK，无需代理一键覆盖升级。",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onAccentContainer.copy(alpha = 0.86f),
                            )
                        }
                        FilterPillButton(
                            label = "一键更新",
                            selected = true,
                            enabled = busyAction == null,
                            onClick = onInstallBundledCompanion,
                        )
                    }
                }
            }
        }

        // Joined 2-Column Metrics (M3 Expressive 20/5 joined corners, 2.5.dp gap)
        item(key = "metrics") {
            val gap = if (style == UiStyle.MIUIX) 10.dp else 2.5.dp
            if (stackMetricTiles) {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    MetricTile(
                        icon = Icons.Rounded.Public,
                        title = "DNS 查询统计",
                        numericTarget = totalQueries,
                        staticText = "—",
                        subtitle = if (totalQueries == null || totalQueries <= 0L) "等待查询统计" else "本周累计 DNS 解析请求",
                        isLeft = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MetricTile(
                        icon = Icons.Rounded.Memory,
                        title = "DNS 核心内存",
                        numericTarget = null,
                        staticText = memValue,
                        unitSuffix = if (memValue == "—") null else "MB",
                        subtitle = memFoot,
                        isLeft = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    MetricTile(
                        icon = Icons.Rounded.Public,
                        title = "DNS 查询统计",
                        numericTarget = totalQueries,
                        staticText = "—",
                        subtitle = if (totalQueries == null || totalQueries <= 0L) "等待查询统计" else "本周累计 DNS 解析请求",
                        isLeft = true,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        icon = Icons.Rounded.Memory,
                        title = "DNS 核心内存",
                        numericTarget = null,
                        staticText = memValue,
                        unitSuffix = if (memValue == "—") null else "MB",
                        subtitle = memFoot,
                        isLeft = false,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "shortcuts_and_status") {
            if (sideBySideSections) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        QuickActionsBlock(busyAction, supportsSelfCheck, onNavigateTab, onRunSelfCheck, onRunDiagnose)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ServiceStatusBlock(snapshot, onRefresh)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    QuickActionsBlock(busyAction, supportsSelfCheck, onNavigateTab, onRunSelfCheck, onRunDiagnose)
                    ServiceStatusBlock(snapshot, onRefresh)
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(14.dp))
        }
    }

    if (showTopBlockedModal) {
        var rankTab by remember { mutableStateOf(0) }
        val appsByUid = remember(installedApps) { installedApps.associateBy { it.uid } }
        val showAppTab = topBlockedUids.isNotEmpty()
        val effectiveTab = if (showAppTab) rankTab else 0
        if (effectiveTab == 1) {
            androidx.compose.runtime.LaunchedEffect(Unit) { onEnsureInstalledApps() }
        }
        val maxDomainCount = (topBlocked.maxOfOrNull { it.count } ?: 1L).coerceAtLeast(1L)
        val maxUidCount = (topBlockedUids.maxOfOrNull { it.count } ?: 1L).coerceAtLeast(1L)
        val modalSubtitle = when {
            effectiveTab == 1 -> "前 ${topBlockedUids.size} 个高频被拦应用 · 按本周拦截次数降序"
            topBlocked.isEmpty() -> "暂无本周拦截记录"
            else -> "前 ${topBlocked.size} 个高频拦截域名 · 按命中次数降序"
        }
        DualSheetModal(
            title = "本周拦截排行",
            subtitle = modalSubtitle,
            onDismiss = { showTopBlockedModal = false },
            presentation = ModalPresentation.CENTER,
            maxWidthFraction = 0.90f,
            maxWidth = 372.dp,
        ) {
            if (showAppTab) {
                DualSegmentedTabs(
                    tabs = listOf("按域名", "按应用"),
                    selectedIndex = effectiveTab,
                    onSelected = {
                        rankTab = it
                        if (it == 1) onEnsureInstalledApps()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }
            if (effectiveTab == 1) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            max = minOf(400.dp, (LocalConfiguration.current.screenHeightDp * 0.52f).dp)
                                .coerceAtLeast(160.dp),
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(topBlockedUids, key = { _, item -> item.uid }) { idx, item ->
                        val app = appsByUid[item.uid]
                        val label = app?.label?.ifBlank { app.packageName } ?: "UID ${item.uid}"
                        val ratio = (item.count.toFloat() / maxUidCount.toFloat()).coerceIn(0.06f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (idx < 3) tokens.accentContainer else tokens.cardHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${idx + 1}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = if (idx < 3) tokens.accent else tokens.onCanvasSecondary,
                                    )
                                }
                                if (app != null) {
                                    AppIconAvatar(
                                        packageName = app.packageName,
                                        label = label,
                                        size = 24.dp,
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = tokens.onCanvas,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (app != null) {
                                        Text(
                                            text = app.packageName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.onCanvasSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = "${numberFmt.format(item.count)} 次",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 30.dp)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(tokens.cardHigh),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(tokens.accent.copy(alpha = if (idx < 3) 0.85f else 0.50f)),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 30.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterPillButton(
                                    label = "查记录",
                                    selected = false,
                                    onClick = {
                                        showTopBlockedModal = false
                                        onInspectUidInQueryLog(item.uid)
                                    },
                                )
                            }
                        }
                        if (idx < topBlockedUids.lastIndex) DualDivider()
                    }
                }
            } else if (topBlocked.isEmpty()) {
                Text(
                    text = "本周拦截统计已清空或尚无命中记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        max = minOf(400.dp, (LocalConfiguration.current.screenHeightDp * 0.52f).dp)
                            .coerceAtLeast(160.dp),
                    ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(topBlocked, key = { _, item -> item.domain }) { idx, item ->
                    val sdkHint = AppDataParsers.matchSdkHint(item.domain)
                    val ratio = (item.count.toFloat() / maxDomainCount.toFloat()).coerceIn(0.06f, 1f)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (idx < 3) tokens.accentContainer else tokens.cardHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = if (idx < 3) tokens.accent else tokens.onCanvasSecondary,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.domain,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (sdkHint != null) {
                                    Text(
                                        text = sdkHint,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.onCanvasSecondary,
                                    )
                                }
                            }
                            Text(
                                text = "${numberFmt.format(item.count)} 次",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = tokens.onCanvasSecondary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 30.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(tokens.cardHigh),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(ratio)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(tokens.accent.copy(alpha = if (idx < 3) 0.85f else 0.50f)),
                            )
                        }
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 30.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterPillButton(
                                label = "查记录",
                                selected = false,
                                onClick = {
                                    showTopBlockedModal = false
                                    onInspectDomainInQueryLog(item.domain)
                                },
                            )
                            FilterPillButton(
                                label = "问 AI",
                                selected = false,
                                onClick = {
                                    val prompt = AppDataParsers.buildExternalAiPrompt(listOf(item.domain))
                                    if (prompt == null) {
                                        onShowMessage("该域名无法生成 AI 分析模板")
                                    } else if (!shareTextToExternalApp(context, prompt, "分享给外部 AI")) {
                                        clipboard.setText(AnnotatedString(prompt))
                                        onShowMessage("已复制 AI 分析模板")
                                    }
                                },
                            )
                            FilterPillButton(
                                label = "放行",
                                selected = false,
                                enabled = busyAction == null,
                                onClick = { onQuickAllowDomain(item.domain) },
                            )
                            FilterPillButton(
                                label = "复制",
                                selected = false,
                                onClick = {
                                    clipboard.setText(AnnotatedString(item.domain))
                                    onShowMessage("已复制 ${item.domain}")
                                },
                            )
                        }
                    }
                    if (idx < topBlocked.lastIndex) DualDivider(modifier = Modifier.padding(start = 14.dp))
                }
            }
            }
        }
    }
}

@Composable
private fun QuickActionsBlock(
    busyAction: String?,
    supportsSelfCheck: Boolean,
    onNavigateTab: (MainTab) -> Unit,
    onRunSelfCheck: () -> Unit,
    onRunDiagnose: () -> Unit,
) {
    DualSectionTitle("快捷操作")
    DualGroupedSection(
        items = buildList {
            add {
                DualArrowRow(
                    title = "规则订阅",
                    summary = "管理来源与更新",
                    icon = Icons.Rounded.Tune,
                    onClick = { onNavigateTab(MainTab.RULES) },
                )
            }
            add {
                DualArrowRow(
                    title = "域名观察",
                    summary = "选择应用并记录请求",
                    icon = Icons.Rounded.Language,
                    onClick = { onNavigateTab(MainTab.LISTS) },
                )
            }
            if (supportsSelfCheck) {
                add {
                    DualArrowRow(
                        title = "链路自检",
                        summary = "秒级实测本地与上游连通性",
                        icon = Icons.Rounded.VerifiedUser,
                        enabled = busyAction == null,
                        onClick = onRunSelfCheck,
                    )
                }
            }
            add {
                DualArrowRow(
                    title = "环境诊断",
                    summary = "检查 DNS 与接管",
                    icon = Icons.Rounded.MonitorHeart,
                    enabled = busyAction == null,
                    onClick = onRunDiagnose,
                )
            }
        },
    )
}

@Composable
private fun ServiceStatusBlock(
    snapshot: Snapshot?,
    onRefresh: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val core = snapshot?.core
    val module = snapshot?.module
    val running = module?.coreRunning ?: (core != null)

    DualSectionTitle("服务状态")
    DualGroupedSection(
        items = listOf(
            {
                DualArrowRow(
                    title = core?.displayName?.ifBlank { "AdBlockPro DNS" } ?: "AdBlockPro DNS",
                    summary = "本地 DNS 过滤核心",
                    trailingText = if (running) "运行中" else if (module != null) "已停止" else "未知",
                    trailingColor = if (running) tokens.green else tokens.amber,
                    icon = Icons.Rounded.Dns,
                    showArrow = false,
                    onClick = onRefresh,
                )
            },
            {
                DualArrowRow(
                    title = "系统 DNS 接管",
                    summary = module?.takeoverModeSubtitle ?: "读取中",
                    trailingText = module?.takeoverStatusTag ?: "读取中",
                    trailingColor = if (module?.dnsRedirect == true) tokens.green else tokens.amber,
                    icon = Icons.Rounded.Public,
                    showArrow = false,
                )
            },
            {
                DualArrowRow(
                    title = "最近规则更新",
                    trailingText = formatShortUpdateTime(module?.lastUpdateEpoch ?: 0L),
                    trailingColor = tokens.onCanvasSecondary,
                    icon = Icons.Rounded.Update,
                    showArrow = false,
                )
            },
        ),
    )
}

@Composable
private fun HeroMetaChip(
    text: String,
    contentColor: androidx.compose.ui.graphics.Color,
    tone: HeroStateTone,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val useNeutralChip = isMiuix && tone == HeroStateTone.ACTIVE
    val chipShape = if (isMiuix) SquircleShape(10.dp) else CircleShape
    Box(
        modifier = Modifier
            .clip(chipShape)
            .background(if (useNeutralChip) tokens.cardHigh else tokens.card.copy(alpha = 0.68f))
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (isMiuix) FontWeight.Medium else FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = if (useNeutralChip) tokens.onCanvasSecondary else contentColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun HeroActionPill(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val pillShape = if (LocalUiStyle.current == UiStyle.MIUIX) SquircleShape(10.dp) else CircleShape
    Surface(
        modifier = Modifier
            .clip(pillShape)
            .springClickable(pressedScale = 0.95f, onClick = onClick),
        shape = pillShape,
        color = tokens.accent,
        border = null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tokens.onAccent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.onAccent,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MetricTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    numericTarget: Long?,
    staticText: String,
    subtitle: String,
    isLeft: Boolean,
    modifier: Modifier = Modifier,
    unitSuffix: String? = null,
) {
    val tokens = LocalAppTokens.current
    val style = LocalUiStyle.current
    val isMiuix = style == UiStyle.MIUIX
    DualCard(
        modifier = modifier,
        shape = if (!isMiuix) m3HorizontalJoinedShape(isLeft = isLeft) else null,
        insidePadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (isMiuix) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(tokens.iconWell),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.onCanvasSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        if (numericTarget != null) {
            AnimatedCounterText(
                targetValue = numericTarget,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = tokens.onCanvas,
            )
        } else {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = staticText,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = tokens.onCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!unitSuffix.isNullOrBlank()) {
                    Text(
                        text = unitSuffix,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.onCanvasSecondary,
            maxLines = 2,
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
    if (!sampled) return value to "RSS 估算 · 可点检测采样"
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

private fun formatShortUpdateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "尚未更新"
    return try {
        SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(epochSec * 1000L))
    } catch (_: Exception) {
        "已更新"
    }
}

enum class HeroStateTone {
    ACTIVE,
    BYPASS,
    OFF,
    ERROR,
    PENDING,
}

data class HeroSummary(
    val title: String,
    val subtitle: String,
    val tone: HeroStateTone,
    val badge: String,
)

/**
 * 1:1 port of `webroot/app.js` `summaryText()` + `heroBadgeLabel()` covering all 16 module states
 * across the 5 Hero tones (`active`, `bypass`, `off`, `error`, `pending`).
 */
fun resolveHeroSummary(snapshot: Snapshot?, filteringOn: Boolean, loading: Boolean = false): HeroSummary {
    if (snapshot?.error != null) {
        return HeroSummary("设备状态暂不可用", "请检查 Root 授权或核心服务状态。", HeroStateTone.ERROR, "状态异常")
    }
    val s = snapshot?.module
        ?: return if (snapshot == null || loading) {
            HeroSummary("正在读取设备状态", "", HeroStateTone.PENDING, "读取状态")
        } else {
            HeroSummary("模块状态暂不可用", "无法读取 bindhosts.sh 状态，请点刷新或检查环境诊断。", HeroStateTone.ERROR, "状态异常")
        }

    fun badgeFor(tone: HeroStateTone): String {
        if (s.watchdogFuseActive) return "已熔断"
        if (s.watchdogRebootRequired) return "需重启"
        return when (tone) {
            HeroStateTone.ACTIVE -> "防护运行中"
            HeroStateTone.BYPASS -> "旁路暂停中"
            HeroStateTone.OFF -> "防护未开启"
            HeroStateTone.ERROR -> "状态异常"
            HeroStateTone.PENDING -> "读取状态"
        }
    }

    fun make(title: String, subtitle: String, tone: HeroStateTone) =
        HeroSummary(title, subtitle, tone, badgeFor(tone))

    if (s.watchdogFuseActive) {
        val reason = s.watchdogFuseReason.ifBlank { "连续异常退出" }
        return make("核心已熔断降级", "已自动恢复直连以防断网（$reason），已停止自动重试，请查看日志后手动重启核心。", HeroStateTone.ERROR)
    }
    if (s.dnsCoreRunning == "0" || s.state == "paused") {
        return make("DNS 核心已停止", "", HeroStateTone.OFF)
    }
    if (s.dnsHealth == "listener_failed" || s.dnsListener == "0") {
        return make("DNS 监听异常", "请在环境诊断中检查监听端口。", HeroStateTone.ERROR)
    }
    if (s.dnsHealth == "api_failed") {
        return make("DNS 管理接口异常", "请查看环境诊断。", HeroStateTone.ERROR)
    }
    if (s.dnsHealth == "takeover_state_unknown" || s.dnsRedirectRaw == "unknown") {
        return make("接管状态未知", "请在环境诊断中检查防火墙规则。", HeroStateTone.ERROR)
    }
    if (s.dnsHealth == "takeover_cleanup_pending") {
        return make("接管尚未清理", "重定向仍在，请检查后再停止核心。", HeroStateTone.ERROR)
    }
    if (s.dnsHealth == "vpn_paused") {
        val proxy = when (s.vpnCompatState) {
            "netproxy_tun" -> "NetProxy（TUN）"
            "netproxy_ebpf" -> "NetProxy（eBPF）"
            else -> "VPN 接口"
        }
        return make("DNS 接管已旁路", "${proxy} 已连接，停止并稳定约 15 秒后按设置恢复。", HeroStateTone.BYPASS)
    }
    if (s.dnsHealth == "vpn_state_unknown") {
        return make("代理状态未知", "已临时旁路 DNS 接管。", HeroStateTone.BYPASS)
    }
    if (s.dnsHealth == "vpn_resume_wait") {
        return if (s.watchdogRebootRequired) {
            make("需重启手机以恢复接管", "模块更新后守护进程未运行，自动恢复倒计时不会生效，请重启手机完成更新。", HeroStateTone.BYPASS)
        } else {
            make("正在等待恢复接管", "代理停止并稳定约 15 秒后恢复。", HeroStateTone.BYPASS)
        }
    }
    if (s.dnsHealth == "vpn_compat_error") {
        return make("VPN 自动兼容异常", "请查看运行日志与环境诊断。", HeroStateTone.ERROR)
    }
    if (s.dnsHealth == "wifi_paused") {
        return make("可信 Wi-Fi 已暂停", "已自动让出 DNS 接管，离开可信 Wi-Fi 后按设置恢复。", HeroStateTone.BYPASS)
    }
    if (s.dnsHealth == "wifi_resume_wait") {
        return make("正在等待恢复接管", "已离开可信 Wi-Fi，稳定后自动恢复 DNS 接管。", HeroStateTone.BYPASS)
    }
    if (s.dnsHealth == "wifi_compat_error") {
        return make("可信 Wi-Fi 兼容异常", "请查看运行日志与环境诊断。", HeroStateTone.ERROR)
    }
    if (s.takeover == "off") {
        return make("已关闭系统接管", "DNS 核心仍在运行。", HeroStateTone.OFF)
    }
    if (s.dnsHealth == "takeover_unknown") {
        return make("接管设置无法读取", "请查看环境诊断。", HeroStateTone.ERROR)
    }
    if (s.dnsRedirectRaw == "0") {
        return make("DNS 接管未成功", "请在环境诊断中检查重定向。", HeroStateTone.ERROR)
    }
    if (s.state == "degraded") {
        return make("DNS 服务未就绪", "请检查监听端口和接管状态。", HeroStateTone.ERROR)
    }
    if (!filteringOn) {
        return make("过滤已暂停", "DNS 解析仍在运行。", HeroStateTone.OFF)
    }
    val enabled = filteringOn && s.takeoverOn && s.dnsRedirect
    return make("广告防护已开启", if (enabled) "广告过滤和系统 DNS 接管均已启用。" else "", HeroStateTone.ACTIVE)
}

private data class HeroTone(
    val badge: String,
    val bg: androidx.compose.ui.graphics.Color,
    val fg: androidx.compose.ui.graphics.Color,
    val dot: androidx.compose.ui.graphics.Color,
    val watermark: androidx.compose.ui.graphics.Color,
    val crest: HeroCrestKind,
    val pulsing: Boolean,
    val border: androidx.compose.ui.graphics.Color,
)
