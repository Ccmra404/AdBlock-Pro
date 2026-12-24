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
        assertTrue(state.isOpen, "second modal must keep the bar hidden")

        state.release()
        assertTrue(state.isOpen, "bar stays hidden until the last modal closes")

        state.release()
        assertFalse(state.isOpen)

        state.release()
        assertFalse(state.isOpen, "extra release must not underflow the counter")
    }
}
