package com.ccmra.adblockpro.ui

import android.content.Context

/** Visual design system chosen by the user. Defaults to Miuix (HyperOS 3) as primary UI. */
enum class UiStyle(val storageKey: String, val label: String, val subtitle: String) {
    MIUIX("miuix", "澎湃 Miuix", "HyperOS 3 悬浮底栏、一体白卡与雷达动效"),
    MATERIAL("material", "Material 3", "Android 原生 M3 分段圆角卡片与莫奈取色"),
    ;

    companion object {
        fun fromKey(key: String?): UiStyle = when (key) {
            MATERIAL.storageKey -> MATERIAL
            MIUIX.storageKey -> MIUIX
            else -> MIUIX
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

/** Curated accent palettes — monochrome for Miuix, pure Monet palettes for Material 3. */
enum class AccentPalette(val storageKey: String, val label: String) {
    MONO("mono", "极简黑白"),
    BLUE("blue", "晴空蓝"),
    GREEN("green", "翡翠绿"),
    PURPLE("purple", "丁香紫"),
    DYNAMIC("dynamic", "莫奈取色"),
    ;

    fun coerceFor(style: UiStyle): AccentPalette =
        if (style == UiStyle.MATERIAL && this == MONO) DYNAMIC else this

    companion object {
        fun fromKey(key: String?): AccentPalette = entries.firstOrNull { it.storageKey == key } ?: MONO

        fun availableFor(style: UiStyle): List<AccentPalette> =
            if (style == UiStyle.MATERIAL) entries.filter { it != MONO } else entries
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
    val style: UiStyle = UiStyle.MIUIX,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accent: AccentPalette = AccentPalette.MONO,
    val fontScale: FontScaleOption = FontScaleOption.SIZE_13,
)

internal data class ResolvedUiPreferences(
    val state: UiPreferencesState,
    val migratedStyleToMiuix: Boolean,
)

/**
 * Pure preference resolver so one-time legacy `material` -> `miuix` silent migration
 * is deterministic and covered by JVM unit tests.
 */
internal fun resolveLoadedUiPreferences(
    storedStyle: String?,
    storedTheme: String?,
    storedAccent: String?,
    storedFont: String?,
    alreadyMigratedToMiuix: Boolean,
): ResolvedUiPreferences {
    val shouldMigrate = !alreadyMigratedToMiuix && (storedStyle == null || storedStyle == UiStyle.MATERIAL.storageKey)
    val style = if (shouldMigrate) UiStyle.MIUIX else UiStyle.fromKey(storedStyle)
    val accent = AccentPalette.fromKey(storedAccent).coerceFor(style)
    return ResolvedUiPreferences(
        state = UiPreferencesState(
            style = style,
            themeMode = ThemeMode.fromKey(storedTheme),
            accent = accent,
            fontScale = FontScaleOption.fromKey(storedFont),
        ),
        migratedStyleToMiuix = !alreadyMigratedToMiuix,
    )
}

internal fun encodeDismissedStormKeys(keys: List<String>): String =
    keys.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")

internal fun decodeDismissedStormKeys(raw: String?): List<String> =
    raw.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()

internal fun pruneDismissedStormKeys(
    dismissed: List<String>,
    liveStormKeys: Set<String>?,
): List<String> = if (liveStormKeys == null) dismissed else dismissed.filter { it in liveStormKeys }

object UiPreferencesStore {
    private const val PREFS = "abp_ui_prefs"
    private const val KEY_STYLE = "ui_style_v2"
    private const val KEY_STYLE_MIGRATED_MIUIX = "ui_style_migrated_miuix_v1"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_palette"
    private const val KEY_FONT_SCALE = "font_scale_v2"
    private const val KEY_UPDATE_CHECKED_AT = "module_update_checked_at"
    private const val KEY_UPDATE_REMOTE_VERSION = "module_update_remote_version"
    private const val KEY_DISMISSED_STORM_KEYS = "dismissed_retry_storm_keys_v1"
    private const val UPDATE_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    fun readDismissedStormKeys(context: Context): List<String> =
        decodeDismissedStormKeys(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_DISMISSED_STORM_KEYS, null),
        )

    fun writeDismissedStormKeys(context: Context, keys: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DISMISSED_STORM_KEYS, encodeDismissedStormKeys(keys))
            .apply()
    }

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
        val resolved = resolveLoadedUiPreferences(
            storedStyle = prefs.getString(KEY_STYLE, null),
            storedTheme = prefs.getString(KEY_THEME, null),
            storedAccent = prefs.getString(KEY_ACCENT, null),
            storedFont = prefs.getString(KEY_FONT_SCALE, null),
            alreadyMigratedToMiuix = prefs.getBoolean(KEY_STYLE_MIGRATED_MIUIX, false),
        )
        if (resolved.migratedStyleToMiuix) {
            prefs.edit()
                .putBoolean(KEY_STYLE_MIGRATED_MIUIX, true)
                .putString(KEY_STYLE, resolved.state.style.storageKey)
                .putString(KEY_ACCENT, resolved.state.accent.storageKey)
                .apply()
        }
        return resolved.state
    }

    fun write(context: Context, state: UiPreferencesState) {
        val normalizedAccent = state.accent.coerceFor(state.style)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STYLE_MIGRATED_MIUIX, true)
            .putString(KEY_STYLE, state.style.storageKey)
            .putString(KEY_THEME, state.themeMode.storageKey)
            .putString(KEY_ACCENT, normalizedAccent.storageKey)
            .putString(KEY_FONT_SCALE, state.fontScale.storageKey)
            .apply()
    }
}
