package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Atomic — affine supersampling math tests (Phase 2.5).
//
// Asserts the CPU-side mirror (AffineMath.kt) against hand-computed
// values and against the affine dump's recorded metadata spot values
// (verify-alpha15/dump-affine-m1.bin, frame 0: bgSx0/bgSy0 at
// y=0/80/159, matrix pa=221/pb=-128/pc=128/pd=221, BG2CNT 0x2C4A).
// SPDX-License-Identifier: GPL-3.0-or-later

class AffineMathTest {

    @Test
    fun decodeBgCntMode1() {
        // The affine ROM's mode-1 BG2CNT (0x2C4A): priority 2, char
        // base 2, mosaic on, screen base 12, overflow on, size 0.
        val g = decodeBgCnt(0x2C4A)
        assertEquals(0x8000, g.charBase)
        assertEquals(0x6000, g.screenBase)
        assertEquals(true, g.overflow)
        assertEquals(0, g.size)
        assertEquals(128, g.mapTexels)
        assertEquals(16, g.mapWidthTiles)
        assertEquals(0x8000, g.sizeAdjusted)
    }

    @Test
    fun decodeBgCntMode2() {
        // Mode-2 BG2CNT (0x2C48) and BG3CNT (0x2E49): same geometry,
        // BG3's map at 0x7000.
        val g2 = decodeBgCnt(0x2C48)
        assertEquals(0x8000, g2.charBase)
        assertEquals(0x6000, g2.screenBase)
        assertEquals(true, g2.overflow)
        val g3 = decodeBgCnt(0x2E49)
        assertEquals(0x8000, g3.charBase)
        assertEquals(0x7000, g3.screenBase)
        assertEquals(true, g3.overflow)
        assertEquals(0, g3.size)
    }

    @Test
    fun decodeBgCntSizes() {
        // Size 1: 256x256 map, 32 tiles wide, sizeAdjusted 0x10000.
        val g = decodeBgCnt(0x4000)
        assertEquals(256, g.mapTexels)
        assertEquals(32, g.mapWidthTiles)
        assertEquals(0x10000, g.sizeAdjusted)
        // Overflow off (bit 13 clear).
        assertEquals(false, decodeBgCnt(0x0C48).overflow)
    }

    @Test
    fun scanlineStartMatchesDump() {
        // Dump spot values, frame 0: sx advances by pb (-128) per
        // scanline, sy by pd (221).
        assertEquals(32768, scanlineStart(32768, -128, 0))
        assertEquals(22528, scanlineStart(32768, -128, 80))
        assertEquals(12416, scanlineStart(32768, -128, 159))
        assertEquals(32768, scanlineStart(32768, 221, 0))
        assertEquals(50448, scanlineStart(32768, 221, 80))
        assertEquals(67907, scanlineStart(32768, 221, 159))
    }

    @Test
    fun sourcePoint() {
        // Dump frame 0, scanline 0: sx=sy=32768, pa=221, pc=128.
        // s8.8: outX=0 -> (32768, 32768); outX=1 -> (32989, 32896);
        // outX=239 -> (85587, 63360).
        assertEquals(Pair(32768, 32768), sourcePoint(32768, 32768, 221, 128, 0))
        assertEquals(Pair(32989, 32896), sourcePoint(32768, 32768, 221, 128, 1))
        assertEquals(Pair(85587, 63360), sourcePoint(32768, 32768, 221, 128, 239))
    }

    @Test
    fun mosaicQuantise() {
        assertEquals(0, mosaicQuantise(0, 3))
        assertEquals(3, mosaicQuantise(5, 3))
        assertEquals(6, mosaicQuantise(8, 3))
        assertEquals(6, mosaicQuantise(6, 3))
        // H=1: every pixel is its own block.
        assertEquals(5, mosaicQuantise(5, 1))
        assertEquals(239, mosaicQuantise(239, 1))
    }

    @Test
    fun mosaicVShift() {
        // y=5, V=3: -(5%3) = -2, times (pb, pd) = (-128, 221).
        assertEquals(Pair(256, -442), mosaicVShift(5, 3, -128, 221))
        assertEquals(Pair(0, 0), mosaicVShift(0, 3, -128, 221))
        assertEquals(Pair(0, 0), mosaicVShift(5, 1, -128, 221))
    }

    @Test
    fun texelIndexSyntheticVram() {
        val geom = decodeBgCnt(0x2C4A) // screen 0x6000, char 0x8000
        val vram = ByteArray(98304)
        // Map entry 0 -> tile 0, tile 0 texel (0,0) = 42.
        vram[0x6000] = 0
        vram[0x8000] = 42
        assertEquals(42, texelIndex(vram, geom, 0, 0))
        // Texel (1,0): tile 0, byte 1.
        vram[0x8001] = 7
        assertEquals(7, texelIndex(vram, geom, 1, 0))
        // Texel (8,0): map entry 1 -> tile 5, byte 5*64.
        vram[0x6001] = 5
        vram[0x8000 + 5 * 64] = 99
        assertEquals(99, texelIndex(vram, geom, 8, 0))
        // Texel (0,8): map entry 16 -> tile 3; within the tile the
        // row is (8&7)=0, so the byte is tile 3's byte 0.
        vram[0x6000 + 16] = 3
        vram[0x8000 + 3 * 64] = 123
        assertEquals(123, texelIndex(vram, geom, 0, 8))
    }

    @Test
    fun texelIndexWrap() {
        val geom = decodeBgCnt(0x2C4A) // overflow on
        val vram = ByteArray(98304)
        vram[0x6000] = 0
        vram[0x8000] = 42
        // tx=128 wraps to 0 (map is 128 texels wide).
        assertEquals(42, texelIndex(vram, geom, 128, 0))
        // tx=-1 wraps to 127: map entry 15, tile 0 byte 7.
        vram[0x6000 + 15] = 0
        vram[0x8000 + 7] = 55
        assertEquals(55, texelIndex(vram, geom, -1, 0))
    }

    @Test
    fun texelIndexNoOverflow() {
        val geom = decodeBgCnt(0x0C48) // overflow off, same bases
        val vram = ByteArray(98304)
        vram[0x6000] = 0
        vram[0x8000] = 42
        assertEquals(42, texelIndex(vram, geom, 0, 0))
        assertEquals(-1, texelIndex(vram, geom, 128, 0))
        assertEquals(-1, texelIndex(vram, geom, -1, 0))
        assertEquals(-1, texelIndex(vram, geom, 0, 128))
    }
}
