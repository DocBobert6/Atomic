package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — scroll-phase eligibility tests (Phase 2.7, pure Kotlin).
//
// The plan §4 gate as a per-scanline decision (mode + mosaic for one
// scanline — unlike dedup's per-frame decision, the snap is computed
// per fragment in the shader from that scanline's metadata).
// Mirrors the DedupEligibilityTest structure.
// SPDX-License-Identifier: GPL-3.0-or-later

class ScrollPhaseEligibilityTest {

    @Test
    fun mode0SnapsAllFourLayers() {
        for (layer in 0..3) {
            assertTrue("mode 0 layer $layer", ScrollPhase.snapEligible(0, 0, layer))
        }
    }

    @Test
    fun mode1SnapsBg0Bg1Only() {
        assertTrue(ScrollPhase.snapEligible(1, 0, 0))
        assertTrue(ScrollPhase.snapEligible(1, 0, 1))
        assertFalse(ScrollPhase.snapEligible(1, 0, 2))
        assertFalse(ScrollPhase.snapEligible(1, 0, 3))
    }

    @Test
    fun modes2To5NeverSnap() {
        for (mode in 2..5) {
            for (layer in 0..3) {
                assertFalse("mode $mode layer $layer", ScrollPhase.snapEligible(mode, 0, layer))
            }
        }
    }

    @Test
    fun mosaicDisablesSnapOnlyForItsOwnLayer() {
        // Phase 2.6: the gate is per-layer now. Mosaic on BG0 only
        // (enable byte 0b0001) disables the snap for BG0 — BG1-3
        // keep snapping on the same scanline. Mosaic on all layers
        // (0b1111) disables it for all four.
        for (layer in 0..3) {
            val want = layer != 0
            if (want) assertTrue("enable 0b0001 layer $layer",
                ScrollPhase.snapEligible(0, 0b0001, layer))
            else assertFalse("enable 0b0001 layer $layer",
                ScrollPhase.snapEligible(0, 0b0001, layer))
        }
        for (layer in 0..3) {
            assertFalse("enable 0b1111 layer $layer",
                ScrollPhase.snapEligible(0, 0b1111, layer))
        }
        // Out-of-range bits (the core only sets bits 0-3) disable
        // nothing: enable 0x0100 snaps all four layers in mode 0.
        for (layer in 0..3) {
            assertTrue("enable 0x0100 layer $layer",
                ScrollPhase.snapEligible(0, 0x0100, layer))
        }
    }

    @Test
    fun mosaicDisablesSnapInMode1Too() {
        // Mosaic on BG1 only: BG0 still snaps in mode 1, BG1 does not.
        assertTrue(ScrollPhase.snapEligible(1, 0b0010, 0))
        assertFalse(ScrollPhase.snapEligible(1, 0b0010, 1))
    }

    @Test
    fun objIsNeverSnapped() {
        // There is no OBJ entry in the gate: the snap is BG-only by
        // construction (snapEligible takes a BG layer index 0..3).
        // Layers outside 0..3 are not eligible in any mode.
        for (mode in 0..5) {
            assertFalse("mode $mode layer 4", ScrollPhase.snapEligible(mode, 0, 4))
            assertFalse("mode $mode layer -1", ScrollPhase.snapEligible(mode, 0, -1))
        }
    }
}
