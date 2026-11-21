package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.63 — temporal reuse for the OAM-affine producer (item 17).
// The sprite pass reads the raw OAM snapshot and the VRAM, so an
// OAM write or a VRAM write invalidates the stored 2x texture even
// when the plane hash is unchanged (the winning sprite's matrix can
// change while its 1x pixels stay identical). The guard is the OAM
// generation at the last scanline plus the affine frame's VRAM
// version + epoch, exactly like the affine/bitmap minification-hole
// guard. Follows TemporalReuseTest's shape (all layers static, all
// hashes equal, producers OAM-affine on the OBJ layer only).
// SPDX-License-Identifier: GPL-3.0-or-later
class TemporalReuseOamTest {

    private fun staticField(): MotionField {
        // All five layers static (TemporalReuseTest's fieldWith).
        val static = BooleanArray(MOTION_LAYERS) { true }
        val per = Array(MOTION_SCANLINES) { _ ->
            Array(MOTION_LAYERS) { i -> LayerMotion(0, 0, !static[i], null) }
        }
        return MotionField(per, static.copyOf(), static.any { !it })
    }

    private fun hashes(): LongArray = LongArray(MOTION_LAYERS) { 42L }

    private fun oamProducers(): IntArray =
        IntArray(MOTION_LAYERS) { i ->
            if (i == MOTION_LAYERS - 1) PRODUCER_OAM_AFFINE else PRODUCER_SCALEFX
        }

    @Test
    fun `oam-affine layer reuses when OAM and VRAM are unchanged`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        // Baseline frame: everything renders fresh.
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // Steady frame: same hashes, same producers, same OAM
        // generation, same VRAM version + epoch — the OBJ layer
        // reuses.
        val decided = tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        assertTrue(decided[MOTION_LAYERS - 1])
    }

    @Test
    fun `oam-affine layer re-renders when the OAM generation moves`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // OAM was written mid-frame (generation 3 -> 4): the
        // stored texture was built from the old OAM.
        val decided = tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 4)
        assertFalse(decided[MOTION_LAYERS - 1])
    }

    @Test
    fun `oam-affine layer re-renders when VRAM moves but OAM does not`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // A tile rewrite (VRAM version 7 -> 8) can change texels
        // the 1x plane skips, with the OAM untouched.
        val decided = tracker.update(field, hashes(), producers, 8, 1, true, oamVersion = 3)
        assertFalse(decided[MOTION_LAYERS - 1])
    }

    @Test
    fun `oam-affine layer re-renders when the epoch moves but OAM does not`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // A save-state load (epoch 1 -> 2) may have changed the
        // content without moving the versions.
        val decided = tracker.update(field, hashes(), producers, 7, 2, true, oamVersion = 3)
        assertFalse(decided[MOTION_LAYERS - 1])
    }

    @Test
    fun `oam-affine layer never reuses when the OAM version is unknown`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // No OAM frame arrived this frame: unknown means changed.
        val decided = tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = null)
        assertFalse(decided[MOTION_LAYERS - 1])
    }

    @Test
    fun `scalefx layers are unaffected by the OAM version`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val producers = oamProducers()
        tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 3)
        // The OAM generation moved, but the BG layers are ScaleFX:
        // they never read the OAM, so they still reuse.
        val decided = tracker.update(field, hashes(), producers, 7, 1, true, oamVersion = 9)
        for (i in 0 until MOTION_LAYERS - 1) assertTrue(decided[i])
    }

    @Test
    fun `producer switch to oam-affine blocks reuse`() {
        val tracker = TemporalReuseTracker()
        val field = staticField()
        val scalefx = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        tracker.update(field, hashes(), scalefx, 7, 1, true, oamVersion = 3)
        // This frame the OBJ layer renders through the sprite pass
        // for the first time: a different producer may produce a
        // different 2x output from the same 1x plane.
        val decided = tracker.update(field, hashes(), oamProducers(), 7, 1, true, oamVersion = 3)
        assertFalse(decided[MOTION_LAYERS - 1])
    }
}
