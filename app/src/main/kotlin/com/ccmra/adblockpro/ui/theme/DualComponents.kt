package com.ccmra.adblockpro.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.ui.UiStyle
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.TabRow as MiuixTabRow
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiuixTabRowDefaults
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.extra.SuperArrow as MiuixSuperArrow
import top.yukonga.miuix.kmp.extra.SuperDropdown as MiuixSuperDropdown
import top.yukonga.miuix.kmp.extra.SuperSwitch as MiuixSuperSwitch

@Composable
fun DualSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    val style = LocalUiStyle.current
    val tokens = LocalAppTokens.current
    if (style == UiStyle.MIUIX) {
        MiuixSmallTitle(
            text = text,
            modifier = modifier,
            textColor = tokens.onCanvasSecondary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        )
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.1.sp,
            ),
            color = tokens.onCanvasSecondary,
            modifier = modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp),
        )
    }
}

@Composable
fun DualCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LocalAppTokens.current.card,
    borderColor: Color = LocalAppTokens.current.cardBorder,
    insidePadding: PaddingValues = PaddingValues(0.dp),
    cornerRadius: Dp = if (LocalUiStyle.current == UiStyle.MIUIX) 18.dp else 24.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val style = LocalUiStyle.current
    if (style == UiStyle.MIUIX) {
        MiuixCard(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = cornerRadius,
            insideMargin = insidePadding,
            colors = MiuixCardDefaults.defaultColors(
                color = containerColor,
                contentColor = LocalAppTokens.current.onCanvas,
            ),
            content = content,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(cornerRadius),
            color = containerColor,
            contentColor = LocalAppTokens.current.onCanvas,
            border = BorderStroke(1.dp, borderColor),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(insidePadding),
                content = content,
            )
        }
    }
}

@Composable
fun DualDivider(modifier: Modifier = Modifier) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixHorizontalDivider(
            modifier = modifier.padding(horizontal = 16.dp),
            thickness = 0.6.dp,
            color = tokens.divider,
        )
    } else {
        HorizontalDivider(
            modifier = modifier.padding(horizontal = 16.dp),
            thickness = 0.75.dp,
            color = tokens.divider,
        )
    }
}

@Composable
fun DualIconWell(
    icon: ImageVector,
    tint: Color = LocalAppTokens.current.onCanvas,
    containerColor: Color = LocalAppTokens.current.iconWell,
    size: Dp = 38.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(if (LocalUiStyle.current == UiStyle.MIUIX) RoundedCornerShape(12.dp) else CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun DualSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    } else {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            thumbContent = if (checked) {
                {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            } else {
                null
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.onAccent,
                checkedTrackColor = tokens.accent,
                checkedIconColor = tokens.accent,
                uncheckedTrackColor = tokens.cardHigh,
                uncheckedBorderColor = tokens.cardBorder,
            ),
        )
    }
}

@Composable
fun DualSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixSuperSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            title = title,
            summary = summary,
            enabled = enabled,
            leftAction = icon?.let { ic ->
                {
                    Box(modifier = Modifier.padding(end = 12.dp)) {
                        DualIconWell(icon = ic)
                    }
                }
            },
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { onCheckedChange(!checked) }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                DualIconWell(icon = icon)
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (enabled) tokens.onCanvas else tokens.onCanvasSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!summary.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            DualSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}

@Composable
fun DualArrowRow(
    title: String,
    summary: String? = null,
    trailingText: String? = null,
    trailingColor: Color = LocalAppTokens.current.onCanvasSecondary,
    icon: ImageVector? = null,
    showArrow: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX && showArrow) {
        MiuixSuperArrow(
            title = title,
            summary = summary,
            enabled = enabled,
            onClick = onClick,
            leftAction = icon?.let { ic ->
                {
                    Box(modifier = Modifier.padding(end = 12.dp)) {
                        DualIconWell(icon = ic)
                    }
                }
            },
            rightActions = {
                if (!trailingText.isNullOrBlank()) {
                    Text(
                        text = trailingText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = trailingColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(enabled = enabled, onClick = onClick)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                DualIconWell(icon = icon)
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (enabled) tokens.onCanvas else tokens.onCanvasSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!summary.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!trailingText.isNullOrBlank()) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = trailingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showArrow && onClick != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = tokens.onCanvasSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun DualDropdownRow(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    summary: String? = null,
    icon: ImageVector? = null,
) {
    val safeIndex = selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixSuperDropdown(
            items = items,
            selectedIndex = safeIndex,
            title = title,
            summary = summary,
            leftAction = icon?.let { ic ->
                {
                    Box(modifier = Modifier.padding(end = 12.dp)) {
                        DualIconWell(icon = ic)
                    }
                }
            },
            onSelectedIndexChange = onSelected,
        )
    } else {
        var expanded by remember { mutableStateOf(false) }
        val tokens = LocalAppTokens.current
        Box {
            DualArrowRow(
                title = title,
                summary = summary,
                trailingText = items.getOrNull(safeIndex).orEmpty(),
                trailingColor = tokens.accent,
                icon = icon,
                showArrow = true,
                onClick = { expanded = true },
            )
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                items.forEachIndexed { idx, label ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                fontWeight = if (idx == safeIndex) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        trailingIcon = if (idx == safeIndex) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else {
                            null
                        },
                        onClick = {
                            expanded = false
                            onSelected(idx)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun DualSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixTabRow(
            tabs = tabs,
            selectedTabIndex = selectedIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)),
            modifier = modifier.fillMaxWidth(),
            colors = MiuixTabRowDefaults.tabRowColors(
                backgroundColor = tokens.cardHigh,
                contentColor = tokens.onCanvasSecondary,
                selectedBackgroundColor = tokens.card,
                selectedContentColor = tokens.onCanvas,
            ),
            onTabSelected = onSelected,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(999.dp),
            color = tokens.cardHigh,
            border = BorderStroke(1.dp, tokens.cardBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                tabs.forEachIndexed { idx, label ->
                    val active = idx == selectedIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) tokens.card else Color.Transparent)
                            .clickable { onSelected(idx) }
                            .padding(vertical = 9.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (active) tokens.onCanvas else tokens.onCanvasSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DualPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixTextButton(
            text = text,
            onClick = onClick,
            modifier = modifier.heightIn(min = 46.dp),
            enabled = enabled,
            colors = MiuixButtonDefaults.textButtonColorsPrimary(),
            cornerRadius = 14.dp,
        )
    } else {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 46.dp),
            enabled = enabled,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.onAccent,
            ),
        ) {
            Text(text = text, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun DualTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixTextButton(
            text = text,
            onClick = onClick,
            modifier = modifier.heightIn(min = 42.dp),
            enabled = enabled,
            cornerRadius = 14.dp,
        )
    } else {
        FilledTonalButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 42.dp),
            enabled = enabled,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = tokens.accentContainer,
                contentColor = tokens.onAccentContainer,
            ),
        ) {
            Text(text = text, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun DualTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.fillMaxWidth(),
            label = placeholder,
            useLabelAsPlaceholder = true,
            singleLine = singleLine,
            insideMargin = DpSize(14.dp, 12.dp),
            cornerRadius = 14.dp,
            backgroundColor = tokens.cardHigh,
            leadingIcon = leadingIcon?.let { icon ->
                {
                    Box(modifier = Modifier.padding(start = 12.dp, end = 4.dp)) {
                        icon()
                    }
                }
            },
            trailingIcon = trailingIcon,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
        )
    } else {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.fillMaxWidth(),
            singleLine = singleLine,
            placeholder = {
                Text(
                    text = placeholder,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = tokens.onCanvasSecondary,
                )
            },
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = tokens.card,
                unfocusedContainerColor = tokens.card,
                focusedBorderColor = tokens.accent,
                unfocusedBorderColor = tokens.cardBorder,
            ),
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    leadingDotColor: Color? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (leadingDotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(leadingDotColor),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun FilterPillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) tokens.accentContainer else tokens.card,
        border = BorderStroke(1.dp, if (selected) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) tokens.onAccentContainer else tokens.onCanvasSecondary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
fun DualConfirmDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissText: String = "取消",
    confirmEnabled: Boolean = true,
    body: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, fontWeight = FontWeight.SemiBold) },
        text = body,
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(confirmText, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(dismissText)
            }
        },
    )
}
