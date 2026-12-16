package com.ccmra.adblockpro.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UiPreferencesTest {

    @Test
    fun defaultsToMaterial3AndFontSize13() {
        val defaults = UiPreferencesState()
        assertEquals(UiStyle.MATERIAL, defaults.style)
        assertEquals(FontScaleOption.SIZE_13, defaults.fontScale)
        assertEquals("13", defaults.fontScale.label)
        assertEquals(0.875f, defaults.fontScale.multiplier, 0.0001f)
    }

    @Test
    fun parsesStoredPreferenceKeysSafely() {
        assertEquals(UiStyle.MIUIX, UiStyle.fromKey("miuix"))
        assertEquals(UiStyle.MATERIAL, UiStyle.fromKey("material"))
        assertEquals(UiStyle.MATERIAL, UiStyle.fromKey(null))
        assertEquals(ThemeMode.DARK, ThemeMode.fromKey("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("invalid"))
        assertEquals(AccentPalette.BLUE, AccentPalette.fromKey("blue"))
        assertEquals(AccentPalette.MONO, AccentPalette.fromKey(null))
        assertEquals(FontScaleOption.SIZE_11, FontScaleOption.fromKey("11"))
        assertEquals(FontScaleOption.SIZE_13, FontScaleOption.fromKey(null))
        assertEquals(FontScaleOption.SIZE_16, FontScaleOption.fromKey("16"))
    }
}
