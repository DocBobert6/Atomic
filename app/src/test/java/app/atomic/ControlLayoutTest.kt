package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the overlay layout model: fractions, clamps,
// clusters, visibility, racing size, and the Done commit rule.
class ControlLayoutTest {

    @Test
    fun `factory defaults match Poing's spots`() {
        val def = ControlLayout.DEFAULT
        assertEquals(10, def.controls.size)
        assertEquals(100, def.opacity)
        // D-pad: 144dp box, 16dp in, vertically centred on 923x411.
        val dpad = def.control(ControlId.DPAD)
        assertEquals(88f / 923f, dpad.cx, 0.001f)
        assertEquals(205.5f / 411f, dpad.cy, 0.001f)
        assertEquals(144, dpad.sizeDp)
        // A: 64dp circle, 16dp in from the right edge.
        val a = def.control(ControlId.A)
        assertEquals((923f - 16f - 32f) / 923f, a.cx, 0.001f)
        assertEquals(64, a.sizeDp)
        // FF trio: 48dp circles, bottom-right corner.
        assertEquals(48, def.control(ControlId.FF).sizeDp)
        assertEquals(48, def.control(ControlId.SLOW).sizeDp)
        assertEquals(48, def.control(ControlId.RW).sizeDp)
    }

    @Test
    fun `clamp keeps centres on screen and sizes in range`() {
        val spec = OverlayControl(ControlId.A, 0.0f, 1.5f, 500).clamped()
        assertEquals(0.03f, spec.cx, 0.001f)
        assertEquals(0.97f, spec.cy, 0.001f)
        assertEquals(220, spec.sizeDp)
        val safe = OverlayControl(ControlId.A, 0.0f, 0.0f, 64).clamped(minCx = 0.1f, maxCx = 0.9f, minCy = 0.2f, maxCy = 0.8f)
        assertEquals(0.1f, safe.cx, 0.001f)
        assertEquals(0.2f, safe.cy, 0.001f)
    }

    @Test
    fun `grouped move drags the cluster, separate move drags one control`() {
        val moved = ControlLayout.DEFAULT.moved(ControlId.A, 0.9f, 0.5f, grouped = true)
        // B moved by the same delta as A.
        val a0 = ControlLayout.DEFAULT.control(ControlId.A)
        val b0 = ControlLayout.DEFAULT.control(ControlId.B)
        val b1 = moved.control(ControlId.B)
        assertEquals(b0.cx + (0.9f - a0.cx), b1.cx, 0.001f)
        assertEquals(b0.cy + (0.5f - a0.cy), b1.cy, 0.001f)
        // Separate: B stays put.
        val single = ControlLayout.DEFAULT.moved(ControlId.A, 0.9f, 0.5f, grouped = false)
        assertEquals(b0.cx, single.control(ControlId.B).cx, 0.001f)
        assertEquals(b0.cy, single.control(ControlId.B).cy, 0.001f)
    }

    @Test
    fun `resize clamps to the 36 to 220 range`() {
        val big = ControlLayout.DEFAULT.resized(ControlId.A, 500, grouped = false)
        assertEquals(220, big.control(ControlId.A).sizeDp)
        val small = ControlLayout.DEFAULT.resized(ControlId.A, 10, grouped = false)
        assertEquals(36, small.control(ControlId.A).sizeDp)
        // Grouped resize: the pair takes the new size together.
        val pair = ControlLayout.DEFAULT.resized(ControlId.A, 80, grouped = true)
        assertEquals(80, pair.control(ControlId.A).sizeDp)
        assertEquals(80, pair.control(ControlId.B).sizeDp)
    }

    @Test
    fun `opacity clamps to 0 to 100`() {
        assertEquals(0, ControlLayout.DEFAULT.withOpacity(-5).opacity)
        assertEquals(100, ControlLayout.DEFAULT.withOpacity(150).opacity)
    }

    @Test
    fun `visibility - FF and slow motion have separate flags`() {
        // All three hidden: 7 of 10 render. FF on, slow off: 8.
        assertEquals(7, ControlLayout.DEFAULT.visibleControls(false, false, false).size)
        val ffOnly = ControlLayout.DEFAULT.visibleControls(true, false, false)
        assertEquals(8, ffOnly.size)
        assertTrue(ffOnly.any { it.id == ControlId.FF })
        assertTrue(ffOnly.none { it.id == ControlId.SLOW })
        // Slow on, FF off: only slow — impossible in Poing! (one toggle).
        val slowOnly = ControlLayout.DEFAULT.visibleControls(false, true, false)
        assertTrue(slowOnly.any { it.id == ControlId.SLOW })
        assertTrue(slowOnly.none { it.id == ControlId.FF })
        assertEquals(10, ControlLayout.DEFAULT.visibleControls(true, true, true).size)
    }

    @Test
    fun `snap rounds to the 8dp grid only when on`() {
        assertEquals(16f, ControlLayout.snap(15f, true), 0.001f)
        assertEquals(16f, ControlLayout.snap(13f, true), 0.001f)
        assertEquals(15f, ControlLayout.snap(15f, false), 0.001f)
    }

    @Test
    fun `safe fraction bounds never go tighter than the screen clamp`() {
        // No inset: the plain 0.03/0.97 clamp.
        assertEquals(0.03f to 0.97f, ControlLayout.safeFractionBounds(0f, 923f))
        // A 48dp cutout on a 923dp canvas: ~0.052.
        val (lo, hi) = ControlLayout.safeFractionBounds(48f, 923f)
        assertEquals(48f / 923f, lo, 0.001f)
        assertEquals(1f - 48f / 923f, hi, 0.001f)
        // Degenerate canvas: the plain clamp.
        assertEquals(0.03f to 0.97f, ControlLayout.safeFractionBounds(48f, 0f))
    }

    @Test
    fun `racing size grows the stick and restores it only from the racing size`() {
        val racing = ControlLayout.DEFAULT.withRacingSize()
        assertEquals(160, racing.control(ControlId.DPAD).sizeDp)
        assertEquals(144, racing.withoutRacingSize().control(ControlId.DPAD).sizeDp)
        // A hand-resized stick (e.g. 180) is left alone by racing-off.
        val hand = ControlLayout.DEFAULT.resized(ControlId.DPAD, 180, grouped = false)
        assertEquals(180, hand.withoutRacingSize().control(ControlId.DPAD).sizeDp)
        assertEquals(144, ControlLayout.FACTORY_STICK_SIZE_DP)
        assertEquals(30, ControlLayout.RACING_DEAD_ZONE_PCT)
    }

    @Test
    fun `done exactly on the default clears the override, anything else saves`() {
        assertEquals(LayoutCommit.CLEAR, layoutCommitFor(ControlLayout.DEFAULT, ControlLayout.DEFAULT))
        val moved = ControlLayout.DEFAULT.moved(ControlId.A, 0.9f, 0.5f, grouped = false)
        assertEquals(LayoutCommit.SAVE, layoutCommitFor(moved, ControlLayout.DEFAULT))
        // A different opacity is a different layout: save.
        assertEquals(LayoutCommit.SAVE, layoutCommitFor(ControlLayout.DEFAULT.withOpacity(80), ControlLayout.DEFAULT))
    }
}
