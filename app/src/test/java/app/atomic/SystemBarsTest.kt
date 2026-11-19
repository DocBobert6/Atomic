package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.42: immersive mode in a game — which screen hides the system bars. */
class SystemBarsTest {
    private val entry = GameEntry(sha = "abc123", title = "Test Game", fileName = "abc123.gba")

    @Test fun `a game hides the bars`() {
        assertTrue(shouldHideSystemBars(AtomicScreen.Player(entry)))
    }

    @Test fun `the library shows the bars`() {
        assertFalse(shouldHideSystemBars(AtomicScreen.Library))
    }

    @Test fun `settings shows the bars`() {
        assertFalse(shouldHideSystemBars(AtomicScreen.Settings))
    }

    @Test fun `licences shows the bars`() {
        assertFalse(shouldHideSystemBars(AtomicScreen.Licences))
    }

    @Test fun `developer shows the bars`() {
        assertFalse(shouldHideSystemBars(AtomicScreen.Developer))
    }

    @Test fun `trace shows the bars`() {
        assertFalse(shouldHideSystemBars(AtomicScreen.Trace))
    }

    @Test fun `a paused game still hides the bars`() {
        // Pausing does not change the screen: the Paused column is
        // a state inside the Player composition, so the decision
        // for the Player screen still applies — the bars stay hidden.
        assertTrue(shouldHideSystemBars(AtomicScreen.Player(entry)))
    }

    @Test fun `the layout editor over a paused game still hides the bars`() {
        // The editor is an overlay inside the Player composition
        // too, not a screen of its own — the bars stay hidden
        // while it is open, exactly as while the game is running.
        assertTrue(shouldHideSystemBars(AtomicScreen.Player(entry)))
    }
}
