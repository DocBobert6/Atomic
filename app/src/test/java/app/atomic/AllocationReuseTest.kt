package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — allocation-reuse tests (alpha.26, audit group 3, P2).
//
// The GL thread's per-frame allocations are cut by reusing scratch
// buffers as fields. These tests pin the reuse contract, not the
// picture: (1) the reused path produces byte-identical frame data
// to the fresh path; (2) the arrays really are shared across frames
// (no allocation); (3) the borrow is visible — a TileFrameData
// built from a scratch holds the NEXT frame's values after the
// scratch is refilled, so no consumer may retain one across
// frames; (4) the motion tracker's retained history is a true copy
// — mutating the delivered bytes after update() must still be
// visible as a change on the next update, separately for the meta
// bytes and the palette history; (5) the deband ramp writing into
// a reused plane (including in place) is byte-identical to the
// fresh-array ramp, and a reused scratch does not leak the previous
// plane's texels.
// SPDX-License-Identifier: GPL-3.0-or-later

class AllocationReuseTest {

    // ---------------------------------------------------------- helpers

    /** A synthetic TileFrame + LayerFrame, distinct per [seed]. */
    private fun frame(seed: Int, alpha0: Byte, alpha1: Byte): Pair<TileFrame, LayerFrame> {
        val gridBytes = java.nio.ByteBuffer.allocateDirect(TileKey.GRID_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
        val gridInts = gridBytes.asIntBuffer()
        for (i in 0 until TileKey.GRID_CELLS) gridInts.put(i, seed + i)
        val versionsBytes = java.nio.ByteBuffer.allocateDirect(TileKey.VERSIONS_BYTES)
            .order(java.nio.ByteOrder.nativeOrder())
        val versionInts = versionsBytes.asIntBuffer()
        for (i in 0 until TileKey.VERSIONS_U32) versionInts.put(i, seed * 7 + i)
        val tileFrame = TileFrame(gridBytes, versionsBytes)
        val layerBuffers = Array(LayerFrame.LAYER_COUNT) {
            java.nio.ByteBuffer.allocateDirect(LayerFrame.LAYER_BYTES)
        }
        for (p in 0 until 160 * 240) {
            layerBuffers[0].put(p * 4 + 3, alpha0)
            layerBuffers[1].put(p * 4 + 3, alpha1)
        }
        val meta = ByteArray(LayerFrame.META_BYTES)
        for (y in 0 until 160) {
            val off = y * 144
            for (layer in 0 until 4) {
                val h = y * (seed % 5 + 1) + layer
                meta[off + 44 + layer * 2] = (h and 0xFF).toByte()
                meta[off + 45 + layer * 2] = ((h shr 8) and 0xFF).toByte()
                val v = y * 2 + layer + seed
                meta[off + 52 + layer * 2] = (v and 0xFF).toByte()
                meta[off + 53 + layer * 2] = ((v shr 8) and 0xFF).toByte()
            }
        }
        val metaBuffer = java.nio.ByteBuffer.allocateDirect(LayerFrame.META_BYTES)
        metaBuffer.put(meta)
        metaBuffer.flip()
        return tileFrame to LayerFrame(layerBuffers, metaBuffer)
    }

    private fun assertSameFrameData(a: TileFrameData, b: TileFrameData) {
        assertTrue(a.grid.contentEquals(b.grid))
        for (layer in 0 until TileKey.LAYERS) {
            assertTrue(a.flags[layer].contentEquals(b.flags[layer]))
        }
        assertTrue(a.palGen.contentEquals(b.palGen))
        assertTrue(a.vramGen.contentEquals(b.vramGen))
        assertEquals(a.epoch, b.epoch)
        assertEquals(a.gridOverflow, b.gridOverflow)
        for (layer in 0 until TileKey.LAYERS) {
            assertTrue(a.bgHofs[layer].contentEquals(b.bgHofs[layer]))
            assertTrue(a.bgVofs[layer].contentEquals(b.bgVofs[layer]))
        }
        assertTrue(a.metaBytes.contentEquals(b.metaBytes))
    }

    private fun px(r8: Int, g8: Int, b8: Int, covered: Boolean = true): Int =
        r8 or (g8 shl 8) or (b8 shl 16) or ((if (covered) 0x80 else 0x00) shl 24)

    /** RGB565 (r5, g6, b5) expanded to 8-bit by bit replication. */
    private fun px565(r5: Int, g6: Int, b5: Int): Int =
        px((r5 shl 3) or (r5 shr 2), (g6 shl 2) or (g6 shr 4), (b5 shl 3) or (b5 shr 2))

    /** #1 vertical sky, as DebandingTest: 8 bands x 20 rows, B +1 LSB. */
    private fun skyV(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 8) {
            for (y in k * 20 until (k + 1) * 20) {
                for (x in 0 until 240) p[y * 240 + x] = px565(8, 12, 10 + k)
            }
        }
        return p
    }

    // ---------------------------------------------------------- tests

    @Test
    fun scratchReuseMatchesFreshFrom() {
        val (tileA, layerA) = frame(0x40, TileKey.FLAG_COVERED.toByte(), 0)
        val (tileB, layerB) = frame(0x1000, 0, TileKey.FLAG_COVERED.toByte())
        val freshA = TileFrameData.from(tileA, layerA)
        val freshB = TileFrameData.from(tileB, layerB)
        val scratch = TileFrameScratch()
        val sA = TileFrameData.from(tileA, layerA, scratch)
        // Compare sA against freshA BEFORE building sB: the second
        // from() refills the scratch, so sA holds frame B's bytes
        // after that point (the borrow contract — see
        // scratchBorrowIsVisible below).
        assertSameFrameData(freshA, sA)
        val sB = TileFrameData.from(tileB, layerB, scratch)
        assertSameFrameData(freshB, sB)
        // The fresh path is independent of the scratch.
        assertEquals(0x40, freshA.grid[0])
        assertEquals(0x1000, freshB.grid[0])
        assertEquals(0x1000, sB.grid[0])
    }

    @Test
    fun scratchArraysAreSharedAcrossFrames() {
        val (tileA, layerA) = frame(0x40, TileKey.FLAG_COVERED.toByte(), 0)
        val (tileB, layerB) = frame(0x1000, 0, TileKey.FLAG_COVERED.toByte())
        val scratch = TileFrameScratch()
        val sA = TileFrameData.from(tileA, layerA, scratch)
        val sB = TileFrameData.from(tileB, layerB, scratch)
        // The second frame reuses the same arrays — no allocation.
        assertSame(sA.grid, sB.grid)
        assertSame(sA.palGen, sB.palGen)
        assertSame(sA.vramGen, sB.vramGen)
        assertSame(sA.metaBytes, sB.metaBytes)
        for (layer in 0 until TileKey.LAYERS) {
            assertSame(sA.flags[layer], sB.flags[layer])
            assertSame(sA.bgHofs[layer], sB.bgHofs[layer])
            assertSame(sA.bgVofs[layer], sB.bgVofs[layer])
        }
    }

    @Test
    fun scratchBorrowIsVisible() {
        // The borrow contract: a TileFrameData built from a scratch
        // is only valid until the scratch is refilled. After frame
        // B lands, the frame A value holds frame B's bytes — a
        // consumer that retained it across frames would read the
        // wrong frame. (GlRenderer consumes it synchronously.)
        val (tileA, layerA) = frame(0x40, TileKey.FLAG_COVERED.toByte(), 0)
        val (tileB, layerB) = frame(0x1000, 0, TileKey.FLAG_COVERED.toByte())
        val scratch = TileFrameScratch()
        val sA = TileFrameData.from(tileA, layerA, scratch)
        assertEquals(0x40, sA.grid[0])
        TileFrameData.from(tileB, layerB, scratch)
        assertEquals(0x1000, sA.grid[0])
        assertEquals(TileKey.FLAG_COVERED.toByte(), sA.flags[1][0])
    }

    @Test
    fun motionFieldRetainedMetaIsACopy() {
        val meta = ByteArray(LayerFrame.META_BYTES)
        val pal = ByteArray(MOTION_PALETTE_HISTORY_BYTES)
        val tracker = MotionFieldTracker()
        tracker.update(meta, pal) // first frame: all-changed
        // Control: an identical second frame is fully static.
        val still = tracker.update(meta, pal)
        assertFalse(still.anyMotion)
        assertTrue(still.staticLayers.all { it })
        // Mutate the DELIVERED meta bytes after they were retained:
        // the next update must see the mutation as a change. If the
        // tracker aliased the delivered buffer, prev == curr and
        // nothing would change.
        meta[0] = 1 // scanline 0 DISPCNT low byte -> global change
        val changed = tracker.update(meta, pal)
        assertTrue(changed.perScanline[0][0].changed)
        assertTrue(changed.perScanline[0][4].changed)
        assertTrue(changed.anyMotion)
    }

    @Test
    fun motionFieldRetainedPaletteIsACopy() {
        val meta = ByteArray(LayerFrame.META_BYTES)
        val pal = ByteArray(MOTION_PALETTE_HISTORY_BYTES)
        val tracker = MotionFieldTracker()
        tracker.update(meta, pal) // first frame: all-changed
        val still = tracker.update(meta, pal)
        assertFalse(still.anyMotion)
        // Mutate only the delivered palette history: row 0 is the
        // BG half, so BG layers change on scanline 0 and OBJ does
        // not — the palette path, isolated from the meta path.
        pal[0] = 1
        val changed = tracker.update(meta, pal)
        assertTrue(changed.perScanline[0][0].changed)
        assertTrue(changed.perScanline[0][3].changed)
        assertFalse(changed.perScanline[0][4].changed)
        assertTrue(changed.anyMotion)
    }

    @Test
    fun rampPlaneIntoMatchesFreshRamp() {
        val plane = skyV()
        val regions = Debanding.detectRegions(plane)
        assertTrue(regions.isNotEmpty())
        val fresh = Debanding.rampPlane(plane, regions)
        // Separate out array.
        val separate = Debanding.rampPlaneInto(plane, regions, IntArray(plane.size))
        assertTrue(fresh.contentEquals(separate))
        // In place: the ramp only reads the alpha byte, which it
        // never modifies, so in-place output must be identical.
        val inPlace = plane.copyOf()
        val same = Debanding.rampPlaneInto(inPlace, regions, inPlace)
        assertSame(inPlace, same)
        assertTrue(fresh.contentEquals(same))
        // A reused scratch across two different planes: the second
        // ramp must not leak the first plane's texels (the flat
        // plane has no regions, so every texel must be refreshed
        // from its own input).
        val other = IntArray(160 * 240) { px(200, 40, 90) }
        val otherRegions = Debanding.detectRegions(other)
        val otherFresh = Debanding.rampPlane(other, otherRegions)
        val scratch = IntArray(plane.size)
        Debanding.rampPlaneInto(plane, regions, scratch)
        val otherOut = Debanding.rampPlaneInto(other, otherRegions, scratch)
        assertTrue(otherFresh.contentEquals(otherOut))
    }
}
