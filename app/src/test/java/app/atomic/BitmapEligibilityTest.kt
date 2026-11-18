package app.atomic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — bitmap supersampling eligibility tests (Phase 2.8).
//
// Builds synthetic 160x144 metadata buffers and asserts
// bitmapEligibleLayers / isBitmapLayer. The matrix fixtures are
// the rom-bitmap-affine.c test ROM's real values (mode 5 scale
// pa=171/pd=205, mode 4 rotation pa=247/pb=-66/pc=66/pd=247,
// mode 3 minification pa=pd=384).
// SPDX-License-Identifier: GPL-3.0-or-later

class BitmapEligibilityTest {

    /** Builds a 160-scanline metadata buffer: every scanline has
     *  [mode] in DISPCNT, BG2 enabled per [bg2Enabled], the BG2
     *  matrix (pa, pb, pc, pd), and [mosaicEnable] — unless
     *  [vary] rewrites scanlines afterwards. */
    private fun meta(
        mode: Int,
        bg2Enabled: Boolean = true,
        matrix: IntArray = intArrayOf(171, 0, 0, 205),
        mosaicEnable: Int = 0,
        vary: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val bytes = ByteArray(ScanlineMeta.FRAME_BYTES)
        for (y in 0 until 160) {
            val off = y * ScanlineMeta.SIZE_BYTES
            bytes[off] = (mode and 0xFF).toByte()
            bytes[off + 1] = ((mode shr 8) and 0xFF).toByte()
            bytes[off + 86 + 2] = if (bg2Enabled) 1 else 0
            // BG2 entries of the per-scanline matrix arrays:
            // bgPa[0] @60, bgPb[0] @64, bgPc[0] @68, bgPd[0] @72
            // (each array holds BG2 then BG3 — NOT four consecutive
            // slots; writing matrix[i] at 60+2*i would put pb into
            // bgPa[1] and leave pd at 0.)
            val matOff = intArrayOf(60, 64, 68, 72)
            for (i in 0 until 4) {
                val v = matrix[i]
                val o = off + matOff[i]
                bytes[o] = (v and 0xFF).toByte()
                bytes[o + 1] = ((v shr 8) and 0xFF).toByte()
            }
            bytes[off + 136] = (mosaicEnable and 0xFF).toByte()
        }
        vary?.invoke(bytes)
        return bytes
    }

    @Test
    fun isBitmapLayerMatrix() {
        assertFalse(isBitmapLayer(0, 2))
        assertFalse(isBitmapLayer(1, 2))
        assertFalse(isBitmapLayer(2, 2))
        assertTrue(isBitmapLayer(3, 2))
        assertTrue(isBitmapLayer(4, 2))
        assertTrue(isBitmapLayer(5, 2))
        assertFalse(isBitmapLayer(5, 0))
        assertFalse(isBitmapLayer(5, 1))
        assertFalse(isBitmapLayer(5, 3))
    }

    @Test
    fun mode5ScaleEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(meta(mode = 5)),
        )
    }

    @Test
    fun mode4RotationEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(
                meta(mode = 4, matrix = intArrayOf(247, -66, 66, 247)),
            ),
        )
    }

    @Test
    fun mode3MinificationEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(
                meta(mode = 3, matrix = intArrayOf(384, 0, 0, 384)),
            ),
        )
    }

    @Test
    fun identityMatrixNotEligible() {
        // A 1:1 bitmap keeps the MMPX pass — it is already exact.
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(
                meta(mode = 5, matrix = intArrayOf(256, 0, 0, 256)),
            ),
        )
    }

    @Test
    fun oneNonIdentityScanlineEligible() {
        // Mixed-matrix frame: identity everywhere except one
        // scanline — the frame qualifies (per-scanline transform).
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(
                meta(mode = 5, matrix = intArrayOf(256, 0, 0, 256)) { bytes ->
                    val off = 80 * ScanlineMeta.SIZE_BYTES
                    val pa = 171
                    bytes[off + 60] = (pa and 0xFF).toByte()
                    bytes[off + 61] = ((pa shr 8) and 0xFF).toByte()
                    val pd = 205
                    bytes[off + 72] = (pd and 0xFF).toByte()
                    bytes[off + 73] = ((pd shr 8) and 0xFF).toByte()
                },
            ),
        )
    }

    @Test
    fun tileModesNotEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 0)),
        )
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 2)),
        )
    }

    @Test
    fun mixedModeNotEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 5) { bytes ->
                // Second half of the frame switches to mode 3.
                for (y in 80 until 160) {
                    val off = y * ScanlineMeta.SIZE_BYTES
                    bytes[off] = 3
                    bytes[off + 1] = 0
                }
            }),
        )
    }

    @Test
    fun bg2DisabledNotEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 5, bg2Enabled = false)),
        )
    }

    @Test
    fun bg2EnableFlipNotEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 5) { bytes ->
                // BG2 flips off halfway down the frame.
                for (y in 80 until 160) {
                    bytes[y * ScanlineMeta.SIZE_BYTES + 88] = 0
                }
            }),
        )
    }

    @Test
    fun mosaicOnNotEligible() {
        // BG2 mosaic enable (bit 2) on every scanline.
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 5, mosaicEnable = 0x04)),
        )
        // ... or on a single scanline.
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            bitmapEligibleLayers(meta(mode = 5) { bytes ->
                bytes[80 * ScanlineMeta.SIZE_BYTES + 136] = 0x04
            }),
        )
    }

    @Test
    fun otherLayersMosaicStillEligible() {
        // Mosaic enable for BG0/BG1 (bits 0/1) does not gate BG2.
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(meta(mode = 5, mosaicEnable = 0x03)),
        )
    }

    @Test
    fun bgCntZeroStillEligible() {
        // The bitmap path needs no map geometry: bgCnt is 0 on
        // every scanline of the test ROM (BG2CNT=0) and the layer
        // still qualifies — unlike the affine path.
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            bitmapEligibleLayers(meta(mode = 5)),
        )
    }
}
