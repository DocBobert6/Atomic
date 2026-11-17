package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — pure JVM unit tests for the GL chain layout (alpha.6).
// No Robolectric, no Android classes, no GL: the tests replay
// runChain()'s target-acquire order through the real
// FrameTargetPool, so they prove the pool rule and the orientation
// rule without a device.
//
// The two alpha.6 bugs, as seen on Robert's Pixel 10a:
//   1. With de-dither ON + ScaleFX, the screen filled with random
//      RGB speckles: ScaleFX pass 1 rendered into the chain-source
//      texture (the old first-fit pool reuse ignored textures the
//      chain still needed), so ScaleFX pass 4 sampled tag data as
//      colours — its main input and its extra input were the SAME
//      texture.
//   2. With de-dither ON + MMPX, the picture was upside down: every
//      FBO pass toggles the image vertically, and nothing corrected
//      the odd pass count.
// SPDX-License-Identifier: GPL-3.0-or-later
class GlChainTest {

    private fun preset(upscaler: String, deDither: Boolean) =
        PresetStore.ResolvedPreset(upscaler, 0.5f, deDither)

    /**
     * Replays runChain()'s acquire order for one chain, through the
     * real FrameTargetPool. [trackUsed] selects the fixed rule (the
     * pool refuses a texture already handed out this frame) or the
     * old rule (first-fit on the exclusion set only) — the old rule
     * is what the regression test below uses to prove the harness
     * can see the bug at all.
     */
    private class ChainSim(private val trackUsed: Boolean) {
        private val pools = mutableMapOf<Pair<Int, Int>, MutableList<Int>>()
        private val used = mutableSetOf<Int>()
        private var nextTex = 1

        /** (pass name, texture the pass rendered into), per frame. */
        val log = mutableListOf<Pair<String, Int>>()
        /** (main input, extra input) ScaleFX pass 4 read. */
        val sfx4Inputs = mutableListOf<Pair<Int, Int>>()
        /** Texture ids handed out, per frame, in acquire order. */
        val frameOutputs = mutableListOf<List<Int>>()

        fun beginFrame() {
            used.clear()
        }

        fun acquire(name: String, w: Int, h: Int, exclude: Set<Int>): Int {
            val pool = pools.getOrPut(w to h) { mutableListOf() }
            val tex = if (trackUsed) {
                selectReusableTarget(pool, exclude, used)
            } else {
                pool.firstOrNull { it !in exclude }
            }
            val out = tex ?: run {
                val id = nextTex++
                pool += id
                id
            }
            if (trackUsed) used += out
            log += name to out
            return out
        }

        fun endFrame() {
            frameOutputs += log.map { it.second }
            log.clear()
        }

        fun poolSize(w: Int, h: Int): Int = pools[w to h]?.size ?: 0
    }

    private fun runChain(
        upscaler: String,
        deDither: Boolean,
        trackUsed: Boolean,
        frames: Int = 3,
    ): ChainSim {
        val sim = ChainSim(trackUsed)
        val src = 0 // the uploaded source texture; never a pool target
        repeat(frames) {
            sim.beginFrame()
            var cur = src
            var chainSource = src
            var pass0 = 0
            if (deDither) {
                cur = sim.acquire("dedither", 240, 160, setOf(cur))
                chainSource = cur
            }
            if (upscaler == PresetStore.UPSCALER_MMPX) {
                cur = sim.acquire("mmpx2x", 480, 320, setOf(cur))
            } else {
                cur = sim.acquire("scalefx0", 240, 160, setOf(cur))
                pass0 = cur
                cur = sim.acquire("scalefx1", 240, 160, setOf(cur))
                cur = sim.acquire("scalefx2", 240, 160, setOf(cur, pass0))
                cur = sim.acquire("scalefx3", 240, 160, setOf(cur))
                val sfx4Main = cur
                cur = sim.acquire("scalefx4", 720, 480, setOf(cur, chainSource))
                sim.sfx4Inputs += sfx4Main to chainSource
                cur = sim.acquire("raa0", 720, 480, setOf(cur))
                cur = sim.acquire("raa1", 720, 480, setOf(cur))
            }
            cur = sim.acquire("jinc2", 1620, 1080, setOf(cur))
            sim.endFrame()
        }
        return sim
    }

    @Test
    fun `old pool rule clobbers the chain source with dedither on`() {
        // The regression proof: with the old first-fit rule, the
        // de-dither ON + ScaleFX chain hands the chain-source
        // texture to ScaleFX pass 1, and pass 4 ends up reading
        // that same texture as both its inputs — tag data as
        // colours, i.e. the speckles Robert saw.
        val sim = runChain(PresetStore.UPSCALER_SCALFX, deDither = true, trackUsed = false)
        for ((main, extra) in sim.sfx4Inputs) {
            assertEquals(
                "old rule: pass 4 main input must equal its extra input (the bug)",
                main,
                extra,
            )
        }
    }

    @Test
    fun `fixed pool rule keeps every chain source and pass-0 output live`() {
        // Every upscaler x de-dither combination, three frames each:
        // no target is handed out twice in one frame, so a texture
        // the chain still needs can never be overwritten, and
        // ScaleFX pass 4 always reads colours from a different
        // texture than its tag input.
        for (upscaler in PresetStore.UPSCALERS) {
            for (deDither in listOf(true, false)) {
                val sim = runChain(upscaler, deDither, trackUsed = true)
                for (outputs in sim.frameOutputs) {
                    assertEquals(
                        "$upscaler deDither=$deDither: a target must not be handed out twice in one frame",
                        outputs.size,
                        outputs.toSet().size,
                    )
                }
                for ((main, extra) in sim.sfx4Inputs) {
                    assertNotEquals(
                        "$upscaler deDither=$deDither: pass 4 must read colours and tags from different textures",
                        main,
                        extra,
                    )
                }
            }
        }
    }

    @Test
    fun `pool sizes are one target per pass per size`() {
        val deditherScalefx = runChain(PresetStore.UPSCALER_SCALFX, true, trackUsed = true)
        assertEquals(5, deditherScalefx.poolSize(240, 160)) // dedither + scalefx0-3
        assertEquals(3, deditherScalefx.poolSize(720, 480)) // scalefx4 + raa0-1
        assertEquals(1, deditherScalefx.poolSize(1620, 1080)) // jinc2

        val scalefx = runChain(PresetStore.UPSCALER_SCALFX, false, trackUsed = true)
        assertEquals(4, scalefx.poolSize(240, 160)) // scalefx0-3
        assertEquals(3, scalefx.poolSize(720, 480))

        val deditherMmpx = runChain(PresetStore.UPSCALER_MMPX, true, trackUsed = true)
        assertEquals(1, deditherMmpx.poolSize(240, 160)) // dedither only
        assertEquals(1, deditherMmpx.poolSize(480, 320)) // mmpx 2x
        assertEquals(1, deditherMmpx.poolSize(1620, 1080))

        val mmpx = runChain(PresetStore.UPSCALER_MMPX, false, trackUsed = true)
        assertEquals(0, mmpx.poolSize(240, 160))
        assertEquals(1, mmpx.poolSize(480, 320))
    }

    @Test
    fun `FBO pass count and final flip for every combination`() {
        // ScaleFX chain: dedither? + scalefx0-4 + raa0-1 + jinc2.
        // MMPX chain: dedither? + mmpx + jinc2. xBRZ falls back to
        // ScaleFX, so it counts the same. An odd count leaves the
        // game target upside down, so the final pass must flip.
        val cases = listOf(
            Triple(PresetStore.UPSCALER_SCALFX, true, 9),
            Triple(PresetStore.UPSCALER_SCALFX, false, 8),
            Triple(PresetStore.UPSCALER_XBRZ, true, 9),
            Triple(PresetStore.UPSCALER_XBRZ, false, 8),
            Triple(PresetStore.UPSCALER_MMPX, true, 3),
            Triple(PresetStore.UPSCALER_MMPX, false, 2),
        )
        for ((upscaler, deDither, expectedCount) in cases) {
            val p = preset(upscaler, deDither)
            assertEquals("$upscaler deDither=$deDither", expectedCount, chainFboPassCount(p))
            assertEquals(
                "$upscaler deDither=$deDither",
                expectedCount % 2 == 1,
                chainNeedsFinalFlip(p),
            )
        }
        // The two combinations Robert saw broken both need the flip;
        // the one he saw working does not.
        assertTrue(chainNeedsFinalFlip(preset(PresetStore.UPSCALER_SCALFX, true)))
        assertTrue(chainNeedsFinalFlip(preset(PresetStore.UPSCALER_MMPX, true)))
        assertFalse(chainNeedsFinalFlip(preset(PresetStore.UPSCALER_SCALFX, false)))
        assertFalse(chainNeedsFinalFlip(preset(PresetStore.UPSCALER_MMPX, false)))
    }

    @Test
    fun `selectReusableTarget skips excluded and already-used textures`() {
        // 1 excluded, 2 already used this frame -> 3 is the first free one.
        assertEquals(3, selectReusableTarget(listOf(1, 2, 3), setOf(1), setOf(2)))
        assertNull(selectReusableTarget(listOf(1, 2), setOf(1), setOf(2)))
        assertNull(selectReusableTarget(emptyList(), emptySet(), emptySet()))
        assertEquals(1, selectReusableTarget(listOf(1, 2), emptySet(), emptySet()))
    }

    @Test
    fun `frame pool hands a texture out once per frame then resets`() {
        val pool = FrameTargetPool()
        assertEquals(1, pool.select(listOf(1, 2), emptySet()))
        assertEquals(2, pool.select(listOf(1, 2), emptySet()))
        assertNull(pool.select(listOf(1, 2), emptySet()))
        pool.recordCreated(3)
        assertNull(pool.select(listOf(1, 2, 3), emptySet()))
        pool.beginFrame()
        assertEquals(1, pool.select(listOf(1, 2, 3), emptySet()))
        assertEquals(3, pool.select(listOf(1, 2, 3), setOf(2)))
    }

    @Test
    fun `core unloads only once the emulation thread has exited`() {
        assertTrue(shouldUnloadCore(coreReady = true, emuThreadAlive = false))
        assertFalse(shouldUnloadCore(coreReady = true, emuThreadAlive = true))
        assertFalse(shouldUnloadCore(coreReady = false, emuThreadAlive = false))
        assertFalse(shouldUnloadCore(coreReady = false, emuThreadAlive = true))
    }
}
