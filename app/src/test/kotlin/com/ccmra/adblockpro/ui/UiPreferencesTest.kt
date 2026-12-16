package com.ccmra.adblockpro.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UiPreferencesTest {

    @Test
    fun xiaomiDevicesDefaultToMiuixAndOthersToMaterial() {
        assertEquals(UiStyle.MIUIX, UiStyle.defaultForDevice("Xiaomi"))
        assertEquals(UiStyle.MIUIX, UiStyle.defaultForDevice("Redmi"))
        assertEquals(UiStyle.MIUIX, UiStyle.defaultForDevice("POCO"))
        assertEquals(UiStyle.MATERIAL, UiStyle.defaultForDevice("Google"))
        assertEquals(UiStyle.MATERIAL, UiStyle.defaultForDevice("samsung"))
    }

    @Test
    fun parsesStoredPreferenceKeysSafely() {
        assertEquals(UiStyle.MIUIX, UiStyle.fromKey("miuix"))
        assertEquals(UiStyle.MATERIAL, UiStyle.fromKey("material"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromKey("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("invalid"))
        assertEquals(AccentPalette.BLUE, AccentPalette.fromKey("blue"))
        assertEquals(AccentPalette.MONO, AccentPalette.fromKey(null))
    }
}
