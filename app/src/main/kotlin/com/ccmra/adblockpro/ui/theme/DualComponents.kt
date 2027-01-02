package com.ccmra.adblockpro.ui.theme

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ccmra.adblockpro.ui.UiStyle
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixLinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ListPopup as MiuixListPopup
import top.yukonga.miuix.kmp.basic.ListPopupColumn as MiuixListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider as MiuixPopupPositionProvider
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.extra.SuperArrow as MiuixSuperArrow
import top.yukonga.miuix.kmp.extra.SuperBottomSheet as MiuixSuperBottomSheet
import top.yukonga.miuix.kmp.extra.SuperDialog as MiuixSuperDialog
import top.yukonga.miuix.kmp.extra.SuperSwitch as MiuixSuperSwitch

val LocalModalSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * Counts currently composed modal dialogs/sheets so the host can keep the bottom navigation
 * hidden while any modal owns the screen. Dialog windows receive their own IME insets, so the
 * host Activity's WindowInsets.ime may stay 0 while a dialog text field opens the keyboard.
 */
@Stable
class ModalPresenceState {
    private var openCount = 0
    private val openState = mutableStateOf(false)

    val isOpen: Boolean get() = openState.value

    fun acquire() {
        openCount += 1
        openState.value = true
    }

    fun release() {
        if (openCount <= 0) return
        openCount -= 1
        openState.value = openCount > 0
    }
}

val LocalModalPresence = staticCompositionLocalOf<ModalPresenceState?> { null }

@Composable
fun ModalPresenceEffect() {
    val presence = LocalModalPresence.current
    DisposableEffect(presence) {
        presence?.acquire()
        onDispose { presence?.release() }
    }
}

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
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pressScale",
    )
    this
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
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
    // Both Miuix and Material 3 now render a clean single-layer TopAppBar (brand on Home,
    // page title on sub-tabs), so only render this block when an explicit subtitle is supplied.
    if (subtitle.isNullOrBlank()) return
    Column(
        modifier = modifier.padding(
            start = if (isMiuix) 6.dp else 2.dp,
            top = 0.dp,
            bottom = 4.dp,
        ),
    ) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.onCanvasSecondary,
        )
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
 * Crisp live status dot with a subtle static halo (zero infinite Choreographer wakeups so
 * LTPO OLED displays can drop cleanly to low-Hz idle power saving).
 */
@Composable
fun PulsingStatusDot(
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val showHalo = active && LocalUiStyle.current == UiStyle.MIUIX
    Box(
        modifier = modifier.size(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (showHalo) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.22f)),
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

enum class HeroCrestKind {
    SHIELD,
    GLOBE,
    POWER,
    ACTIVITY,
    INFO,
}

/**
 * Watermark radar crest tucked in the bottom-right corner of the Hero card,
 * recreating all 5 `webroot/app.js` `heroCrest(kind)` states (`shield`, `globe`, `power`, `activity`, `info`).
 */
@Composable
fun HeroShieldWatermark(
    tint: Color,
    kind: HeroCrestKind = HeroCrestKind.SHIELD,
    @Suppress("UNUSED_PARAMETER") pulsing: Boolean = false,
    isDark: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val dashAlpha = if (isDark) 0.09f else 0.06f
    val innerRingAlpha = if (isDark) 0.12f else 0.08f
    val crestAlpha = if (isDark) 0.18f else 0.12f
    val crestFillAlpha = if (isDark) 0.07f else 0.045f
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w * 0.56f
        val cy = h * 0.58f
        val r = minOf(w, h) * 0.30f

        // Serene concentric radar arcs matching WebUI heroCrest proportions.
        drawCircle(
            color = tint.copy(alpha = dashAlpha),
            radius = r * 1.48f,
            center = Offset(cx, cy),
            style = Stroke(
                width = 1.3.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx())),
                cap = StrokeCap.Round,
            ),
        )
        drawCircle(
            color = tint.copy(alpha = innerRingAlpha),
            radius = r * 1.10f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.3.dp.toPx()),
        )

        val strokeStyle = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            HeroCrestKind.SHIELD -> {
                val sw = r * 0.52f
                val sh = r * 0.62f
                val shield = Path().apply {
                    moveTo(cx, cy - sh)
                    lineTo(cx + sw, cy - sh * 0.56f)
                    lineTo(cx + sw, cy + sh * 0.06f)
                    cubicTo(cx + sw, cy + sh * 0.55f, cx + sw * 0.36f, cy + sh * 0.86f, cx, cy + sh)
                    cubicTo(cx - sw * 0.36f, cy + sh * 0.86f, cx - sw, cy + sh * 0.55f, cx - sw, cy + sh * 0.06f)
                    lineTo(cx - sw, cy - sh * 0.56f)
                    close()
                }
                drawPath(path = shield, color = tint.copy(alpha = crestFillAlpha))
                drawPath(path = shield, color = tint.copy(alpha = crestAlpha), style = strokeStyle)

                val check = Path().apply {
                    moveTo(cx - sw * 0.36f, cy + sh * 0.02f)
                    lineTo(cx - sw * 0.08f, cy + sh * 0.28f)
                    lineTo(cx + sw * 0.42f, cy - sh * 0.22f)
                }
                drawPath(
                    path = check,
                    color = tint.copy(alpha = crestAlpha),
                    style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            HeroCrestKind.GLOBE -> {
                val gr = r * 0.62f
                drawCircle(color = tint.copy(alpha = 0.05f), radius = gr, center = Offset(cx, cy))
                drawCircle(color = tint.copy(alpha = 0.15f), radius = gr, center = Offset(cx, cy), style = strokeStyle)
                drawLine(
                    color = tint.copy(alpha = 0.14f),
                    start = Offset(cx - gr, cy),
                    end = Offset(cx + gr, cy),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                val meridian = Path().apply {
                    moveTo(cx, cy - gr)
                    cubicTo(cx + gr * 0.52f, cy - gr * 0.45f, cx + gr * 0.52f, cy + gr * 0.45f, cx, cy + gr)
                    cubicTo(cx - gr * 0.52f, cy + gr * 0.45f, cx - gr * 0.52f, cy - gr * 0.45f, cx, cy - gr)
                }
                drawPath(path = meridian, color = tint.copy(alpha = 0.14f), style = strokeStyle)
            }
            HeroCrestKind.POWER -> {
                val pr = r * 0.56f
                drawArc(
                    color = tint.copy(alpha = 0.16f),
                    startAngle = -52f,
                    sweepAngle = 284f,
                    useCenter = false,
                    topLeft = Offset(cx - pr, cy - pr),
                    size = androidx.compose.ui.geometry.Size(pr * 2f, pr * 2f),
                    style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round),
                )
                drawLine(
                    color = tint.copy(alpha = 0.18f),
                    start = Offset(cx, cy - pr * 1.15f),
                    end = Offset(cx, cy - pr * 0.10f),
                    strokeWidth = 2.0.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            HeroCrestKind.ACTIVITY -> {
                val aw = r * 0.68f
                val ah = r * 0.52f
                val pulse = Path().apply {
                    moveTo(cx - aw, cy)
                    lineTo(cx - aw * 0.42f, cy)
                    lineTo(cx - aw * 0.16f, cy - ah)
                    lineTo(cx + aw * 0.18f, cy + ah * 0.92f)
                    lineTo(cx + aw * 0.44f, cy)
                    lineTo(cx + aw, cy)
                }
                drawPath(path = pulse, color = tint.copy(alpha = 0.17f), style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            HeroCrestKind.INFO -> {
                val ir = r * 0.58f
                drawCircle(color = tint.copy(alpha = 0.05f), radius = ir, center = Offset(cx, cy))
                drawCircle(color = tint.copy(alpha = 0.15f), radius = ir, center = Offset(cx, cy), style = strokeStyle)
                drawLine(
                    color = tint.copy(alpha = 0.16f),
                    start = Offset(cx, cy - ir * 0.05f),
                    end = Offset(cx, cy + ir * 0.42f),
                    strokeWidth = 2.0.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(color = tint.copy(alpha = 0.18f), radius = 1.6.dp.toPx(), center = Offset(cx, cy - ir * 0.34f))
            }
        }
    }
}

internal fun computeSquircleGeometry(width: Float, height: Float, radiusPx: Float): Pair<Float, Float> {
    if (width <= 0f || height <= 0f || radiusPx <= 0f) return 0f to 0f
    val ext = (radiusPx * 1.25f).coerceAtMost(minOf(width, height) * 0.5f)
    return if (ext <= 0.5f) (0f to 0f) else (ext to (ext * 0.26f))
}

/**
 * HyperOS 4 G2-continuous superellipse (squircle) corner geometry: starts curving
 * smoothly 25% earlier than a circular arc while keeping a fuller corner crown.
 */
data class SquircleShape(val cornerRadius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return Outline.Generic(Path())
        val rPx = with(density) { cornerRadius.toPx() }.coerceAtLeast(0f)
        val (ext, handle) = computeSquircleGeometry(w, h, rPx)
        if (ext <= 0f) {
            return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, w, h))
        }
        val path = Path().apply {
            moveTo(ext, 0f)
            lineTo(w - ext, 0f)
            cubicTo(w - handle, 0f, w, handle, w, ext)
            lineTo(w, h - ext)
            cubicTo(w, h - handle, w - handle, h, w - ext, h)
            lineTo(ext, h)
            cubicTo(handle, h, 0f, h - handle, 0f, h - ext)
            lineTo(0f, ext)
            cubicTo(0f, handle, handle, 0f, ext, 0f)
            close()
        }
        return Outline.Generic(path)
    }
}

@Composable
fun dualSurfaceShape(cornerRadius: Dp): Shape =
    if (LocalUiStyle.current == UiStyle.MIUIX) SquircleShape(cornerRadius) else RoundedCornerShape(cornerRadius)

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
    watermarkKind: HeroCrestKind = HeroCrestKind.SHIELD,
    pulsing: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val style = LocalUiStyle.current
    val isDark = LocalIsDarkTheme.current
    val animatedBg by animateColorAsState(
        targetValue = containerColor,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "sheenBg",
    )
    val animatedBorder by animateColorAsState(
        targetValue = borderColor,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "sheenBorder",
    )
    if (style == UiStyle.MIUIX) {
        // Refined 30dp Hero card harmonized with the porcelain card family, subtle pearlescent
        // diagonal sheen, crisp hairline border, and serene static radar shield crest.
        val tokens = LocalAppTokens.current
        val subtleBorder = if (borderColor != Color.Transparent) {
            BorderStroke(1.dp, animatedBorder)
        } else if (isDark) {
            BorderStroke(
                0.75.dp,
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.06f)),
                ),
            )
        } else {
            BorderStroke(0.75.dp, Color.Black.copy(alpha = 0.06f))
        }
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = SquircleShape(30.dp),
            color = animatedBg,
            contentColor = tokens.onCanvas,
            border = subtleBorder,
            shadowElevation = if (isDark) 0.dp else 1.dp,
            tonalElevation = 0.dp,
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Dual-layer specular lighting matching WebUI `.hero` (radial glow + diagonal sheen).
                Canvas(modifier = Modifier.matchParentSize()) {
                    if (size.width <= 0f || size.height <= 0f) return@Canvas
                    if (isDark) {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(Color.White.copy(alpha = 0.095f), Color.Transparent),
                                center = Offset(size.width * 0.12f, size.height * 0.06f),
                                radius = maxOf(size.width, size.height) * 0.72f,
                            ),
                        )
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.085f),
                                    Color.White.copy(alpha = 0.02f),
                                    Color.Transparent,
                                ),
                                start = Offset.Zero,
                                end = Offset(size.width * 0.85f, size.height * 0.90f),
                            ),
                        )
                    } else {
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.85f),
                                    tokens.accent.copy(alpha = 0.032f),
                                ),
                                start = Offset.Zero,
                                end = Offset(size.width * 0.85f, size.height * 0.90f),
                            ),
                        )
                    }
                }
                if (watermarkTint != null) {
                    HeroShieldWatermark(
                        tint = watermarkTint,
                        kind = watermarkKind,
                        pulsing = pulsing,
                        isDark = isDark,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 18.dp, y = 22.dp)
                            .size(148.dp),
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
    // Pure AOSP Material 3 Expressive tonal block: zero watermark, zero ripple, zero border.
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = animatedBg,
        contentColor = LocalAppTokens.current.onCanvas,
        border = if (borderColor == Color.Transparent) null else BorderStroke(1.dp, animatedBorder),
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

/**
 * Material 3 Expressive joined-card corner geometry (`20dp` outer, `5dp` inner join),
 * matching KernelSU Material 3 Expressive segmented settings groups.
 */
fun m3JoinedShape(index: Int, count: Int, outer: Dp = 20.dp, inner: Dp = 5.dp): Shape = when {
    count <= 1 -> RoundedCornerShape(outer)
    index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
    index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
    else -> RoundedCornerShape(inner)
}

/**
 * Horizontal joined metric pair (`20dp` outer, `5dp` inner join).
 */
fun m3HorizontalJoinedShape(isLeft: Boolean, outer: Dp = 20.dp, inner: Dp = 5.dp): Shape =
    if (isLeft) RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
    else RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer)

/**
 * Renders a group of rows in the authentic idiom of the active design system:
 * - **澎湃 Miuix**: single borderless pure-white card (`19dp`), zero inner dividers.
 * - **Material 3**: individual expressive joined cards separated by a `2.5.dp` gap (`20dp` outer / `5dp` inner, borderless).
 */
@Composable
fun DualGroupedSection(
    items: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
    dividerStartInset: Dp = 64.dp,
) {
    if (items.isEmpty()) return
    val style = LocalUiStyle.current
    val tokens = LocalAppTokens.current
    if (style == UiStyle.MIUIX) {
        DualCard(modifier = modifier, cornerRadius = 24.dp) {
            items.forEachIndexed { idx, rowContent ->
                rowContent()
                if (idx < items.lastIndex) {
                    MiuixHorizontalDivider(
                        modifier = Modifier.padding(start = dividerStartInset, end = 18.dp),
                        thickness = 0.5.dp,
                        color = tokens.divider,
                    )
                }
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.5.dp),
        ) {
            items.forEachIndexed { idx, rowContent ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = m3JoinedShape(idx, items.size),
                    color = tokens.card,
                    contentColor = tokens.onCanvas,
                    border = null,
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
    cornerRadius: Dp = if (LocalUiStyle.current == UiStyle.MIUIX) 24.dp else 20.dp,
    shape: Shape? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val style = LocalUiStyle.current
    val resolvedShape = shape ?: dualSurfaceShape(cornerRadius)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = resolvedShape,
        color = containerColor,
        contentColor = LocalAppTokens.current.onCanvas,
        border = if (borderColor == Color.Transparent) null else BorderStroke(if (style == UiStyle.MIUIX) 0.75.dp else 1.dp, borderColor),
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
    size: Dp = 36.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(dualSurfaceShape(12.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(19.dp),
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
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.onCanvasSecondary,
                    modifier = Modifier.size(21.dp),
                )
                Spacer(Modifier.width(15.dp))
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
    trailingBadge: String? = null,
    trailingBadgeContainer: Color = Color.Unspecified,
    trailingBadgeContent: Color = Color.Unspecified,
    icon: ImageVector? = null,
    danger: Boolean = false,
    showArrow: Boolean = true,
    dropdownIndicator: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val iconTint = if (danger) tokens.red else if (isMiuix) tokens.accent else tokens.onCanvasSecondary
    val iconBg = if (danger) tokens.redContainer else tokens.iconWell
    val titleColor = if (danger) tokens.red else if (enabled) tokens.onCanvas else tokens.onCanvasSecondary

    if (isMiuix && showArrow && !danger && !dropdownIndicator) {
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
                if (!trailingBadge.isNullOrBlank()) {
                    StatusPill(
                        text = trailingBadge,
                        containerColor = if (trailingBadgeContainer == Color.Unspecified) tokens.redContainer else trailingBadgeContainer,
                        contentColor = if (trailingBadgeContent == Color.Unspecified) tokens.onRedContainer else trailingBadgeContent,
                    )
                } else if (!trailingText.isNullOrBlank()) {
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
                .padding(horizontal = 16.dp, vertical = if (isMiuix) 14.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                if (isMiuix) {
                    DualIconWell(icon = icon, tint = iconTint, containerColor = iconBg)
                    Spacer(Modifier.width(12.dp))
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(21.dp),
                    )
                    Spacer(Modifier.width(15.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = titleColor,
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
            if (!trailingBadge.isNullOrBlank()) {
                Spacer(Modifier.width(10.dp))
                StatusPill(
                    text = trailingBadge,
                    containerColor = if (trailingBadgeContainer == Color.Unspecified) tokens.redContainer else trailingBadgeContainer,
                    contentColor = if (trailingBadgeContent == Color.Unspecified) tokens.onRedContainer else trailingBadgeContent,
                )
            } else if (!trailingText.isNullOrBlank()) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (!isMiuix && dropdownIndicator) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = trailingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isMiuix && dropdownIndicator && onClick != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.UnfoldMore,
                    contentDescription = null,
                    tint = tokens.onCanvasSecondary.copy(alpha = 0.8f),
                    modifier = Modifier.size(18.dp),
                )
            } else if (showArrow && onClick != null && !(dropdownIndicator && !isMiuix)) {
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
    var expanded by remember { mutableStateOf(false) }
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    Box(modifier = Modifier.fillMaxWidth()) {
        DualArrowRow(
            title = title,
            summary = summary,
            trailingText = items.getOrNull(safeIndex).orEmpty(),
            trailingColor = if (isMiuix) tokens.onCanvasSecondary else tokens.accent,
            icon = icon,
            showArrow = true,
            dropdownIndicator = true,
            onClick = { expanded = true },
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp),
        ) {
            DualPopupMenu(
                expanded = expanded,
                onDismiss = { expanded = false },
                alignEnd = true,
                items = items.mapIndexed { idx, label ->
                    DualMenuOption(
                        label = label,
                        selected = idx == safeIndex,
                        onClick = { onSelected(idx) },
                    )
                },
            )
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
    if (tabs.isEmpty()) return
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val isDark = LocalIsDarkTheme.current
    val outerShape = if (isMiuix) SquircleShape(14.dp) else CircleShape
    val innerShape = if (isMiuix) SquircleShape(11.dp) else CircleShape
    val activeBg = when {
        !isMiuix -> tokens.accentContainer
        isDark -> Color(0xFF3A3C44)
        else -> tokens.card
    }
    val activeFg = if (!isMiuix) tokens.onAccentContainer else tokens.onCanvas

    val trackBg = when {
        !isMiuix -> tokens.cardHigh
        isDark -> Color(0xFF101114)
        else -> Color.Black.copy(alpha = 0.055f)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = outerShape,
        color = trackBg,
        border = if (isMiuix && isDark) BorderStroke(0.5.dp, Color.White.copy(alpha = 0.06f)) else null,
    ) {
        val count = tabs.size
        val safeIdx = selectedIndex.coerceIn(0, count - 1)
        val animatedIndexState = animateFloatAsState(
            targetValue = safeIdx.toFloat(),
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 520f),
            label = "segIndicatorIndex",
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp)
                .height(IntrinsicSize.Min),
        ) {
            // Slide purely in graphicsLayer (draw phase) to avoid recomposition/relayout per frame.
            Box(
                modifier = Modifier
                    .fillMaxWidth(1f / count)
                    .fillMaxHeight()
                    .graphicsLayer { translationX = size.width * animatedIndexState.value }
                    .clip(innerShape)
                    .background(activeBg),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { idx, label ->
                    val active = idx == safeIdx
                    val labelColor by animateColorAsState(
                        targetValue = if (active) activeFg else tokens.onCanvasSecondary,
                        animationSpec = tween(150),
                        label = "segTextColor",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(innerShape)
                            .springClickable(pressedScale = 0.96f) { onSelected(idx) }
                            .padding(vertical = 8.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = labelColor,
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
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val tokens = LocalAppTokens.current
    val isDark = LocalIsDarkTheme.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        val bg = when {
            enabled -> tokens.accent
            isDark -> Color(0xFF3B3E47)
            else -> tokens.cardHigh
        }
        val fg = when {
            enabled -> tokens.onAccent
            isDark -> Color(0xFFC2C6D0)
            else -> tokens.onCanvasSecondary
        }
        Surface(
            modifier = modifier
                .heightIn(min = 44.dp)
                .semantics { role = Role.Button }
                .clip(SquircleShape(14.dp))
                .springClickable(enabled = enabled, pressedScale = 0.97f, onClick = onClick),
            shape = SquircleShape(14.dp),
            color = bg,
            border = if (!enabled && isDark) BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f)) else null,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                if (leadingIcon != null) {
                    Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (trailingIcon != null) {
                    Icon(trailingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                }
            }
        }
    } else {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 44.dp),
            enabled = enabled,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.onAccent,
                disabledContainerColor = tokens.cardHigh,
                disabledContentColor = tokens.onCanvasSecondary,
            ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                if (leadingIcon != null) {
                    Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Text(text = text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (trailingIcon != null) {
                    Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
fun DualTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color? = null,
    contentColor: Color? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val tokens = LocalAppTokens.current
    val hasIcon = leadingIcon != null || trailingIcon != null
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        if (containerColor != null || contentColor != null || hasIcon) {
            val baseBg = containerColor ?: tokens.cardHigh
            val baseFg = contentColor ?: tokens.onCanvas
            val fg = if (enabled) baseFg else tokens.onCanvasSecondary.copy(alpha = 0.55f)
            Surface(
                modifier = modifier
                    .heightIn(min = 44.dp)
                    .semantics { role = Role.Button }
                    .clip(SquircleShape(14.dp))
                    .springClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick),
                shape = SquircleShape(14.dp),
                color = if (enabled) baseBg else baseBg.copy(alpha = 0.5f),
                border = null,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                ) {
                    if (leadingIcon != null) {
                        Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (trailingIcon != null) {
                        Icon(trailingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                    }
                }
            }
        } else {
            MiuixTextButton(
                text = text,
                onClick = onClick,
                modifier = modifier.heightIn(min = 44.dp),
                enabled = enabled,
                cornerRadius = 14.dp,
            )
        }
    } else {
        val bg = containerColor ?: tokens.cardHigh
        val fg = contentColor ?: tokens.onCanvas
        FilledTonalButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 44.dp),
            enabled = enabled,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = bg,
                contentColor = fg,
                disabledContainerColor = bg.copy(alpha = 0.5f),
                disabledContentColor = tokens.onCanvasSecondary.copy(alpha = 0.55f),
            ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                if (leadingIcon != null) {
                    Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Text(text = text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (trailingIcon != null) {
                    Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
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
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val tokens = LocalAppTokens.current
    val inputTextStyle = MaterialTheme.typography.bodyMedium.copy(
        color = if (enabled) tokens.onCanvas else tokens.onCanvasSecondary,
    )
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        val isDark = LocalIsDarkTheme.current
        val fieldMod = if (isDark) {
            modifier
                .fillMaxWidth()
                .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
        } else {
            modifier.fillMaxWidth()
        }
        MiuixTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldMod,
            label = placeholder,
            labelColor = tokens.onCanvasSecondary,
            borderColor = tokens.accent,
            useLabelAsPlaceholder = true,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = inputTextStyle,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            insideMargin = DpSize(14.dp, 11.dp),
            cornerRadius = 14.dp,
            backgroundColor = if (isDark) Color(0xFF111216) else tokens.cardHigh,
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
            enabled = enabled,
            readOnly = readOnly,
            textStyle = inputTextStyle,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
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
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = tokens.onCanvas,
                unfocusedTextColor = tokens.onCanvas,
                disabledTextColor = tokens.onCanvasSecondary,
                focusedContainerColor = tokens.cardHigh,
                unfocusedContainerColor = tokens.cardHigh,
                disabledContainerColor = tokens.cardHigh.copy(alpha = 0.65f),
                focusedBorderColor = tokens.accent,
                unfocusedBorderColor = tokens.onCanvasSecondary.copy(alpha = 0.28f),
                disabledBorderColor = tokens.onCanvasSecondary.copy(alpha = 0.14f),
                focusedPlaceholderColor = tokens.onCanvasSecondary,
                unfocusedPlaceholderColor = tokens.onCanvasSecondary,
                disabledPlaceholderColor = tokens.onCanvasSecondary,
                cursorColor = tokens.accent,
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
    val pillShape = if (LocalUiStyle.current == UiStyle.MIUIX) RoundedCornerShape(10.dp) else CircleShape
    Row(
        modifier = modifier
            .clip(pillShape)
            .background(containerColor)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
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
    enabled: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val shape = if (isMiuix) RoundedCornerShape(10.dp) else CircleShape
    val bg = when {
        !enabled -> if (isMiuix) tokens.cardHigh.copy(alpha = 0.55f) else tokens.card.copy(alpha = 0.55f)
        selected -> tokens.accentContainer
        isMiuix -> tokens.cardHigh
        else -> tokens.card
    }
    val fg = when {
        !enabled -> tokens.onCanvasSecondary.copy(alpha = 0.45f)
        selected -> if (isMiuix) tokens.accent else tokens.onAccentContainer
        else -> tokens.onCanvasSecondary
    }
    val animatedBg by animateColorAsState(bg, tween(160), label = "pillBg")
    val animatedFg by animateColorAsState(fg, tween(160), label = "pillFg")
    Surface(
        modifier = modifier
            .clip(shape)
            .springClickable(enabled = enabled, pressedScale = 0.95f, onClick = onClick),
        shape = shape,
        color = animatedBg,
        border = if (isMiuix) null else BorderStroke(
            1.dp,
            if (selected && enabled) tokens.accent.copy(alpha = 0.25f) else tokens.cardBorder,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = animatedFg,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

data class DualMenuOption(
    val label: String,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Dual-style anchored popup menu:
 * - **澎湃 Miuix**: Authentic native `MiuixListPopup` with HyperOS spring scale-in & dim backdrop.
 * - **Material 3**: Right-aligned rounded `16dp` M3 `DropdownMenu`.
 */
@Composable
fun DualPopupMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    items: List<DualMenuOption>,
    alignEnd: Boolean = true,
) {
    val tokens = LocalAppTokens.current
    val scaledDensity = LocalDensity.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        val showState = remember { mutableStateOf(expanded) }
        LaunchedEffect(expanded) { showState.value = expanded }
        MiuixListPopup(
            show = showState,
            alignment = if (alignEnd) MiuixPopupPositionProvider.Align.Right else MiuixPopupPositionProvider.Align.Left,
            minWidth = 124.dp,
            onDismissRequest = {
                showState.value = false
                onDismiss()
            },
        ) {
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                MiuixListPopupColumn {
                    Column(
                        modifier = Modifier
                            .width(IntrinsicSize.Max)
                            .widthIn(min = 124.dp, max = 216.dp),
                    ) {
                        items.forEachIndexed { idx, item ->
                            val fg = when {
                                item.danger -> tokens.red
                                item.selected -> tokens.accent
                                else -> tokens.onCanvas
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (item.selected) tokens.accentContainer.copy(alpha = 0.55f) else Color.Transparent)
                                    .clickable {
                                        showState.value = false
                                        onDismiss()
                                        item.onClick()
                                    }
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = fg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.selected) {
                                    Spacer(Modifier.width(14.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = tokens.accent,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                            if (idx < items.lastIndex) {
                                MiuixHorizontalDivider(thickness = 0.5.dp, color = tokens.divider)
                            }
                        }
                    }
                }
            }
        }
    } else {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(16.dp),
            containerColor = tokens.card,
            tonalElevation = 4.dp,
            offset = DpOffset(0.dp, 4.dp),
        ) {
            // Re-provide scaledDensity because Android Popup creates a new window that resets LocalDensity.
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                items.forEach { item ->
                    val fg = when {
                        item.danger -> tokens.red
                        item.selected -> tokens.accent
                        else -> tokens.onCanvas
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = fg,
                            )
                        },
                        trailingIcon = if (item.selected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = tokens.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            onDismiss()
                            item.onClick()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun DualCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        val tokens = LocalAppTokens.current
        val fill = when {
            checked && enabled -> tokens.accent
            checked -> tokens.accent.copy(alpha = 0.45f)
            else -> Color.Transparent
        }
        val stroke = if (enabled) tokens.onCanvasSecondary.copy(alpha = 0.72f) else tokens.onCanvasSecondary.copy(alpha = 0.32f)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .toggleable(
                    value = checked,
                    onValueChange = onCheckedChange,
                    enabled = enabled,
                    role = Role.Checkbox,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .then(if (checked) Modifier else Modifier.border(1.5.dp, stroke, CircleShape)),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = tokens.onAccent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    } else {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
fun DualLinearProgress(modifier: Modifier = Modifier) {
    val tokens = LocalAppTokens.current
    if (LocalUiStyle.current == UiStyle.MIUIX) {
        MiuixLinearProgressIndicator(
            progress = null,
            modifier = modifier.fillMaxWidth(),
        )
    } else {
        LinearProgressIndicator(
            modifier = modifier.fillMaxWidth(),
            color = tokens.accent,
            trackColor = tokens.cardHigh,
        )
    }
}

/**
 * Non-blocking local loading placeholder with a compact progress indicator and
 * soft pulsing skeleton bars. Use only for initial empty-state loads so cached
 * lists never flash blank during refresh.
 */
@Composable
fun DualLoadingCard(
    message: String,
    subtitle: String? = null,
    skeletonLines: Int = 2,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAppTokens.current
    val transition = rememberInfiniteTransition(label = "abp_loading_pulse")
    val pulseState = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "abp_loading_alpha",
    )
    DualCard(
        modifier = modifier,
        insidePadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = tokens.accent,
                trackColor = tokens.cardHigh,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = tokens.onCanvas,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onCanvasSecondary,
                    )
                }
            }
        }
        if (skeletonLines > 0) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(skeletonLines.coerceAtMost(3)) { idx ->
                    val widthFraction = when (idx) {
                        0 -> 0.88f
                        1 -> 0.64f
                        else -> 0.76f
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(widthFraction)
                            .height(10.dp)
                            .graphicsLayer { alpha = pulseState.value }
                            .background(
                                color = tokens.cardHigh,
                                shape = RoundedCornerShape(6.dp),
                            ),
                    )
                }
            }
        }
    }
}

/**
 * Dual-style confirmation / info dialog:
 * - **澎湃 Miuix**: Native HyperOS bottom-docked `SuperDialog` with equal dual `MiuixTextButton` bar.
 * - **Material 3**: Centered `24dp` rounded M3 `AlertDialog`.
 */
@Composable
fun DualConfirmDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissText: String? = "取消",
    confirmEnabled: Boolean = true,
    dismissable: Boolean = true,
    body: @Composable () -> Unit,
) {
    val tokens = LocalAppTokens.current
    val scaledDensity = LocalDensity.current
    val modalSnackbar = LocalModalSnackbarHostState.current
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
    val effectiveMaxWidth = if (LocalConfiguration.current.screenWidthDp >= 600) 520.dp else 380.dp
    val scope = rememberCoroutineScope()
    var dismissing by remember { mutableStateOf(false) }
    ModalPresenceEffect()

    if (LocalUiStyle.current == UiStyle.MIUIX) {
        // Start false so Miuix SuperDialog runs its native enter spring; play exit before unmount.
        val show = remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { show.value = true }
        val requestDismiss: () -> Unit = {
            if (dismissable && !dismissing) {
                dismissing = true
                show.value = false
                scope.launch {
                    delay(200L)
                    onDismiss()
                }
            }
        }
        // Keep the density override outside SuperDialog so its title bar and body share one scale.
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            MiuixSuperDialog(
                title = title,
                show = show,
                modifier = Modifier
                    .heightIn(max = maxDialogHeight)
                    .imePadding(),
                onDismissRequest = {
                    if (dismissable) requestDismiss() else show.value = true
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Callers (LogsScreen / diagnose / SharedRulesDialog) own verticalScroll or
                    // LazyColumn inside body, so bound the slot with weight instead of nesting a
                    // second scroll container here.
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        body()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!dismissText.isNullOrBlank()) {
                            MiuixTextButton(
                                text = dismissText,
                                onClick = requestDismiss,
                                enabled = dismissable && !dismissing,
                                modifier = Modifier.weight(1f),
                                cornerRadius = 14.dp,
                            )
                        }
                        MiuixTextButton(
                            text = confirmText,
                            onClick = { if (!dismissing) onConfirm() },
                            enabled = confirmEnabled && !dismissing,
                            colors = MiuixButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                            cornerRadius = 14.dp,
                        )
                    }
                    if (modalSnackbar != null) {
                        SnackbarHost(
                            hostState = modalSnackbar,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        // Preempt MiuixSuperDialog's unconditional PredictiveBackHandler when dismissal is locked.
        BackHandler(enabled = !dismissable) {}
    } else {
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { visible = true }
        val requestDismiss: () -> Unit = {
            if (dismissable && !dismissing) {
                dismissing = true
                visible = false
                scope.launch {
                    delay(140L)
                    onDismiss()
                }
            }
        }
        Dialog(
            onDismissRequest = requestDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = dismissable,
                dismissOnClickOutside = dismissable,
            ),
        ) {
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                AnimatedVisibility(
                    visible = visible,
                    modifier = Modifier.imePadding(),
                    enter = fadeIn(tween(180)) + scaleIn(
                        animationSpec = tween(200, easing = FastOutSlowInEasing),
                        initialScale = 0.93f,
                    ),
                    exit = fadeOut(tween(130)) + scaleOut(
                        animationSpec = tween(130),
                        targetScale = 0.95f,
                    ),
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth(0.88f)
                            .widthIn(max = effectiveMaxWidth)
                            .heightIn(max = maxDialogHeight),
                        shape = RoundedCornerShape(28.dp),
                        color = tokens.card,
                        border = null,
                        shadowElevation = 6.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvas,
                            )
                            // Body callers already contain verticalScroll/LazyColumn; keep the slot
                            // bounded with weight to avoid nested-scroll IllegalStateException.
                            Box(modifier = Modifier.weight(1f, fill = false)) {
                                body()
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!dismissText.isNullOrBlank()) {
                                    TextButton(onClick = requestDismiss, enabled = dismissable && !dismissing) {
                                        Text(
                                            text = dismissText,
                                            color = if (dismissable && !dismissing) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.45f),
                                        )
                                    }
                                }
                                TextButton(onClick = { if (!dismissing) onConfirm() }, enabled = confirmEnabled && !dismissing) {
                                    Text(
                                        text = confirmText,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (confirmEnabled && !dismissing) tokens.accent else tokens.onCanvasSecondary.copy(alpha = 0.45f),
                                    )
                                }
                            }
                            if (modalSnackbar != null) {
                                SnackbarHost(
                                    hostState = modalSnackbar,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

enum class ModalPresentation {
    /** Heavy multi-control secondary pages: native slide-up bottom sheet in both Miuix & Material 3. */
    SHEET,
    /** Lightweight info / ranking / notice popups: crisp centered floating dialog in both styles. */
    CENTER,
}

/**
 * Dual-style modal container with intentional 2-tier presentation matching each OS idiom:
 * - [ModalPresentation.CENTER] (ranking, notice history): centered rounded floating card in both
 *   Miuix (`24dp` porcelain spring pop) and Material 3 (`28dp` borderless tonal dialog).
 * - [ModalPresentation.SHEET] (multi-control subpages): native HyperOS `MiuixSuperBottomSheet`
 *   in Miuix, and native AOSP Material 3 `ModalBottomSheet` with drag handle in Material 3.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DualSheetModal(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    dismissable: Boolean = true,
    presentation: ModalPresentation = ModalPresentation.SHEET,
    maxWidthFraction: Float = 0.90f,
    maxWidth: Dp = 380.dp,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalAppTokens.current
    val isMiuix = LocalUiStyle.current == UiStyle.MIUIX
    val isDark = LocalIsDarkTheme.current
    val scaledDensity = LocalDensity.current
    val modalSnackbar = LocalModalSnackbarHostState.current
    val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
    val effectiveMaxWidth = if (maxWidth == 380.dp && LocalConfiguration.current.screenWidthDp >= 600) 520.dp else maxWidth
    val scope = rememberCoroutineScope()
    var dismissing by remember { mutableStateOf(false) }
    ModalPresenceEffect()

    if (presentation == ModalPresentation.CENTER) {
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { visible = true }
        val requestDismiss: () -> Unit = {
            if (dismissable && !dismissing) {
                dismissing = true
                visible = false
                scope.launch {
                    delay(150L)
                    onDismiss()
                }
            }
        }
        Dialog(
            onDismissRequest = requestDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = dismissable,
                dismissOnClickOutside = dismissable,
            ),
        ) {
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = if (isMiuix) {
                            fadeIn(tween(180)) + scaleIn(
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                                initialScale = 0.90f,
                            )
                        } else {
                            fadeIn(tween(190)) +
                                scaleIn(tween(210, easing = FastOutSlowInEasing), initialScale = 0.94f) +
                                slideInVertically(tween(210, easing = FastOutSlowInEasing)) { it / 20 }
                        },
                        exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.94f),
                    ) {
                        val corner = 28.dp
                        val containerBg = tokens.card
                        val border = if (isMiuix && isDark) {
                            BorderStroke(0.5.dp, Color.White.copy(alpha = 0.08f))
                        } else {
                            null
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth(maxWidthFraction)
                                .then(if (effectiveMaxWidth != Dp.Unspecified) Modifier.widthIn(max = effectiveMaxWidth) else Modifier)
                                .heightIn(max = maxModalHeight),
                            shape = dualSurfaceShape(corner),
                            color = containerBg,
                            border = border,
                            shadowElevation = if (isMiuix) (if (isDark) 16.dp else 12.dp) else 6.dp,
                            tonalElevation = 0.dp,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            color = tokens.onCanvas,
                                        )
                                        if (!subtitle.isNullOrBlank()) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.onCanvasSecondary,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    if (isMiuix) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(CircleShape)
                                                .background(tokens.cardHigh)
                                                .springClickable(
                                                    enabled = dismissable && !dismissing,
                                                    pressedScale = 0.9f,
                                                    onClick = requestDismiss,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "关闭",
                                                tint = if (dismissable && !dismissing) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.35f),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        IconButton(
                                            onClick = requestDismiss,
                                            enabled = dismissable && !dismissing,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "关闭",
                                                tint = if (dismissable && !dismissing) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.35f),
                                            )
                                        }
                                    }
                                }
                                Box(modifier = Modifier.weight(1f, fill = false)) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        content()
                                    }
                                }
                                if (modalSnackbar != null) {
                                    SnackbarHost(
                                        hostState = modalSnackbar,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (footer != null) {
                                    footer()
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    if (isMiuix) {
        val show = remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { show.value = true }
        val requestDismiss: () -> Unit = {
            if (dismissable && !dismissing) {
                dismissing = true
                show.value = false
                scope.launch {
                    delay(220L)
                    onDismiss()
                }
            }
        }
        // Keep the density override outside SuperBottomSheet so its title bar and content share one scale.
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            MiuixSuperBottomSheet(
                show = show,
                title = title,
                modifier = Modifier
                    .heightIn(max = maxModalHeight)
                    .imePadding(),
                backgroundColor = tokens.canvas,
                defaultWindowInsetsPadding = false,
                allowDismiss = dismissable,
                rightAction = {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(tokens.cardHigh)
                            .springClickable(
                                enabled = dismissable && !dismissing,
                                pressedScale = 0.9f,
                                onClick = requestDismiss,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = if (dismissable && !dismissing) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.35f),
                            modifier = Modifier.size(17.dp),
                        )
                    }
                },
                onDismissRequest = {
                    if (dismissable) requestDismiss() else show.value = true
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.onCanvasSecondary,
                        )
                    }
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            content()
                        }
                        if (modalSnackbar != null) {
                            SnackbarHost(
                                hostState = modalSnackbar,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                    if (footer != null) {
                        footer()
                    }
                }
            }
        }
        // Preempt MiuixSuperBottomSheet's unconditional PredictiveBackHandler when locked.
        BackHandler(enabled = !dismissable) {}
    } else {
        val sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { next -> dismissable || next != SheetValue.Hidden },
        )
        val requestDismiss: () -> Unit = {
            if (dismissable && !dismissing) {
                dismissing = true
                scope.launch {
                    try {
                        sheetState.hide()
                    } catch (_: Exception) {
                    }
                    onDismiss()
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = { if (dismissable && !dismissing) requestDismiss() },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = tokens.canvas,
            contentColor = tokens.onCanvas,
            tonalElevation = 0.dp,
            dragHandle = {
                BottomSheetDefaults.DragHandle(color = tokens.onCanvasSecondary.copy(alpha = 0.35f))
            },
            properties = ModalBottomSheetProperties(shouldDismissOnBackPress = dismissable),
        ) {
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxModalHeight)
                        .imePadding()
                        .navigationBarsPadding()
                        .padding(start = 18.dp, end = 18.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.onCanvas,
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.onCanvasSecondary,
                                )
                            }
                        }
                        IconButton(
                            onClick = requestDismiss,
                            enabled = dismissable && !dismissing,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = if (dismissable && !dismissing) tokens.onCanvasSecondary else tokens.onCanvasSecondary.copy(alpha = 0.35f),
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            content()
                        }
                        // Overlay above the footer so showing a message never shifts footer actions.
                        if (modalSnackbar != null) {
                            SnackbarHost(
                                hostState = modalSnackbar,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                    if (footer != null) {
                        footer()
                    }
                }
            }
        }
    }
}
