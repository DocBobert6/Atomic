package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — tile-key tests (Phase 2.2, pure Kotlin).
//
// The hash core is verified against vectors the host oracle
// (verify-alpha9/dedup_check.py) computed on real core dumps — the
// same inputs, the same expected FNV-1a key. If the Kotlin hash
// drifts from the oracle by even one byte order, every vector fails.
// The invalidation tests pin §3.4: a palette write, a VRAM write, an
// epoch bump, a scroll change, or a flag change must change the key;
// a sprite moving must not (the BG key never sees sprites).
// SPDX-License-Identifier: GPL-3.0-or-later

class TileKeyTest {

    @Test
    fun hashCoreMatchesOracleVectors() {
        for (v in TileKeyVectors.all) {
            val got = TileKey.hashKey(
                v.gkeys, v.mask, v.rowOff, v.hofsMod, v.leftClamp, v.rightClamp,
                v.palIds, v.palVers, v.slotIds, v.slotVers, v.epoch,
            )
            assertEquals("vector ${v.name}", v.expectedKey, got)
        }
    }

    @Test
    fun oracleVectorKeysAreDistinct() {
        // Zero collisions across the vector set: two different cells
        // must never share a key (a collision would stamp the wrong
        // tile over a cell).
        val keys = TileKeyVectors.all.map { v ->
            TileKey.hashKey(
                v.gkeys, v.mask, v.rowOff, v.hofsMod, v.leftClamp, v.rightClamp,
                v.palIds, v.palVers, v.slotIds, v.slotVers, v.epoch,
            )
        }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun cellKeyEndToEndExtraction() {
        // A synthetic frame: one 4bpp tile (addr 0x40, pal 2) covering
        // every grid cell, every flag covered, no scroll. Two cells
        // in the same uniform region must key identically (that is
        // what makes dedup work); a cell at the frame edge keys
        // differently (the left clamp + the edge centre rule).
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 or (2 shl TileKey.KEY_PAL_SHIFT) }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val keyA = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        val keyB = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 6, 5)
        assertEquals("uniform region keys identically", keyA, keyB)
        val keyEdge = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 0, 0)
        assertNotEquals("edge cell keys differently (clamp + alignment)", keyA, keyEdge)
    }

    @Test
    fun paletteWriteChangesKey() {
        // §3.4: a palette write bumps the generation of the palette
        // the patch's tiles use, so the key changes and the atlas
        // refills — the old entry is never served stale.
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 or (2 shl TileKey.KEY_PAL_SHIFT) }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val before = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        palGen[2] = 2 // the palette this tile uses was rewritten
        val after = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertNotEquals(before, after)
        // A palette the patch does NOT use must not change its key.
        palGen[2] = 1
        palGen[7] = 9
        val untouched = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertEquals(before, untouched)
    }

    @Test
    fun vramWriteChangesKey() {
        // §3.4: a VRAM write bumps the generation of the slot the
        // tile's bytes live in, so the key changes.
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 or (2 shl TileKey.KEY_PAL_SHIFT) }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val before = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        vramGen[0x40 shr 5] = 2 // the slot holding tile 0x40 was rewritten
        val after = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertNotEquals(before, after)
        // An 8bpp tile spans two slots; a write to either invalidates.
        val grid8 = IntArray(TileKey.GRID_CELLS) {
            0x80 or TileKey.KEY_DEPTH_8BPP
        }
        val key8Before = TileKey.cellKey(grid8, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        vramGen[(0x80 shr 5) + 1] = 3
        val key8After = TileKey.cellKey(grid8, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertNotEquals(key8Before, key8After)
    }

    @Test
    fun epochChangeChangesKey() {
        // §3.4: a save-state load / renderer reset bumps the epoch,
        // so every key changes and the whole atlas is dropped.
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val before = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        val after = TileKey.cellKey(grid, flags, palGen, vramGen, 2, hofs, vofs, 0, 5, 5)
        assertNotEquals(before, after)
    }

    @Test
    fun scrollChangeChangesKey() {
        // A 1-pixel scroll changes the patch alignment (the §2.1
        // correction), so the key changes — the atlas refills for
        // the new alignment instead of serving the old one.
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val before = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        hofs[40] = 1
        val after = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertNotEquals(before, after)
    }

    @Test
    fun flagChangeChangesKey() {
        // A sprite moving over the patch changes the coverage mask
        // (the flag plane is the 12x12 mask input), so the key
        // changes — the stamped cell carries the right flags.
        val grid = IntArray(TileKey.GRID_CELLS) { 0x40 }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val before = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        flags[44 * 240 + 44] = 0 // a texel in the patch is no longer covered
        val after = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        assertNotEquals(before, after)
    }

    @Test
    fun differentLayersKeyDifferently() {
        // The grid is layer-major: layer 0's tile 0x40 and layer 1's
        // tile 0x80 are different keys, so they never share a slot.
        // (The layer index itself is not a key input: two layers
        // with identical patch content — same tiles, same flags,
        // same alignment — render identically and may share a slot.)
        val grid = IntArray(TileKey.GRID_CELLS) { i ->
            if (i < TileKey.ROWS * TileKey.COLS) 0x40 else 0x80
        }
        val flags = ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }
        val palGen = IntArray(TileKey.PALETTE_GENS) { 1 }
        val vramGen = IntArray(TileKey.VRAM_SLOTS) { 1 }
        val hofs = IntArray(160)
        val vofs = IntArray(160)
        val l0 = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 0, 5, 5)
        val l1 = TileKey.cellKey(grid, flags, palGen, vramGen, 1, hofs, vofs, 1, 5, 5)
        assertNotEquals(l0, l1)
    }

    @Test
    fun tileFrameDataExtraction() {
        // TileFrameData.from bulk-copies the session's direct buffers
        // into plain arrays: the grid (u32s, native order), the
        // versions (palette gens, VRAM gens, epoch, flags), the flag
        // planes (the alpha channel of each layer's RGBA buffer),
        // and the per-scanline scroll (metadata offsets 44/52).
        val gridBytes = java.nio.ByteBuffer.allocateDirect(TileKey.GRID_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
        val gridInts = gridBytes.asIntBuffer()
        for (i in 0 until TileKey.GRID_CELLS) gridInts.put(i, 0x40 + i)
        val versionsBytes = java.nio.ByteBuffer.allocateDirect(TileKey.VERSIONS_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
        val versionInts = versionsBytes.asIntBuffer()
        for (i in 0 until TileKey.VERSIONS_U32) versionInts.put(i, i + 1)
        val tileFrame = TileFrame(gridBytes, versionsBytes)
        val layerBuffers = Array(LayerFrame.LAYER_COUNT) {
            java.nio.ByteBuffer.allocateDirect(LayerFrame.LAYER_BYTES)
        }
        // Layer 0: alpha = 0x80 (covered) on every texel; layer 1:
        // alpha = 0x00. The flag plane is the alpha channel.
        for (p in 0 until 160 * 240) {
            layerBuffers[0].put(p * 4 + 3, TileKey.FLAG_COVERED.toByte())
        }
        val metaBytes = ByteArray(LayerFrame.META_BYTES)
        for (y in 0 until 160) {
            val off = y * 144
            for (layer in 0 until 4) {
                val h = y + layer
                metaBytes[off + 44 + layer * 2] = (h and 0xFF).toByte()
                metaBytes[off + 45 + layer * 2] = ((h shr 8) and 0xFF).toByte()
                val v = y * 2 + layer
                metaBytes[off + 52 + layer * 2] = (v and 0xFF).toByte()
                metaBytes[off + 53 + layer * 2] = ((v shr 8) and 0xFF).toByte()
            }
        }
        val metaBuffer = java.nio.ByteBuffer.allocateDirect(LayerFrame.META_BYTES)
        metaBuffer.put(metaBytes)
        metaBuffer.flip() // position back to 0 for the reader
        val layerFrame = LayerFrame(layerBuffers, metaBuffer)
        val data = TileFrameData.from(tileFrame, layerFrame)
        assertEquals(0x40, data.grid[0])
        assertEquals(0x40 + 100, data.grid[100])
        assertEquals(1, data.palGen[0])
        assertEquals(32, data.palGen[31])
        assertEquals(33, data.vramGen[0])
        assertEquals(3105, data.epoch) // versions[3104] = 3104 + 1
        // versions[3105] = 3106 (even): the overflow bit is clear.
        assertFalse(data.gridOverflow)
        assertEquals(TileKey.FLAG_COVERED.toByte(), data.flags[0][0])
        assertEquals(TileKey.FLAG_COVERED.toByte(), data.flags[0][160 * 240 - 1])
        assertEquals(0.toByte(), data.flags[1][0])
        assertEquals(10, data.bgHofs[0][10])
        assertEquals(12, data.bgHofs[2][10])
        assertEquals(20, data.bgVofs[0][10])
        assertEquals(22, data.bgVofs[2][10])
        assertEquals(LayerFrame.META_BYTES, data.metaBytes.size)
    }

    @Test
    fun tileSlotsAndPalettes() {
        // 4bpp tile 0x40, pal 2: one slot (addr>>5), one palette.
        assertEquals(intArrayOf(2).toList(), TileKey.tileSlots(0x40).toList())
        assertEquals(listOf(2), TileKey.tilePalettes(0x40 or (2 shl TileKey.KEY_PAL_SHIFT)).toList())
        // 8bpp tile 0x80: two slots; all 16 BG palettes.
        assertEquals(listOf(4, 5), TileKey.tileSlots(0x80 or TileKey.KEY_DEPTH_8BPP).toList())
        assertEquals(
            (0 until 16).toList(),
            TileKey.tilePalettes(0x80 or TileKey.KEY_DEPTH_8BPP).toList(),
        )
        // Key 0 (no tile / tile 0, pal 0, 4bpp): one slot, palette 0.
        assertEquals(listOf(0), TileKey.tileSlots(0).toList())
        assertTrue(TileKey.tilePalettes(0).contentEquals(intArrayOf(0)))
    }
}
