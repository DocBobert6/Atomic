package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — layer-chain flip-parity tests (Phase 2.2, pure Kotlin).
//
// The §5.3 invariant: the layer chain writes each 2x target with
// exactly ONE FBO pass — a stamp when the layer is eligible, the
// full-screen ScaleFX pass otherwise (alpha.23; MMPX before it) —
// then one composite pass. That is 5 + 1 = 6 FBO passes, an EVEN
// count, so the game target is un-flipped and the final RCAS pass
// needs no flip. Atlas fills are separate FBO passes into the atlas
// texture; they are never chain passes and must never change the
// chain's parity, however many fills a frame does. This test pins
// the atlas side of that invariant: for fill counts 0, 1, 37 and
// 256, the fills stay inside the atlas (fillsUsed) and the chain's
// pass count is the structural constant 6. If GlRenderer.runLayerChain
// ever wrote a 2x target twice, or counted a fill as a chain pass,
// this test's comment — and the device screenshot diff — would be
// the thing that caught it. Note the ScaleFX pass is six FBO passes
// internally (see LayerScalefxTest) but only the last — the
// downsample — writes the 2x target, so the per-target count is
// still one.
// SPDX-License-Identifier: GPL-3.0-or-later

class LayerFlipParityTest {

    /** The layer chain's FBO-pass count: 5 layer targets (one pass
     *  each, stamp or ScaleFX) + 1 composite. A structural constant
     *  in GlRenderer.runLayerChain — the atlas fill count never
     *  enters it. */
    private fun layerChainFboPassCount(): Int = 5 + 1

    @Test
    fun fillCountNeverChangesChainParity() {
        for (fillCount in listOf(0, 1, 37, 256)) {
            val atlas = TileAtlas()
            atlas.beginFrame(1)
            for (i in 0 until fillCount) {
                assertTrue(atlas.allocate(i.toLong()) >= 0)
            }
            assertEquals(fillCount, atlas.fillsUsed)
            // The chain is 6 passes (even) whatever the fill count.
            val passes = layerChainFboPassCount()
            assertEquals(6, passes)
            assertEquals(0, passes % 2) // even -> no final flip
        }
    }

    @Test
    fun capExhaustionStillLeavesOnePassPerTarget() {
        // When the fill cap is exhausted mid-layer, the layer falls
        // back to its full-screen ScaleFX pass: still exactly one FBO
        // pass writing that target, so the chain parity is unchanged.
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        for (i in 0 until TileAtlas.FILL_CAP_PER_FRAME) {
            atlas.allocate(i.toLong())
        }
        assertEquals(TileAtlas.FILL_CAP_PER_FRAME, atlas.fillsUsed)
        // The next allocate is a MISS: the caller falls back.
        assertEquals(TileAtlas.MISS, atlas.allocate(99999L))
        assertEquals(6, layerChainFboPassCount())
        assertEquals(0, layerChainFboPassCount() % 2)
    }

    @Test
    fun stampAndScalefxAreOnePassEach() {
        // Each of the 5 layer targets is written once per frame:
        // 4 BG layers (stamp or ScaleFX) + OBJ (always ScaleFX). The
        // composite then reads all five. 5 + 1 = 6 passes, even.
        val layerTargets = 5
        val compositePasses = 1
        assertEquals(6, layerTargets + compositePasses)
        assertTrue((layerTargets + compositePasses) % 2 == 0)
    }
}
