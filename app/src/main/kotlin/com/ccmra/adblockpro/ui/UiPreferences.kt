package com.ccmra.adblockpro.ui

import android.content.Context
import android.os.Build

/** Visual design system chosen by the user. */
enum class UiStyle(val storageKey: String, val label: String, val subtitle: String) {
    MIUIX("miuix", "澎湃 Miuix", "HyperOS 连续曲率圆角与澎湃分组卡片"),
    MATERIAL("material", "Material 3", "Android 原生 M3 卡片与胶囊导航"),
    ;

    companion object {
        fun fromKey(key: String?): UiStyle = when (key) {
            MIUIX.storageKey -> MIUIX
            MATERIAL.storageKey -> MATERIAL
            else -> defaultForDevice()
        }

        /** Xiaomi / Redmi / POCO devices default to HyperOS Miuix; others default to native M3. */
        fun defaultForDevice(manufacturer: String = Build.MANUFACTURER.orEmpty()): UiStyle {
            val m = manufacturer.lowercase()
            return if ("xiaomi" in m || "redmi" in m || "poco" in m) MIUIX else MATERIAL
        }
    }
}

/** Light / dark appearance mode. */
enum class ThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.storageKey == key } ?: SYSTEM
    }
}

/** Curated accent palettes — crisp monochrome default, dynamic color opt-in only. */
enum class AccentPalette(val storageKey: String, val label: String) {
    MONO("mono", "极简黑白"),
    PURPLE("purple", "丁香紫"),
    BLUE("blue", "晴空蓝"),
    GREEN("green", "翡翠绿"),
    DYNAMIC("dynamic", "系统动态取色"),
    ;

    companion object {
        fun fromKey(key: String?): AccentPalette = entries.firstOrNull { it.storageKey == key } ?: MONO
    }
}

/** User-selectable text scale matching the WebUI font scale options. */
enum class FontScaleOption(val storageKey: String, val label: String, val multiplier: Float) {
    SMALL("12", "较小", 0.88f),
    COMPACT("14", "紧凑", 0.94f),
    STANDARD("16", "标准", 1.00f),
    LARGE("18", "偏大", 1.08f),
    ;

    companion object {
        fun fromKey(key: String?): FontScaleOption =
            entries.firstOrNull { it.storageKey == key } ?: STANDARD
    }
}

data class UiPreferencesState(
    val style: UiStyle = UiStyle.defaultForDevice(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: AccentPalette = AccentPalette.MONO,
    val fontScale: FontScaleOption = FontScaleOption.STANDARD,
)

object UiPreferencesStore {
    private const val PREFS = "abp_ui_prefs"
    private const val KEY_STYLE = "ui_style"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_palette"
    private const val KEY_FONT_SCALE = "font_scale"

    fun read(context: Context): UiPreferencesState {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UiPreferencesState(
            style = UiStyle.fromKey(prefs.getString(KEY_STYLE, null)),
            themeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME, null)),
            accent = AccentPalette.fromKey(prefs.getString(KEY_ACCENT, null)),
            fontScale = FontScaleOption.fromKey(prefs.getString(KEY_FONT_SCALE, null)),
        )
    }

    fun write(context: Context, state: UiPreferencesState) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STYLE, state.style.storageKey)
            .putString(KEY_THEME, state.themeMode.storageKey)
            .putString(KEY_ACCENT, state.accent.storageKey)
            .putString(KEY_FONT_SCALE, state.fontScale.storageKey)
            .apply()
    }
}
