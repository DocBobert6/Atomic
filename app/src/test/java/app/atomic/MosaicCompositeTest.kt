package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — Phase 2.6 mosaic re-application tests (pure Kotlin).
//
// The host oracle mirror of the composite shader's mosaic branch:
// a mosaic'd BG layer takes the 1x texel at the mosaic block
// origin, a mosaic-free layer takes its own texel, and an OBJ pixel
// takes the block-origin texel only behind the equality guard. The
// Python host proof (verify-alpha16/mosaic_proof.py) is the
// authority for the whole-output claims; these tests pin the oracle
// helpers and the branch's edge cases (size 1, the OBJ guard, the
// per-layer snap-gate refinement vectors live in
// ScrollPhaseEligibilityTest).
// SPDX-License-Identifier: GPL-3.0-or-later

class MosaicCompositeTest {

    /** Builds a 144-byte meta buffer with the fields the tests set. */
    private fun metaBytes(
        mosaic: Int = 0,
        mosaicEnable: Int = 0,
        bgPriority: IntArray = intArrayOf(0, 1, 2, 3),
        bgEnabled: IntArray = intArrayOf(1, 1, 1, 1),
    ): ByteArray {
        val b = ByteBuffer.allocate(ScanlineMeta.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0) // dispcnt: mode 0
        b.putShort(0) // bldcnt
        b.putShort(0) // bldalpha
        b.putShort(0) // bldy
        b.putShort(0) // backdrop
        b.putShort(mosaic.toShort())
        repeat(8) { b.putInt(0) } // bgRefX/Y/Sx/Sy
        repeat(16) { b.putShort(0) } // bgHofs/Vofs/Pa/Pb/Pc/Pd
        repeat(6) { b.put(0) } // blendEffect/forceTarget1/forcedBlank/stereo/nWindows/reserved0
        bgPriority.forEach { b.put(it.toByte()) }
        bgEnabled.forEach { b.put(it.toByte()) }
        repeat(5) { b.put(240.toByte()) } // winEndX
        repeat(5) { b.put(0x3F.toByte()) } // winControl
        b.put(0x3F.toByte()) // winoutControl
        b.put(0x3F.toByte()) // objwinControl
        repeat(30) { b.put(0) } // objwinMask
        repeat(4) { b.put(0) } // bgCnt[2]
        b.put(mosaicEnable.toByte()) // offset 136
        repeat(7) { b.put(0) } // reserved
        return b.array()
    }

    private fun meta(mosaic: Int = 0, mosaicEnable: Int = 0) =
        ScanlineMeta.decode(metaBytes(mosaic, mosaicEnable))

    /** A 160x240 plane of LayerPixels, filled by [f]. */
    private fun plane(f: (x: Int, y: Int) -> LayerPixel): Array<Array<LayerPixel>> =
        Array(160) { y -> Array(240) { x -> f(x, y) } }

    /** Five planes: BG0-3 then OBJ. */
    private fun layers(
        bg0: (x: Int, y: Int) -> LayerPixel = { _, _ -> LayerPixel(0, 0) },
        bg1: (x: Int, y: Int) -> LayerPixel = { _, _ -> LayerPixel(0, 0) },
        bg2: (x: Int, y: Int) -> LayerPixel = { _, _ -> LayerPixel(0, 0) },
        bg3: (x: Int, y: Int) -> LayerPixel = { _, _ -> LayerPixel(0, 0) },
        obj: (x: Int, y: Int) -> LayerPixel = { _, _ -> LayerPixel(0, 0) },
    ): Array<Array<Array<LayerPixel>>> =
        arrayOf(plane(bg0), plane(bg1), plane(bg2), plane(bg3), plane(obj))

    @Test
    fun mosaicOriginQuantisation() {
        assertEquals(0 to 0, CompositeRules.mosaicOrigin(0, 0, 2, 2))
        assertEquals(0 to 0, CompositeRules.mosaicOrigin(1, 1, 2, 2))
        assertEquals(2 to 2, CompositeRules.mosaicOrigin(2, 3, 2, 2))
        assertEquals(2 to 2, CompositeRules.mosaicOrigin(3, 3, 2, 2))
        assertEquals(3 to 6, CompositeRules.mosaicOrigin(5, 7, 3, 3))
        assertEquals(236 to 156, CompositeRules.mosaicOrigin(239, 159, 4, 4))
        // Size 1 is the identity on its own axis: mh=1 leaves x
        // alone, mv=1 leaves y alone; both 1 is the full identity.
        assertEquals(5 to 7, CompositeRules.mosaicOrigin(5, 7, 1, 1))
        assertEquals(5 to 4, CompositeRules.mosaicOrigin(5, 7, 1, 4))
        assertEquals(4 to 7, CompositeRules.mosaicOrigin(5, 7, 2, 1))
    }

    @Test
    fun bgMosaicTakesBlockOriginColour() {
        // BG0 mosaic 2x2 (MOSAIC 0x11), enable on BG0 only. BG0's
        // colour is the block index, so every pixel in a block must
        // come out as the block origin's colour — including the
        // off-origin pixels, which is exactly what the old 2x path
        // smeared.
        val m = meta(mosaic = 0x11, mosaicEnable = 0b0001)
        val ls = layers(bg0 = { x, y ->
            val bx = x / 2
            val by = y / 2
            LayerPixel(0x1000 + bx * 16 + by, CompositeRules.FB_COVERED)
        })
        for ((x, y) in listOf(0 to 0, 1 to 1, 2 to 2, 3 to 3, 5 to 7, 239 to 159)) {
            val want = 0x1000 + (x / 2) * 16 + (y / 2)
            assertEquals("pixel ($x,$y)", want,
                CompositeRules.compositeMosaicPixel(ls, m, x, y))
        }
    }

    @Test
    fun mosaicFreeLayerKeepsItsOwnTexel() {
        // BG0 mosaic 2x2, BG1 mosaic-free. BG1 wins (prio 0 over
        // BG0's prio 1 here — see the meta's bgPriority below) and
        // must keep its own texel, not its block origin's.
        val b = metaBytes(mosaic = 0x11, mosaicEnable = 0b0001,
            bgPriority = intArrayOf(1, 0, 2, 3))
        val m = ScanlineMeta.decode(b)
        val ls = layers(
            bg0 = { _, _ -> LayerPixel(0x1111, CompositeRules.FB_COVERED) },
            bg1 = { x, y -> LayerPixel(0x2000 + x * 4 + y, CompositeRules.FB_COVERED) },
        )
        // (5, 7) and its block origin (4, 6) have different colours.
        assertEquals(0x2000 + 5 * 4 + 7,
            CompositeRules.compositeMosaicPixel(ls, m, 5, 7))
        assertEquals(0x2000 + 4 * 4 + 6,
            CompositeRules.compositeMosaicPixel(ls, m, 4, 6))
    }

    @Test
    fun sizeOneMosaicIsIdentity() {
        // The MOSAIC register is 0 (sizes 1x1) but BG0's BGCNT
        // mosaic bit is set: the quantisation is the identity, so
        // the pixel is its own texel.
        val m = meta(mosaic = 0x00, mosaicEnable = 0b0001)
        val ls = layers(bg0 = { x, y ->
            LayerPixel(0x3000 + x * 8 + y, CompositeRules.FB_COVERED)
        })
        assertEquals(0x3000 + 5 * 8 + 7,
            CompositeRules.compositeMosaicPixel(ls, m, 5, 7))
    }

    @Test
    fun objGuardFiresOnDifferentSprite() {
        // OBJ mosaic 2x2 (MOSAIC 0x1100: OBJ H field 1, V field 1).
        // The mosaic sprite's pixel (11, 11) has block origin
        // (10, 10), which belongs to a DIFFERENT sprite — without
        // the guard the pixel would come out as the other sprite's
        // colour; with it, it stays its own.
        val m = meta(mosaic = 0x1100, mosaicEnable = 0)
        val mosaicSprite = CompositeRules.FB_COVERED or CompositeRules.FB_MOSAIC
        val plainSprite = CompositeRules.FB_COVERED
        val ls = layers(obj = { x, y ->
            when {
                x == 10 && y == 10 -> LayerPixel(0x2222, plainSprite)
                x in 10..13 && y in 10..13 -> LayerPixel(0x1111, mosaicSprite)
                else -> LayerPixel(0, 0)
            }
        })
        assertEquals(0x1111, CompositeRules.compositeMosaicPixel(ls, m, 11, 11))
    }

    @Test
    fun objGuardFiresOnUncoveredBlockOrigin() {
        // The block origin is uncovered (no sprite there at all):
        // the remapped texel is (0, flags 0), which differs from
        // the source, so the guard falls back to the source texel.
        val m = meta(mosaic = 0x1100, mosaicEnable = 0)
        val mosaicSprite = CompositeRules.FB_COVERED or CompositeRules.FB_MOSAIC
        val ls = layers(obj = { x, y ->
            if (x == 11 && y == 11) LayerPixel(0x1111, mosaicSprite)
            else LayerPixel(0, 0)
        })
        assertEquals(0x1111, CompositeRules.compositeMosaicPixel(ls, m, 11, 11))
    }

    @Test
    fun objGuardPassesOnFlatSprite() {
        // The whole 2x2 block is one flat mosaic sprite: the
        // remapped texel equals the source, so the guard passes and
        // the pixel is the block origin's colour (identical to its
        // own — the observable point is that the mosaic'd sprite
        // still renders its own colour, not the backdrop).
        val m = meta(mosaic = 0x1100, mosaicEnable = 0)
        val mosaicSprite = CompositeRules.FB_COVERED or CompositeRules.FB_MOSAIC
        val ls = layers(obj = { x, y ->
            if (x in 10..11 && y in 10..11) LayerPixel(0x1111, mosaicSprite)
            else LayerPixel(0, 0)
        })
        assertEquals(0x1111, CompositeRules.compositeMosaicPixel(ls, m, 11, 11))
        assertEquals(0x1111, CompositeRules.compositeMosaicPixel(ls, m, 10, 10))
    }

    @Test
    fun objWithoutMosaicFlagIsUntouched() {
        // A plain (non-mosaic) sprite renders its own texel even
        // when the OBJ mosaic size is > 1 — the branch only engages
        // on the per-sprite flag bit.
        val m = meta(mosaic = 0x1100, mosaicEnable = 0)
        val ls = layers(obj = { x, y ->
            if (x in 10..13 && y in 10..13)
                LayerPixel(0x2000 + x * 4 + y, CompositeRules.FB_COVERED)
            else LayerPixel(0, 0)
        })
        assertEquals(0x2000 + 11 * 4 + 11,
            CompositeRules.compositeMosaicPixel(ls, m, 11, 11))
    }

    @Test
    fun mosaicBranchMatchesPlainCompositeWhenMosaicOff() {
        // With no mosaic anywhere (register 0, enable 0, no OBJ
        // flag), the mosaic branch is the plain composite at every
        // sampled pixel.
        val m = meta()
        val ls = layers(
            bg0 = { x, y -> LayerPixel(0x1000 + x + y, CompositeRules.FB_COVERED) },
            bg1 = { x, y -> LayerPixel(0x2000 + x * 2 + y, CompositeRules.FB_COVERED) },
            obj = { x, y ->
                if (x in 50..60 && y in 50..60)
                    LayerPixel(0x3000 + x, CompositeRules.FB_COVERED)
                else LayerPixel(0, 0)
            },
        )
        for ((x, y) in listOf(0 to 0, 5 to 7, 55 to 55, 100 to 100, 239 to 159)) {
            val single = Array<LayerPixel>(5) { i -> ls[i][y][x] }
            assertEquals("pixel ($x,$y)",
                CompositeRules.compositePixel(single, m, x),
                CompositeRules.compositeMosaicPixel(ls, m, x, y))
        }
    }
}
