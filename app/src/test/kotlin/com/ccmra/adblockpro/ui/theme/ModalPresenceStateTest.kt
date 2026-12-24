package com.ccmra.adblockpro.ui.theme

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
}
