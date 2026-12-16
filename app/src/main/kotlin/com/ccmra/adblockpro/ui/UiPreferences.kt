package com.ccmra.adblockpro.ui

import android.content.Context
import android.os.Build

/** Visual design system chosen by the user. */
enum class UiStyle(val storageKey: String, val label: String, val subtitle: String) {
    MIUIX("miuix", "澎湃 Miuix", "HyperOS 连续曲率圆角与澎湃分组卡片"),
    MATERIAL("material", "Android 原生 Material 3", "原生 M3 卡片与胶囊导航"),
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
    BLUE("blue", "晴空蓝"),
    PURPLE("purple", "丁香紫"),
    GREEN("green", "翡翠绿"),
    DYNAMIC("dynamic", "系统动态取色"),
    ;

    companion object {
        fun fromKey(key: String?): AccentPalette = entries.firstOrNull { it.storageKey == key } ?: MONO
    }
}

data class UiPreferencesState(
    val style: UiStyle = UiStyle.defaultForDevice(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: AccentPalette = AccentPalette.MONO,
)

object UiPreferencesStore {
    private const val PREFS = "abp_ui_prefs"
    private const val KEY_STYLE = "ui_style"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_palette"

    fun read(context: Context): UiPreferencesState {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UiPreferencesState(
            style = UiStyle.fromKey(prefs.getString(KEY_STYLE, null)),
            themeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME, null)),
            accent = AccentPalette.fromKey(prefs.getString(KEY_ACCENT, null)),
        )
    }

    fun write(context: Context, state: UiPreferencesState) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STYLE, state.style.storageKey)
            .putString(KEY_THEME, state.themeMode.storageKey)
            .putString(KEY_ACCENT, state.accent.storageKey)
            .apply()
    }
}
