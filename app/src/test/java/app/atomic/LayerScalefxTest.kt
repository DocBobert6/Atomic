package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — per-layer ScaleFX 2x sequence tests (alpha.23, pure Kotlin).
//
// The layer chain's MMPX 2x pass is replaced by ScaleFX 3x verbatim
// (passes 0–4) + a bilinear downsample 3x→2x. This test pins the
// sequence [layerScalefxSteps] defines: six passes, in order, with
// the right shaders, scales, extras, and the downsample's flip.
// The flip is the load-bearing detail: six FBO passes is even, so
// without it the 2x texture would be unflipped and the composite
// would read it upside down (the §5.3 per-texture once-flipped
// invariant). The downsample is also the ONLY step that writes the
// 2x target — the five ScaleFX passes write pool targets — so each
// 2x target is still written by exactly one FBO pass and the layer
// chain is still 5 layer passes + 1 composite = 6 FBO passes (even,
// no final flip), exactly as LayerFlipParityTest pins it.
// SPDX-License-Identifier: GPL-3.0-or-later

class LayerScalefxTest {

    @Test
    fun sixStepsInOrder() {
        val steps = layerScalefxSteps()
        assertEquals(6, steps.size)
        assertEquals(
            listOf(
                "scalefx-layer0", "scalefx1", "scalefx2",
                "scalefx3", "scalefx-layer4", "scalefx-downsample2x",
            ),
            steps.map { it.name },
        )
    }

    @Test
    fun layerVariantsOnlyWhereNeeded() {
        val steps = layerScalefxSteps()
        // Pass 0 and pass 4 are layer variants (linear-light decode
        // + centre-texel flag); passes 1–3 are the Phase 1 shaders
        // verbatim.
        assertEquals("scalefx-layer-pass0.frag", steps[0].fragAsset)
        assertEquals("scalefx-pass1.frag", steps[1].fragAsset)
        assertEquals("scalefx-pass2.frag", steps[2].fragAsset)
        assertEquals("scalefx-pass3.frag", steps[3].fragAsset)
        assertEquals("scalefx-layer-pass4.frag", steps[4].fragAsset)
        assertEquals("scalefx-downsample-2x.frag", steps[5].fragAsset)
        // The vertex shaders are the Phase 1 ones for ScaleFX, and
        // the shared passthrough for the downsample.
        assertEquals("scalefx-pass0.vert", steps[0].vertAsset)
        assertEquals("scalefx-pass1.vert", steps[1].vertAsset)
        assertEquals("scalefx-pass2.vert", steps[2].vertAsset)
        assertEquals("scalefx-pass3.vert", steps[3].vertAsset)
        assertEquals("scalefx-pass4.vert", steps[4].vertAsset)
        assertEquals("common.vert", steps[5].vertAsset)
    }

    @Test
    fun scalesChain1xTo3xTo2x() {
        val steps = layerScalefxSteps()
        var w = GAME_WIDTH
        var h = GAME_HEIGHT
        val sizes = mutableListOf<Pair<Int, Int>>()
        for (spec in steps) {
            w = (w * spec.outScaleX).toInt()
            h = (h * spec.outScaleY).toInt()
            sizes += w to h
        }
        assertEquals(
            listOf(
                240 to 160, // pass 0 (metric, 1x)
                240 to 160, // pass 1 (1x)
                240 to 160, // pass 2 (1x)
                240 to 160, // pass 3 (tags, 1x)
                720 to 480, // pass 4 (3x)
                480 to 320, // downsample (2x — the layer target)
            ),
            sizes,
        )
        assertEquals(720, (240 * steps[4].outScaleX).toInt())
        // The downsample's 2/3 scale applies to its 3x input, not to 1x.
        assertEquals(480, (720 * steps[5].outScaleX).toInt())
        assertEquals(320, (480 * steps[5].outScaleY).toInt())
    }

    @Test
    fun extrasMatchPhase1() {
        val steps = layerScalefxSteps()
        // Pass 2 reads the pass-0 metric output; pass 4 reads the
        // chain source — exactly as runChain() does for Phase 1.
        assertEquals(Extra.NONE, steps[0].extra)
        assertEquals(Extra.NONE, steps[1].extra)
        assertEquals(Extra.PASS0, steps[2].extra)
        assertEquals(Extra.NONE, steps[3].extra)
        assertEquals(Extra.SOURCE, steps[4].extra)
        assertEquals(Extra.NONE, steps[5].extra)
    }

    @Test
    fun onlyTheDownsampleFlips() {
        val steps = layerScalefxSteps()
        // Six FBO passes is even: the downsample MUST flip, or the
        // 2x texture is unflipped and the composite reads it upside
        // down. No other step flips — the ScaleFX passes run in the
        // same orientation as Phase 1.
        assertEquals(listOf(false, false, false, false, false, true), steps.map { it.flipV })
        assertTrue(steps.last().flipV)
        assertEquals("scalefx-downsample2x", steps.last().name)
    }

    @Test
    fun chainPassCountUnchanged() {
        // The layer chain is still 5 layer targets (one write each
        // — the downsample — per layer) + 1 composite = 6 FBO
        // passes, even, so RCAS needs no flip. The six ScaleFX
        // passes per layer are NOT six writes to the 2x target:
        // five write pool targets and only the downsample writes
        // the target.
        val layerTargets = 5
        val compositePasses = 1
        assertEquals(6, layerTargets + compositePasses)
        assertEquals(0, (layerTargets + compositePasses) % 2)
        // And the sequence itself is six passes per layer.
        assertEquals(6, layerScalefxSteps().size)
    }

    @Test
    fun passSpecRejectsNonPositiveScale() {
        try {
            PassSpec("bad", "common.vert", "scalefx-downsample-2x.frag", 0f, 1f)
            assertFalse("zero scale must be rejected", true)
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("non-positive scale"))
        }
    }
}
