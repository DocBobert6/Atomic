package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — tile-atlas tests (Phase 2.2, pure Kotlin).
//
// The slot table is the only CPU state the stamp path keeps: lookup,
// allocate, the per-frame fill cap, LRU eviction, and dropAll. The
// §3.4 invalidation truth table lives here as behaviour: a key that
// is not in the table is a MISS (so the layer refills it), and
// dropAll empties the table (epoch / colour-correction / toggle /
// context-loss all funnel through it).
// SPDX-License-Identifier: GPL-3.0-or-later

class TileAtlasTest {

    @Test
    fun lookupMissOnEmpty() {
        val atlas = TileAtlas()
        assertEquals(TileAtlas.MISS, atlas.lookup(12345L))
        assertEquals(0, atlas.usedSlots())
    }

    @Test
    fun allocateThenLookupHits() {
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val slot = atlas.allocate(12345L)
        assertTrue(slot >= 0)
        assertEquals(slot, atlas.lookup(12345L))
        assertEquals(1, atlas.usedSlots())
    }

    @Test
    fun sameKeyAllocatesOnce() {
        // Two cells sharing one key (the common case: a repeated
        // tile) share one slot and cost one fill.
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        val a = atlas.allocate(777L)
        val b = atlas.allocate(777L)
        assertEquals(a, b)
        assertEquals(1, atlas.fillsUsed)
        assertEquals(1, atlas.usedSlots())
    }

    @Test
    fun fillCapPerFrame() {
        // The cap is 256 fills per frame: the 257th allocate in a
        // frame returns MISS, so the layer falls back to its
        // full-screen MMPX pass (never a half-stamped layer).
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        for (i in 0 until TileAtlas.FILL_CAP_PER_FRAME) {
            assertTrue(atlas.allocate(i.toLong()) >= 0)
        }
        assertEquals(TileAtlas.FILL_CAP_PER_FRAME, atlas.fillsUsed)
        assertEquals(TileAtlas.MISS, atlas.allocate(99999L))
        // The cap resets next frame; already-filled keys still hit.
        atlas.beginFrame(2)
        assertEquals(0, atlas.fillsUsed)
        assertTrue(atlas.allocate(99999L) >= 0)
        assertEquals(0, atlas.lookup(0L))
    }

    @Test
    fun lruEvictsLeastRecentlyUsed() {
        // Fill every slot, touch slot 0 again (so it is newest),
        // then allocate one more key: the evicted slot is the
        // least-recently-used one, not slot 0.
        val atlas = TileAtlas()
        var frame = 1
        for (i in 0 until TileAtlas.SLOT_COUNT) {
            if (atlas.fillsUsed >= TileAtlas.FILL_CAP_PER_FRAME) {
                atlas.beginFrame(++frame)
            }
            atlas.allocate(i.toLong())
        }
        assertEquals(TileAtlas.SLOT_COUNT, atlas.usedSlots())
        atlas.beginFrame(++frame)
        val slot0 = atlas.lookup(0L)
        assertTrue(slot0 >= 0)
        // Touching slot 0 refreshed it; allocate a new key.
        val evicted = atlas.allocate(TileAtlas.SLOT_COUNT.toLong())
        assertTrue(evicted >= 0)
        assertEquals(TileAtlas.SLOT_COUNT, atlas.usedSlots())
        // Slot 0's key still hits (it was refreshed, not evicted).
        assertEquals(slot0, atlas.lookup(0L))
        // Some other key must have been evicted instead.
        var evictedCount = 0
        for (i in 1 until TileAtlas.SLOT_COUNT) {
            if (atlas.lookup(i.toLong()) == TileAtlas.MISS) evictedCount++
        }
        assertEquals(1, evictedCount)
    }

    @Test
    fun dropAllEmpties() {
        val atlas = TileAtlas()
        atlas.beginFrame(1)
        atlas.allocate(1L)
        atlas.allocate(2L)
        assertEquals(2, atlas.usedSlots())
        atlas.dropAll()
        assertEquals(0, atlas.usedSlots())
        assertEquals(TileAtlas.MISS, atlas.lookup(1L))
        assertEquals(TileAtlas.MISS, atlas.lookup(2L))
    }

    @Test
    fun slotOriginGeometry() {
        // 64 slots per row, 16 px each: slot 0 is the top-left,
        // slot 63 the top-right, slot 64 the second row's first.
        assertEquals(0 to 0, TileAtlas().slotOrigin(0))
        assertEquals(1008 to 0, TileAtlas().slotOrigin(63))
        assertEquals(0 to 16, TileAtlas().slotOrigin(64))
        assertEquals(1008 to 1008, TileAtlas().slotOrigin(TileAtlas.SLOT_COUNT - 1))
    }

    @Test
    fun atlasGeometryConstants() {
        assertEquals(1024, TileAtlas.ATLAS_SIZE)
        assertEquals(16, TileAtlas.SLOT_PX)
        assertEquals(64, TileAtlas.SLOTS_PER_ROW)
        assertEquals(4096, TileAtlas.SLOT_COUNT)
        assertEquals(256, TileAtlas.FILL_CAP_PER_FRAME)
    }
}
