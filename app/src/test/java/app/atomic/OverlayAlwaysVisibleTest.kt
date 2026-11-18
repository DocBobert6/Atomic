package app.atomic

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alpha.32: the player controls are always on screen. There is no
 * auto-hide timer and no tap-to-show, so the visibility decision has
 * no inputs and no expiry — this pins the removal: if a fade ever
 * comes back, it must go through overlayAlwaysVisible() and this
 * test, not slip back into GameScreen unnoticed.
 */
class OverlayAlwaysVisibleTest {
    @Test fun `overlay is always visible`() {
        assertTrue(overlayAlwaysVisible())
    }

    @Test fun `overlay stays visible on a repeated check`() {
        assertTrue(overlayAlwaysVisible())
        assertTrue(overlayAlwaysVisible())
    }
}
