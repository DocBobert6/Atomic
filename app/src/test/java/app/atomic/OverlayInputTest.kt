package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the overlay input gates (D-pad + stick share the
// ratio rule; audit bug 2's diagonal dead band is gone).
class OverlayInputTest {

    @Test
    fun `dpad cardinal registers just past the dead zone`() {
        // Straight right, magnitude 0.3 (past 0.22, well under the old 0.35 axis threshold).
        val mask = OverlayInput.dpadDirection(0.8f, 0.5f, 1.0f)
        assertEquals(GbaInput.RIGHT, mask)
    }

    @Test
    fun `dpad diagonal registers as soon as it clears the dead zone`() {
        // 45 degrees, magnitude ~0.31: inside the OLD dead band
        // (0.22-0.495 at 45 degrees reported nothing) — the ratio
        // rule reports the diagonal as soon as the dead zone clears.
        // Press at 0.61, 0.61 in a 1px pad: dx = dy = 0.22, mag ~0.31.
        // +x is right, +y is down, so this is DOWN+RIGHT.
        val mask = OverlayInput.dpadDirection(0.61f, 0.61f, 1.0f)
        assertEquals(GbaInput.DOWN or GbaInput.RIGHT, mask)
    }

    @Test
    fun `dpad centre press is neutral`() {
        assertEquals(0, OverlayInput.dpadDirection(0.5f, 0.5f, 1.0f))
        assertEquals(0, OverlayInput.dpadDirection(0.55f, 0.55f, 1.0f))
    }

    @Test
    fun `dpad near-cardinal stays cardinal`() {
        // Mostly right, slightly up: smaller/larger = 0.1/0.5 < 0.35.
        val mask = OverlayInput.dpadDirection(0.9f, 0.45f, 1.0f)
        assertEquals(GbaInput.RIGHT, mask)
    }

    @Test
    fun `stick direction matches the dpad gate`() {
        assertEquals(GbaInput.RIGHT, StickInput.direction(0.8f, 0.0f))
        assertEquals(GbaInput.UP or GbaInput.RIGHT, StickInput.direction(0.6f, -0.6f))
        assertEquals(0, StickInput.direction(0.1f, 0.1f))
    }

    @Test
    fun `stick dead zone is adjustable`() {
        // 50% dead zone swallows a 0.4 push; 0% passes a 0.05 push.
        assertEquals(0, StickInput.direction(0.4f, 0.0f, 0.5f))
        assertEquals(GbaInput.RIGHT, StickInput.direction(0.05f, 0.0f, 0.0f))
    }

    @Test
    fun `stick clamp keeps the knob in the base`() {
        val (x, y) = StickInput.clamp(2.0f, 0.0f)
        assertEquals(1.0f, x, 0.001f)
        assertEquals(0.0f, y, 0.001f)
        val (cx, cy) = StickInput.clamp(0.3f, 0.4f)
        assertEquals(0.3f, cx, 0.001f)
        assertEquals(0.4f, cy, 0.001f)
    }

    @Test
    fun `dead zone percent clamps to the 0 to 50 range`() {
        assertEquals(0.0f, StickInput.deadZoneFraction(-5), 0.001f)
        assertEquals(0.22f, StickInput.deadZoneFraction(22), 0.001f)
        assertEquals(0.5f, StickInput.deadZoneFraction(99), 0.001f)
    }

    @Test
    fun `actuation fires only on direction transitions`() {
        assertTrue(ActuationDetector.isActuation(0, GbaInput.UP))
        assertTrue(ActuationDetector.isActuation(GbaInput.UP, GbaInput.UP or GbaInput.RIGHT))
        // Steady hold: no click. Release: no click. Button bits ignored.
        assertTrue(!ActuationDetector.isActuation(GbaInput.UP, GbaInput.UP))
        assertTrue(!ActuationDetector.isActuation(GbaInput.UP, 0))
        assertTrue(!ActuationDetector.isActuation(GbaInput.UP, GbaInput.UP or GbaInput.A))
    }

    @Test
    fun `left control name parses with dpad default`() {
        assertEquals(LeftControl.STICK, leftControlFromName("stick"))
        assertEquals(LeftControl.DPAD, leftControlFromName("dpad"))
        assertEquals(LeftControl.DPAD, leftControlFromName(null))
        assertEquals(LeftControl.DPAD, leftControlFromName("STICK".lowercase().replace("stick", "bogus")))
    }
}
