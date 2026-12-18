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

val LocalUiStyle = staticCompositionLocalOf { UiStyle.MATERIAL }
val LocalIsDarkTheme = staticCompositionLocalOf { false }
val LocalAppTokens = staticCompositionLocalOf { lightAppTokens(AccentPalette.MONO, UiStyle.MATERIAL) }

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

    val m3Scheme = buildMaterial3ColorScheme(context, prefs.accent, isDark)
    val tokens = buildAppTokens(prefs.accent, prefs.style, isDark, m3Scheme)
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density,
        fontScale = baseDensity.fontScale * prefs.fontScale.multiplier,
    )

    val miuixColors = buildMiuixColorScheme(prefs.accent, isDark, m3Scheme)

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
                primary = Color(0xFFE8EAED),
                onPrimary = Color(0xFF141518),
                primaryContainer = Color(0xFF2E3036),
                onPrimaryContainer = Color(0xFFF4F5F7),
                secondaryContainer = Color(0xFF282A30),
                onSecondaryContainer = Color(0xFFE8EAED),
                background = Color(0xFF0E0E10),
                surface = Color(0xFF1A1A1E),
                surfaceContainer = Color(0xFF1A1A1E),
                surfaceContainerHigh = Color(0xFF242429),
                onBackground = Color(0xFFF2F2F5),
                onSurface = Color(0xFFF2F2F5),
                onSurfaceVariant = Color(0xFFA1A1AA),
                outlineVariant = Color(0xFF2F3036),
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
                primary = Color(0xFF1A1B1E),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE8EAED),
                onPrimaryContainer = Color(0xFF141518),
                secondaryContainer = Color(0xFFECEEF1),
                onSecondaryContainer = Color(0xFF18191C),
                background = Color(0xFFF4F5F7),
                surface = Color.White,
                surfaceContainer = Color.White,
                surfaceContainerHigh = Color(0xFFEFF0F2),
                onBackground = Color(0xFF141518),
                onSurface = Color(0xFF141518),
                onSurfaceVariant = Color(0xFF63666F),
                outlineVariant = Color(0xFFE4E6EA),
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
            disabledOnPrimary = Color(0xFF8C9099),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF8C9099),
            background = Color(0xFFF3F4F6),
            surface = Color(0xFFF3F4F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEBECEF),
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
            disabledPrimary = Color(0xFFDCE6F7),
            disabledOnPrimary = Color(0xFF8CA4C8),
            disabledPrimaryButton = Color(0xFFDCE6F7),
            disabledOnPrimaryButton = Color(0xFF8CA4C8),
            background = Color(0xFFF3F4F6),
            surface = Color(0xFFF3F4F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEBECEF),
        )
        AccentPalette.PURPLE -> miuixLightColorScheme(
            primary = Color(0xFF6B5CE7),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF5B4CD7),
            background = Color(0xFFF3F4F6),
            surface = Color(0xFFF3F4F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEBECEF),
        )
        AccentPalette.GREEN -> miuixLightColorScheme(
            primary = Color(0xFF2F8F57),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF267647),
            background = Color(0xFFF3F4F6),
            surface = Color(0xFFF3F4F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEBECEF),
        )
        else -> miuixLightColorScheme(
            primary = Color(0xFF1C1D20),
            onPrimary = Color.White,
            primaryVariant = Color(0xFF2F3136),
            onPrimaryVariant = Color(0xFFE4E6EB),
            disabledPrimary = Color(0xFFE0E2E6),
            disabledOnPrimary = Color(0xFF8C9099),
            disabledPrimaryButton = Color(0xFFE0E2E6),
            disabledOnPrimaryButton = Color(0xFF8C9099),
            background = Color(0xFFF3F4F6),
            surface = Color(0xFFF3F4F6),
            surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFEBECEF),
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
            canvas = if (miuix) (if (isDark) Color(0xFF000000) else Color(0xFFF3F4F6)) else m3.background,
            card = if (miuix) (if (isDark) Color(0xFF1C1C1E) else Color.White) else m3.surface,
            cardHigh = if (miuix) (if (isDark) Color(0xFF26262A) else Color(0xFFEFEFF2)) else m3.surfaceContainerHigh,
            cardBorder = if (miuix) Color.Transparent else m3.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.55f),
            heroBg = if (miuix) (if (isDark) Color(0xFF1C1C1E) else Color.White) else m3.surface,
            heroBorder = if (miuix) Color.Transparent else m3.primary.copy(alpha = if (isDark) 0.25f else 0.16f),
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
            divider = m3.outlineVariant.copy(alpha = 0.55f),
            iconWell = m3.surfaceContainerHigh,
            navBar = if (miuix) (if (isDark) Color(0xFF0A0A0C) else Color(0xFFF7F7F9)) else m3.surface,
        )
    }
    return if (isDark) darkAppTokens(accent, style) else lightAppTokens(accent, style)
}

private fun lightAppTokens(accent: AccentPalette, style: UiStyle): AppPaletteTokens {
    val miuix = style == UiStyle.MIUIX
    val canvas = if (miuix) Color(0xFFF3F4F6) else when (accent) {
        AccentPalette.BLUE -> Color(0xFFF4F7FB)
        AccentPalette.GREEN -> Color(0xFFF4F7F4)
        else -> Color(0xFFF4F5F7)
    }
    val accentColor = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF3482FF) else Color(0xFF3F5F90)
        AccentPalette.PURPLE -> if (miuix) Color(0xFF6B5CE7) else Color(0xFF65558F)
        AccentPalette.GREEN -> if (miuix) Color(0xFF2F8F57) else Color(0xFF386A4C)
        else -> if (miuix) Color(0xFF1C1D20) else Color(0xFF1A1B1E)
    }
    val accentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFFEAF2FF) else Color(0xFFE3EEFF)
        AccentPalette.PURPLE -> Color(0xFFECE5FF)
        AccentPalette.GREEN -> Color(0xFFDDF3E5)
        else -> if (miuix) Color(0xFFECEEF2) else Color(0xFFECEEF1)
    }
    val onAccentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF1755BF) else Color(0xFF0E336E)
        AccentPalette.PURPLE -> Color(0xFF2B1B54)
        AccentPalette.GREEN -> Color(0xFF0D3D22)
        else -> Color(0xFF141518)
    }
    return AppPaletteTokens(
        canvas = canvas,
        card = if (miuix) Color.White else Color(0xFFFAFBFD),
        cardHigh = if (miuix) Color(0xFFEFEFF2) else when (accent) {
            AccentPalette.BLUE -> Color(0xFFE7EDF6)
            AccentPalette.PURPLE -> Color(0xFFEAE6EF)
            AccentPalette.GREEN -> Color(0xFFE6EFE8)
            else -> Color(0xFFEFF0F3)
        },
        cardBorder = if (miuix) Color.Transparent else Color(0x10000000),
        heroBg = if (miuix) Color.White else accentContainer,
        heroBorder = if (miuix) Color.Transparent else accentColor.copy(alpha = 0.14f),
        onCanvas = Color(0xFF141518),
        onCanvasSecondary = if (miuix) Color(0xFF737780) else Color(0xFF646873),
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
        divider = if (miuix) Color(0x0F000000) else Color(0x14000000),
        iconWell = if (miuix && accent != AccentPalette.MONO) accentContainer else Color(0xFFF0F1F4),
        navBar = if (miuix) Color(0xFFF7F7F9) else Color.White,
    )
}

private fun darkAppTokens(accent: AccentPalette, style: UiStyle): AppPaletteTokens {
    val miuix = style == UiStyle.MIUIX
    val canvas = if (miuix) Color(0xFF000000) else when (accent) {
        AccentPalette.BLUE -> Color(0xFF11161E)
        AccentPalette.GREEN -> Color(0xFF111712)
        AccentPalette.PURPLE -> Color(0xFF141318)
        else -> Color(0xFF0E0E10)
    }
    val card = if (miuix) Color(0xFF1C1C1E) else when (accent) {
        AccentPalette.BLUE -> Color(0xFF1A2029)
        AccentPalette.GREEN -> Color(0xFF19201B)
        AccentPalette.PURPLE -> Color(0xFF211F26)
        else -> Color(0xFF1A1A1E)
    }
    val accentColor = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF3482FF) else Color(0xFF5DA0FF)
        AccentPalette.PURPLE -> if (miuix) Color(0xFF7B5CE6) else Color(0xFFC3B1FF)
        AccentPalette.GREEN -> if (miuix) Color(0xFF1F8A52) else Color(0xFF6ED398)
        else -> Color(0xFFE8EAED)
    }
    val onAccent = when (accent) {
        AccentPalette.MONO, AccentPalette.DYNAMIC -> Color(0xFF121316)
        else -> if (miuix) Color.White else Color(0xFF091426)
    }
    val accentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF142847) else Color(0xFF1E365C)
        AccentPalette.PURPLE -> Color(0xFF3A2E5C)
        AccentPalette.GREEN -> Color(0xFF1A3D29)
        else -> if (miuix) Color(0xFF2A2B30) else Color(0xFF2C2E34)
    }
    val onAccentContainer = when (accent) {
        AccentPalette.BLUE -> if (miuix) Color(0xFF7CB2FF) else Color(0xFFD6E6FF)
        AccentPalette.PURPLE -> Color(0xFFEAE2FF)
        AccentPalette.GREEN -> Color(0xFFC8F4D8)
        else -> Color(0xFFF2F3F6)
    }
    return AppPaletteTokens(
        canvas = canvas,
        card = card,
        cardHigh = if (miuix) Color(0xFF26262A) else Color(0xFF26252D),
        cardBorder = if (miuix) Color.Transparent else Color(0x16FFFFFF),
        heroBg = if (miuix) card else accentContainer,
        heroBorder = if (miuix) Color.Transparent else accentColor.copy(alpha = 0.22f),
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
        divider = Color(0x18FFFFFF),
        iconWell = if (miuix && accent != AccentPalette.MONO) accentContainer else Color(0xFF26272B),
        navBar = if (miuix) Color(0xFF0A0A0C) else card,
    )
}
