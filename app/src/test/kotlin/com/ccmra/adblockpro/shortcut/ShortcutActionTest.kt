package com.ccmra.adblockpro.shortcut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutActionTest {

    @Test
    fun `maps the two actions declared in shortcuts xml`() {
        assertEquals(
            ShortcutAction.ToggleTakeover,
            ShortcutAction.fromAction("com.ccmra.adblockpro.action.TOGGLE_TAKEOVER"),
        )
        assertEquals(
            ShortcutAction.ClearCache,
            ShortcutAction.fromAction("com.ccmra.adblockpro.action.CLEAR_CACHE"),
        )
    }

    @Test
    fun `ignores anything outside the allowlist`() {
        assertNull(ShortcutAction.fromAction(null))
        assertNull(ShortcutAction.fromAction(""))
        assertNull(ShortcutAction.fromAction("android.intent.action.MAIN"))
        assertNull(ShortcutAction.fromAction("com.ccmra.adblockpro.action.TOGGLE_TAKEOVER_EXTRA"))
        assertNull(ShortcutAction.fromAction("com.ccmra.adblockpro.action.toggle_takeover"))
        assertNull(ShortcutAction.fromAction(" com.ccmra.adblockpro.action.CLEAR_CACHE"))
        assertNull(ShortcutAction.fromAction("com.ccmra.adblockpro.action.CLEAR_CACHE\n"))
    }
}
