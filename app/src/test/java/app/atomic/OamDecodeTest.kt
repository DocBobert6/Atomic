package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.63 — OAM decode (item 26). Pins the two traps the host proof
// found (verify-alpha63/PROOF-RECORD.md): the affine matrix elements
// are STRIDED 8 bytes apart (a+0, b+8, c+16, d+24, group base
// 0x06 + grp*32) — a consecutive int16 read decodes garbage — and
// the DISABLE bit (attr0 bit 9 set with rot/scale off draws
// nothing; Mario Kart parks 109 unused entries at (0,0) with
// a0=0x0200). The decode mirrors the proof's decode_oam exactly.
// SPDX-License-Identifier: GPL-3.0-or-later
class OamDecodeTest {

    private fun packU16(oam: ByteArray, off: Int, v: Int) {
        oam[off] = (v and 0xFF).toByte()
        oam[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun packS16(oam: ByteArray, off: Int, v: Int) {
        packU16(oam, off, v and 0xFFFF)
    }

    /** Sprite 0 affine, 32x32 at (100,60), matrix group 0 = the
     *  fixture's 30-degree rotation (222, -128, 128, 222); sprite 1
     *  a normal 16x16 at (150,100) with attrs that a consecutive
     *  matrix read would mistake for (b, c, d). */
    private fun fixtureOam(): ByteArray {
        val oam = ByteArray(1024)
        packU16(oam, 0, 60 or (1 shl 8)) // y=60, rot/scale, shape 0
        packU16(oam, 2, 100 or (2 shl 14)) // x=100, group 0, size 2
        packU16(oam, 4, 0)
        packS16(oam, 0x06, 222)
        packS16(oam, 0x0E, -128)
        packS16(oam, 0x16, 128)
        packS16(oam, 0x1E, 222)
        packU16(oam, 8, 100) // sprite 1: y=100, normal
        packU16(oam, 10, 150 or (1 shl 14)) // x=150, size 1
        packU16(oam, 12, 16 or (1 shl 10)) // tile 16, prio 1
        for (i in 2 until 128) packU16(oam, i * 8, 160) // parked
        return oam
    }

    @Test
    fun `strided matrices — elements are 8 bytes apart, not consecutive`() {
        val decoded = decodeOam(fixtureOam())
        // A consecutive <hhhh read at group base 0x06 would return
        // (222, sprite1.attr0=100, sprite1.attr1, sprite1.attr2) —
        // garbage. The strided read returns the real matrix.
        assertEquals(OamMatrix(222, -128, 128, 222), decoded.matrices[0])
        // Group 1's elements sit at 0x26/0x2E/0x36/0x3E — inside
        // sprites 4-7's attribute words, all zero here.
        assertEquals(OamMatrix(0, 0, 0, 0), decoded.matrices[1])
    }

    @Test
    fun `fixture sprite decodes to the proof's attributes`() {
        val decoded = decodeOam(fixtureOam())
        val s = decoded.sprites[0]
        assertEquals(0, s.index)
        assertEquals(60, s.y)
        assertTrue(s.rotScale)
        assertFalse(s.doubleSize)
        assertEquals(0, s.mode)
        assertFalse(s.mosaic)
        assertFalse(s.color256)
        assertEquals(0, s.shape)
        assertEquals(100, s.x)
        assertEquals(0, s.matIndex)
        assertEquals(2, s.size)
        assertEquals(0, s.tile)
        assertEquals(0, s.priority)
        assertEquals(0, s.palette)
        val n = decoded.sprites[1]
        assertFalse(n.rotScale)
        assertEquals(150, n.x)
        assertEquals(16, n.tile)
        assertEquals(1, n.priority)
    }

    @Test
    fun `disable bit — bit 9 set with rot-scale off draws nothing`() {
        val oam = ByteArray(1024)
        // Mario Kart's parked entries: (0,0), a0=0x0200.
        packU16(oam, 0, 0x0200)
        val s = decodeOam(oam).sprites[0]
        assertTrue(isDisabled(s))
        assertFalse(isOnScreen(s))
        assertFalse(hasRenderableAffineSprite(decodeOam(oam)))
        // The same bit 9 on an affine sprite is double-size, NOT
        // disabled.
        packU16(oam, 0, 0x0300) // y=0, rot/scale + double-size
        packU16(oam, 2, 0 or (2 shl 14)) // 32x32
        val d = decodeOam(oam).sprites[0]
        assertFalse(isDisabled(d))
        assertEquals(Pair(64, 64), spriteTotalSize(d))
    }

    @Test
    fun `shape-size table — all twelve entries plus the invalid shape`() {
        assertEquals(Pair(8, 8), spriteSize(0, 0))
        assertEquals(Pair(16, 16), spriteSize(0, 1))
        assertEquals(Pair(32, 32), spriteSize(0, 2))
        assertEquals(Pair(64, 64), spriteSize(0, 3))
        assertEquals(Pair(16, 8), spriteSize(1, 0))
        assertEquals(Pair(32, 8), spriteSize(1, 1))
        assertEquals(Pair(32, 16), spriteSize(1, 2))
        assertEquals(Pair(64, 32), spriteSize(1, 3))
        assertEquals(Pair(8, 16), spriteSize(2, 0))
        assertEquals(Pair(8, 32), spriteSize(2, 1))
        assertEquals(Pair(16, 32), spriteSize(2, 2))
        assertEquals(Pair(32, 64), spriteSize(2, 3))
        assertEquals(Pair(0, 0), spriteSize(3, 0))
        assertEquals(Pair(0, 0), spriteSize(3, 3))
    }

    @Test
    fun `signed x — 9-bit sign extension`() {
        val oam = ByteArray(1024)
        packU16(oam, 0, 0)
        packU16(oam, 2, 511) // raw 511 -> -1
        assertEquals(-1, decodeOam(oam).sprites[0].x)
        packU16(oam, 2, 256) // raw 256 -> -256
        assertEquals(-256, decodeOam(oam).sprites[0].x)
        packU16(oam, 2, 255)
        assertEquals(255, decodeOam(oam).sprites[0].x)
    }

    @Test
    fun `y wrap — a sprite past the bottom edge wraps to the top`() {
        val oam = ByteArray(1024)
        // y=250, 16x16: the core draws scanlines [0, 6) — top -6.
        packU16(oam, 0, 250)
        packU16(oam, 2, 0 or (1 shl 14))
        val s = decodeOam(oam).sprites[0]
        assertEquals(-6, effectiveTop(s))
        assertTrue(isOnScreen(s))
        // y=200, 8x8: wrapped range [-56, -48) — entirely offscreen.
        packU16(oam, 0, 200)
        packU16(oam, 2, 0)
        val t = decodeOam(oam).sprites[0]
        assertEquals(-56, effectiveTop(t))
        assertFalse(isOnScreen(t))
        // y=161, 64x64 affine double-size: top -95, extent 128 —
        // visible [0, 33).
        packU16(oam, 0, 161 or (1 shl 8) or (1 shl 9))
        packU16(oam, 2, 0 or (3 shl 14))
        val u = decodeOam(oam).sprites[0]
        assertEquals(-95, effectiveTop(u))
        assertTrue(isOnScreen(u))
    }

    @Test
    fun `hasRenderableAffineSprite — only affine, enabled, onscreen, non-mosaic, non-objwin`() {
        // The fixture's sprite 0 is renderable.
        assertTrue(hasRenderableAffineSprite(decodeOam(fixtureOam())))
        // Mosaic affine: not renderable (v1 falls back to the 1x plane).
        val mosaic = fixtureOam().also { packU16(it, 0, 60 or (1 shl 8) or (1 shl 12)) }
        assertFalse(hasRenderableAffineSprite(decodeOam(mosaic)))
        // OBJ-window affine: never a colour winner.
        val objwin = fixtureOam().also { packU16(it, 0, 60 or (1 shl 8) or (2 shl 10)) }
        assertFalse(hasRenderableAffineSprite(decodeOam(objwin)))
        // Semi-transparent affine: renderable (the flag byte rides
        // the parent through the pass).
        val semi = fixtureOam().also { packU16(it, 0, 60 or (1 shl 8) or (1 shl 10)) }
        assertTrue(hasRenderableAffineSprite(decodeOam(semi)))
        // No affine sprite at all: only the normal sprite 1.
        val none = ByteArray(1024).also {
            packU16(it, 8, 100)
            packU16(it, 10, 150 or (1 shl 14))
            packU16(it, 12, 16 or (1 shl 10))
            for (i in 2 until 128) packU16(it, i * 8, 160)
        }
        assertFalse(hasRenderableAffineSprite(decodeOam(none)))
        // Affine sprite parked offscreen (y=160, 8x8): not renderable.
        val off = fixtureOam().also { packU16(it, 0, 160 or (1 shl 8)) }
        assertFalse(hasRenderableAffineSprite(decodeOam(off)))
    }
}
