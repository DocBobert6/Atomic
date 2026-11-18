package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — pure JVM unit tests for the per-scanline metadata decode
// (Phase 2.1). No Robolectric, no Android classes, no GL: the tests
// build a 144-byte AtomicScanlineMeta by hand (little-endian, the
// layout the core captures) and check the decode plus the window /
// OBJWIN helpers the composite relies on.
// SPDX-License-Identifier: GPL-3.0-or-later
class LayerMetadataTest {

    /** Builds a 144-byte meta buffer with the fields the tests set. */
    private fun metaBytes(
        dispcnt: Int = 0,
        bldcnt: Int = 0,
        bldalpha: Int = 0,
        bldy: Int = 0,
        backdrop: Int = 0,
        blendEffect: Int = 0,
        forceTarget1: Int = 0,
        forcedBlank: Int = 0,
        nWindows: Int = 1,
        bgPriority: IntArray = intArrayOf(0, 1, 2, 3),
        bgEnabled: IntArray = intArrayOf(1, 1, 1, 1),
        winEndX: IntArray = intArrayOf(240, 0, 0, 0, 0),
        winControl: IntArray = intArrayOf(0x3F, 0, 0, 0, 0),
        winoutControl: Int = 0x3F,
        objwinControl: Int = 0x3F,
        objwinMask: ByteArray = ByteArray(30),
        // Phase 2.6: per-BG mosaic enable (metadata offset 136).
        mosaicEnable: Int = 0,
        // Phase 3, 5.10: BG0CNT/BG1CNT (metadata offsets 138/140).
        bgCntText: IntArray = intArrayOf(0, 0),
    ): ByteArray {
        val b = ByteBuffer.allocate(ScanlineMeta.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(dispcnt.toShort())
        b.putShort(bldcnt.toShort())
        b.putShort(bldalpha.toShort())
        b.putShort(bldy.toShort())
        b.putShort(backdrop.toShort())
        b.putShort(0) // mosaic
        repeat(2) { b.putInt(0) } // bgRefX
        repeat(2) { b.putInt(0) } // bgRefY
        repeat(2) { b.putInt(0) } // bgSx
        repeat(2) { b.putInt(0) } // bgSy
        repeat(4) { b.putShort(0) } // bgHofs
        repeat(4) { b.putShort(0) } // bgVofs
        repeat(2) { b.putShort(0) } // bgPa
        repeat(2) { b.putShort(0) } // bgPb
        repeat(2) { b.putShort(0) } // bgPc
        repeat(2) { b.putShort(0) } // bgPd
        b.put(blendEffect.toByte())
        b.put(forceTarget1.toByte())
        b.put(forcedBlank.toByte())
        b.put(0) // stereo
        b.put(nWindows.toByte())
        b.put(0) // reserved0
        bgPriority.forEach { b.put(it.toByte()) }
        bgEnabled.forEach { b.put(it.toByte()) }
        winEndX.forEach { b.put(it.toByte()) }
        winControl.forEach { b.put(it.toByte()) }
        b.put(winoutControl.toByte())
        b.put(objwinControl.toByte())
        b.put(objwinMask)
        // Phase 2.5: bgCnt[2] (4 zero bytes here). Phase 2.6:
        // mosaicEnable at offset 136, then 1 reserved byte.
        // Phase 3, 5.10: bgCntText[2] at offsets 138/140, then
        // 2 reserved bytes.
        repeat(4) { b.put(0) }
        b.put(mosaicEnable.toByte())
        b.put(0) // reserved byte 137
        bgCntText.forEach { b.putShort(it.toShort()) }
        repeat(2) { b.put(0) }
        return b.array()
    }

    @Test
    fun decodeRoundTrip() {
        val bytes = metaBytes(
            dispcnt = 0x8003, bldcnt = 0x1234, bldalpha = 0x0808,
            bldy = 9, backdrop = 0x7C1F, blendEffect = 2,
            forceTarget1 = 1, forcedBlank = 0, nWindows = 3,
            bgPriority = intArrayOf(3, 2, 1, 0),
            winEndX = intArrayOf(100, 200, 240, 0, 0),
        )
        val m = ScanlineMeta.decode(bytes)
        assertEquals(0x8003, m.dispcnt)
        assertEquals(0x1234, m.bldcnt)
        assertEquals(0x0808, m.bldalpha)
        assertEquals(9, m.bldy)
        assertEquals(0x7C1F, m.backdrop)
        assertEquals(2, m.blendEffect)
        assertEquals(1, m.forceTarget1)
        assertEquals(0, m.forcedBlank)
        assertEquals(3, m.nWindows)
        assertEquals(1, m.slow)
        assertEquals(3, m.bgPriority[0])
        assertEquals(0, m.bgPriority[3])
        assertEquals(100, m.winEndX[0])
        assertEquals(200, m.winEndX[1])
        assertEquals(240, m.winEndX[2])
    }

    @Test
    fun structSize() {
        assertEquals(144, ScanlineMeta.SIZE_BYTES)
        assertEquals(160, ScanlineMeta.SCANLINES)
        assertEquals(144 * 160, ScanlineMeta.FRAME_BYTES)
    }

    @Test
    fun segmentOf() {
        val m = ScanlineMeta.decode(metaBytes(
            nWindows = 3,
            winEndX = intArrayOf(100, 200, 240, 0, 0),
        ))
        assertEquals(0, m.segmentOf(0))
        assertEquals(0, m.segmentOf(99))
        assertEquals(1, m.segmentOf(100))
        assertEquals(1, m.segmentOf(199))
        assertEquals(2, m.segmentOf(200))
        assertEquals(2, m.segmentOf(239))
    }

    @Test
    fun segmentOfPastLastEndStaysLast() {
        val m = ScanlineMeta.decode(metaBytes(
            nWindows = 2,
            winEndX = intArrayOf(100, 200, 0, 0, 0),
        ))
        assertEquals(1, m.segmentOf(239))
    }

    @Test
    fun objwinBit() {
        // Set the mask bit for x=10 (byte 1, bit 2) and x=239
        // (byte 29, bit 7); everything else clear.
        val mask = ByteArray(30)
        mask[1] = (1 shl 2).toByte()
        mask[29] = (1 shl 7).toByte()
        val m = ScanlineMeta.decode(metaBytes(objwinMask = mask))
        assertEquals(0, m.objwinBit(0))
        assertEquals(1, m.objwinBit(10))
        assertEquals(0, m.objwinBit(11))
        assertEquals(1, m.objwinBit(239))
    }

    @Test
    fun effectiveControlUsesObjwinInsideMask() {
        val mask = ByteArray(30)
        mask[0] = 0xFF.toByte() // x=0..7 inside the OBJ window
        val m = ScanlineMeta.decode(metaBytes(
            winControl = intArrayOf(0x3F, 0, 0, 0, 0),
            objwinControl = 0x10, // OBJ only, no blend
            objwinMask = mask,
        ))
        assertEquals(0x10, m.effectiveControl(0))
        assertEquals(0x3F, m.effectiveControl(8))
    }

    @Test
    fun blendAndObjEnabled() {
        val m = ScanlineMeta.decode(metaBytes())
        assertTrue(m.blendEnabled(0x20))
        assertFalse(m.blendEnabled(0x1F))
        assertTrue(m.objEnabled(0x10))
        assertFalse(m.objEnabled(0x0F))
    }

    @Test
    fun mosaicEnableDecode() {
        // Phase 2.6: the byte at offset 136 is the per-BG mosaic
        // enable — bit i = BGCNT[i] bit 6 for that scanline.
        val m = ScanlineMeta.decode(metaBytes(mosaicEnable = 0b0101))
        assertEquals(0b0101, m.mosaicEnable)
        val all = ScanlineMeta.decode(metaBytes(mosaicEnable = 0b1111))
        assertEquals(0b1111, all.mosaicEnable)
    }

    @Test
    fun mosaicEnableDefaultsToZeroOnOldDumps() {
        // An old dump (all-zero tail) reads "no mosaic info" — the
        // composite renders today's picture for that scanline.
        val m = ScanlineMeta.decode(metaBytes())
        assertEquals(0, m.mosaicEnable)
    }

    @Test
    fun mosaicEnableParticipatesInEquality() {
        val a = ScanlineMeta.decode(metaBytes(mosaicEnable = 0b0001))
        val b = ScanlineMeta.decode(metaBytes(mosaicEnable = 0b0001))
        val c = ScanlineMeta.decode(metaBytes(mosaicEnable = 0b0010))
        assertEquals(a, b)
        assertFalse(a == c)
    }

    @Test
    fun bgCntTextDecode() {
        // Phase 3, 5.10: the u16s at offsets 138/140 are
        // BG0CNT/BG1CNT — the E7 test ROM's values round-trip.
        val m = ScanlineMeta.decode(
            metaBytes(bgCntText = intArrayOf(0x1000, 0x0000)))
        assertEquals(0x1000, m.bgCntText[0])
        assertEquals(0x0000, m.bgCntText[1])
        val swapped = ScanlineMeta.decode(
            metaBytes(bgCntText = intArrayOf(0x5104, 0x5638)))
        assertEquals(0x5104, swapped.bgCntText[0])
        assertEquals(0x5638, swapped.bgCntText[1])
    }

    @Test
    fun bgCntTextDefaultsToZeroOnOldDumps() {
        // An old dump (all-zero tail) reads geometry-0 for both
        // text BGs — which IS the hardware-correct reading of
        // BGCNT=0 (charBase 0, screenBase 0, 32x32, 4bpp), not an
        // "unknown" marker (plan §1.2).
        val m = ScanlineMeta.decode(metaBytes())
        assertEquals(0, m.bgCntText[0])
        assertEquals(0, m.bgCntText[1])
    }

    @Test
    fun bgCntTextParticipatesInEquality() {
        val a = ScanlineMeta.decode(
            metaBytes(bgCntText = intArrayOf(0x1000, 0)))
        val b = ScanlineMeta.decode(
            metaBytes(bgCntText = intArrayOf(0x1000, 0)))
        val c = ScanlineMeta.decode(
            metaBytes(bgCntText = intArrayOf(0x5104, 0)))
        assertEquals(a, b)
        assertFalse(a == c)
    }
}
