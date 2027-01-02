package com.ccmra.adblockpro.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.core.content.FileProvider
import com.ccmra.adblockpro.web.DiagnosticShare
import com.ccmra.adblockpro.web.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.data.AiConfigState
import com.ccmra.adblockpro.data.AppDataParsers
import com.ccmra.adblockpro.data.AppRepository
import com.ccmra.adblockpro.data.DnsTestRow
import com.ccmra.adblockpro.data.DnsUpstreamConfig
import com.ccmra.adblockpro.data.DnsUpstreamInfo
import com.ccmra.adblockpro.data.FeedbackThreadStatus
import com.ccmra.adblockpro.data.FeedbackTicketRecord
import com.ccmra.adblockpro.data.UpstreamEndpointHealth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.ccmra.adblockpro.data.InstalledAppInfo
import com.ccmra.adblockpro.data.ModuleStatus
import com.ccmra.adblockpro.data.TrustedWifiState
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualCheckbox
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualGroupedSection
import com.ccmra.adblockpro.ui.theme.DualIconWell
import com.ccmra.adblockpro.ui.theme.DualLinearProgress
import com.ccmra.adblockpro.ui.theme.DualLoadingCard
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualSwitchRow
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.FilterPillButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.StatusPill
import kotlinx.coroutines.launch

private val UPSTREAM_MODES = listOf(
    "load_balance" to "负载均衡",
    "parallel" to "并行查询",
    "fastest_addr" to "最快地址",
)

private data class AiProviderPreset(val label: String, val endpoint: String, val model: String)

private val AI_PRESETS = listOf(
    AiProviderPreset("DeepSeek", "https://api.deepseek.com/chat/completions", "deepseek-flash"),
    AiProviderPreset("硅基流动", "https://api.siliconflow.cn/v1/chat/completions", "deepseek-ai/DeepSeek-V3"),
    AiProviderPreset("OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "deepseek/deepseek-chat"),
    AiProviderPreset("OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
    AiProviderPreset("Ollama", "http://127.0.0.1:11434/v1/chat/completions", "qwen2.5:7b"),
)

private val FEEDBACK_KINDS = listOf(
    "ad_leak" to "广告漏拦",
    "false_positive" to "页面误杀",
    "network_conflict" to "断网 / 代理冲突",
    "other" to "其他建议",
)

// =========================================================================
// 1. 信任 Wi-Fi (TrustedWifiModal)
// =========================================================================

@Composable
fun TrustedWifiModal(
    repository: AppRepository,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(TrustedWifiState()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            loading = true
            try {
                state = repository.loadTrustedWifi(withCurrent = true)
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    fun saveList(next: List<String>, okMsg: String) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val res = repository.saveTrustedWifi(next, okMsg)
                onShowMessage(res.message)
                if (res.ok) {
                    state = state.copy(ssids = AppDataParsers.parseTrustedWifiList(next.joinToString(",")), error = "")
                    input = ""
                } else {
                    state = state.copy(error = res.message)
                }
            } finally {
                busy = false
            }
        }
    }

    fun tryAdd(raw: String) {
        val name = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        when {
            !state.loaded -> onShowMessage("正在读取信任 Wi-Fi，请稍候")
            name.isEmpty() -> onShowMessage("请输入 Wi-Fi 名称")
            name.length > 64 || ',' in name || name.any { it.code < 32 } ->
                onShowMessage("Wi-Fi 名称需为 1–64 个字符，且不能包含逗号")
            name in state.ssids -> onShowMessage("该 Wi-Fi 已在信任列表中")
            state.ssids.size >= 32 -> onShowMessage("最多只能添加 32 个信任 Wi-Fi")
            else -> saveList(state.ssids + name, "已添加「$name」，连接时自动暂停接管")
        }
    }

    DualSheetModal(
        title = "信任 Wi-Fi",
        subtitle = "连接信任的 Wi-Fi 时自动暂停 DNS 接管，断开后恢复",
        onDismiss = onDismiss,
        dismissable = !busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 460.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (loading || busy) DualLinearProgress()

            DualCard(insidePadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DualIconWell(icon = Icons.Rounded.Wifi)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "当前 Wi-Fi",
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.onCanvasSecondary,
                        )
                        Text(
                            text = when {
                                loading -> "正在读取…"
                                state.currentSsid.isNotBlank() -> state.currentSsid
                                else -> "未连接 Wi-Fi"
                            },
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val alreadyAdded = state.currentSsid.isNotBlank() && state.currentSsid in state.ssids
                    DualTonalButton(
                        text = if (alreadyAdded) "已添加" else "添加当前",
                        enabled = !loading && !busy && state.loaded && state.currentSsid.isNotBlank() && !alreadyAdded,
                        onClick = { tryAdd(state.currentSsid) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DualTextField(
                    value = input,
                    onValueChange = { if (it.length <= 64) input = it },
                    placeholder = "手动输入 Wi-Fi 名称（SSID）",
                    readOnly = busy || !state.loaded,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { tryAdd(input) }),
                    modifier = Modifier.weight(1f),
                )
                DualPrimaryButton(
                    text = "添加",
                    enabled = !busy && state.loaded && input.isNotBlank(),
                    onClick = { tryAdd(input) },
                )
            }

            if (state.error.isNotBlank()) {
                NoticeBanner(text = state.error, isError = true)
            }

            if (state.ssids.isEmpty()) {
                if (loading) {
                    DualLoadingCard(message = "正在读取信任 Wi-Fi…", skeletonLines = 2)
                } else {
                    DualCard(insidePadding = PaddingValues(16.dp)) {
                        Text(
                            text = "尚未添加信任 Wi-Fi。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
            } else {
                DualGroupedSection(
                    dividerStartInset = 18.dp,
                    items = state.ssids.map { ssid ->
                        {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = ssid,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (ssid == state.currentSsid) {
                                    StatusPill(
                                        text = "当前",
                                        containerColor = tokens.greenContainer,
                                        contentColor = tokens.onGreenContainer,
                                    )
                                }
                                IconButton(
                                    onClick = { saveList(state.ssids.filterNot { it == ssid }, "已移除「$ssid」") },
                                    enabled = !busy,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "移除",
                                        tint = tokens.red,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                        }
                    },
                )
            }

            Text(
                text = "仅保存 Wi-Fi 名称，不申请定位权限；SSID 由 Root 只读查询，配置写入本机 settings.conf。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
        }
    }
}

// =========================================================================
// 2. 选择应用 (AppFilterModal)
// =========================================================================

@Composable
fun AppFilterModal(
    repository: AppRepository,
    module: ModuleStatus?,
    installedApps: List<InstalledAppInfo>,
    onRefreshApps: () -> Unit,
    onModuleChanged: () -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scope = rememberCoroutineScope()

    var excluded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var busyPkg by remember { mutableStateOf<String?>(null) }
    var tproxyOn by remember(module?.perAppTproxy) { mutableStateOf(module?.perAppTproxy ?: false) }
    var tproxyBusy by remember { mutableStateOf(false) }

    var search by remember { mutableStateOf("") }
    var filterTab by remember { mutableIntStateOf(0) } // 0 = 用户应用, 1 = 系统应用, 2 = 已排除

    fun reload() {
        scope.launch {
            loading = true
            error = null
            try {
                val (set, err) = repository.loadAppFilterExcluded()
                excluded = set
                error = err
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    data class FilterRow(
        val key: String,
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val userId: Int,
        val unlisted: Boolean = false,
    )

    val allRows = remember(installedApps, excluded) {
        val byKey = LinkedHashMap<String, FilterRow>()
        for (app in installedApps) {
            val userId = (app.uid / 100000).coerceAtLeast(0)
            val key = AppDataParsers.appFilterKey(app.uid, app.packageName)
            byKey[key] = FilterRow(
                key = key,
                packageName = app.packageName,
                label = app.label,
                isSystem = app.isSystem,
                userId = userId,
            )
        }
        for (key in excluded) {
            if (key !in byKey) {
                val userId = key.substringBefore(':').toIntOrNull() ?: 0
                val pkg = key.substringAfter(':', key)
                byKey[key] = FilterRow(
                    key = key,
                    packageName = pkg,
                    label = if (userId > 0) "$pkg（用户 $userId）" else pkg,
                    isSystem = false,
                    userId = userId,
                    unlisted = true,
                )
            }
        }
        byKey.values.toList()
    }

    val filteredApps = remember(allRows, excluded, search, filterTab) {
        val q = search.trim().lowercase()
        allRows.filter { row ->
            val tabOk = when (filterTab) {
                1 -> row.isSystem
                2 -> row.key in excluded
                else -> !row.isSystem && !row.unlisted
            }
            tabOk && (q.isEmpty() || row.label.lowercase().contains(q) || row.packageName.lowercase().contains(q) || row.key.lowercase().contains(q))
        }.sortedWith(
            compareByDescending<FilterRow> { it.key in excluded }
                .thenBy { it.label.lowercase() },
        )
    }

    DualSheetModal(
        title = "选择应用",
        subtitle = if (excluded.isEmpty()) "默认接管全部应用 · 开关控制是否过滤" else "已排除 ${excluded.size} 个应用 · 修改立即生效",
        onDismiss = onDismiss,
        dismissable = !tproxyBusy && busyPkg == null,
    ) {
        if (loading || tproxyBusy) DualLinearProgress()

        if (module?.tproxySupported == true) {
            DualCard(insidePadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "分应用 TPROXY 接管",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        Text(
                            text = "全局接管模式 · 开启后排除单应用时更精准隔离 DNS",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    DualSwitch(
                        checked = tproxyOn,
                        enabled = !tproxyBusy && busyPkg == null,
                        onCheckedChange = { checked ->
                            if (tproxyBusy) return@DualSwitch
                            scope.launch {
                                tproxyBusy = true
                                try {
                                    val res = repository.setPerAppTproxy(checked)
                                    if (res.ok) {
                                        tproxyOn = checked
                                        onModuleChanged()
                                    }
                                    onShowMessage(res.message)
                                } finally {
                                    tproxyBusy = false
                                }
                            }
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DualTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "搜索应用名称或包名",
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = tokens.onCanvasSecondary, modifier = Modifier.size(18.dp))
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
                modifier = Modifier.weight(1f),
            )
            DualTonalButton(
                text = "刷新",
                enabled = !loading && busyPkg == null,
                onClick = {
                    onRefreshApps()
                    reload()
                },
            )
        }

        DualSegmentedTabs(
            tabs = listOf("用户应用", "系统应用", "已排除 (${excluded.size})"),
            selectedIndex = filterTab,
            onSelected = { filterTab = it },
        )

        if (!error.isNullOrBlank()) {
            NoticeBanner(text = error!!, isError = true)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(140.dp, 340.dp)),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (filteredApps.isEmpty()) {
                item(key = "empty") {
                    if (loading) {
                        DualLoadingCard(
                            message = "正在扫描本机应用与排除名单…",
                            subtitle = "加载完成后可按用户应用 / 系统应用筛选",
                            skeletonLines = 3,
                        )
                    } else {
                        DualCard(insidePadding = PaddingValues(16.dp)) {
                            Text(
                                text = "暂无匹配应用",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }
                }
            } else {
                items(filteredApps, key = { it.key }) { row ->
                    val isFiltered = row.key !in excluded
                    val rowBusy = busyPkg == row.key
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = tokens.card,
                        border = if (tokens.cardBorder == androidx.compose.ui.graphics.Color.Transparent) null else BorderStroke(0.75.dp, tokens.cardBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AppIconAvatar(packageName = row.packageName, label = row.label, size = 36.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        if (!isFiltered) append("已排除 · ")
                                        if (row.userId > 0) append("用户 ${row.userId} · ")
                                        append(row.packageName)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isFiltered) tokens.onCanvasSecondary else tokens.amber,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            DualSwitch(
                                checked = isFiltered,
                                enabled = !loading && !rowBusy && busyPkg == null && !tproxyBusy,
                                onCheckedChange = { nextFiltered ->
                                    if (busyPkg != null) return@DualSwitch
                                    scope.launch {
                                        busyPkg = row.key
                                        try {
                                            val res = repository.setAppFilter(row.key, nextFiltered)
                                            if (res.ok) {
                                                excluded = if (nextFiltered) excluded - row.key else excluded + row.key
                                                onModuleChanged()
                                            }
                                            onShowMessage(res.message)
                                        } finally {
                                            busyPkg = null
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 3. DNS 上游设置 (DnsUpstreamModal)
// =========================================================================

@Composable
fun DnsUpstreamModal(
    repository: AppRepository,
    cacheEntries: Int,
    upstreamHealth: List<UpstreamEndpointHealth> = emptyList(),
    supportsSplitDns: Boolean = true,
    onModuleChanged: () -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scope = rememberCoroutineScope()

    var info by remember { mutableStateOf<DnsUpstreamInfo?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var testResults by remember { mutableStateOf<List<DnsTestRow>>(emptyList()) }

    var upstreamText by remember { mutableStateOf("") }
    var bootstrapText by remember { mutableStateOf("") }
    var fallbackText by remember { mutableStateOf("") }
    var modeIdx by remember { mutableIntStateOf(0) }

    var confirmSave by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var showSplitBuilder by remember { mutableStateOf(false) }
    var splitUnqualified by remember { mutableStateOf(false) }
    var splitDomains by remember { mutableStateOf("") }
    var splitTarget by remember { mutableStateOf("") }

    fun applyConfig(cfg: DnsUpstreamConfig) {
        upstreamText = cfg.upstreamDns.joinToString("\n")
        bootstrapText = cfg.bootstrapDns.joinToString("\n")
        fallbackText = cfg.fallbackDns.joinToString("\n")
        modeIdx = UPSTREAM_MODES.indexOfFirst { it.first == cfg.upstreamMode }.coerceAtLeast(0)
    }

    fun buildDraft(): DnsUpstreamConfig = DnsUpstreamConfig(
        upstreamDns = upstreamText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(),
        bootstrapDns = bootstrapText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(),
        fallbackDns = fallbackText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(),
        upstreamMode = UPSTREAM_MODES.getOrElse(modeIdx) { UPSTREAM_MODES.first() }.first,
    )

    fun reload() {
        scope.launch {
            loading = true
            error = null
            message = null
            testResults = emptyList()
            try {
                val (loaded, err) = repository.loadDnsUpstreamInfo()
                info = loaded
                error = err
                if (loaded != null) applyConfig(loaded.config)
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    val editable = info?.editable == true && !loading && !busy

    DualSheetModal(
        title = "DNS 上游设置",
        subtitle = "修改本地核心上游解析 · 不影响系统私人 DNS 或 VPN",
        onDismiss = onDismiss,
        dismissable = !busy,
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirmSave) {
                    InlineConfirmCard(
                        title = "测试并保存 DNS 设置？",
                        body = "会在设备当前网络测试所填地址，通过后保存并保留上次配置的私有恢复点。",
                        confirmText = "确认测试并保存",
                        busy = busy,
                        onCancel = { confirmSave = false },
                        onConfirm = {
                            confirmSave = false
                            val rev = info?.revision ?: return@InlineConfirmCard
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    val res = repository.saveDnsUpstream(buildDraft(), rev)
                                    onShowMessage(res.message)
                                    if (res.ok) {
                                        onModuleChanged()
                                        reload()
                                    } else {
                                        error = res.message
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                } else if (confirmRestore) {
                    InlineConfirmCard(
                        title = "恢复上次 DNS 配置？",
                        body = "只恢复 DNS 上游字段，不影响个人名单和订阅。",
                        confirmText = "确认恢复",
                        busy = busy,
                        onCancel = { confirmRestore = false },
                        onConfirm = {
                            confirmRestore = false
                            val rev = info?.revision ?: return@InlineConfirmCard
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    val res = repository.restoreDnsUpstream(rev)
                                    onShowMessage(res.message)
                                    if (res.ok) {
                                        onModuleChanged()
                                        reload()
                                    } else {
                                        error = res.message
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DualTonalButton(
                            text = "测试草稿",
                            enabled = editable,
                            onClick = {
                                val rev = info?.revision ?: return@DualTonalButton
                                scope.launch {
                                    busy = true
                                    error = null
                                    message = null
                                    testResults = emptyList()
                                    try {
                                        val (rows, err) = repository.testDnsUpstream(buildDraft(), rev)
                                        testResults = rows
                                        error = err
                                        if (err == null && rows.isNotEmpty()) {
                                            message = if (rows.all { it.ok }) "测试查询全部通过；尚未写入配置。" else "存在测试失败的地址，请调整后重试。"
                                        }
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        DualPrimaryButton(
                            text = if (busy) "处理中…" else "测试并保存",
                            enabled = editable,
                            onClick = {
                                confirmRestore = false
                                confirmSave = true
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 440.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loading || busy) DualLinearProgress()

            if (info != null && !info!!.editable) {
                NoticeBanner(text = "当前使用高级 DNS 配置，此处只读；请在 abp-dns.json 中管理。", isError = false)
            }
            if (!error.isNullOrBlank()) {
                NoticeBanner(text = error!!, isError = true)
            }
            if (!message.isNullOrBlank()) {
                Text(text = message!!, style = MaterialTheme.typography.bodySmall, color = tokens.accent)
            }

            if (upstreamHealth.isNotEmpty()) {
                DualCard(insidePadding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "当前上游实时健康",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        upstreamHealth.forEach { ep ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ep.server,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = tokens.onCanvas,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val statsText = buildString {
                                        if (ep.avgMs > 0L) append("均延 ${ep.avgMs}ms") else append("待采样")
                                        if (ep.successes > 0L || ep.failures > 0L) {
                                            append(" · 成功 ${ep.successes}")
                                            if (ep.failures > 0L) append(" / 失败 ${ep.failures}")
                                        }
                                    }
                                    Text(
                                        text = statsText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.onCanvasSecondary,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                StatusPill(
                                    text = when {
                                        ep.penalized -> "冷却降权"
                                        ep.successes > 0L -> "健康"
                                        else -> "待机"
                                    },
                                    containerColor = when {
                                        ep.penalized -> tokens.redContainer
                                        ep.successes > 0L -> tokens.greenContainer
                                        else -> tokens.cardHigh
                                    },
                                    contentColor = when {
                                        ep.penalized -> tokens.onRedContainer
                                        ep.successes > 0L -> tokens.onGreenContainer
                                        else -> tokens.onCanvasSecondary
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (loading && info == null) {
                DualLoadingCard(
                    message = "正在读取当前 DNS 上游配置…",
                    subtitle = "加载完成后自动填充上游与引导节点",
                    skeletonLines = 3,
                )
            } else {
                // Quick presets separated from rollback action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("快速预设", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                    if (info?.backupAvailable == true) {
                        FilterPillButton(
                            label = "恢复上次配置",
                            selected = false,
                            enabled = editable,
                            onClick = {
                                if (editable) {
                                    confirmSave = false
                                    confirmRestore = true
                                }
                            },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterPillButton(
                        label = "填入国内普通 DNS",
                        selected = false,
                        enabled = editable,
                        onClick = {
                            if (!editable) return@FilterPillButton
                            upstreamText = "223.5.5.5\n119.29.29.29"
                            bootstrapText = "223.5.5.5\n119.29.29.29"
                            testResults = emptyList()
                            message = "已填入草稿，测试并保存后生效。"
                        },
                    )
                    FilterPillButton(
                        label = "填入阿里 + 腾讯 DoH",
                        selected = false,
                        enabled = editable,
                        onClick = {
                            if (!editable) return@FilterPillButton
                            upstreamText = "https://dns.alidns.com/dns-query\nhttps://doh.pub/dns-query"
                            bootstrapText = "223.5.5.5\n119.29.29.29"
                            testResults = emptyList()
                            message = "已填入草稿，测试并保存后生效。"
                        },
                    )
                    if (supportsSplitDns) {
                        FilterPillButton(
                            label = if (showSplitBuilder) "收起分流向导" else "+ 添加域名分流",
                            selected = showSplitBuilder,
                            enabled = editable,
                            onClick = { if (editable) showSplitBuilder = !showSplitBuilder },
                        )
                    }
                }

                val splitRuleCount = AppDataParsers.countSplitDnsRules(upstreamText)
                Text("上游 DNS（每行一个地址）", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                DualTextField(
                    value = upstreamText,
                    onValueChange = {
                        upstreamText = it
                        testResults = emptyList()
                        message = null
                    },
                    placeholder = "如 223.5.5.5 或 https://dns.alidns.com/dns-query",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    readOnly = !editable,
                )
                Text(
                    when {
                        !supportsSplitDns -> "支持 IP（可带端口）或 https:// / tls:// 加密上游地址"
                        splitRuleCount > 0 -> "已含 $splitRuleCount 条域名分流规则 · 需保留至少一个不限域名的默认上游"
                        else -> "支持按域名分流：[/corp.lan/]192.168.1.1 或 [//]192.168.1.1（需保留至少一个默认上游）"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                if (supportsSplitDns && showSplitBuilder) {
                    DualCard(insidePadding = PaddingValues(12.dp)) {
                        Text(
                            text = "域名分流向导",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterPillButton(
                                label = "指定域名后缀",
                                selected = !splitUnqualified,
                                enabled = editable,
                                onClick = { if (editable) splitUnqualified = false },
                            )
                            FilterPillButton(
                                label = "仅无点短域名 [//]",
                                selected = splitUnqualified,
                                enabled = editable,
                                onClick = { if (editable) splitUnqualified = true },
                            )
                        }
                        if (!splitUnqualified) {
                            Spacer(Modifier.height(8.dp))
                            DualTextField(
                                value = splitDomains,
                                onValueChange = { splitDomains = it },
                                placeholder = "匹配域名（可用逗号或 / 分隔，如 corp.lan, home.arpa）",
                                singleLine = true,
                                readOnly = !editable,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        DualTextField(
                            value = splitTarget,
                            onValueChange = { splitTarget = it },
                            placeholder = "目标 DNS（如 192.168.1.1 或 https://dns.corp.lan/dns-query）",
                            singleLine = true,
                            readOnly = !editable,
                        )
                        Spacer(Modifier.height(8.dp))
                        DualTonalButton(
                            text = "插入分流规则到草稿",
                            enabled = editable,
                            onClick = {
                                val (updated, err) = AppDataParsers.appendSplitDnsRule(
                                    existingText = upstreamText,
                                    domainsInput = splitDomains,
                                    targetServer = splitTarget,
                                    unqualifiedOnly = splitUnqualified,
                                )
                                if (err != null || updated == null) {
                                    error = err
                                } else {
                                    upstreamText = updated
                                    splitDomains = ""
                                    splitTarget = ""
                                    testResults = emptyList()
                                    error = null
                                    message = "已插入分流规则到草稿，测试并保存后生效。"
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Text("引导 DNS（解析加密 DNS 域名，填 IP）", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                DualTextField(
                    value = bootstrapText,
                    onValueChange = {
                        bootstrapText = it
                        testResults = emptyList()
                        message = null
                    },
                    placeholder = "如 223.5.5.5",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 3,
                    readOnly = !editable,
                )

                Text("备用 DNS（可选，留空表示不启用）", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                DualTextField(
                    value = fallbackText,
                    onValueChange = {
                        fallbackText = it
                        testResults = emptyList()
                        message = null
                    },
                    placeholder = "可选，上游失败时回退",
                    singleLine = false,
                    minLines = 1,
                    maxLines = 3,
                    readOnly = !editable,
                )

                DualCard(insidePadding = PaddingValues(14.dp)) {
                    Text(
                        text = "查询模式",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.onCanvas,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "多上游时的调度策略，与上方地址列表共同生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UPSTREAM_MODES.forEachIndexed { idx, (_, label) ->
                            FilterPillButton(
                                label = label,
                                selected = idx == modeIdx,
                                enabled = editable,
                                onClick = {
                                    if (editable && modeIdx != idx) {
                                        modeIdx = idx
                                        testResults = emptyList()
                                        message = null
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (testResults.isNotEmpty()) {
                DualCard(insidePadding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        testResults.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = row.server,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                StatusPill(
                                    text = if (row.ok) "通过" else "失败",
                                    containerColor = if (row.ok) tokens.greenContainer else tokens.redContainer,
                                    contentColor = if (row.ok) tokens.onGreenContainer else tokens.onRedContainer,
                                )
                            }
                        }
                    }
                }
            }

            // DNS Cache clear card
            DualCard(insidePadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DNS 响应缓存",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onCanvas,
                        )
                        Text(
                            text = if (cacheEntries > 0) "当前缓存 $cacheEntries 条响应记录" else "清理后首次查询将重新向上游解析",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    DualTonalButton(
                        text = "清理缓存",
                        enabled = !busy && !loading,
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val res = repository.clearDnsCache()
                                    onShowMessage(res.message)
                                    if (res.ok) onModuleChanged()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

// =========================================================================
// 4. 备份与恢复 (BackupRestoreModal)
// =========================================================================

@Composable
fun BackupRestoreModal(
    repository: AppRepository,
    onModuleChanged: () -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scope = rememberCoroutineScope()

    var backups by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var filename by remember { mutableStateOf("") }
    var confirmRestoreFile by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    fun reloadBackups() {
        scope.launch {
            loading = true
            try {
                backups = repository.listBackupFiles()
                if (filename.isBlank() && backups.isNotEmpty()) filename = backups.first()
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reloadBackups() }

    DualSheetModal(
        title = "备份与恢复",
        subtitle = "导出、恢复配置备份或恢复默认设置",
        onDismiss = onDismiss,
        dismissable = !busy,
        footer = if (confirmRestoreFile != null || confirmReset) {
            {
                if (confirmRestoreFile != null) {
                    val file = confirmRestoreFile!!
                    InlineConfirmCard(
                        title = "恢复完整备份？",
                        body = "将使用「$file」覆盖当前配置与个人名单，并重启本地 DNS 核心。",
                        confirmText = "立即恢复",
                        busy = busy,
                        onCancel = { confirmRestoreFile = null },
                        onConfirm = {
                            confirmRestoreFile = null
                            scope.launch {
                                busy = true
                                try {
                                    val res = repository.restoreBackup(file)
                                    onShowMessage(res.message)
                                    if (res.ok) {
                                        onModuleChanged()
                                        onDismiss()
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                } else {
                    InlineConfirmCard(
                        title = "恢复默认设置？",
                        body = "将清空所有个人名单、订阅、AI 密钥、日志与历史快照并恢复默认接管设置。此操作不可撤销。",
                        confirmText = "确认清空并恢复",
                        busy = busy,
                        danger = true,
                        onCancel = { confirmReset = false },
                        onConfirm = {
                            confirmReset = false
                            scope.launch {
                                busy = true
                                try {
                                    val res = repository.factoryReset()
                                    onShowMessage(res.message)
                                    if (res.ok) {
                                        onModuleChanged()
                                        onDismiss()
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                }
            }
        } else {
            null
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 460.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (loading || busy) DualLinearProgress()

            DualGroupedSection(
                items = listOf(
                    {
                        DualArrowRow(
                            title = "导出完整备份",
                            summary = "保存至 Download/AdBlock Pro",
                            icon = Icons.Rounded.Backup,
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        val res = repository.exportBackup()
                                        onShowMessage(res.message)
                                        if (res.ok) reloadBackups()
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        )
                    },
                ),
            )

            DualCard(insidePadding = PaddingValues(14.dp)) {
                Text(
                    text = "恢复所选备份",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.onCanvas,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "从 Download/AdBlock Pro 选择备份文件或手动输入文件名：",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                if (loading && backups.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    DualLoadingCard(message = "正在扫描配置备份文件…", skeletonLines = 2)
                } else if (backups.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        backups.take(6).forEach { file ->
                            val selected = filename == file
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !busy) { filename = file },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) tokens.accentContainer else tokens.cardHigh,
                            ) {
                                Text(
                                    text = file,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (selected) tokens.onAccentContainer else tokens.onCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                DualTextField(
                    value = filename,
                    onValueChange = { filename = it },
                    placeholder = "AdBlock-Pro-config-YYYYMMDD-HHMMSS.tar.gz",
                    readOnly = busy,
                )
                Spacer(Modifier.height(10.dp))
                DualPrimaryButton(
                    text = "恢复所选备份",
                    enabled = !busy && AppDataParsers.isValidBackupFilename(filename),
                    onClick = { confirmRestoreFile = filename.trim() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Separated Danger Zone at bottom so destructive reset cannot be mis-tapped beside Export.
            DualGroupedSection(
                items = listOf(
                    {
                        DualArrowRow(
                            title = "恢复默认设置",
                            summary = "清空配置、名单与密钥，操作前请先导出备份",
                            icon = Icons.Rounded.RestartAlt,
                            danger = true,
                            enabled = !busy,
                            onClick = {
                                confirmRestoreFile = null
                                confirmReset = true
                            },
                        )
                    },
                ),
            )

            Text(
                text = "备份含 AdBlockPro DNS 账号与 AI 密钥，请仅恢复信任来源的备份文件；恢复默认设置不会自动备份。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
        }
    }
}

// =========================================================================
// 5. AI 域名分析设置 (AiSettingsModal)
// =========================================================================

@Composable
fun AiSettingsModal(
    repository: AppRepository,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scope = rememberCoroutineScope()

    var config by remember { mutableStateOf<AiConfigState?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var endpoint by remember { mutableStateOf("https://api.deepseek.com/chat/completions") }
    var model by remember { mutableStateOf("deepseek-flash") }
    var apiKey by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            loading = true
            error = null
            try {
                val (loaded, err) = repository.loadAiConfig()
                config = loaded
                error = err
                if (loaded != null) {
                    endpoint = loaded.endpoint
                    model = loaded.model
                }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    DualSheetModal(
        title = "AI 域名分析",
        subtitle = "配置 DeepSeek 或 OpenAI 兼容接口（密钥仅存本机，不回显）",
        onDismiss = onDismiss,
        dismissable = !busy,
        footer = {
            if (confirmClear) {
                InlineConfirmCard(
                    title = "删除 AI 配置？",
                    body = "删除本机保存的接口密钥与配置，不影响 DNS 或个人规则。",
                    confirmText = "确认删除",
                    busy = busy,
                    danger = true,
                    onCancel = { confirmClear = false },
                    onConfirm = {
                        confirmClear = false
                        scope.launch {
                            busy = true
                            try {
                                val res = repository.clearAiConfig()
                                onShowMessage(res.message)
                                if (res.ok) {
                                    apiKey = ""
                                    reload()
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (config?.configured == true) {
                        DualTonalButton(
                            text = "删除配置",
                            enabled = !busy && !loading,
                            onClick = { confirmClear = true },
                        )
                    }
                    DualPrimaryButton(
                        text = if (busy) "保存中…" else "保存配置",
                        enabled = !busy && !loading && endpoint.isNotBlank() && model.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    val (saved, err) = repository.saveAiConfig(endpoint, model, apiKey)
                                    if (saved != null) {
                                        config = saved
                                        endpoint = saved.endpoint
                                        model = saved.model
                                        apiKey = ""
                                        onShowMessage("AI 接口配置已保存")
                                    } else {
                                        error = err ?: "保存失败"
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 440.dp))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loading || busy) DualLinearProgress()

            val cfg = config
            if (loading && cfg == null) {
                DualLoadingCard(message = "正在读取 AI 接口状态…", skeletonLines = 1)
            } else {
                DualCard(insidePadding = PaddingValues(14.dp)) {
                    if (cfg?.configured == true) {
                        Text(
                            text = "当前配置已保存",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.green,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "接口：${cfg.endpoint}\n模型：${cfg.model}\nAPI 密钥：${if (cfg.hasKey) "已保存（不回显）" else "未设置"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    } else {
                        Text(
                            text = "尚未配置 AI 接口，可先点下方预设快速填入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                }
            }

            if (!error.isNullOrBlank()) {
                NoticeBanner(text = error!!, isError = true)
            }

            Text("服务商预设", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AI_PRESETS.forEach { preset ->
                    FilterPillButton(
                        label = preset.label,
                        selected = endpoint.equals(preset.endpoint, ignoreCase = true),
                        onClick = {
                            endpoint = preset.endpoint
                            model = preset.model
                            error = null
                        },
                    )
                }
            }

            Text("接口地址", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
            DualTextField(
                value = endpoint,
                onValueChange = { endpoint = it },
                placeholder = "https://…/v1/chat/completions",
                readOnly = busy,
            )

            Text("模型名称", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
            DualTextField(
                value = model,
                onValueChange = { model = it },
                placeholder = "服务商提供的模型 ID",
                readOnly = busy,
            )

            Text("API 密钥", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
            DualTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = if (config?.configured == true) "留空保留原密钥；换接口需重新填写" else "在本机填写，不会上传到无关服务",
                readOnly = busy,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = if (apiKey.isNotEmpty()) {
                    {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showApiKey) "隐藏密钥" else "显示密钥",
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
            )

            Text(
                text = "本机或局域网 IP 可用 HTTP 且密钥可留空；公网接口需使用 HTTPS 与密钥。不会自动发送域名。",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
        }
    }
}

// =========================================================================
// 6. 问题反馈 (FeedbackModal)
// =========================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeedbackModal(
    repository: AppRepository,
    tickets: List<FeedbackTicketRecord> = emptyList(),
    refreshingHistory: Boolean = false,
    onSaveTicket: (id: String, replyToken: String, kind: String, description: String) -> Unit = { _, _, _, _ -> },
    onRefreshHistory: () -> Unit = {},
    onMarkHistoryRead: () -> Unit = {},
    onApplyThreadStatus: (FeedbackThreadStatus) -> Unit = {},
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val unreadCount = remember(tickets) { countUnreadFeedbackReplies(tickets) }
    var activeTab by remember { mutableIntStateOf(if (unreadCount > 0) 1 else 0) }
    var followupInputs by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var followupSendingId by remember { mutableStateOf<String?>(null) }
    var followupErrors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    var kind by remember { mutableStateOf("ad_leak") }
    var description by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var includeDiag by remember { mutableStateOf(true) }
    var attachSuspects by remember { mutableStateOf(false) }
    var suspectLoading by remember { mutableStateOf(false) }
    var suspectLoadToken by remember { mutableStateOf(0) }
    var suspectError by remember { mutableStateOf<String?>(null) }
    var suspectCandidates by remember { mutableStateOf<List<AppDataParsers.SuspectDomainCandidate>>(emptyList()) }
    var selectedSuspectDomains by remember { mutableStateOf<Set<String>>(emptySet()) }

    var previewOpen by remember { mutableStateOf(false) }
    var previewBusy by remember { mutableStateOf(false) }
    var previewRequestId by remember { mutableStateOf(0) }
    var previewText by remember { mutableStateOf("") }
    var previewError by remember { mutableStateOf<String?>(null) }

    var submitting by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var receiptId by remember { mutableStateOf<String?>(null) }
    var exportPath by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeTab) {
        if (activeTab == 1) {
            onMarkHistoryRead()
            if (tickets.any { it.replyToken.isNotBlank() }) {
                onRefreshHistory()
            }
        }
    }

    val cleanDesc = description.trim()
    val descValid = cleanDesc.length >= 6 && cleanDesc.toByteArray(Charsets.UTF_8).size >= 6
    val selectedSuspectList = remember(attachSuspects, kind, suspectCandidates, selectedSuspectDomains) {
        if (kind == "ad_leak" && attachSuspects) {
            suspectCandidates.filter { it.domain in selectedSuspectDomains }.take(10)
        } else {
            emptyList()
        }
    }
    val effectiveDescription = remember(description, selectedSuspectList) {
        AppDataParsers.appendSuspectDomains(description, selectedSuspectList)
    }

    fun invalidatePreview() {
        previewRequestId++
        previewBusy = false
        previewText = ""
        previewError = null
        previewOpen = false
    }

    DualSheetModal(
        title = "问题反馈",
        subtitle = "直接提交给开发者，可在「我的记录」查看回复",
        onDismiss = onDismiss,
        dismissable = !submitting && !exporting && !sharing && followupSendingId == null,
        footer = if (activeTab == 0 && receiptId == null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DualPrimaryButton(
                        text = if (submitting) "正在提交…" else "一键提交反馈",
                        enabled = !submitting && !exporting && descValid,
                        onClick = {
                            scope.launch {
                                submitting = true
                                error = null
                                exportPath = null
                                try {
                                    val submittedDesc = effectiveDescription
                                    val reply = repository.submitFeedback(kind, submittedDesc, contact, includeDiag)
                                    if (reply.ok && reply.id.isNotBlank()) {
                                        onSaveTicket(reply.id, reply.replyToken, kind, submittedDesc)
                                        receiptId = reply.id
                                        description = ""
                                        contact = ""
                                        attachSuspects = false
                                        selectedSuspectDomains = emptySet()
                                        invalidatePreview()
                                        previewOpen = false
                                        onShowMessage("反馈已提交：${reply.id}")
                                    } else {
                                        error = reply.message.ifBlank { "网络不可用或超时，可切换网络或导出诊断包" }
                                    }
                                } finally {
                                    submitting = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        enabled = !submitting && !exporting && descValid,
                        onClick = {
                            scope.launch {
                                exporting = true
                                error = null
                                try {
                                    // Keep offline diagnostic archive (`user-note.txt` inside zip/tar.gz)
                                    // free of selected suspect domains to match the privacy disclosure.
                                    val reply = repository.exportFeedbackBundle(kind, description, contact, includeDiag)
                                    if (reply.ok && reply.path.isNotBlank()) {
                                        exportPath = reply.path
                                        onShowMessage("诊断包已导出：${reply.path}")
                                    } else {
                                        error = reply.message.ifBlank { "导出诊断包失败" }
                                    }
                                } finally {
                                    exporting = false
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = if (descValid && !submitting && !exporting) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.45f),
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (exporting) "正在导出本地诊断包…" else "离线或仅导出本地诊断包",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (descValid && !submitting && !exporting) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.45f),
                        )
                    }
                }
            }
        } else {
            null
        },
    ) {
        val historyTabLabel = when {
            unreadCount > 0 -> "我的记录 ($unreadCount 未读)"
            else -> "我的记录 (${tickets.size})"
        }
        DualSegmentedTabs(
            tabs = listOf("新建反馈", historyTabLabel),
            selectedIndex = activeTab,
            onSelected = {
                if (!submitting && !exporting && !sharing && followupSendingId == null) {
                    activeTab = it
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        if (activeTab == 1) {
            FeedbackHistoryTab(
                tickets = tickets,
                refreshing = refreshingHistory,
                followupInputs = followupInputs,
                followupSendingId = followupSendingId,
                followupErrors = followupErrors,
                onRefresh = onRefreshHistory,
                onChangeFollowup = { id, text ->
                    followupInputs = followupInputs + (id to text)
                },
                onSendFollowup = { ticket ->
                    val draft = followupInputs[ticket.id].orEmpty().trim()
                    if (draft.length < 2 || followupSendingId != null) return@FeedbackHistoryTab
                    scope.launch {
                        followupSendingId = ticket.id
                        followupErrors = followupErrors - ticket.id
                        try {
                            val post = repository.sendFeedbackFollowup(ticket.id, ticket.replyToken, draft)
                            if (post.ok) {
                                followupInputs = followupInputs - ticket.id
                                val latest = repository.fetchFeedbackStatus(ticket.id, ticket.replyToken)
                                if (latest.ok) onApplyThreadStatus(latest)
                                onShowMessage("补充说明已发送")
                            } else {
                                followupErrors = followupErrors + (ticket.id to post.message.ifBlank { "发送失败" })
                            }
                        } finally {
                            followupSendingId = null
                        }
                    }
                },
                onCopyId = { id ->
                    clipboard.setText(AnnotatedString(id))
                    onShowMessage("反馈编号已复制")
                },
            )
        } else if (receiptId != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.58f).dp.coerceAtLeast(180.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = tokens.green,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = "已收到你的反馈",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tokens.onCanvas,
                )
                Text(
                    text = "感谢反馈，开发者回复后会同步到「我的记录」，无需联系微信或邮箱。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                DualCard(insidePadding = PaddingValues(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = receiptId!!,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = tokens.onCanvas,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        DualTonalButton(
                            text = "复制编号",
                            onClick = {
                                clipboard.setText(AnnotatedString(receiptId!!))
                                onShowMessage("反馈编号已复制")
                            },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DualTonalButton(
                        text = "查看进度",
                        onClick = {
                            receiptId = null
                            activeTab = 1
                        },
                        modifier = Modifier.weight(1f),
                    )
                    DualPrimaryButton(
                        text = "完成",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp.coerceIn(160.dp, 420.dp))
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (submitting || exporting) DualLinearProgress()

                if (!error.isNullOrBlank()) {
                    NoticeBanner(text = "提交失败（内容已保留）：${error!!}", isError = true)
                }
                if (!exportPath.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NoticeBanner(text = "诊断包已导出：$exportPath", isError = false)
                        DualTonalButton(
                            text = if (sharing) "正在准备分享…" else "分享诊断包",
                            enabled = !sharing,
                            onClick = {
                                val path = exportPath ?: return@DualTonalButton
                                scope.launch {
                                    sharing = true
                                    try {
                                        val ok = shareDiagnosticArchive(context, path)
                                        if (!ok) onShowMessage("无法调起系统分享，请在 Download/AdBlock Pro 查看文件")
                                    } finally {
                                        sharing = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Text("反馈类型", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FEEDBACK_KINDS.forEach { (id, label) ->
                        FilterPillButton(
                            label = label,
                            selected = kind == id,
                            onClick = {
                                kind = id
                                if (id != "ad_leak") {
                                    suspectLoadToken++
                                    suspectLoading = false
                                    attachSuspects = false
                                    selectedSuspectDomains = emptySet()
                                    suspectError = null
                                }
                                invalidatePreview()
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("发生了什么（至少 6 字）", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                    Text(
                        text = "${effectiveDescription.length} / 2000",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.onCanvasSecondary,
                    )
                }
                DualTextField(
                    value = description,
                    onValueChange = {
                        if (it.length <= 2000) {
                            description = it
                            invalidatePreview()
                        }
                    },
                    placeholder = "如：打开 XX App 仍有开屏广告，或开启某功能后某应用异常",
                    singleLine = false,
                    minLines = 3,
                    maxLines = 5,
                    readOnly = submitting,
                )

                Text("联系方式（选填 · 仅开发者可见）", style = MaterialTheme.typography.labelMedium, color = tokens.onCanvasSecondary)
                DualTextField(
                    value = contact,
                    onValueChange = {
                        if (it.length <= 120) {
                            contact = it
                            invalidatePreview()
                        }
                    },
                    placeholder = "酷安 ID / 邮箱，方便回访",
                    readOnly = submitting,
                )

                // Opt-in suspect unblocked domains (方案 B): default unchecked, kept physically
                // separate from the sanitized diagnostic archive (`diag-export.sh`).
                if (kind == "ad_leak") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(tokens.cardHigh.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val toggleSuspects: (Boolean) -> Unit = { checked ->
                            attachSuspects = checked
                            suspectError = null
                            invalidatePreview()
                            if (checked && !suspectLoading) {
                                val reqToken = ++suspectLoadToken
                                scope.launch {
                                    suspectLoading = true
                                    try {
                                        val res = repository.loadQueryLog(limit = 200)
                                        if (reqToken != suspectLoadToken || !attachSuspects) return@launch
                                        if (res.ok) {
                                            suspectCandidates = AppDataParsers.selectSuspectUnblockedDomains(res.entries, limit = 10)
                                        } else {
                                            suspectError = res.error.ifBlank { "无法读取本地查询日志" }
                                        }
                                    } finally {
                                        if (reqToken == suspectLoadToken) {
                                            suspectLoading = false
                                        }
                                    }
                                }
                            } else if (!checked) {
                                suspectLoadToken++
                                suspectLoading = false
                                selectedSuspectDomains = emptySet()
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DualCheckbox(
                                checked = attachSuspects,
                                enabled = !submitting && !exporting,
                                onCheckedChange = toggleSuspects,
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(enabled = !submitting && !exporting) { toggleSuspects(!attachSuspects) },
                            ) {
                                Text(
                                    text = "附带我挑选的疑似漏拦域名（最多 10 条）",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.onCanvas,
                                )
                                Text(
                                    text = "默认不附带，勾选后仅以明文追加到在线反馈说明中，不写入脱敏诊断包",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                        }
                        if (attachSuspects) {
                            when {
                                suspectLoading -> Text(
                                    text = "正在扫描最近 200 条本地查询…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                )
                                !suspectError.isNullOrBlank() -> Text(
                                    text = suspectError!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.red,
                                )
                                suspectCandidates.isEmpty() -> Text(
                                    text = "近期未发现匹配已知广告 SDK 特征的放行域名（若已关闭查询日志也会为空）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.onCanvasSecondary,
                                )
                                else -> {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        suspectCandidates.forEach { item ->
                                            val chosen = item.domain in selectedSuspectDomains
                                            FilterPillButton(
                                                label = "${item.domain} · x${item.count}",
                                                selected = chosen,
                                                onClick = {
                                                    if (submitting || exporting) return@FilterPillButton
                                                    selectedSuspectDomains = if (chosen) {
                                                        selectedSuspectDomains - item.domain
                                                    } else if (selectedSuspectDomains.size < 10) {
                                                        selectedSuspectDomains + item.domain
                                                    } else {
                                                        selectedSuspectDomains
                                                    }
                                                    invalidatePreview()
                                                },
                                            )
                                        }
                                    }
                                    val omitted = selectedSuspectList.count { !effectiveDescription.contains("- ${it.domain} ") }
                                    Text(
                                        text = if (omitted > 0) {
                                            "已勾选 ${selectedSuspectList.size} / 10 条（因 2000 字上限，有 $omitted 条未写入）"
                                        } else {
                                            "已勾选 ${selectedSuspectList.size} / 10 条（点「预览」可查看最终提交内容）"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (omitted > 0) tokens.amber else tokens.onCanvasSecondary,
                                    )
                                }
                            }
                        }
                    }
                }

                // Compact, low-emphasis privacy/diagnostics attachment row (industry standard:
                // secondary option uses Checkbox + inline preview link so it never competes with
                // the main text input or primary submit CTA).
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(tokens.cardHigh.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DualCheckbox(
                            checked = includeDiag,
                            enabled = !submitting,
                            onCheckedChange = {
                                includeDiag = it
                                invalidatePreview()
                            },
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = !submitting) {
                                    includeDiag = !includeDiag
                                    invalidatePreview()
                                },
                        ) {
                            Text(
                                text = "附带脱敏诊断摘要",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = tokens.onCanvas,
                            )
                            Text(
                                text = "已剔除密码/密钥、查询记录、个人名单与 Wi-Fi 名",
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.onCanvasSecondary,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    previewOpen = !previewOpen
                                    if (previewOpen && descValid && previewText.isBlank() && !previewBusy) {
                                        val reqId = ++previewRequestId
                                        scope.launch {
                                            previewBusy = true
                                            previewError = null
                                            try {
                                                val (txt, err) = repository.previewFeedback(kind, effectiveDescription, contact, includeDiag)
                                                if (reqId != previewRequestId) return@launch
                                                if (err != null) {
                                                    previewError = err
                                                } else {
                                                    previewText = txt
                                                }
                                            } finally {
                                                if (reqId == previewRequestId) {
                                                    previewBusy = false
                                                }
                                            }
                                        }
                                    }
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "预览",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = tokens.accent,
                            )
                            Icon(
                                imageVector = if (previewOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = tokens.accent,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    AnimatedVisibility(visible = previewOpen) {
                        Text(
                            text = when {
                                !descValid -> "请先填写至少 6 个字的描述再生成预览。"
                                previewBusy -> "正在本机生成脱敏预览…"
                                !previewError.isNullOrBlank() -> previewError!!
                                previewText.isNotBlank() -> previewText
                                else -> "展开后由本机生成，不上传原始日志。"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            ),
                            color = if (!previewError.isNullOrBlank()) tokens.red else tokens.onCanvasSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(tokens.card)
                                .padding(10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackHistoryTab(
    tickets: List<FeedbackTicketRecord>,
    refreshing: Boolean,
    followupInputs: Map<String, String>,
    followupSendingId: String?,
    followupErrors: Map<String, String>,
    onRefresh: () -> Unit,
    onChangeFollowup: (String, String) -> Unit,
    onSendFollowup: (FeedbackTicketRecord) -> Unit,
    onCopyId: (String) -> Unit,
) {
    val tokens = LocalAppTokens.current
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    val kindLabel = { k: String -> FEEDBACK_KINDS.firstOrNull { it.first == k }?.second ?: "其他建议" }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(180.dp, 440.dp))
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (refreshing) DualLinearProgress()
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "仅展示本机提交记录与开发者回复",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.onCanvasSecondary,
                modifier = Modifier.weight(1f),
            )
            FilterPillButton(
                label = if (refreshing) "刷新中…" else "刷新进度",
                selected = false,
                enabled = !refreshing && tickets.any { it.replyToken.isNotBlank() },
                onClick = onRefresh,
            )
        }
        if (tickets.isEmpty()) {
            DualCard(insidePadding = PaddingValues(16.dp)) {
                Text(
                    text = "暂无本机反馈记录",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = tokens.onCanvas,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "在「新建反馈」提交后，开发者回复与处理进度会自动同步到这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
            }
        } else {
            tickets.forEach { ticket ->
                DualCard(insidePadding = PaddingValues(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = kindLabel(ticket.kind),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.accent,
                        )
                        Text(
                            text = if (ticket.createdAtMs > 0L) dateFmt.format(Date(ticket.createdAtMs)) else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.onCanvasSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        val isClosed = ticket.issueState == "closed"
                        StatusPill(
                            text = when {
                                isClosed -> "已关闭"
                                ticket.replies.any { it.role == "dev" } -> "有回复"
                                else -> "处理中"
                            },
                            containerColor = if (isClosed) tokens.cardHigh else tokens.accentContainer,
                            contentColor = if (isClosed) tokens.onCanvasSecondary else tokens.onAccentContainer,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onCopyId(ticket.id) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = ticket.id,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = tokens.onCanvasSecondary,
                        )
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制编号",
                            tint = tokens.onCanvasSecondary,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    if (ticket.preview.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = ticket.preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvas,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (ticket.replies.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ticket.replies.forEach { reply ->
                                val isDev = reply.role == "dev"
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isDev) tokens.accentContainer.copy(alpha = 0.7f) else tokens.cardHigh,
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                        Text(
                                            text = if (isDev) "开发者回复" else "我的补充",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (isDev) tokens.accent else tokens.onCanvasSecondary,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = reply.body,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isDev) tokens.onAccentContainer else tokens.onCanvas,
                                        )
                                    }
                                }
                            }
                        }
                    } else if (ticket.replyToken.isBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "旧版回执不支持在线进度查询",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    val canFollowup = ticket.replyToken.isNotBlank() &&
                        ticket.issueState != "closed" &&
                        ticket.remainingFollowups > 0
                    if (canFollowup) {
                        val draft = followupInputs[ticket.id].orEmpty()
                        val err = followupErrors[ticket.id]
                        Spacer(Modifier.height(8.dp))
                        if (!err.isNullOrBlank()) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.red,
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DualTextField(
                                value = draft,
                                onValueChange = { if (it.length <= 1500) onChangeFollowup(ticket.id, it) },
                                placeholder = "补充说明（剩余 ${ticket.remainingFollowups} 次）",
                                readOnly = followupSendingId == ticket.id,
                                modifier = Modifier.weight(1f),
                            )
                            DualTonalButton(
                                text = if (followupSendingId == ticket.id) "发送中" else "发送",
                                enabled = draft.trim().length >= 2 && followupSendingId == null,
                                onClick = { onSendFollowup(ticket) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun shareDiagnosticArchive(context: Context, path: String): Boolean = withContext(Dispatchers.IO) {
    val name = DiagnosticShare.archiveName(path) ?: return@withContext false
    val source = File(DiagnosticShare.EXPORT_DIR, name)
    val copy = RootShell.run("cat ${RootShell.quote(source.path)}", 10_000L)
    if (copy.code != 0 || copy.stdout.isEmpty()) return@withContext false
    if (!DiagnosticShare.hasArchiveMagic(name, copy.stdout)) return@withContext false
    val targetDir = File(context.cacheDir, "diag")
    val target = File(targetDir, name)
    try {
        targetDir.mkdirs()
        targetDir.listFiles()?.forEach { existing -> if (existing.name != name) existing.delete() }
        target.writeBytes(copy.stdout)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = DiagnosticShare.mimeType(name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享诊断包")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        withContext(Dispatchers.Main) {
            context.startActivity(chooser)
        }
        true
    } catch (_: Exception) {
        false
    }
}

@Composable
private fun InlineConfirmCard(
    title: String,
    body: String,
    confirmText: String,
    busy: Boolean,
    danger: Boolean = false,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val tokens = LocalAppTokens.current
    DualCard(
        containerColor = if (danger) tokens.redContainer else tokens.amberContainer,
        insidePadding = PaddingValues(12.dp),
    ) {
        val fg = if (danger) tokens.onRedContainer else tokens.onAmberContainer
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = fg.copy(alpha = 0.9f),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DualTonalButton(
                text = "取消",
                enabled = !busy,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            DualPrimaryButton(
                text = confirmText,
                enabled = !busy,
                onClick = onConfirm,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun NoticeBanner(text: String, isError: Boolean) {
    val tokens = LocalAppTokens.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) tokens.redContainer else tokens.amberContainer,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (isError) tokens.onRedContainer else tokens.onAmberContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) tokens.onRedContainer else tokens.onAmberContainer,
            )
        }
    }
}
