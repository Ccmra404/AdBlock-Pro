package com.ccmra.adblockpro.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme as m3DarkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme as m3LightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ccmra.adblockpro.ui.AccentPalette
import com.ccmra.adblockpro.ui.ThemeMode
import com.ccmra.adblockpro.ui.UiPreferencesState
import com.ccmra.adblockpro.ui.UiStyle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDarkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLightColorScheme

@Immutable
data class AppPaletteTokens(
    val canvas: Color,
    val card: Color,
    val cardHigh: Color,
    val cardBorder: Color,
    val heroBg: Color,
    val heroBorder: Color,
    val onCanvas: Color,
    val onCanvasSecondary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val green: Color,
    val greenContainer: Color,
    val onGreenContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val onAmberContainer: Color,
    val red: Color,
    val redContainer: Color,
    val onRedContainer: Color,
    val divider: Color,
    val iconWell: Color,
    val navBar: Color,
)

val LocalUiStyle = staticCompositionLocalOf { UiStyle.MIUIX }
val LocalIsDarkTheme = staticCompositionLocalOf { false }
val LocalAppTokens = staticCompositionLocalOf { lightAppTokens(AccentPalette.MONO, UiStyle.MIUIX) }
val LocalFloatingBottomInset = staticCompositionLocalOf { 0.dp }

@Composable
fun AdBlockProTheme(
    prefs: UiPreferencesState,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (prefs.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> systemDark
    }
    val context = LocalContext.current

    val effectiveAccent = prefs.accent.coerceFor(prefs.style)
    val m3Scheme = buildMaterial3ColorScheme(context, effectiveAccent, isDark)
    val tokens = buildAppTokens(effectiveAccent, prefs.style, isDark, m3Scheme)
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density,
        fontScale = baseDensity.fontScale * prefs.fontScale.multiplier,
    )

    val miuixColors = buildMiuixColorScheme(effectiveAccent, isDark, m3Scheme)

    // Single unconditional composition path: switching style, theme, or accent never
    // unmounts/recreates the app tree, preserving current tab, drafts, snackbars & active jobs.
    // Provide scaledDensity outside MaterialTheme/MiuixTheme so theme typography & popup hosts inherit it.
    CompositionLocalProvider(LocalDensity provides scaledDensity) {
        MaterialTheme(colorScheme = m3Scheme) {
            MiuixTheme(colors = miuixColors) {
                CompositionLocalProvider(
                    LocalUiStyle provides prefs.style,
                    LocalIsDarkTheme provides isDark,
                    LocalAppTokens provides tokens,
                    LocalContentColor provides tokens.onCanvas,
                    content = content,
                )
            }
        }
    }
}

private fun buildMaterial3ColorScheme(
    context: android.content.Context,
    accent: AccentPalette,
    isDark: Boolean,
): ColorScheme {
    if (accent == AccentPalette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    return if (isDark) {
        when (accent) {
            AccentPalette.BLUE -> m3DarkColorScheme(
                primary = Color(0xFFAAC7FF),
                onPrimary = Color(0xFF001B3D),
                primaryContainer = Color(0xFF294775),
                onPrimaryContainer = Color(0xFFD6E3FF),
                secondaryContainer = Color(0xFF26303E),
                onSecondaryContainer = Color(0xFFDCE6F5),
                background = Color(0xFF11161E),
                surface = Color(0xFF1A2029),
                surfaceContainer = Color(0xFF1A2029),
                surfaceContainerHigh = Color(0xFF232B37),
                onBackground = Color(0xFFE6ECF5),
                onSurface = Color(0xFFE6ECF5),
                onSurfaceVariant = Color(0xFF9BA5B5),
                outlineVariant = Color(0xFF313B4B),
            )
            AccentPalette.PURPLE -> m3DarkColorScheme(
                primary = Color(0xFFD0BCFF),
                onPrimary = Color(0xFF25134B),
                primaryContainer = Color(0xFF4D3D75),
                onPrimaryContainer = Color(0xFFE9DDFF),
                secondaryContainer = Color(0xFF332F3C),
                onSecondaryContainer = Color(0xFFE8E2EC),
                background = Color(0xFF141318),
                surface = Color(0xFF211F26),
                surfaceContainer = Color(0xFF211F26),
                surfaceContainerHigh = Color(0xFF2B2931),
                onBackground = Color(0xFFE8E2EC),
                onSurface = Color(0xFFE8E2EC),
                onSurfaceVariant = Color(0xFFCAC4D0),
                outlineVariant = Color(0xFF3A3742),
            )
            AccentPalette.GREEN -> m3DarkColorScheme(
                primary = Color(0xFF9ED5AF),
                onPrimary = Color(0xFF002111),
                primaryContainer = Color(0xFF205137),
                onPrimaryContainer = Color(0xFFB9F0CA),
                secondaryContainer = Color(0xFF263129),
                onSecondaryContainer = Color(0xFFDDEDE2),
                background = Color(0xFF111712),
                surface = Color(0xFF19201B),
                surfaceContainer = Color(0xFF19201B),
                surfaceContainerHigh = Color(0xFF222C25),
                onBackground = Color(0xFFE3ECE5),
                onSurface = Color(0xFFE3ECE5),
                onSurfaceVariant = Color(0xFFA0AFA4),
                outlineVariant = Color(0xFF313D34),
            )
            else -> m3DarkColorScheme(
                primary = Color(0xFFA3D199),
                onPrimary = Color(0xFF112D0D),
                primaryContainer = Color(0xFF284423),
                onPrimaryContainer = Color(0xFFC5F0BB),
                secondaryContainer = Color(0xFF263124),
                onSecondaryContainer = Color(0xFFDCE8D8),
                background = Color(0xFF121411),
                surface = Color(0xFF1D201B),
                surfaceContainerLow = Color(0xFF121411),
                surfaceContainerLowest = Color(0xFF1D201B),
                surfaceContainer = Color(0xFF181B16),
                surfaceContainerHigh = Color(0xFF272B24),
                onBackground = Color(0xFFE4E6DF),
                onSurface = Color(0xFFE4E6DF),
                onSurfaceVariant = Color(0xFF9EA59A),
                outlineVariant = Color(0xFF31372E),
            )
        }
    } else {
        when (accent) {
            AccentPalette.BLUE -> m3LightColorScheme(
                primary = Color(0xFF3F5F90),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFD6E3FF),
                onPrimaryContainer = Color(0xFF001B3D),
                secondaryContainer = Color(0xFFE1E9F4),
                onSecondaryContainer = Color(0xFF1C2330),
                background = Color(0xFFF4F7FB),
                surface = Color.White,
                surfaceContainer = Color.White,
                surfaceContainerHigh = Color(0xFFE7EDF6),
                onBackground = Color(0xFF181D24),
                onSurface = Color(0xFF181D24),
                onSurfaceVariant = Color(0xFF5D6675),
                outlineVariant = Color(0xFFDCE3EE),
            )
            AccentPalette.PURPLE -> m3LightColorScheme(
                primary = Color(0xFF65558F),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE9DDFF),
                onPrimaryContainer = Color(0xFF25134B),
                secondaryContainer = Color(0xFFE7E1EF),
                onSecondaryContainer = Color(0xFF201E25),
                background = Color(0xFFF4F5F7),
                surface = Color.White,
                surfaceContainer = Color.White,
                surfaceContainerHigh = Color(0xFFEAE6EF),
                onBackground = Color(0xFF201E25),
                onSurface = Color(0xFF201E25),
                onSurfaceVariant = Color(0xFF645F6C),
                outlineVariant = Color(0xFFE1DCE8),
            )
            AccentPalette.GREEN -> m3LightColorScheme(
                primary = Color(0xFF386A4C),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFB9F0CA),
                onPrimaryContainer = Color(0xFF002111),
                secondaryContainer = Color(0xFFE2EEE5),
                onSecondaryContainer = Color(0xFF19241D),
                background = Color(0xFFF4F7F4),
                surface = Color.White,
                surfaceContainer = Color.White,
                surfaceContainerHigh = Color(0xFFE6EFE8),
                onBackground = Color(0xFF19241D),
                onSurface = Color(0xFF19241D),
                onSurfaceVariant = Color(0xFF5A685E),
                outlineVariant = Color(0xFFD7E2DA),
            )
            else -> m3LightColorScheme(
                primary = Color(0xFF3A5A34),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFD3E8CB),
                onPrimaryContainer = Color(0xFF152B11),
                secondaryContainer = Color(0xFFDEE7D9),
                onSecondaryContainer = Color(0xFF1A2518),
                background = Color(0xFFEEF1E8),
                surface = Color(0xFFF8FAF4),
                surfaceContainerLow = Color(0xFFEEF1E8),
                surfaceContainerLowest = Color(0xFFF8FAF4),
                surfaceContainer = Color(0xFFE9EDE3),
                surfaceContainerHigh = Color(0xFFE3E8DB),
                onBackground = Color(0xFF1A1C19),
                onSurface = Color(0xFF1A1C19),
                onSurfaceVariant = Color(0xFF545B50),
                outlineVariant = Color(0xFFD5DCCF),
            )
        }
    }
}

private fun buildMiuixColorScheme(
    accent: AccentPalette,
    isDark: Boolean,
    m3Scheme: ColorScheme,
) = if (accent == AccentPalette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    if (isDark) {
        miuixDarkColorScheme(
            primary = m3Scheme.primary,
            onPrimary = m3Scheme.onPrimary,
            primaryVariant = m3Scheme.primaryContainer,
            onPrimaryVariant = m3Scheme.onPrimaryContainer,
            disabledPrimary = Color(0xFF2C2C30),
            disabledOnPrimary = Color(0xFF6E717A),
            disabledPrimaryButton = Color(0xFF2C2C30),
            disabledOnPrimaryButton = Color(0xFF6E717A),
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF26262A),
        )
    } else {
        miuixLightColorScheme(
            primary = m3Scheme.primary,
            onPrimary = m3Scheme.onPrimary,
            primaryVariant = m3Scheme.primaryContainer,
            onPrimaryVariant = m3Scheme.onPrimaryContainer,
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF646873),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF646873),
            background = Color(0xFFF6F6F6),
            surface = Color(0xFFF6F6F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEFEFF2),
        )
    }
} else if (isDark) {
    when (accent) {
        AccentPalette.BLUE -> miuixDarkColorScheme(
            primary = Color(0xFF277AF7),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF3482FF),
            disabledPrimary = Color(0xFF242B36),
            disabledOnPrimary = Color(0xFF6B778C),
            disabledPrimaryButton = Color(0xFF242B36),
            disabledOnPrimaryButton = Color(0xFF6B778C),
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF26262A),
        )
        AccentPalette.PURPLE -> miuixDarkColorScheme(
            primary = Color(0xFF7B5CE6),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF6A49D9),
            disabledPrimary = Color(0xFF2A2636),
            disabledOnPrimary = Color(0xFF78728C),
            disabledPrimaryButton = Color(0xFF2A2636),
            disabledOnPrimaryButton = Color(0xFF78728C),
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF26262A),
        )
        AccentPalette.GREEN -> miuixDarkColorScheme(
            primary = Color(0xFF1F8A52),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF1A7344),
            disabledPrimary = Color(0xFF232E28),
            disabledOnPrimary = Color(0xFF6C8074),
            disabledPrimaryButton = Color(0xFF232E28),
            disabledOnPrimaryButton = Color(0xFF6C8074),
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF26262A),
        )
        else -> miuixDarkColorScheme(
            primary = Color(0xFFE8EAED),
            onPrimary = Color(0xFF121214),
            primaryVariant = Color(0xFFDADCE0),
            onPrimaryVariant = Color(0xFF18191C),
            disabledPrimary = Color(0xFF2C2C30),
            disabledOnPrimary = Color(0xFF6E717A),
            disabledPrimaryButton = Color(0xFF2C2C30),
            disabledOnPrimaryButton = Color(0xFF6E717A),
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            surfaceContainer = Color(0xFF1C1C1E),
            surfaceContainerHigh = Color(0xFF26262A),
        )
    }
} else {
    when (accent) {
        AccentPalette.BLUE -> miuixLightColorScheme(
            primary = Color(0xFF3482FF),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF277AF7),
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF646873),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF646873),
            background = Color(0xFFF6F6F6),
            surface = Color(0xFFF6F6F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEFEFF2),
        )
        AccentPalette.PURPLE -> miuixLightColorScheme(
            primary = Color(0xFF6B5CE7),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF5B4CD7),
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF646873),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF646873),
            background = Color(0xFFF6F6F6),
            surface = Color(0xFFF6F6F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEFEFF2),
        )
        AccentPalette.GREEN -> miuixLightColorScheme(
            primary = Color(0xFF2F8F57),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF267647),
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF646873),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF646873),
            background = Color(0xFFF6F6F6),
            surface = Color(0xFFF6F6F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEFEFF2),
        )
        else -> miuixLightColorScheme(
            primary = Color(0xFF1C1D20),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF2F3136),
            onPrimaryVariant = Color(0xFFE4E6EB),
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF646873),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF646873),
            background = Color(0xFFF6F6F6),
            surface = Color(0xFFF6F6F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEFEFF2),
        )
    }
}

private fun buildAppTokens(
    accent: AccentPalette,
    style: UiStyle,
    isDark: Boolean,
    m3: ColorScheme,
): AppPaletteTokens {
    if (accent == AccentPalette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val miuix = style == UiStyle.MIUIX
        return AppPaletteTokens(
            canvas = if (miuix) (if (isDark) Color(0xFF000000) else Color(0xFFF3F4F6)) else m3.surfaceContainerLow,
            card = if (miuix) (if (isDark) Color(0xFF1B1B1E) else Color(0xFFFAFBFD)) else m3.surfaceContainerLowest,
            cardHigh = if (miuix) (if (isDark) Color(0xFF26262A) else Color(0xFFEFF0F3)) else m3.surfaceContainerHigh,
            cardBorder = if (miuix) (if (isDark) Color(0x18FFFFFF) else Color(0x10000000)) else Color.Transparent,
            heroBg = if (miuix) (if (isDark) Color(0xFF1E1F23) else m3.surface) else m3.primaryContainer,
            heroBorder = if (miuix) m3.primary.copy(alpha = if (isDark) 0.24f else 0.16f) else Color.Transparent,
            onCanvas = m3.onSurface,
            onCanvasSecondary = m3.onSurfaceVariant,
            accent = m3.primary,
            onAccent = m3.onPrimary,
            accentContainer = m3.primaryContainer,
            onAccentContainer = m3.onPrimaryContainer,
            green = if (isDark) Color(0xFF7FD9A2) else Color(0xFF247A4B),
            greenContainer = if (isDark) Color(0xFF1A3A27) else Color(0xFFE3F6EA),
            onGreenContainer = if (isDark) Color(0xFFB9F0CA) else Color(0xFF0E4427),
            amber = if (isDark) Color(0xFFF3C27A) else Color(0xFF9A6008),
            amberContainer = if (isDark) Color(0xFF3B2D14) else Color(0xFFFFF3DF),
            onAmberContainer = if (isDark) Color(0xFFF8D69B) else Color(0xFF5A3700),
            red = if (isDark) Color(0xFFF2B8B5) else Color(0xFFC62828),
            redContainer = if (isDark) Color(0xFF471E1C) else Color(0xFFFDECEB),
            onRedContainer = if (isDark) Color(0xFFF9DEDC) else Color(0xFF6E1111),
            divider = m3.outlineVariant.copy(alpha = if (miuix) 0.25f else 0.45f),
            iconWell = if (miuix) m3.primaryContainer.copy(alpha = if (isDark) 0.65f else 0.78f) else m3.surfaceContainerHigh,
            navBar = if (miuix) (if (isDark) Color(0xFF222226).copy(alpha = 0.98f) else Color.White.copy(alpha = 0.98f)) else m3.surfaceContainer,
        )
    }
    return if (isDark) darkAppTokens(accent, style) else lightAppTokens(accent, style)
}

private fun lightAppTokens(accent: AccentPalette, style: UiStyle): AppPaletteTokens {
    val miuix = style == UiStyle.MIUIX
    val canvas = if (miuix) Color(0xFFF3F4F6) else when (accent) {
        AccentPalette.BLUE -> Color(0xFFEDF1F8)
        AccentPalette.PURPLE -> Color(0xFFF2EFF7)
        else -> Color(0xFFEEF1E8)
    }
    val card = if (miuix) Color(0xFFFAFBFD) else when (accent) {
        AccentPalette.BLUE -> Color(0xFFF8FAFF)
        AccentPalette.PURPLE -> Color(0xFFFAF8FE)
        else -> Color(0xFFF8FAF4)
    }
    val accentColor = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF3482FF) else Color(0xFF2D5A9E)
        AccentPalette.PURPLE -> if (miuix) Color(0xFF6B5CE7) else Color(0xFF65558F)
        AccentPalette.GREEN -> if (miuix) Color(0xFF2F8F57) else Color(0xFF3A5A34)
        else -> if (miuix) Color(0xFF18181B) else Color(0xFF3A5A34)
    }
    val accentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFFE3EEFF) else Color(0xFFD4E3FF)
        AccentPalette.PURPLE -> if (miuix) Color(0xFFECE5FF) else Color(0xFFE9DDFF)
        AccentPalette.GREEN -> if (miuix) Color(0xFFDDF3E5) else Color(0xFFD3E8CB)
        else -> if (miuix) Color(0xFFECEEF1) else Color(0xFFD3E8CB)
    }
    val miuixHeroBg = when (accent) {
        AccentPalette.BLUE -> Color(0xFFF3F8FF)
        AccentPalette.PURPLE -> Color(0xFFF7F3FF)
        AccentPalette.GREEN -> Color(0xFFF1FAF4)
        else -> Color(0xFFFAFBFD)
    }
    val onAccentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF0E336E) else Color(0xFF0C264D)
        AccentPalette.PURPLE -> Color(0xFF25134B)
        AccentPalette.GREEN -> if (miuix) Color(0xFF0D3D22) else Color(0xFF152B11)
        else -> if (miuix) Color(0xFF141518) else Color(0xFF152B11)
    }
    return AppPaletteTokens(
        canvas = canvas,
        card = card,
        cardHigh = if (miuix) Color(0xFFEFF0F3) else when (accent) {
            AccentPalette.BLUE -> Color(0xFFDFE7F4)
            AccentPalette.PURPLE -> Color(0xFFE7E1EF)
            else -> Color(0xFFE3E8DB)
        },
        cardBorder = if (miuix) Color(0x10000000) else Color.Transparent,
        heroBg = if (miuix) miuixHeroBg else accentContainer,
        heroBorder = if (miuix) accentColor.copy(alpha = 0.14f) else Color.Transparent,
        onCanvas = Color(0xFF141518),
        onCanvasSecondary = if (miuix) Color(0xFF646873) else Color(0xFF545B50),
        accent = accentColor,
        onAccent = Color.White,
        accentContainer = accentContainer,
        onAccentContainer = onAccentContainer,
        green = Color(0xFF247A4B),
        greenContainer = Color(0xFFE5F6EC),
        onGreenContainer = Color(0xFF10482A),
        amber = Color(0xFF9A6008),
        amberContainer = Color(0xFFFFF4E0),
        onAmberContainer = Color(0xFF5A3700),
        red = Color(0xFFC62828),
        redContainer = Color(0xFFFDECEB),
        onRedContainer = Color(0xFF7B1515),
        divider = if (miuix) Color(0x0D000000) else Color(0x10000000),
        iconWell = if (miuix && accent != AccentPalette.MONO) accentContainer.copy(alpha = 0.80f) else Color(0xFFF1F2F5),
        navBar = if (miuix) Color(0xFFFAFBFD).copy(alpha = 0.86f) else when (accent) {
            AccentPalette.BLUE -> Color(0xFFE6ECF6)
            AccentPalette.PURPLE -> Color(0xFFECE8F4)
            else -> Color(0xFFE9EDE3)
        },
    )
}

private fun darkAppTokens(accent: AccentPalette, style: UiStyle): AppPaletteTokens {
    val miuix = style == UiStyle.MIUIX
    val canvas = if (miuix) Color(0xFF000000) else when (accent) {
        AccentPalette.BLUE -> Color(0xFF111318)
        AccentPalette.PURPLE -> Color(0xFF141318)
        else -> Color(0xFF121411)
    }
    val card = if (miuix) Color(0xFF1B1B1E) else when (accent) {
        AccentPalette.BLUE -> Color(0xFF1B1F27)
        AccentPalette.PURPLE -> Color(0xFF211F26)
        else -> Color(0xFF1D201B)
    }
    val accentColor = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF4090FF) else Color(0xFFA4C6FF)
        AccentPalette.PURPLE -> if (miuix) Color(0xFF7B5CE6) else Color(0xFFD0BCFF)
        AccentPalette.GREEN -> if (miuix) Color(0xFF1F8A52) else Color(0xFFA3D199)
        else -> if (miuix) Color(0xFFF2F2F5) else Color(0xFFA3D199)
    }
    val onAccent = when {
        miuix && accent == AccentPalette.MONO -> Color(0xFF121214)
        miuix -> Color.White
        accent == AccentPalette.BLUE -> Color(0xFF0B2957)
        accent == AccentPalette.PURPLE -> Color(0xFF25134B)
        else -> Color(0xFF112D0D)
    }
    val accentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF142847) else Color(0xFF1E3F73)
        AccentPalette.PURPLE -> if (miuix) Color(0xFF2E224C) else Color(0xFF3A2E5C)
        AccentPalette.GREEN -> if (miuix) Color(0xFF183624) else Color(0xFF284423)
        else -> if (miuix) Color(0xFF222429) else Color(0xFF284423)
    }
    val miuixDarkHeroBg = when (accent) {
        AccentPalette.BLUE -> Color(0xFF182130)
        AccentPalette.PURPLE -> Color(0xFF201C2B)
        AccentPalette.GREEN -> Color(0xFF17231C)
        else -> Color(0xFF1E1F23)
    }
    val onAccentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFFD4E6FF) else Color(0xFFD4E3FF)
        AccentPalette.PURPLE -> Color(0xFFE9DDFF)
        AccentPalette.GREEN -> Color(0xFFC5F0BB)
        else -> if (miuix) Color(0xFFF2F3F6) else Color(0xFFC5F0BB)
    }
    return AppPaletteTokens(
        canvas = canvas,
        card = card,
        cardHigh = if (miuix) Color(0xFF26262A) else Color(0xFF272B24),
        cardBorder = if (miuix) Color(0x18FFFFFF) else Color.Transparent,
        heroBg = if (miuix) miuixDarkHeroBg else accentContainer,
        heroBorder = if (miuix) accentColor.copy(alpha = 0.22f) else Color.Transparent,
        onCanvas = Color(0xFFF2F2F5),
        onCanvasSecondary = Color(0xFF9C9FA8),
        accent = accentColor,
        onAccent = onAccent,
        accentContainer = accentContainer,
        onAccentContainer = onAccentContainer,
        green = Color(0xFF7FD9A2),
        greenContainer = Color(0xFF193926),
        onGreenContainer = Color(0xFFB9F0CA),
        amber = Color(0xFFF3C27A),
        amberContainer = Color(0xFF3C2D14),
        onAmberContainer = Color(0xFFF8D69B),
        red = Color(0xFFF2B8B5),
        redContainer = Color(0xFF471E1C),
        onRedContainer = Color(0xFFF9DEDC),
        divider = Color(0x12FFFFFF),
        iconWell = if (miuix && accent != AccentPalette.MONO) accentContainer.copy(alpha = 0.72f) else Color(0xFF28282D),
        navBar = if (miuix) Color(0xFF1F2026).copy(alpha = 0.84f) else when (accent) {
            AccentPalette.BLUE -> Color(0xFF161A21)
            AccentPalette.PURPLE -> Color(0xFF1A1820)
            else -> Color(0xFF181B16)
        },
    )
}
