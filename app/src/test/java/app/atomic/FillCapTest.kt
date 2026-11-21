package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — tile-dedup fill-cap fix (alpha.59, pure Kotlin).
//
// The cap counts DISTINCT atlas fills (distinct missed keys), not
// missed cells: a cold atlas warms up progressively instead of
// falling back on every layer (the old check counted missed cells —
// up to 600 per layer — so 0 fills happened over 190 frames; see
// measurements/fill-cap-proof/REPORT.md). [planFills] is the
// decision: a plan (fills + per-cell slots) or null (fall back,
// nothing allocated — the cap check runs BEFORE any allocation, so
// a fallback layer is never half-stamped). The GL side
// (runLayerChain) calls it per layer in layer order, so the
// per-frame cap accounting matches the old per-layer stampLayer
// calls exactly.
// SPDX-License-Identifier: GPL-3.0-or-later

class FillCapTest {

    private fun zeroFrameData(): TileFrameData = TileFrameData(
        grid = IntArray(TileKey.GRID_CELLS),
        flags = Array(TileKey.LAYERS) { ByteArray(160 * 240) },
        palGen = IntArray(32),
        vramGen = IntArray(3072),
        epoch = 0,
        gridOverflow = false,
        bgHofs = Array(TileKey.LAYERS) { IntArray(160) },
        bgVofs = Array(TileKey.LAYERS) { IntArray(160) },
        metaBytes = ByteArray(160 * 144),
    )

    @Test
    fun `layerCellKeys covers all 600 cells`() {
        val keys = layerCellKeys(zeroFrameData(), 0)
        assertEquals(TileKey.CELLS_X * TileKey.CELLS_Y, keys.size)
    }

    @Test
    fun `layerCellKeys is uniform on a uniform frame interior`() {
        // The key hashes the edge-clamp terms (leftClamp /
        // rightClamp, plus the clamped patch rows), so the frame-edge
        // cells differ even on a uniform frame — but every interior
        // cell (cx 1..28, cy 1..18) shares one key.
        val keys = layerCellKeys(zeroFrameData(), 0)
        val interior = keys[1 * TileKey.CELLS_X + 1]
        for (cy in 1 until TileKey.CELLS_Y - 1) {
            for (cx in 1 until TileKey.CELLS_X - 1) {
                assertEquals(interior, keys[cy * TileKey.CELLS_X + cx])
            }
        }
        // ...and the corner cell differs (its clamp terms are set).
        assertTrue(keys[0] != interior)
        assertTrue(keys[TileKey.CELLS_X * TileKey.CELLS_Y - 1] != interior)
    }

    @Test
    fun `layerCellKeys varies with the grid`() {
        val data = zeroFrameData()
        val grid = IntArray(TileKey.GRID_CELLS) { it }
        val varied = TileFrameData(
            grid = grid,
            flags = data.flags,
            palGen = data.palGen,
            vramGen = data.vramGen,
            epoch = data.epoch,
            gridOverflow = data.gridOverflow,
            bgHofs = data.bgHofs,
            bgVofs = data.bgVofs,
            metaBytes = data.metaBytes,
        )
        val keys = layerCellKeys(varied, 0)
        assertTrue(keys.toSet().size > 1)
    }

    @Test
    fun `same key at many cells counts once`() {
        // The common case: a repeated tile at 600 cells costs one
        // fill, one slot — the old per-cell count charged 600.
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val keys = LongArray(600) { 42L }
        val plan = planFills(atlas, keys)
        assertNotNull(plan)
        assertEquals(1, plan!!.fills.size)
        assertEquals(Triple(0, 0, plan.fills[0].third), plan.fills[0])
        assertTrue(plan.slots.all { it == plan.fills[0].third })
        assertEquals(1, atlas.fillsUsed)
    }

    @Test
    fun `many cells few keys stamp`() {
        // 600 missed cells, 100 distinct keys: stamps (the old
        // check fell back: 600 missed cells > 256 remaining).
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val keys = LongArray(600) { (it % 100).toLong() }
        val plan = planFills(atlas, keys)
        assertNotNull(plan)
        assertEquals(100, plan!!.fills.size)
        assertEquals(100, atlas.fillsUsed)
        // Every cell's slot is its key's slot.
        for (i in keys.indices) {
            assertEquals(atlas.lookup(keys[i]), plan.slots[i])
        }
    }

    @Test
    fun `exactly 256 distinct keys stamp`() {
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val keys = LongArray(600) { (it % 256).toLong() }
        val plan = planFills(atlas, keys)
        assertNotNull(plan)
        assertEquals(256, plan!!.fills.size)
        assertEquals(256, atlas.fillsUsed)
    }

    @Test
    fun `257 distinct keys fall back and allocate nothing`() {
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val keys = LongArray(600) { (it % 257).toLong() }
        assertNull(planFills(atlas, keys))
        assertEquals(0, atlas.fillsUsed)
    }

    @Test
    fun `cap is per-frame across layers`() {
        // Layer 0 takes 200 fills; layer 1 (100 more distinct keys)
        // exceeds the remaining 56 and falls back — the frame never
        // exceeds 256 fills.
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val keys0 = LongArray(600) { (it % 200).toLong() }
        val plan0 = planFills(atlas, keys0)
        assertNotNull(plan0)
        assertEquals(200, atlas.fillsUsed)
        val keys1 = LongArray(600) { (1000 + it % 100).toLong() }
        assertNull(planFills(atlas, keys1))
        assertEquals(200, atlas.fillsUsed)
        // A layer that fits the remainder stamps.
        val keys2 = LongArray(600) { (2000 + it % 56).toLong() }
        val plan2 = planFills(atlas, keys2)
        assertNotNull(plan2)
        assertEquals(256, atlas.fillsUsed)
    }

    @Test
    fun `fills list one entry per distinct key at its first cell`() {
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        // Key 7 at cells 0..2, key 9 at cells 3..599: the fills are
        // cell (0,0) for key 7 and cell (3,0) for key 9.
        val keys = LongArray(600) { i -> if (i < 3) 7L else 9L }
        val plan = planFills(atlas, keys)
        assertNotNull(plan)
        assertEquals(2, plan!!.fills.size)
        val slot7 = atlas.lookup(7L)
        val slot9 = atlas.lookup(9L)
        assertTrue(slot7 >= 0)
        assertTrue(slot9 >= 0)
        assertTrue(plan.fills.contains(Triple(0, 0, slot7)))
        assertTrue(plan.fills.contains(Triple(3, 0, slot9)))
        assertTrue(plan.slots.take(3).all { it == slot7 })
        assertTrue(plan.slots.drop(3).all { it == slot9 })
    }
}
