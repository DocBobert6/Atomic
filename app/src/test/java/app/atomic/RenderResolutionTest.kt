package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — pure JVM unit tests for the Render resolution setting
// (alpha.7). No Robolectric, no Android classes, no GL.
//
// The setting (Auto / 1080p / 4K, Robert's choice) resolves to an
// internal render target height; the chain renders JINC2 into the
// internal game area at that height and the final pass draws it
// into the on-screen game-area rect. The safety rule under test is
// the alpha.6 pool rule, per size: when the resolved height
// changes, every render target is dropped and rebuilt — a stale
// pool across a resolution change would hand the chain a target of
// the old size.
// SPDX-License-Identifier: GPL-3.0-or-later
class RenderResolutionTest {

    @Test
    fun `auto follows the display limiting dimension`() {
        // Pixel 10a landscape: 2424x1080 -> 1080 (6.75x).
        assertEquals(
            1080,
            resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 2424, 1080),
        )
        // 4K display: 3840x2160 -> 2160 (13.5x).
        assertEquals(
            2160,
            resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 3840, 2160),
        )
        // 1440p display: 2560x1440 -> the display's own height.
        assertEquals(
            1440,
            resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 2560, 1440),
        )
        // Portrait phone: 1080x2424 -> width limits, 720.
        assertEquals(
            720,
            resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 1080, 2424),
        )
    }

    @Test
    fun `forced heights ignore the display`() {
        assertEquals(
            1080,
            resolveTargetHeight(PresetStore.RESOLUTION_1080P, 3840, 2160),
        )
        assertEquals(
            1080,
            resolveTargetHeight(PresetStore.RESOLUTION_1080P, 2424, 1080),
        )
        assertEquals(
            2160,
            resolveTargetHeight(PresetStore.RESOLUTION_4K, 2424, 1080),
        )
        assertEquals(
            2160,
            resolveTargetHeight(PresetStore.RESOLUTION_4K, 3840, 2160),
        )
    }

    @Test
    fun `unknown resolution falls back to auto`() {
        assertEquals(
            1080,
            resolveTargetHeight("bogus", 2424, 1080),
        )
        assertEquals(
            2160,
            resolveTargetHeight("", 3840, 2160),
        )
    }

    @Test
    fun `internal game area follows the resolved height`() {
        val at1080 = Framing.targetGameArea(1080)
        assertEquals(1620, at1080.width)
        assertEquals(1080, at1080.height)
        val at4k = Framing.targetGameArea(2160)
        assertEquals(3240, at4k.width)
        assertEquals(2160, at4k.height)
        val at1440 = Framing.targetGameArea(1440)
        assertEquals(2160, at1440.width)
        assertEquals(1440, at1440.height)
    }

    @Test
    fun `resolve passes the render resolution through from defaults`() {
        val fourK = PresetStore.resolve(
            PresetStore.defaultPreset(),
            GlobalDisplayDefaults(renderResolution = PresetStore.RESOLUTION_4K),
        )
        assertEquals(PresetStore.RESOLUTION_4K, fourK.renderResolution)
        val unknown = PresetStore.resolve(
            PresetStore.defaultPreset(),
            GlobalDisplayDefaults(renderResolution = "bogus"),
        )
        assertEquals(PresetStore.RESOLUTION_AUTO, unknown.renderResolution)
        val defaults = PresetStore.resolve(
            PresetStore.defaultPreset(),
            GlobalDisplayDefaults(),
        )
        assertEquals(PresetStore.RESOLUTION_AUTO, defaults.renderResolution)
    }

    /**
     * Replays runChain()'s acquire order through the real
     * FrameTargetPool, with the JINC2 target at the resolved
     * internal size. [release] mirrors the renderer's
     * releaseTargets(): every pool is dropped, so a resolution
     * change can never hand the chain a target of the old size.
     */
    private class ResolutionSim {
        private val pools = mutableMapOf<Pair<Int, Int>, MutableList<Int>>()
        private val framePool = FrameTargetPool()
        private var nextTex = 1

        /** JINC2 target sizes acquired, in order. */
        val jinc2Sizes = mutableListOf<Pair<Int, Int>>()

        /** Texture ids handed out, per frame, in acquire order. */
        val frameOutputs = mutableListOf<List<Int>>()
        private val frameLog = mutableListOf<Int>()

        fun release() {
            pools.clear()
            framePool.beginFrame()
            frameLog.clear()
        }

        fun runFrame(upscaler: String, deDither: Boolean, targetHeight: Int) {
            framePool.beginFrame()
            frameLog.clear()
            val src = 0
            var cur = src
            var chainSource = src
            var pass0 = 0
            if (deDither) {
                cur = acquire(240, 160, setOf(cur))
                chainSource = cur
            }
            if (upscaler == PresetStore.UPSCALER_MMPX) {
                cur = acquire(480, 320, setOf(cur))
            } else {
                cur = acquire(240, 160, setOf(cur))
                pass0 = cur
                cur = acquire(240, 160, setOf(cur))
                cur = acquire(240, 160, setOf(cur, pass0))
                cur = acquire(240, 160, setOf(cur))
                cur = acquire(720, 480, setOf(cur, chainSource))
                cur = acquire(720, 480, setOf(cur))
                cur = acquire(720, 480, setOf(cur))
            }
            val internal = Framing.targetGameArea(targetHeight)
            acquire(internal.width, internal.height, setOf(cur))
            jinc2Sizes += internal.width to internal.height
            frameOutputs += frameLog.toList()
        }

        private fun acquire(w: Int, h: Int, exclude: Set<Int>): Int {
            val pool = pools.getOrPut(w to h) { mutableListOf() }
            val tex = framePool.select(pool, exclude) ?: run {
                val id = nextTex++
                pool += id
                framePool.recordCreated(id)
                id
            }
            frameLog += tex
            return tex
        }

        fun poolSize(w: Int, h: Int): Int = pools[w to h]?.size ?: 0
    }

    @Test
    fun `jinc2 target follows the resolved height across a switch`() {
        val sim = ResolutionSim()
        // Auto on Robert's 1080p phone: 1080, two frames.
        val auto1080 = resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 2424, 1080)
        assertEquals(1080, auto1080)
        repeat(2) { sim.runFrame(PresetStore.UPSCALER_SCALFX, true, auto1080) }
        assertEquals(listOf(1620 to 1080, 1620 to 1080), sim.jinc2Sizes)
        assertEquals(1, sim.poolSize(1620, 1080))

        // Switch to 4K: the pool is dropped and rebuilt at 3240x2160.
        sim.release()
        val forced4k = resolveTargetHeight(PresetStore.RESOLUTION_4K, 2424, 1080)
        assertEquals(2160, forced4k)
        repeat(2) { sim.runFrame(PresetStore.UPSCALER_SCALFX, true, forced4k) }
        assertEquals(
            listOf(1620 to 1080, 1620 to 1080, 3240 to 2160, 3240 to 2160),
            sim.jinc2Sizes,
        )
        assertEquals(1, sim.poolSize(3240, 2160))
        // The old-size pool is gone, not reused: a stale 1620x1080
        // target must never serve a 3240x2160 pass.
        assertEquals(0, sim.poolSize(1620, 1080))

        // No target handed out twice in any frame, at either size.
        for (outputs in sim.frameOutputs) {
            assertEquals(outputs.size, outputs.toSet().size)
        }
        assertTrue(sim.frameOutputs.size == 4)
    }

    @Test
    fun `auto on a 4k display renders jinc2 at 3240x2160`() {
        val sim = ResolutionSim()
        val auto4k = resolveTargetHeight(PresetStore.RESOLUTION_AUTO, 3840, 2160)
        assertEquals(2160, auto4k)
        repeat(2) { sim.runFrame(PresetStore.UPSCALER_MMPX, false, auto4k) }
        assertEquals(listOf(3240 to 2160, 3240 to 2160), sim.jinc2Sizes)
        assertEquals(1, sim.poolSize(3240, 2160))
    }
}
