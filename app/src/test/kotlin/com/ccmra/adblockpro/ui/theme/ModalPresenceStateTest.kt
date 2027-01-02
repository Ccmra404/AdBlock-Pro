package com.ccmra.adblockpro.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalPresenceStateTest {

    @Test
    fun `tracks nested modal acquire and release without underflow`() {
        val state = ModalPresenceState()

        assertFalse(state.isOpen)

        state.acquire()
        assertTrue(state.isOpen)

        state.acquire()
        assertTrue("second modal must keep the bar hidden", state.isOpen)

        state.release()
        assertTrue("bar stays hidden until the last modal closes", state.isOpen)

        state.release()
        assertFalse(state.isOpen)

        state.release()
        assertFalse("extra release must not underflow the counter", state.isOpen)
    }

    @Test
    fun `squircle geometry clamps tiny and empty bounds cleanly`() {
        val (extNormal, handleNormal) = computeSquircleGeometry(300f, 120f, 48f)
        assertEquals(60f, extNormal, 0.01f)
        assertEquals(15.6f, handleNormal, 0.01f)

        val (extTiny, _) = computeSquircleGeometry(4f, 4f, 48f)
        assertEquals(2f, extTiny, 0.01f)

        val (extEmpty, handleEmpty) = computeSquircleGeometry(0f, 100f, 48f)
        assertEquals(0f, extEmpty, 0.01f)
        assertEquals(0f, handleEmpty, 0.01f)
    }
}
