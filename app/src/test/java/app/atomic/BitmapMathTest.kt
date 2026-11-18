package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — bitmap-mode supersampling math tests (Phase 2.8).
//
// Fixture values are the rom-bitmap-affine.c test ROM's real
// numbers, also proven by the host proof (verify-alpha17, E2):
// mode 5, pa=171/pd=205, ref (131, 189) — bitmap (80, 64) maps to
// screen (120, 80). The per-scanline start for scanline 80 is
// sy = 189 + 80*205 = 16589 (the metadata already carries the
// per-scanline values).
// SPDX-License-Identifier: GPL-3.0-or-later

class BitmapMathTest {

    @Test
    fun isBitmapModeMatrix() {
        assertFalse(isBitmapMode(0))
        assertFalse(isBitmapMode(1))
        assertFalse(isBitmapMode(2))
        assertTrue(isBitmapMode(3))
        assertTrue(isBitmapMode(4))
        assertTrue(isBitmapMode(5))
    }

    @Test
    fun bitmapSizeMatrix() {
        assertEquals(Pair(240, 160), bitmapSize(3))
        assertEquals(Pair(240, 160), bitmapSize(4))
        assertEquals(Pair(160, 128), bitmapSize(5))
    }

    @Test
    fun matrixIdentity() {
        assertTrue(bitmapMatrixIdentity(256, 0, 0, 256))
        assertFalse(bitmapMatrixIdentity(171, 0, 0, 205)) // mode-5 scale
        assertFalse(bitmapMatrixIdentity(247, -66, 66, 247)) // mode-4 rotation
        assertFalse(bitmapMatrixIdentity(384, 0, 0, 384)) // mode-3 minification
        assertFalse(bitmapMatrixIdentity(256, 0, 0, 255))
        assertFalse(bitmapMatrixIdentity(256, 1, 0, 256))
    }

    @Test
    fun sourcePointMode5Fixture() {
        // Scanline 80, output pixel 120: the ROM's ref maps bitmap
        // (80, 64) to screen (120, 80).
        val (x, y) = bitmapSourcePoint(131, 16589, 171, 0, 120)
        assertEquals(20651, x)
        assertEquals(16589, y)
        assertEquals(80, x shr 8)
        assertEquals(64, y shr 8)
    }

    @Test
    fun screenXConvention() {
        // Centre-aligned 2x sample position: (ox+0.5)/2 - 0.5.
        assertEquals(119.75f, bitmapScreenX(240), 1e-6f)
        assertEquals(-0.25f, bitmapScreenX(0), 1e-6f)
        assertEquals(239.75f, bitmapScreenX(480), 1e-6f)
    }

    @Test
    fun sourceUvMode5Fixture() {
        // Output pixel 240 at 2x sits at screen x 119.75; the
        // source point is (80.50, 64.80) texels.
        val (u, v) = bitmapSourceUV(131, 16589, 171, 0, bitmapScreenX(240))
        assertEquals(80.50f, u, 0.01f)
        assertEquals(64.80f, v, 0.01f)
    }

    @Test
    fun byteAddressModes() {
        // Mode 5: u16 at 2*(x + 160*y), bounds (160, 128).
        assertEquals(0, bitmapByteAddress(5, 0, 0, 0))
        assertEquals(40958, bitmapByteAddress(5, 0, 159, 127))
        assertEquals(-1, bitmapByteAddress(5, 0, 160, 0))
        assertEquals(-1, bitmapByteAddress(5, 0, 0, 128))
        assertEquals(-1, bitmapByteAddress(5, 0, -1, 0))
        // Mode 3: u16 at 2*(x + 240*y), bounds (240, 160).
        assertEquals(0, bitmapByteAddress(3, 0, 0, 0))
        assertEquals(76798, bitmapByteAddress(3, 0, 239, 159))
        assertEquals(-1, bitmapByteAddress(3, 0, 240, 0))
        // Mode 4: u8 index at (fsel ? 0xA000 : 0) + (x + 240*y).
        assertEquals(0, bitmapByteAddress(4, 0, 0, 0))
        assertEquals(38399, bitmapByteAddress(4, 0, 239, 159))
        assertEquals(0xA000, bitmapByteAddress(4, 1, 0, 0))
        assertEquals(0xA000 + 38399, bitmapByteAddress(4, 1, 239, 159))
        assertEquals(-1, bitmapByteAddress(4, 0, 0, 160))
        // Not a bitmap mode.
        assertEquals(-1, bitmapByteAddress(2, 0, 0, 0))
    }

    @Test
    fun color565Expansion() {
        // mColorFrom555: 5-bit green maps to 6-bit by doubling
        // (LSB 0), so 555 white becomes 565 0xFFDF, not 0xFFFF.
        assertEquals(0xFFDF, bitmapColor565(0x7FFF))
        assertEquals(0xF800, bitmapColor565(0x001F)) // pure red
        assertEquals(0x07C0, bitmapColor565(0x03E0)) // pure green
        assertEquals(0x001F, bitmapColor565(0x7C00)) // pure blue
        assertEquals(0, bitmapColor565(0))
    }

    @Test
    fun srgbChannels() {
        val (r, g, b) = bitmapSrgb(0xF800)
        assertEquals(1f, r, 1e-6f)
        assertEquals(0f, g, 1e-6f)
        assertEquals(0f, b, 1e-6f)
        val (r2, g2, b2) = bitmapSrgb(0xFFDF)
        assertEquals(1f, r2, 1e-6f)
        assertEquals(62f / 63f, g2, 1e-6f)
        assertEquals(1f, b2, 1e-6f)
    }
}
