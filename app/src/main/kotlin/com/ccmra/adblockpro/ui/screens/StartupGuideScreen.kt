package com.ccmra.adblockpro.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.R
import com.ccmra.adblockpro.ui.UiStyle
import com.ccmra.adblockpro.ui.theme.DualArrowRow
import com.ccmra.adblockpro.ui.theme.DualCard
import com.ccmra.adblockpro.ui.theme.DualPrimaryButton
import com.ccmra.adblockpro.ui.theme.DualSheenCard
import com.ccmra.adblockpro.ui.theme.DualSheetModal
import com.ccmra.adblockpro.ui.theme.DualTonalButton
import com.ccmra.adblockpro.ui.theme.HeroCrestKind
import com.ccmra.adblockpro.ui.theme.LocalAppTokens
import com.ccmra.adblockpro.ui.theme.LocalUiStyle
import com.ccmra.adblockpro.ui.theme.ModalPresentation
import com.ccmra.adblockpro.ui.theme.StatusPill
import com.ccmra.adblockpro.web.RootManagerInfo
import com.ccmra.adblockpro.web.StartupFailure
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils

internal const val OFFICIAL_SITE_URL = "https://adblockpro.ccmra.top/"

internal sealed interface StartupGuideStage {
    data object WaitingForRoot : StartupGuideStage
    data class Failed(val reason: StartupFailure) : StartupGuideStage
}

internal enum class StepNodeStatus {
    IDLE,
    LOADING,
    OK,
    WARN,
    FAIL,
}

internal enum class StartupTone {
    ACCENT,
    AMBER,
    RED,
}

internal data class StepNodeSpec(
    @param:StringRes val labelRes: Int,
    val status: StepNodeStatus,
    val active: Boolean,
)

internal data class StartupStepSpec(
    @param:StringRes val textRes: Int,
    val usesManagerName: Boolean = false,
)

internal data class StartupSheetItemSpec(
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
)

internal data class StartupGuideSpec(
    @param:StringRes val headingRes: Int,
    @param:StringRes val pillRes: Int,
    val tone: StartupTone,
    val pulsing: Boolean,
    val watermarkKind: HeroCrestKind,
    @param:StringRes val summaryRes: Int,
    val summaryUsesManagerName: Boolean,
    val nodes: List<StepNodeSpec>,
    val showManagerQuickRow: Boolean,
    @param:StringRes val managerRowTitleRes: Int?,
    @param:StringRes val managerRowSummaryRes: Int?,
    val showMissingManagerFallbackRow: Boolean,
    @param:StringRes val guideTitleRes: Int,
    val steps: List<StartupStepSpec>,
    @param:StringRes val helpLabelRes: Int?,
    @param:StringRes val sheetTitleRes: Int?,
    val sheetItems: List<StartupSheetItemSpec>,
    @param:StringRes val primaryActionRes: Int?,
    @param:StringRes val secondaryDocsActionRes: Int?,
)

/**
 * Pure state-to-UI mapping for [StartupGuideScreen], kept free of Compose/Android
 * dependencies so all 6 startup states can be verified in plain JVM unit tests.
 */
internal fun buildStartupGuideSpec(stage: StartupGuideStage): StartupGuideSpec = when (stage) {
    StartupGuideStage.WaitingForRoot -> StartupGuideSpec(
        headingRes = R.string.startup_waiting_title,
        pillRes = R.string.startup_waiting_pill,
        tone = StartupTone.ACCENT,
        pulsing = true,
        watermarkKind = HeroCrestKind.SHIELD,
        summaryRes = R.string.startup_waiting_message,
        summaryUsesManagerName = true,
        nodes = listOf(
            StepNodeSpec(R.string.startup_step_root, StepNodeStatus.LOADING, active = true),
            StepNodeSpec(R.string.startup_step_module, StepNodeStatus.IDLE, active = false),
            StepNodeSpec(R.string.startup_step_console, StepNodeStatus.IDLE, active = false),
        ),
        showManagerQuickRow = true,
        managerRowTitleRes = R.string.startup_quick_open_manager,
        managerRowSummaryRes = R.string.startup_quick_open_manager_waiting_sub,
        showMissingManagerFallbackRow = false,
        guideTitleRes = R.string.startup_waiting_guide_title,
        steps = listOf(
            StartupStepSpec(R.string.startup_waiting_step_1, usesManagerName = true),
            StartupStepSpec(R.string.startup_waiting_step_2),
        ),
        helpLabelRes = R.string.startup_waiting_help_label,
        sheetTitleRes = R.string.startup_waiting_sheet_title,
        sheetItems = listOf(
            StartupSheetItemSpec(
                R.string.startup_waiting_sheet_item_1_title,
                R.string.startup_waiting_sheet_item_1_body,
            ),
            StartupSheetItemSpec(
                R.string.startup_sheet_webui_title,
                R.string.startup_sheet_webui_body,
            ),
        ),
        primaryActionRes = null,
        secondaryDocsActionRes = null,
    )

    is StartupGuideStage.Failed -> when (stage.reason) {
        StartupFailure.ROOT_DENIED -> StartupGuideSpec(
            headingRes = R.string.startup_root_denied_title,
            pillRes = R.string.startup_root_denied_pill,
            tone = StartupTone.RED,
            pulsing = false,
            watermarkKind = HeroCrestKind.SHIELD,
            summaryRes = R.string.startup_root_denied_message,
            summaryUsesManagerName = false,
            nodes = listOf(
                StepNodeSpec(R.string.startup_step_root, StepNodeStatus.FAIL, active = true),
                StepNodeSpec(R.string.startup_step_module, StepNodeStatus.IDLE, active = false),
                StepNodeSpec(R.string.startup_step_console, StepNodeStatus.IDLE, active = false),
            ),
            showManagerQuickRow = true,
            managerRowTitleRes = R.string.startup_quick_open_manager,
            managerRowSummaryRes = R.string.startup_quick_open_manager_denied_sub,
            showMissingManagerFallbackRow = true,
            guideTitleRes = R.string.startup_root_denied_guide_title,
            steps = listOf(
                StartupStepSpec(R.string.startup_root_denied_step_1, usesManagerName = true),
                StartupStepSpec(R.string.startup_root_denied_step_2),
            ),
            helpLabelRes = R.string.startup_root_denied_help_label,
            sheetTitleRes = R.string.startup_root_denied_sheet_title,
            sheetItems = listOf(
                StartupSheetItemSpec(
                    R.string.startup_sheet_zygisk_title,
                    R.string.startup_sheet_zygisk_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_random_pkg_title,
                    R.string.startup_sheet_random_pkg_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_no_root_title,
                    R.string.startup_sheet_no_root_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_webui_title,
                    R.string.startup_sheet_webui_body,
                ),
            ),
            primaryActionRes = R.string.startup_root_denied_action,
            secondaryDocsActionRes = null,
        )

        StartupFailure.ROOT_TIMEOUT -> StartupGuideSpec(
            headingRes = R.string.startup_root_timeout_title,
            pillRes = R.string.startup_root_timeout_pill,
            tone = StartupTone.AMBER,
            pulsing = false,
            watermarkKind = HeroCrestKind.ACTIVITY,
            summaryRes = R.string.startup_root_timeout_message,
            summaryUsesManagerName = false,
            nodes = listOf(
                StepNodeSpec(R.string.startup_step_root, StepNodeStatus.WARN, active = true),
                StepNodeSpec(R.string.startup_step_module, StepNodeStatus.IDLE, active = false),
                StepNodeSpec(R.string.startup_step_console, StepNodeStatus.IDLE, active = false),
            ),
            showManagerQuickRow = true,
            managerRowTitleRes = R.string.startup_quick_open_manager,
            managerRowSummaryRes = R.string.startup_quick_open_manager_timeout_sub,
            showMissingManagerFallbackRow = false,
            guideTitleRes = R.string.startup_root_timeout_guide_title,
            steps = listOf(
                StartupStepSpec(R.string.startup_root_timeout_step_1),
                StartupStepSpec(R.string.startup_root_timeout_step_2, usesManagerName = true),
            ),
            helpLabelRes = R.string.startup_root_timeout_help_label,
            sheetTitleRes = R.string.startup_root_timeout_sheet_title,
            sheetItems = listOf(
                StartupSheetItemSpec(
                    R.string.startup_sheet_popup_blocked_title,
                    R.string.startup_sheet_popup_blocked_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_no_autoloop_title,
                    R.string.startup_sheet_no_autoloop_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_webui_title,
                    R.string.startup_sheet_webui_body,
                ),
            ),
            primaryActionRes = R.string.startup_root_timeout_action,
            secondaryDocsActionRes = null,
        )

        StartupFailure.MODULE_UNAVAILABLE -> StartupGuideSpec(
            headingRes = R.string.startup_module_unavailable_title,
            pillRes = R.string.startup_module_unavailable_pill,
            tone = StartupTone.AMBER,
            pulsing = false,
            watermarkKind = HeroCrestKind.INFO,
            summaryRes = R.string.startup_module_unavailable_message,
            summaryUsesManagerName = false,
            nodes = listOf(
                StepNodeSpec(R.string.startup_step_root, StepNodeStatus.OK, active = false),
                StepNodeSpec(R.string.startup_step_module, StepNodeStatus.FAIL, active = true),
                StepNodeSpec(R.string.startup_step_console, StepNodeStatus.IDLE, active = false),
            ),
            showManagerQuickRow = true,
            managerRowTitleRes = R.string.startup_quick_open_manager_module,
            managerRowSummaryRes = R.string.startup_quick_open_manager_module_sub,
            showMissingManagerFallbackRow = false,
            guideTitleRes = R.string.startup_module_unavailable_guide_title,
            steps = listOf(
                StartupStepSpec(R.string.startup_module_unavailable_step_1),
                StartupStepSpec(R.string.startup_module_unavailable_step_2, usesManagerName = true),
            ),
            helpLabelRes = R.string.startup_module_unavailable_help_label,
            sheetTitleRes = R.string.startup_module_unavailable_sheet_title,
            sheetItems = listOf(
                StartupSheetItemSpec(
                    R.string.startup_sheet_module_disabled_title,
                    R.string.startup_sheet_module_disabled_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_curl_legacy_title,
                    R.string.startup_sheet_curl_legacy_body,
                ),
            ),
            primaryActionRes = R.string.startup_module_unavailable_action,
            secondaryDocsActionRes = R.string.startup_module_unavailable_docs_action,
        )

        StartupFailure.MODULE_PENDING_REBOOT -> StartupGuideSpec(
            headingRes = R.string.startup_module_pending_reboot_title,
            pillRes = R.string.startup_module_pending_reboot_pill,
            tone = StartupTone.AMBER,
            pulsing = true,
            watermarkKind = HeroCrestKind.POWER,
            summaryRes = R.string.startup_module_pending_reboot_message,
            summaryUsesManagerName = false,
            nodes = listOf(
                StepNodeSpec(R.string.startup_step_root, StepNodeStatus.OK, active = false),
                StepNodeSpec(R.string.startup_step_module, StepNodeStatus.WARN, active = true),
                StepNodeSpec(R.string.startup_step_console, StepNodeStatus.IDLE, active = false),
            ),
            showManagerQuickRow = true,
            managerRowTitleRes = R.string.startup_quick_open_manager,
            managerRowSummaryRes = R.string.startup_quick_open_manager_reboot_sub,
            showMissingManagerFallbackRow = false,
            guideTitleRes = R.string.startup_module_pending_reboot_guide_title,
            steps = listOf(
                StartupStepSpec(R.string.startup_module_pending_reboot_step_1),
                StartupStepSpec(R.string.startup_module_pending_reboot_step_2),
            ),
            helpLabelRes = R.string.startup_module_pending_reboot_help_label,
            sheetTitleRes = R.string.startup_module_pending_reboot_sheet_title,
            sheetItems = listOf(
                StartupSheetItemSpec(
                    R.string.startup_sheet_config_kept_title,
                    R.string.startup_sheet_config_kept_body,
                ),
                StartupSheetItemSpec(
                    R.string.startup_sheet_soft_reboot_title,
                    R.string.startup_sheet_soft_reboot_body,
                ),
            ),
            primaryActionRes = R.string.startup_module_pending_reboot_action,
            secondaryDocsActionRes = null,
        )

        StartupFailure.ASSET_LOAD_FAILED -> StartupGuideSpec(
            headingRes = R.string.startup_asset_load_failed_title,
            pillRes = R.string.startup_asset_load_failed_pill,
            tone = StartupTone.RED,
            pulsing = false,
            watermarkKind = HeroCrestKind.ACTIVITY,
            summaryRes = R.string.startup_asset_load_failed_message,
            summaryUsesManagerName = false,
            nodes = listOf(
                StepNodeSpec(R.string.startup_step_root, StepNodeStatus.OK, active = false),
                StepNodeSpec(R.string.startup_step_module, StepNodeStatus.OK, active = false),
                StepNodeSpec(R.string.startup_step_console, StepNodeStatus.FAIL, active = true),
            ),
            showManagerQuickRow = false,
            managerRowTitleRes = null,
            managerRowSummaryRes = null,
            showMissingManagerFallbackRow = false,
            guideTitleRes = R.string.startup_asset_load_failed_guide_title,
            steps = listOf(
                StartupStepSpec(R.string.startup_asset_load_failed_step_1),
                StartupStepSpec(R.string.startup_asset_load_failed_step_2),
            ),
            helpLabelRes = null,
            sheetTitleRes = null,
            sheetItems = emptyList(),
            primaryActionRes = R.string.startup_asset_load_failed_action,
            secondaryDocsActionRes = R.string.startup_asset_load_failed_docs_action,
        )
    }
}

@Composable
internal fun StartupGuideScreen(
    stage: StartupGuideStage,
    detectedManager: RootManagerInfo?,
    onPrimaryAction: () -> Unit,
    onOpenManager: (RootManagerInfo) -> Unit,
    onOpenOfficialDocs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val style = LocalUiStyle.current
    val spec = remember(stage) { buildStartupGuideSpec(stage) }
    val managerLabel = detectedManager?.displayName ?: stringResource(R.string.startup_manager_fallback)
    var showHelpSheet by remember { mutableStateOf(false) }

    LaunchedEffect(stage) {
        showHelpSheet = false
    }

    val (pillBg, pillFg, toneDot, heroBorder, watermarkTint) = when (spec.tone) {
        StartupTone.ACCENT -> StartupToneColors(
            pillBg = tokens.accentContainer,
            pillFg = tokens.onAccentContainer,
            dot = tokens.accent,
            border = tokens.heroBorder,
            watermark = tokens.accent,
        )
        StartupTone.AMBER -> StartupToneColors(
            pillBg = tokens.amberContainer,
            pillFg = tokens.onAmberContainer,
            dot = tokens.amber,
            border = if (style == UiStyle.MIUIX) tokens.amber.copy(alpha = 0.25f) else Color.Transparent,
            watermark = tokens.amber,
        )
        StartupTone.RED -> StartupToneColors(
            pillBg = tokens.redContainer,
            pillFg = tokens.onRedContainer,
            dot = tokens.red,
            border = if (style == UiStyle.MIUIX) tokens.red.copy(alpha = 0.25f) else Color.Transparent,
            watermark = tokens.red,
        )
    }

    val hasBottomDock = spec.primaryActionRes != null || spec.secondaryDocsActionRes != null
    val heroContainerColor = if (style == UiStyle.MIUIX) tokens.heroBg else tokens.card

    val screenContent: @Composable () -> Unit = {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(tokens.canvas)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 1. Left-aligned editorial heading with brand eyebrow
                    Column(modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_tile),
                                contentDescription = null,
                                tint = tokens.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.startup_brand_name),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvasSecondary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(spec.headingRes),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontSize = 25.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.5).sp,
                            ),
                            color = tokens.onCanvas,
                        )
                    }

                    // 2. Hero status card with watermark + semantic pill + 3-node stepper
                    DualSheenCard(
                        containerColor = heroContainerColor,
                        borderColor = heroBorder,
                        insidePadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
                        watermarkTint = watermarkTint,
                        watermarkKind = spec.watermarkKind,
                        pulsing = spec.pulsing,
                    ) {
                    StatusPill(
                        text = stringResource(spec.pillRes),
                        containerColor = pillBg,
                        contentColor = pillFg,
                        leadingDotColor = toneDot,
                        pulsing = spec.pulsing,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (spec.summaryUsesManagerName) {
                            stringResource(spec.summaryRes, managerLabel)
                        } else {
                            stringResource(spec.summaryRes)
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                        color = tokens.onCanvasSecondary,
                    )
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = tokens.divider)
                    Spacer(Modifier.height(12.dp))
                    StartupStepper(nodes = spec.nodes)
                }

                // 3. Quick-launch Root manager row (or soft fallback in ROOT_DENIED)
                if (spec.showManagerQuickRow && detectedManager != null &&
                    spec.managerRowTitleRes != null && spec.managerRowSummaryRes != null
                ) {
                    DualCard(
                        cornerRadius = if (style == UiStyle.MIUIX) 20.dp else 22.dp,
                    ) {
                        DualArrowRow(
                            title = stringResource(spec.managerRowTitleRes, detectedManager.displayName),
                            summary = stringResource(spec.managerRowSummaryRes),
                            icon = Icons.Rounded.OpenInNew,
                            onClick = { onOpenManager(detectedManager) },
                        )
                    }
                } else if (spec.showMissingManagerFallbackRow && spec.sheetItems.isNotEmpty()) {
                    DualCard(
                        cornerRadius = if (style == UiStyle.MIUIX) 20.dp else 22.dp,
                    ) {
                        DualArrowRow(
                            title = stringResource(R.string.startup_quick_missing_manager_title),
                            summary = stringResource(R.string.startup_quick_missing_manager_sub),
                            icon = Icons.Rounded.Info,
                            onClick = { showHelpSheet = true },
                        )
                    }
                }

                // 4. Concise 2-step guide card
                DualCard(
                    cornerRadius = if (style == UiStyle.MIUIX) 22.dp else 26.dp,
                    insidePadding = PaddingValues(16.dp),
                ) {
                    Text(
                        text = stringResource(spec.guideTitleRes),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = tokens.onCanvas,
                    )
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        spec.steps.forEachIndexed { idx, step ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(tokens.cardHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = (idx + 1).toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = tokens.onCanvas,
                                    )
                                }
                                Text(
                                    text = if (step.usesManagerName) {
                                        stringResource(step.textRes, managerLabel)
                                    } else {
                                        stringResource(step.textRes)
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                    ),
                                    color = tokens.onCanvasSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                // 5. Subtle troubleshooting bottom-sheet trigger
                if (spec.helpLabelRes != null && spec.sheetItems.isNotEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        TextButton(onClick = { showHelpSheet = true }) {
                            Text(
                                text = stringResource(spec.helpLabelRes),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = tokens.onCanvasSecondary,
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = tokens.onCanvasSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // 6. Single-hand bottom action dock (no "open app info" button)
            if (hasBottomDock) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.canvas)
                        .navigationBarsPadding(),
                ) {
                    HorizontalDivider(thickness = 0.5.dp, color = tokens.divider)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (spec.primaryActionRes != null) {
                            DualPrimaryButton(
                                text = stringResource(spec.primaryActionRes),
                                onClick = onPrimaryAction,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (spec.secondaryDocsActionRes != null) {
                            DualTonalButton(
                                text = stringResource(spec.secondaryDocsActionRes),
                                onClick = onOpenOfficialDocs,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.navigationBarsPadding())
                }
            }
        }
    }

    val helpSheet: @Composable () -> Unit = {
        if (showHelpSheet && spec.sheetTitleRes != null && spec.sheetItems.isNotEmpty()) {
            DualSheetModal(
                title = stringResource(spec.sheetTitleRes),
                onDismiss = { showHelpSheet = false },
                dismissable = true,
                presentation = ModalPresentation.SHEET,
                footer = {
                    DualTonalButton(
                        text = stringResource(R.string.startup_sheet_ack),
                        onClick = { showHelpSheet = false },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.52f).dp.coerceIn(160.dp, 380.dp))
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    spec.sheetItems.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(tokens.card)
                                .padding(horizontal = 13.dp, vertical = 11.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = stringResource(item.titleRes),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvas,
                            )
                            Text(
                                text = stringResource(item.bodyRes),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = tokens.onCanvasSecondary,
                            )
                        }
                    }
                }
            }
        }
    }

    if (style == UiStyle.MIUIX) {
        // MiuixSuperBottomSheet must render inside MiuixScaffold so it attaches to MiuixPopupHost.
        MiuixScaffold(
            containerColor = tokens.canvas,
            popupHost = { MiuixPopupUtils.MiuixPopupHost() },
        ) {
            screenContent()
            helpSheet()
        }
    } else {
        screenContent()
        helpSheet()
    }
}

@Composable
private fun StartupStepper(nodes: List<StepNodeSpec>) {
    val tokens = LocalAppTokens.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        nodes.forEachIndexed { idx, node ->
            val (circleBg, circleFg) = when (node.status) {
                StepNodeStatus.OK -> tokens.greenContainer to tokens.onGreenContainer
                StepNodeStatus.FAIL -> tokens.redContainer to tokens.onRedContainer
                StepNodeStatus.WARN -> tokens.amberContainer to tokens.onAmberContainer
                StepNodeStatus.LOADING -> tokens.accentContainer to tokens.onAccentContainer
                StepNodeStatus.IDLE -> tokens.cardHigh to tokens.onCanvasSecondary
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(circleBg),
                    contentAlignment = Alignment.Center,
                ) {
                    when (node.status) {
                        StepNodeStatus.OK -> Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = circleFg,
                            modifier = Modifier.size(14.dp),
                        )
                        StepNodeStatus.FAIL -> Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = circleFg,
                            modifier = Modifier.size(14.dp),
                        )
                        StepNodeStatus.WARN -> Icon(
                            imageVector = Icons.Rounded.PriorityHigh,
                            contentDescription = null,
                            tint = circleFg,
                            modifier = Modifier.size(14.dp),
                        )
                        StepNodeStatus.LOADING -> CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 2.dp,
                            color = circleFg,
                        )
                        StepNodeStatus.IDLE -> Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(circleFg.copy(alpha = 0.6f)),
                        )
                    }
                }
                Text(
                    text = stringResource(node.labelRes),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (node.active) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = if (node.active) tokens.onCanvas else tokens.onCanvasSecondary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < nodes.lastIndex) {
                val lineColor = if (node.status == StepNodeStatus.OK) {
                    tokens.green.copy(alpha = 0.65f)
                } else {
                    tokens.divider
                }
                Box(
                    modifier = Modifier
                        .padding(top = 11.dp)
                        .weight(0.28f)
                        .height(2.dp)
                        .clip(CircleShape)
                        .background(lineColor),
                )
            }
        }
    }
}

private data class StartupToneColors(
    val pillBg: Color,
    val pillFg: Color,
    val dot: Color,
    val border: Color,
    val watermark: Color,
)
