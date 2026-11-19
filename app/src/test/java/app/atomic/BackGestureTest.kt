package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Back-gesture rule (alpha.36): the double-back exit state
 * machine and the in-game pause-toggle decision, pinned against
 * the real code (extracted verbatim by the pure-test runner —
 * see run-pure-tests.py). The Compose wiring (BackHandler in the
 * library and in the player, the prompt slot, the 2 s clear) is
 * verified by inspection (see INSPECTION.md); CI is the gate
 * for it.
 */
class BackGestureTest {

    @Test fun `window defaults to two seconds`() {
        assertEquals(2000L, DoubleBackExit().windowMs)
    }

    @Test fun `prompt text is press back again to exit`() {
        assertEquals("Press back again to exit", DOUBLE_BACK_EXIT_PROMPT)
    }

    @Test fun `first press arms and does not exit`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 1000L))
    }

    @Test fun `second press inside the window exits`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 1000L))
        assertTrue(exit.press(nowMs = 2500L))
    }

    @Test fun `second press at exactly the window edge exits`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 1000L))
        assertTrue(exit.press(nowMs = 3000L))
    }

    @Test fun `second press just past the window re-arms instead of exiting`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 1000L))
        assertFalse(exit.press(nowMs = 3001L))
        // The re-armed press exits on a prompt second press.
        assertTrue(exit.press(nowMs = 4000L))
    }

    @Test fun `a press long after arming does not exit`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 0L))
        assertFalse(exit.press(nowMs = 60_000L))
    }

    @Test fun `exit disarms so a later press arms again`() {
        val exit = DoubleBackExit()
        assertFalse(exit.press(nowMs = 1000L))
        assertTrue(exit.press(nowMs = 1500L))
        assertFalse(exit.press(nowMs = 2000L))
    }

    @Test fun `two machines are independent`() {
        val first = DoubleBackExit()
        val second = DoubleBackExit()
        assertFalse(first.press(nowMs = 1000L))
        assertFalse(second.press(nowMs = 1100L))
        assertTrue(first.press(nowMs = 1500L))
        assertFalse(second.press(nowMs = 4000L))
    }

    @Test fun `custom window is honoured`() {
        val exit = DoubleBackExit(windowMs = 500L)
        assertFalse(exit.press(nowMs = 1000L))
        assertFalse(exit.press(nowMs = 1600L))
    }

    @Test fun `back while running pauses`() {
        assertEquals(PlayerBackAction.PAUSE, playerBackAction(paused = false))
    }

    @Test fun `back while paused resumes`() {
        assertEquals(PlayerBackAction.RESUME, playerBackAction(paused = true))
    }
}
