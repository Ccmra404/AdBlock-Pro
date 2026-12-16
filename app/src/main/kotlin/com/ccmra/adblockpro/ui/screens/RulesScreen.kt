package com.ccmra.adblockpro.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.ccmra.adblockpro.data.RuleSource
import com.ccmra.adblockpro.data.RuleSourcesSnapshot
import com.ccmra.adblockpro.data.Snapshot
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualConfirmDialog
import com.ccmra.adblockpro.ui.theme.DualDivider
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSectionTitle
import com.ccmra.adblockpro.ui.theme.DualSegmentedTabs
import com.ccmra.adblockpro.ui.theme.DualSwitch
import com.ccmra.adblockpro.ui.theme.DualTextField
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import java.text.NumberFormat
import java.util.Locale

private val MODES = listOf("light" to "轻量", "balanced" to "均衡", "strict" to "严格")

@Composable
fun RulesScreen(
    snapshot: Snapshot?,
    sourcesSnapshot: RuleSourcesSnapshot,
    updatingRules: Boolean,
    updateProgressLog: String,
    busyAction: String?,
    onSelectMode: (String) -> Unit,
    onToggleSource: (RuleSource, Boolean) -> Unit,
    onAddSource: (url: String, name: String) -> Unit,
    onRemoveSource: (RuleSource) -> Unit,
    onUpdateRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val numberFmt = NumberFormat.getIntegerInstance(Locale.CHINA)
    val activeRules = snapshot?.core?.rules?.takeIf { it > 0 } ?: snapshot?.module?.blockedRules ?: 0
    val enabledSources = remember(sourcesSnapshot.sources) { sourcesSnapshot.sources.filter { it.enabled } }
    val catalogSources = remember(sourcesSnapshot.sources) { sourcesSnapshot.sources.filter { !it.enabled } }

    var showAddDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<RuleSource?>(null) }

    val selectedModeIndex = MODES.indexOfFirst { it.first == sourcesSnapshot.mode }.coerceAtLeast(1)

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "rules_hero") {
            DualCard(insidePadding = PaddingValues(18.dp)) {
                Text(
                    text = "当前生效规则",
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.onCanvasSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = numberFmt.format(activeRules),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = tokens.onCanvas,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "已启用 ${enabledSources.size} 个规则源",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "拦截强度",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.onCanvasSecondary,
                )
                Spacer(Modifier.height(8.dp))
                DualSegmentedTabs(
                    tabs = MODES.map { it.second },
                    selectedIndex = selectedModeIndex,
                    onSelected = { idx ->
                        val target = MODES.getOrNull(idx)?.first ?: return@DualSegmentedTabs
                        if (target != sourcesSnapshot.mode && busyAction == null && !updatingRules) {
                            onSelectMode(target)
                        }
                    },
                )

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DualPrimaryButton(
                        text = if (updatingRules) "正在更新规则…" else "立即更新规则",
                        onClick = onUpdateRules,
                        enabled = !updatingRules && busyAction == null,
                        modifier = Modifier.weight(1f),
                    )
                    DualTonalButton(
                        text = "添加源",
                        onClick = { showAddDialog = true },
                        enabled = !updatingRules && busyAction == null,
                    )
                }

                if (updatingRules || updateProgressLog.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    if (updatingRules) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = tokens.accent,
                            trackColor = tokens.cardHigh,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (updateProgressLog.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = tokens.cardHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = updateProgressLog.takeLast(800),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = tokens.onCanvasSecondary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }

        if (enabledSources.isNotEmpty()) {
            item(key = "enabled_header") {
                DualSectionTitle("已启用订阅（${enabledSources.size}）")
            }
            item(key = "enabled_list") {
                DualCard {
                    enabledSources.forEachIndexed { idx, src ->
                        RuleSourceRow(
                            source = src,
                            enabled = !updatingRules && busyAction == null,
                            onToggle = { checked -> onToggleSource(src, checked) },
                            onDelete = if (src.isCustom && src.removable) {
                                { pendingDelete = src }
                            } else {
                                null
                            },
                        )
                        if (idx < enabledSources.lastIndex) DualDivider()
                    }
                }
            }
        }

        if (catalogSources.isNotEmpty()) {
            item(key = "catalog_header") {
                DualSectionTitle("可选规则目录（${catalogSources.size}）")
            }
            item(key = "catalog_list") {
                DualCard {
                    catalogSources.forEachIndexed { idx, src ->
                        RuleSourceRow(
                            source = src,
                            enabled = !updatingRules && busyAction == null,
                            onToggle = { checked -> onToggleSource(src, checked) },
                            onDelete = if (src.isCustom && src.removable) {
                                { pendingDelete = src }
                            } else {
                                null
                            },
                        )
                        if (idx < catalogSources.lastIndex) DualDivider()
                    }
                }
            }
        }

        item(key = "rules_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showAddDialog) {
        DualConfirmDialog(
            title = "添加自定义规则源",
            onDismiss = { showAddDialog = false },
            confirmText = "添加",
            confirmEnabled = newName.isNotBlank() && newUrl.trim().startsWith("https://"),
            onConfirm = {
                val url = newUrl.trim()
                val name = newName.trim()
                showAddDialog = false
                newName = ""
                newUrl = ""
                onAddSource(url, name)
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "支持 AdGuard / Hosts 格式的 HTTPS 规则订阅地址。",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onCanvasSecondary,
                )
                DualTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = "规则源名称（如：自定义去广告）",
                )
                DualTextField(
                    value = newUrl,
                    onValueChange = { newUrl = it },
                    placeholder = "https://example.com/rules.txt",
                )
            }
        }
    }

    pendingDelete?.let { src ->
        DualConfirmDialog(
            title = "移除规则源",
            onDismiss = { pendingDelete = null },
            confirmText = "移除",
            onConfirm = {
                pendingDelete = null
                onRemoveSource(src)
            },
        ) {
            Text("确定移除自定义规则源「${src.name}」吗？")
        }
    }
}

@Composable
private fun RuleSourceRow(
    source: RuleSource,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val tokens = LocalAppTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = tokens.onCanvas,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (source.isShared) "模块内置共享抓包规则" else source.url,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onDelete != null) {
            IconButton(
                onClick = onDelete,
                enabled = enabled,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "移除",
                    tint = tokens.red,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        DualSwitch(
            checked = source.enabled,
            onCheckedChange = onToggle,
            enabled = enabled,
        )
    }
}
