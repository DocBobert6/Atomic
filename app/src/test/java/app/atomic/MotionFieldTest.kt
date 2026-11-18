package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — pure JVM unit tests for the per-scanline motion field
// (Phase 3, item 5.10). No Robolectric, no Android classes, no GL:
// the tests build synthetic 160x144 metadata frames by hand
// (little-endian, the layout the core captures) and check the diff
// rules the host proof (verify-alpha18/motion_proof.py, exit 0)
// pins — including the two proof bugs, so the Kotlin port does not
// repeat them (a nonzero scroll delta MUST set changed; the affine
// fixture's base value must be the 1:1 matrix, not 0).
// SPDX-License-Identifier: GPL-3.0-or-later
class MotionFieldTest {

    private fun blankFrame(): ByteArray {
        val f = ByteArray(ScanlineMeta.FRAME_BYTES)
        for (y in 0 until ScanlineMeta.SCANLINES) {
            val o = y * ScanlineMeta.SIZE_BYTES
            setU16(f, o + 0, 0x1000 or 0x0F00) // OBJ on, BG0-3 on, mode 0
            f[o + 80] = 1 // nWindows
            f[o + 90] = 240.toByte() // winEndX[0]
            for (i in 0 until 4) {
                f[o + 82 + i] = i.toByte() // priority
                f[o + 86 + i] = 1 // enabled
            }
        }
        return f
    }

    private fun setU16(f: ByteArray, off: Int, v: Int) {
        f[off] = (v and 0xFF).toByte()
        f[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun setS16(f: ByteArray, off: Int, v: Int) = setU16(f, off, v and 0xFFFF)

    private fun setS32(f: ByteArray, off: Int, v: Int) {
        f[off] = (v and 0xFF).toByte()
        f[off + 1] = ((v shr 8) and 0xFF).toByte()
        f[off + 2] = ((v shr 16) and 0xFF).toByte()
        f[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun setHofs(f: ByteArray, layer: Int, y0: Int, y1: Int, v: Int) {
        for (y in y0 until y1) setU16(f, y * ScanlineMeta.SIZE_BYTES + 44 + 2 * layer, v)
    }

    private fun setVofs(f: ByteArray, layer: Int, y0: Int, y1: Int, v: Int) {
        for (y in y0 until y1) setU16(f, y * ScanlineMeta.SIZE_BYTES + 52 + 2 * layer, v)
    }

    private fun setBgCntText(f: ByteArray, layer: Int, y0: Int, y1: Int, v: Int) {
        require(layer in 0..1)
        for (y in y0 until y1) setU16(f, y * ScanlineMeta.SIZE_BYTES + 138 + 2 * layer, v)
    }

    private fun setMode(f: ByteArray, y0: Int, y1: Int, mode: Int) {
        for (y in y0 until y1) {
            val o = y * ScanlineMeta.SIZE_BYTES
            val cur = (f[o].toInt() and 0xFF) or ((f[o + 1].toInt() and 0xFF) shl 8)
            setU16(f, o, (cur and 0xFFF8) or mode)
        }
    }

    private fun blankHist(): ByteArray = ByteArray(MOTION_PALETTE_HISTORY_BYTES)

    private fun setHistEntry(h: ByteArray, row: Int, col: Int) {
        h[row * MOTION_PALETTE_COLS * MOTION_PALETTE_ENTRY_BYTES +
            col * MOTION_PALETTE_ENTRY_BYTES] = 0xFF.toByte()
    }

    @Test
    fun identicalFramesAllStatic() {
        val a = blankFrame()
        val field = diffMotion(a, a.copyOf())
        assertTrue(field.staticLayers.all { it })
        assertFalse(field.anyMotion)
        for (row in field.perScanline) for (m in row) {
            assertEquals(0, m.dx)
            assertEquals(0, m.dy)
            assertFalse(m.changed)
        }
    }

    @Test
    fun hofsStepBg1Scanlines40to79() {
        // The oracle bug, pinned: dx=+3 AND changed=true exactly on
        // those scanlines; the first proof run had dx right and
        // changed false (the text branch never set the flag).
        val a = blankFrame()
        val b = blankFrame()
        setHofs(b, 1, 40, 80, 3)
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            if (y in 40 until 80) {
                assertEquals(3, field.perScanline[y][1].dx)
                assertTrue(field.perScanline[y][1].changed)
            } else {
                assertEquals(0, field.perScanline[y][1].dx)
                assertFalse(field.perScanline[y][1].changed)
            }
            for (l in listOf(0, 2, 3, 4)) assertFalse(field.perScanline[y][l].changed)
        }
        assertFalse(field.staticLayers[1])
        assertTrue(field.staticLayers[0])
        assertTrue(field.staticLayers[2])
        assertTrue(field.staticLayers[3])
        assertTrue(field.staticLayers[4])
    }

    @Test
    fun vofsWrap510to2GivesPlus4() {
        val a = blankFrame()
        val b = blankFrame()
        setVofs(a, 0, 0, 160, 510)
        setVofs(b, 0, 0, 160, 2)
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            assertEquals(4, field.perScanline[y][0].dy)
            assertTrue(field.perScanline[y][0].changed)
        }
    }

    @Test
    fun paletteRowsBgOnlyAndCombine() {
        val h0 = blankHist()
        val h1 = blankHist()
        for (y in 100 until 110) setHistEntry(h1, y, 10)
        val pal = paletteChangedRows(h0, h1)
        for (y in 0 until 160) {
            assertEquals(y in 100 until 110, pal.changedBg[y])
            assertFalse(pal.changedObj[y])
        }
        val base = diffMotion(blankFrame(), blankFrame())
        val combined = combine(base, pal)
        for (y in 0 until 160) {
            val want = y in 100 until 110
            for (l in 0 until 4) assertEquals(want, combined.perScanline[y][l].changed)
            assertFalse(combined.perScanline[y][4].changed)
        }
    }

    @Test
    fun paletteObjEntryOnly() {
        val h0 = blankHist()
        val h1 = blankHist()
        for (y in 50 until 55) setHistEntry(h1, y, 300)
        val pal = paletteChangedRows(h0, h1)
        assertTrue(pal.changedObj.slice(50 until 55).all { it })
        assertFalse(pal.changedBg.any { it })
        val base = diffMotion(blankFrame(), blankFrame())
        val combined = combine(base, pal)
        for (y in 50 until 55) {
            assertTrue(combined.perScanline[y][4].changed)
            for (l in 0 until 4) assertFalse(combined.perScanline[y][l].changed)
        }
    }

    @Test
    fun affineDeltaExact() {
        // Mode 1 frame; the base matrix is the 1:1 matrix (pa=256),
        // NOT 0 — the first proof run set the delta against a 0 base
        // and expected +1 from an absolute 257 (a fixture bug).
        val a = blankFrame()
        val b = blankFrame()
        setMode(a, 0, 160, 1)
        setMode(b, 0, 160, 1)
        for (y in 0 until 160) {
            val o = y * ScanlineMeta.SIZE_BYTES
            setS16(a, o + 60, 256) // bgPa base 256 (1:1)
            setS32(b, o + 28, 256) // bgSx +256 (1 texel)
            setS16(b, o + 60, 257) // bgPa 256->257 (+1)
        }
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            val m = field.perScanline[y][2]
            assertEquals(1, m.dx)
            assertEquals(AffineDelta(256, 0, 1, 0, 0, 0), m.affineDelta)
            assertTrue(m.changed)
            for (l in listOf(0, 1, 3, 4)) assertFalse(field.perScanline[y][l].changed)
        }
    }

    @Test
    fun modeSwitchIsGlobalChange() {
        val a = blankFrame()
        val b = blankFrame()
        setMode(b, 80, 160, 1)
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            val want = y >= 80
            for (l in 0 until 5) assertEquals(want, field.perScanline[y][l].changed)
        }
    }

    @Test
    fun windowMoveIsGlobalChange() {
        val a = blankFrame()
        val b = blankFrame()
        for (y in 20 until 30) b[y * ScanlineMeta.SIZE_BYTES + 90] = 120
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            val want = y in 20 until 30
            for (l in 0 until 5) assertEquals(want, field.perScanline[y][l].changed)
        }
    }

    @Test
    fun bgCntTextChangeCaughtNewLayoutMissedOldLayout() {
        // The discriminating case (proof E2.8): the same BG0CNT
        // change is caught when the field is present and MISSED when
        // the old layout forces it to 0 — the fork byte is necessary.
        val a = blankFrame()
        val b = blankFrame()
        setBgCntText(b, 0, 0, 160, 0x1234)
        val caught = diffMotion(a, b)
        for (y in 0 until 160) {
            assertTrue(caught.perScanline[y][0].changed)
            assertEquals(0, caught.perScanline[y][0].dx)
            assertEquals(0, caught.perScanline[y][0].dy)
            for (l in 1 until 5) assertFalse(caught.perScanline[y][l].changed)
        }
        val bold = b.copyOf()
        for (y in 0 until 160) setU16(bold, y * ScanlineMeta.SIZE_BYTES + 138, 0)
        val missed = diffMotion(a, bold)
        for (y in 0 until 160) assertFalse(missed.perScanline[y][0].changed)
    }

    @Test
    fun unknownToKnownChangedOnceThenStatic() {
        val a = blankFrame()
        val b = blankFrame()
        setBgCntText(b, 0, 0, 160, 0x1234)
        val once = diffMotion(a, b)
        assertTrue(once.perScanline.all { it[0].changed })
        val steady = diffMotion(b, b.copyOf())
        assertTrue(steady.staticLayers.all { it })
    }

    @Test
    fun mosaicEnableFlipOneScanline() {
        val a = blankFrame()
        val b = blankFrame()
        b[33 * ScanlineMeta.SIZE_BYTES + 136] = 0x01
        val field = diffMotion(a, b)
        assertTrue(field.perScanline[33][0].changed)
        for (y in 0 until 160) {
            if (y == 33) continue
            assertFalse(field.perScanline[y][0].changed)
        }
        for (y in 0 until 160) for (l in 1 until 5) {
            assertFalse(field.perScanline[y][l].changed)
        }
    }

    @Test
    fun combineNullPaletteIsAllChanged() {
        val base = diffMotion(blankFrame(), blankFrame())
        val combined = combine(base, null)
        assertTrue(combined.perScanline.all { row -> row.all { it.changed } })
        assertFalse(combined.staticLayers.any { it })
    }

    @Test
    fun nonDrawnLayerIgnoresItsScroll() {
        // Mode 1: BG3 is not drawn — a BG3 HOFS write changes
        // nothing (dx=0, changed=false); only globals matter.
        val a = blankFrame()
        val b = blankFrame()
        setMode(a, 0, 160, 1)
        setMode(b, 0, 160, 1)
        setHofs(b, 3, 0, 160, 7)
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            assertEquals(0, field.perScanline[y][3].dx)
            assertFalse(field.perScanline[y][3].changed)
        }
        assertTrue(field.staticLayers[3])
    }

    @Test
    fun bitmapLayerUsesAffineShape() {
        // Mode 4: BG2 is a bitmap layer — motion comes from the
        // affine start point, and bgCnt is NOT required to report
        // motion (only to report a geometry change).
        val a = blankFrame()
        val b = blankFrame()
        setMode(a, 0, 160, 4)
        setMode(b, 0, 160, 4)
        for (y in 0 until 160) {
            val o = y * ScanlineMeta.SIZE_BYTES
            setS32(b, o + 28, 512) // bgSx +512 (2 texels)
        }
        val field = diffMotion(a, b)
        for (y in 0 until 160) {
            assertEquals(2, field.perScanline[y][2].dx)
            assertTrue(field.perScanline[y][2].changed)
        }
    }

    @Test
    fun trackerFirstFrameAllChangedThenStatic() {
        val tracker = MotionFieldTracker()
        val a = blankFrame()
        val first = tracker.update(a, blankHist())
        assertTrue(first.perScanline.all { row -> row.all { it.changed } })
        assertFalse(first.staticLayers.any { it })
        val second = tracker.update(a.copyOf(), blankHist())
        assertTrue(second.staticLayers.all { it })
        assertFalse(second.anyMotion)
    }

    @Test
    fun trackerDetectsScrollThenSettles() {
        val tracker = MotionFieldTracker()
        val a = blankFrame()
        tracker.update(a, blankHist())
        tracker.update(a.copyOf(), blankHist())
        val b = blankFrame()
        setHofs(b, 1, 0, 160, 5)
        val moved = tracker.update(b, blankHist())
        assertFalse(moved.staticLayers[1])
        assertEquals(5, moved.perScanline[0][1].dx)
        assertTrue(moved.staticLayers[0])
        val settled = tracker.update(b.copyOf(), blankHist())
        assertTrue(settled.staticLayers.all { it })
    }

    @Test
    fun trackerPaletteGapForcesAllChangedOnce() {
        // A frame without palette history clears the retained
        // history: the next delivery is a fresh pairing
        // (all-changed), never a comparison against stale data.
        val tracker = MotionFieldTracker()
        val a = blankFrame()
        tracker.update(a, blankHist())
        tracker.update(a.copyOf(), blankHist())
        val gap = tracker.update(a.copyOf(), null)
        assertTrue(gap.perScanline.all { row -> row.all { it.changed } })
        val fresh = tracker.update(a.copyOf(), blankHist())
        assertTrue(fresh.perScanline.all { row -> row.all { it.changed } })
        val settled = tracker.update(a.copyOf(), blankHist())
        assertTrue(settled.staticLayers.all { it })
    }

    @Test
    fun trackerResetRestartsAllChanged() {
        val tracker = MotionFieldTracker()
        val a = blankFrame()
        tracker.update(a, blankHist())
        tracker.update(a.copyOf(), blankHist())
        tracker.reset()
        val again = tracker.update(a.copyOf(), blankHist())
        assertTrue(again.perScanline.all { row -> row.all { it.changed } })
    }

    @Test
    fun diffRejectsShortBuffers() {
        var threw = false
        try {
            diffMotion(ByteArray(100), blankFrame())
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        threw = false
        try {
            paletteChangedRows(ByteArray(100), blankHist())
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
