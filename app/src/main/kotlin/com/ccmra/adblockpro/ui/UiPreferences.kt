package com.ccmra.adblockpro.ui

import android.content.Context

/** Visual design system chosen by the user. Defaults to Material 3 on all devices. */
enum class UiStyle(val storageKey: String, val label: String, val subtitle: String) {
    MATERIAL("material", "Material 3", "Android 原生 M3 分组卡片与胶囊导航"),
    MIUIX("miuix", "澎湃 Miuix", "HyperOS 连续曲率圆角与澎湃分组卡片"),
    ;

    companion object {
        fun fromKey(key: String?): UiStyle = when (key) {
            MIUIX.storageKey -> MIUIX
            MATERIAL.storageKey -> MATERIAL
            else -> MATERIAL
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
    DYNAMIC("dynamic", "莫奈取色"),
    ;

    companion object {
        fun fromKey(key: String?): AccentPalette = entries.firstOrNull { it.storageKey == key } ?: MONO
    }
}

/**
 * Numeric font sizes matching `webroot/style.css` (`11` / `12` / `13` / `14` / `16`),
 * defaulting to `13` (`0.875x`) for airy magazine-grade typography.
 */
enum class FontScaleOption(val storageKey: String, val label: String, val multiplier: Float) {
    SIZE_11("11", "11", 0.75f),
    SIZE_12("12", "12", 0.8125f),
    SIZE_13("13", "13", 0.875f),
    SIZE_14("14", "14", 0.9375f),
    SIZE_16("16", "16", 1.00f),
    ;

    companion object {
        fun fromKey(key: String?): FontScaleOption =
            entries.firstOrNull { it.storageKey == key } ?: SIZE_13
    }
}

data class UiPreferencesState(
    val style: UiStyle = UiStyle.MATERIAL,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: AccentPalette = AccentPalette.MONO,
    val fontScale: FontScaleOption = FontScaleOption.SIZE_13,
)

object UiPreferencesStore {
    private const val PREFS = "abp_ui_prefs"
    private const val KEY_STYLE = "ui_style_v2"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_palette"
    private const val KEY_FONT_SCALE = "font_scale_v2"
    private const val KEY_UPDATE_CHECKED_AT = "module_update_checked_at"
    private const val KEY_UPDATE_REMOTE_VERSION = "module_update_remote_version"
    private const val UPDATE_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    fun shouldCheckModuleUpdate(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_UPDATE_CHECKED_AT, 0L)
        return nowMs - last >= UPDATE_CHECK_INTERVAL_MS
    }

    fun readCachedRemoteVersion(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_UPDATE_REMOTE_VERSION, "") ?: ""

    fun writeUpdateCheckCache(context: Context, remoteVersion: String, nowMs: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_UPDATE_CHECKED_AT, nowMs)
            .putString(KEY_UPDATE_REMOTE_VERSION, remoteVersion)
            .apply()
    }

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
