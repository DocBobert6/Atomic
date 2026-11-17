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
    fun nonzeroMosaicDisablesSnapForThatScanline() {
        // Any nonzero mosaic field (offset 10) -> no snap, even in
        // mode 0 with all layers text.
        for (mosaic in listOf(1, 0x11, 0xFF, 0x0100, 0xFFFF)) {
            for (layer in 0..3) {
                assertFalse("mosaic $mosaic layer $layer",
                    ScrollPhase.snapEligible(0, mosaic, layer))
            }
        }
    }

    @Test
    fun mosaicDisablesSnapInMode1Too() {
        assertFalse(ScrollPhase.snapEligible(1, 1, 0))
        assertFalse(ScrollPhase.snapEligible(1, 1, 1))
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
