package app.atomic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — affine supersampling eligibility tests (Phase 2.5).
//
// Builds synthetic 160x144 metadata buffers and asserts
// affineEligibleLayers / isAffineLayer. The bgCnt fixtures are
// the affine ROM's real values (mode 1 BG2CNT 0x2C4A, mode 2
// BG3CNT 0x2E49).
// SPDX-License-Identifier: GPL-3.0-or-later

class AffineEligibilityTest {

    /** Builds a 160-scanline metadata buffer: every scanline has
     *  [mode] in DISPCNT, [enabled] per BG layer, and [bgCnt]
     *  (BG2CNT, BG3CNT) — unless [vary] rewrites one scanline. */
    private fun meta(
        mode: Int,
        enabled: BooleanArray = booleanArrayOf(true, true, true, false),
        bgCnt: IntArray = intArrayOf(0x2C4A, 0x2E49),
        vary: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val bytes = ByteArray(ScanlineMeta.FRAME_BYTES)
        for (y in 0 until 160) {
            val off = y * ScanlineMeta.SIZE_BYTES
            bytes[off] = (mode and 0xFF).toByte()
            bytes[off + 1] = ((mode shr 8) and 0xFF).toByte()
            for (layer in 0 until 4) {
                bytes[off + 86 + layer] = if (enabled[layer]) 1 else 0
            }
            bytes[off + 132] = (bgCnt[0] and 0xFF).toByte()
            bytes[off + 133] = ((bgCnt[0] shr 8) and 0xFF).toByte()
            bytes[off + 134] = (bgCnt[1] and 0xFF).toByte()
            bytes[off + 135] = ((bgCnt[1] shr 8) and 0xFF).toByte()
        }
        vary?.invoke(bytes)
        return bytes
    }

    @Test
    fun isAffineLayerMatrix() {
        assertFalse(isAffineLayer(0, 2))
        assertTrue(isAffineLayer(1, 2))
        assertFalse(isAffineLayer(1, 3))
        assertTrue(isAffineLayer(2, 2))
        assertTrue(isAffineLayer(2, 3))
        assertFalse(isAffineLayer(2, 0))
        assertFalse(isAffineLayer(3, 2)) // bitmap BG2, not affine
        assertFalse(isAffineLayer(4, 2))
        assertFalse(isAffineLayer(5, 2))
    }

    @Test
    fun mode1Bg2Eligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, false),
            affineEligibleLayers(meta(mode = 1)),
        )
    }

    @Test
    fun mode2BothEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, true, true),
            affineEligibleLayers(
                meta(mode = 2, enabled = booleanArrayOf(false, false, true, true)),
            ),
        )
    }

    @Test
    fun mode0NoneEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            affineEligibleLayers(meta(mode = 0)),
        )
    }

    @Test
    fun bgCntZeroFallsBack() {
        // Unknown geometry on every scanline: no affine pass.
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            affineEligibleLayers(meta(mode = 1, bgCnt = intArrayOf(0, 0))),
        )
        // Unknown geometry on ONE scanline: the whole frame falls
        // back (the shader reads bgCnt per scanline).
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            affineEligibleLayers(meta(mode = 1) { bytes ->
                val off = 80 * ScanlineMeta.SIZE_BYTES
                bytes[off + 132] = 0
                bytes[off + 133] = 0
            }),
        )
    }

    @Test
    fun mixedModeFallsBack() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            affineEligibleLayers(meta(mode = 1) { bytes ->
                // One scanline switches to mode 2 mid-frame.
                val off = 100 * ScanlineMeta.SIZE_BYTES
                bytes[off] = 2
            }),
        )
    }

    @Test
    fun disabledLayerNotEligible() {
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            affineEligibleLayers(
                meta(
                    mode = 1,
                    enabled = booleanArrayOf(true, true, false, false),
                ),
            ),
        )
    }

    @Test
    fun bgCntDecodesInScanlineMeta() {
        val bytes = meta(mode = 1)
        val m = ScanlineMeta.decode(bytes, 0)
        assertEquals(0x2C4A, m.bgCnt[0])
        assertEquals(0x2E49, m.bgCnt[1])
    }
}
