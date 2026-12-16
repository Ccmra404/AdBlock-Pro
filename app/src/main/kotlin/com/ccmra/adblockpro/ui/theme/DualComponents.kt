package com.ccmra.adblockpro.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ccmra.adblockpro.ui.UiStyle
import java.text.NumberFormat
import java.util.Locale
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

/**
 * Tactile spring press scale matching the WebUI's `--motion-spring` active feedback.
 */
fun Modifier.springClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.975f,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pressScale",
    )
    this
        .scale(scale)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
}

/**
 * Editorial bold page title (`28.sp`) matching `webroot/style.css` `.heading h1`.
 */
@Composable
fun EditorialPageHeading(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    Column(
        modifier = modifier.padding(
            start = if (isMiuix) 6.dp else 2.dp,
            top = if (isMiuix) 6.dp else 2.dp,
            bottom = if (isMiuix) 8.dp else 6.dp,
        ),
    ) {
        Text(
            text = title,
            style = if (isMiuix) {
                MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Normal,
                    fontSize = 32.sp,
                    letterSpacing = (-0.2).sp,
                    lineHeight = 38.sp,
                )
            } else {
                MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    lineHeight = 34.sp,
                )
            },
            color = tokens.onCanvas,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.onCanvasSecondary,
            )
        }
    }
}

/**
 * Smooth rolling integer counter for Hero blocked count, total queries, and loaded rules.
 */
@Composable
fun AnimatedCounterText(
    targetValue: Long,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val clamped = targetValue.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val animated by animateIntAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "counter",
    )
    val fmt = remember { NumberFormat.getIntegerInstance(Locale.CHINA) }
    Text(
        text = fmt.format(animated),
        style = style.copy(fontFeatureSettings = "tnum"),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Breathing live pulse dot matching `webroot/style.css` `@keyframes hero-pulse`.
 */
@Composable
fun PulsingStatusDot(
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "pulse")
    val haloScale by infinite.animateFloat(
        initialValue = 1f,
        targetValue = if (active) 2.1f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "haloScale",
    )
    val haloAlpha by infinite.animateFloat(
        initialValue = if (active) 0.34f else 0f,
        targetValue = if (active) 0.08f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "haloAlpha",
    )
    Box(
        modifier = modifier.size(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (active) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .scale(haloScale)
                    .clip(CircleShape)
                    .background(color.copy(alpha = haloAlpha)),
            )
        }
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

/**
 * Watermark radar-shield emblem tucked in the bottom-right corner of the Hero card,
 * recreating `webroot/style.css` `.hero-symbol`.
 */
@Composable
fun HeroShieldWatermark(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w * 0.58f
        val cy = h * 0.62f
        val r = minOf(w, h) * 0.38f

        // Concentric subtle radar arcs matching WebUI .hero-symbol
        drawCircle(
            color = tint.copy(alpha = 0.055f),
            radius = r * 1.48f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.5.dp.toPx()),
        )
        drawCircle(
            color = tint.copy(alpha = 0.085f),
            radius = r * 1.12f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.5.dp.toPx()),
        )

        // Crisp outlined shield silhouette
        val sw = r * 0.56f
        val sh = r * 0.66f
        val shield = Path().apply {
            moveTo(cx, cy - sh)
            lineTo(cx + sw, cy - sh * 0.56f)
            lineTo(cx + sw, cy + sh * 0.06f)
            cubicTo(cx + sw, cy + sh * 0.55f, cx + sw * 0.36f, cy + sh * 0.86f, cx, cy + sh)
            cubicTo(cx - sw * 0.36f, cy + sh * 0.86f, cx - sw, cy + sh * 0.55f, cx - sw, cy + sh * 0.06f)
            lineTo(cx - sw, cy - sh * 0.56f)
            close()
        }
        drawPath(
            path = shield,
            color = tint.copy(alpha = 0.05f),
        )
        drawPath(
            path = shield,
            color = tint.copy(alpha = 0.13f),
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Centered checkmark inside the shield
        val check = Path().apply {
            moveTo(cx - sw * 0.38f, cy + sh * 0.02f)
            lineTo(cx - sw * 0.08f, cy + sh * 0.30f)
            lineTo(cx + sw * 0.44f, cy - sh * 0.24f)
        }
        drawPath(
            path = check,
            color = tint.copy(alpha = 0.15f),
            style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Luminous sheen card used by the Home Hero, Rules Summary, and Domain Observation Hero.
 * Recreates the exact radial highlight + diagonal sheen gradient of the original WebUI.
 */
@Composable
fun DualSheenCard(
    containerColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    insidePadding: PaddingValues = PaddingValues(20.dp),
    watermarkTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val style = LocalUiStyle.current
    val isDark = LocalIsDarkTheme.current
    if (style == UiStyle.MIUIX) {
        // Authentic HyperOS borderless smooth-corner MiuixCard
        MiuixCard(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = 18.dp,
            colors = MiuixCardDefaults.defaultColors(
                color = containerColor,
                contentColor = LocalAppTokens.current.onCanvas,
            ),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (watermarkTint != null) {
                    HeroShieldWatermark(
                        tint = watermarkTint,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(144.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(insidePadding),
                    content = content,
                )
            }
        }
        return
    }
    val shape = RoundedCornerShape(30.dp)
    val sheenAlpha = if (isDark) 0.08f else 0.42f

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = containerColor,
        contentColor = LocalAppTokens.current.onCanvas,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = if (isDark) 0.dp else 0.5.dp,
        tonalElevation = 0.dp,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (sheenAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = sheenAlpha),
                                    Color.White.copy(alpha = 0f),
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(720f, 520f),
                            ),
                        ),
                )
            }
            if (watermarkTint != null) {
                HeroShieldWatermark(
                    tint = watermarkTint,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(152.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(insidePadding),
                content = content,
            )
        }
    }
}

/**
 * Material 3 Expressive joined-card corner geometry (`24dp` outer, `6dp` inner join),
 * matching `webroot/style.css` `.m3-group > .m3-row`.
 */
fun m3JoinedShape(index: Int, count: Int, outer: Dp = 24.dp, inner: Dp = 6.dp): Shape = when {
    count <= 1 -> RoundedCornerShape(outer)
    index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
    index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
    else -> RoundedCornerShape(inner)
}

/**
 * Horizontal joined metric pair (`24dp` outer, `6dp` inner join) matching `webroot/style.css` `.metrics`.
 */
fun m3HorizontalJoinedShape(isLeft: Boolean, outer: Dp = 24.dp, inner: Dp = 6.dp): Shape =
    if (isLeft) RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
    else RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)

/**
 * Renders a group of rows in the authentic idiom of the active design system:
 * - **Material 3**: individual expressive joined cards separated by a `3.dp` gap (`24dp` outer / `6dp` inner).
 * - **澎湃 Miuix**: a single continuous-curve white Miuix card with subtle hairline dividers.
 */
@Composable
fun DualGroupedSection(
    items: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val style = LocalUiStyle.current
    val tokens = LocalAppTokens.current
    if (style == UiStyle.MIUIX) {
        DualCard(modifier = modifier) {
            items.forEachIndexed { idx, rowContent ->
                rowContent()
                if (idx < items.lastIndex) DualDivider()
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items.forEachIndexed { idx, rowContent ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = m3JoinedShape(idx, items.size),
                    color = tokens.card,
                    contentColor = tokens.onCanvas,
                    border = BorderStroke(1.dp, tokens.cardBorder),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp,
                ) {
                    rowContent()
                }
            }
        }
    }
}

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
            color = tokens.accent,
            modifier = modifier.padding(start = 6.dp, top = 10.dp, bottom = 6.dp),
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
    shape: Shape? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val style = LocalUiStyle.current
    if (style == UiStyle.MIUIX && shape == null) {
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
            shape = shape ?: RoundedCornerShape(cornerRadius),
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
    tint: Color = LocalAppTokens.current.accent,
    containerColor: Color = LocalAppTokens.current.iconWell,
    size: Dp = 38.dp,
) {
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    Box(
        modifier = Modifier
            .size(size)
            .clip(if (isMiuix) CircleShape else RoundedCornerShape(12.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (isMiuix) 19.dp else 20.dp),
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
                uncheckedBorderColor = tokens.onCanvasSecondary.copy(alpha = 0.45f),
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
            DualSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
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
    danger: Boolean = false,
    showArrow: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalAppTokens.current
    val iconTint = if (danger) tokens.onRedContainer else tokens.accent
    val iconBg = if (danger) tokens.redContainer else tokens.iconWell
    val titleColor = if (danger) tokens.red else if (enabled) tokens.onCanvas else tokens.onCanvasSecondary

    if (LocalUiStyle.current == UiStyle.MIUIX && showArrow && !danger) {
        MiuixSuperArrow(
            title = title,
            summary = summary,
            enabled = enabled,
            onClick = onClick,
            leftAction = icon?.let { ic ->
                {
                    Box(modifier = Modifier.padding(end = 12.dp)) {
                        DualIconWell(icon = ic, tint = iconTint, containerColor = iconBg)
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
                    if (onClick != null) Modifier.springClickable(enabled = enabled, pressedScale = 0.985f, onClick = onClick)
                    else Modifier,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                DualIconWell(icon = icon, tint = iconTint, containerColor = iconBg)
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = titleColor,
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
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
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
                            .springClickable(pressedScale = 0.96f) { onSelected(idx) }
                            .padding(vertical = 8.dp, horizontal = 8.dp),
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
            modifier = modifier.heightIn(min = 44.dp),
            enabled = enabled,
            colors = MiuixButtonDefaults.textButtonColorsPrimary(),
            cornerRadius = 14.dp,
        )
    } else {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 44.dp),
            enabled = enabled,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.onAccent,
                disabledContainerColor = tokens.cardHigh,
                disabledContentColor = tokens.onCanvasSecondary.copy(alpha = 0.6f),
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
                containerColor = tokens.card,
                contentColor = tokens.onCanvas,
            ),
        ) {
            Text(text = text, fontWeight = FontWeight.SemiBold)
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
            insideMargin = DpSize(14.dp, 11.dp),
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
    pulsing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = if (LocalUiStyle.current == UiStyle.MIUIX) RoundedCornerShape(10.dp) else RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingDotColor != null) {
            if (pulsing) {
                PulsingStatusDot(color = leadingDotColor, active = true)
            } else {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(leadingDotColor),
                )
            }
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
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val shape = if (isMiuix) RoundedCornerShape(10.dp) else RoundedCornerShape(999.dp)
    Surface(
        modifier = modifier
            .clip(shape)
            .springClickable(pressedScale = 0.95f, onClick = onClick),
        shape = shape,
        color = if (selected) tokens.accentContainer else if (isMiuix) tokens.cardHigh else tokens.card,
        border = if (isMiuix) null else BorderStroke(1.dp, if (selected) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) {
                if (isMiuix) tokens.accent else tokens.onAccentContainer
            } else {
                tokens.onCanvasSecondary
            },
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
