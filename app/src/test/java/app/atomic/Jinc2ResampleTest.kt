package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Atomic — JINC2 final resample, shape (b) (alpha.44), superseded
// by the jinc2×xBR hybrid final stage (alpha.46, shape S2b).
//
// The layer chain's composite runs at the 2x grid (480x320) with
// point priority, then the hybrid final stage takes it to the
// game area — the composite no longer resamples to the game area
// itself, and the chain name says so. These tests pin the two pure
// decisions: the composite target size and the chain name per
// toggle. The GL wiring (drawComposite's uPointSample/uLinearOutput,
// the six unflipped hybrid passes into the game target, RCAS still
// unflipped) needs a GL context and is verified by inspection (see
// INSPECTION.md); CI is the gate. The pixel numbers — real-edge
// width 1.36 -> 1.02 px, checker 1.134 -> 1.204, sine MTF@0.2
// 0.9615 -> 0.9827 — are proven host-side by the Python harness
// (verify-alpha46/hybrid_host_test.py, importing the proof's
// super_xbr_proof.py); the JVM cannot run the shader.
// Old-code discrimination: reverting layerChainNameFor to the
// single-"jinc2" string, or the composite target to the game area,
// fails these tests (see discrim.py).
// SPDX-License-Identifier: GPL-3.0-or-later
class Jinc2ResampleTest {

    @Test fun `the composite runs at the 2x grid`() {
        assertEquals(480 to 320, layerCompositeTargetSize())
    }

    @Test fun `the plain layer chain names the hybrid resample`() {
        assertEquals(
            "gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            layerChainNameFor(ditherEnabled = false, debandingEnabled = false),
        )
    }

    @Test fun `dither and deband markers stay ahead of the resample`() {
        assertEquals(
            "gl:layers>deband>dither>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            layerChainNameFor(ditherEnabled = true, debandingEnabled = true),
        )
        assertEquals(
            "gl:layers>dither>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            layerChainNameFor(ditherEnabled = true, debandingEnabled = false),
        )
        assertEquals(
            "gl:layers>deband>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            layerChainNameFor(ditherEnabled = false, debandingEnabled = true),
        )
    }

    @Test fun `the resample is after the composite, not in place of it`() {
        // The name carries both stages in order: the composite
        // still runs (at 2x), and the hybrid stage is an added pass after it —
        // a name with only one of the two would be a different
        // chain (the single-JINC2 shape, or the old bilinear composite).
        val name = layerChainNameFor(ditherEnabled = false, debandingEnabled = false)
        val compositeAt = name.indexOf("composite2x")
        val jinc2At = name.indexOf("hybrid-jinc2-xbr")
        assertEquals(true, compositeAt >= 0 && jinc2At > compositeAt)
    }
}
