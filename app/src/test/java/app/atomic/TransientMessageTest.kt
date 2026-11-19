package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.40: transient messages auto-hide after 3 s. */
class TransientMessageTest {
    @Test fun `visible at the moment it is set`() {
        assertTrue(transientMessageVisible(TransientMessage("State saved", 1000L), 1000L))
    }

    @Test fun `visible just before 3000 ms`() {
        assertTrue(transientMessageVisible(TransientMessage("State saved", 1000L), 3999L))
    }

    @Test fun `hidden at exactly 3000 ms`() {
        assertFalse(transientMessageVisible(TransientMessage("State saved", 1000L), 4000L))
    }

    @Test fun `hidden after 3000 ms`() {
        assertFalse(transientMessageVisible(TransientMessage("State saved", 1000L), 9000L))
    }

    @Test fun `no message is never visible`() {
        assertFalse(transientMessageVisible(null, 1000L))
    }

    @Test fun `a newer message gets its own full window`() {
        val first = TransientMessage("State saved", 0L)
        val second = TransientMessage("State loaded", 2500L)
        assertFalse(transientMessageVisible(first, 4000L))
        assertTrue(transientMessageVisible(second, 4000L))
        assertFalse(transientMessageVisible(second, 5500L))
    }

    @Test fun `hide fires for the message it was scheduled for`() {
        val shown = TransientMessage("State saved", 0L)
        assertFalse(shouldHideTransientMessage(shown, shown, 2999L))
        assertTrue(shouldHideTransientMessage(shown, shown, 3000L))
    }

    @Test fun `a stale hide never clears a newer message`() {
        val first = TransientMessage("State saved", 0L)
        val second = TransientMessage("State loaded", 2500L)
        assertFalse(shouldHideTransientMessage(second, first, 9000L))
    }

    @Test fun `expiring a transient message leaves the error message alone`() {
        // The error screen (SessionState.Error / PlayerError) is a
        // different path with its own message and its own lifetime: it
        // never goes through the transient slot, so a transient hide
        // firing must not change what the error screen says.
        val shown = TransientMessage("State saved", 0L)
        assertTrue(shouldHideTransientMessage(shown, shown, 3000L))
        assertEquals(
            "The graphics layer stopped working.",
            glFailureMessage(GlFailureKind.CHAIN),
        )
        assertEquals(
            "Could not start the graphics layer on this device.",
            glFailureMessage(GlFailureKind.VIEW_CREATION),
        )
    }
}
