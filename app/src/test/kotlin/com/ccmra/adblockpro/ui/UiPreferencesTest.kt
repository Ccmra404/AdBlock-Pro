package com.ccmra.adblockpro.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPreferencesTest {

    @Test
    fun defaultsToMiuixAndFontSize13() {
        val defaults = UiPreferencesState()
        assertEquals(UiStyle.MIUIX, defaults.style)
        assertEquals(AccentPalette.MONO, defaults.accent)
        assertEquals(FontScaleOption.SIZE_13, defaults.fontScale)
        assertEquals("13", defaults.fontScale.label)
        assertEquals(0.875f, defaults.fontScale.multiplier, 0.0001f)
    }

    @Test
    fun parsesStoredPreferenceKeysSafely() {
        assertEquals(UiStyle.MIUIX, UiStyle.fromKey("miuix"))
        assertEquals(UiStyle.MATERIAL, UiStyle.fromKey("material"))
        assertEquals(UiStyle.MIUIX, UiStyle.fromKey(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromKey("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("invalid"))
        assertEquals(AccentPalette.BLUE, AccentPalette.fromKey("blue"))
        assertEquals(AccentPalette.MONO, AccentPalette.fromKey(null))
        assertEquals(FontScaleOption.SIZE_11, FontScaleOption.fromKey("11"))
        assertEquals(FontScaleOption.SIZE_13, FontScaleOption.fromKey(null))
        assertEquals(FontScaleOption.SIZE_16, FontScaleOption.fromKey("16"))
    }

    @Test
    fun silentlyMigratesLegacyMaterialOnceAndRespectsLaterManualChoice() {
        val migrated = resolveLoadedUiPreferences(
            storedStyle = "material",
            storedTheme = "light",
            storedAccent = "mono",
            storedFont = "13",
            alreadyMigratedToMiuix = false,
        )
        assertEquals(UiStyle.MIUIX, migrated.state.style)
        assertEquals(AccentPalette.MONO, migrated.state.accent)
        assertTrue(migrated.migratedStyleToMiuix)

        val manualMaterial = resolveLoadedUiPreferences(
            storedStyle = "material",
            storedTheme = "light",
            storedAccent = "mono",
            storedFont = "13",
            alreadyMigratedToMiuix = true,
        )
        assertEquals(UiStyle.MATERIAL, manualMaterial.state.style)
        assertEquals(AccentPalette.DYNAMIC, manualMaterial.state.accent)
        assertFalse(manualMaterial.migratedStyleToMiuix)
    }

    @Test
    fun hidesMonochromeAccentInMaterial3AndKeepsItInMiuix() {
        assertFalse(AccentPalette.availableFor(UiStyle.MATERIAL).contains(AccentPalette.MONO))
        assertTrue(AccentPalette.availableFor(UiStyle.MIUIX).contains(AccentPalette.MONO))
        assertEquals(AccentPalette.DYNAMIC, AccentPalette.MONO.coerceFor(UiStyle.MATERIAL))
        assertEquals(AccentPalette.MONO, AccentPalette.MONO.coerceFor(UiStyle.MIUIX))
    }

    @Test
    fun encodesDecodesAndPrunesDismissedStormKeys() {
        val raw = encodeDismissedStormKeys(listOf("101:ads.example.com", "", "101:ads.example.com", "202:log.example.com"))
        val decoded = decodeDismissedStormKeys(raw)
        assertEquals(listOf("101:ads.example.com", "202:log.example.com"), decoded)

        assertEquals(decoded, pruneDismissedStormKeys(decoded, null))
        assertEquals(
            listOf("202:log.example.com"),
            pruneDismissedStormKeys(decoded, setOf("202:log.example.com", "303:other.example.com")),
        )
        assertEquals(emptyList<String>(), pruneDismissedStormKeys(decoded, emptySet()))
    }
}
