package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.63 — affine-sprite 2x evaluation (item 17). The CPU mirror of
// oam-affine-upscale-2x.frag: the forward map, the tile fetch and the
// bilinear blend in linear light. The fixture expectations come from
// the host reference (alpha63-build/oam-eval-reference.py), which
// runs the SHIPPED shader rules over the real fixture files
// (verify-alpha63/fix.oam/.vram/.pal: one 32x32 affine sprite, 30
// degrees, at (100,60), diagonal stripes + one normal sprite).
// The palette table below is the reference's own output (the
// proof's mcolor + rgb565_to_lin conversion): OBJ palette 0 holds
// red, white, blue, green at indices 1-4.
// SPDX-License-Identifier: GPL-3.0-or-later
class OamSpriteEvalTest {

    /** Linear-light RGB for OBJ palette indices 0x101-0x104
     *  (red / white / blue / green), from the host reference. */
    private val paletteLinear: (Int) -> FloatArray = { index ->
        when (index) {
            0x101 -> floatArrayOf(1.0f, 0.0f, 0.0f)
            0x102 -> floatArrayOf(1.0f, 0.964686f, 1.0f)
            0x103 -> floatArrayOf(0.0f, 0.0f, 1.0f)
            0x104 -> floatArrayOf(0.0f, 0.964686f, 0.0f)
            else -> floatArrayOf(0.0f, 0.0f, 0.0f)
        }
    }

    private val tolerance = 2e-3f

    private fun packU16(oam: ByteArray, off: Int, v: Int) {
        oam[off] = (v and 0xFF).toByte()
        oam[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun packS16(oam: ByteArray, off: Int, v: Int) {
        packU16(oam, off, v and 0xFFFF)
    }

    /** Writes palette index [idx] at sprite-texel (tx,ty) of 4bpp
     *  tile [tile] (1D layout, OBJ tile base 0x10000) — the fixture
     *  builder's put_texel, verbatim. */
    private fun putTexel(vram: ByteArray, tile: Int, tx: Int, ty: Int, idx: Int) {
        val base = 0x10000 + tile * 32 + (ty % 8) * 4 + (tx % 8) / 2
        vram[base] = if (tx % 2 == 0) {
            ((vram[base].toInt() and 0xF0) or (idx and 0xF)).toByte()
        } else {
            ((vram[base].toInt() and 0x0F) or ((idx and 0xF) shl 4)).toByte()
        }
    }

    /** The fixture's OAM + VRAM, built in-test exactly as
     *  make_affine_fixture.py builds them: sprite 0 is 32x32,
     *  30 degrees, at (100,60), tiles 0-15 diagonal stripes. */
    private fun fixture(): Pair<ByteArray, ByteArray> {
        val oam = ByteArray(1024)
        packU16(oam, 0, 60 or (1 shl 8))
        packU16(oam, 2, 100 or (2 shl 14))
        packU16(oam, 4, 0)
        packS16(oam, 0x06, 222)
        packS16(oam, 0x0E, -128)
        packS16(oam, 0x16, 128)
        packS16(oam, 0x1E, 222)
        packU16(oam, 8, 100)
        packU16(oam, 10, 150 or (1 shl 14))
        packU16(oam, 12, 16 or (1 shl 10))
        for (i in 2 until 128) packU16(oam, i * 8, 160)
        val vram = ByteArray(98304)
        for (ty in 0 until 32) {
            for (tx in 0 until 32) {
                val tile = (ty / 8) * 4 + (tx / 8)
                val idx = if (tx == ty) 3 else if (((tx + ty) / 4) % 2 == 1) 1 else 2
                putTexel(vram, tile, tx, ty, idx)
            }
        }
        for (ty in 0 until 16) {
            for (tx in 0 until 16) {
                val tile = 16 + (ty / 8) * 2 + (tx / 8)
                val idx = if (tx == 0 || tx == 15 || ty == 0 || ty == 15) 2 else 4
                putTexel(vram, tile, tx, ty, idx)
            }
        }
        return Pair(oam, vram)
    }

    private fun assertSample(
        sample: OamSpriteSample,
        r: Float,
        g: Float,
        b: Float,
    ) {
        assertTrue("expected an evaluated pixel", sample.evaluated)
        assertEquals(r, sample.r, tolerance)
        assertEquals(g, sample.g, tolerance)
        assertEquals(b, sample.b, tolerance)
    }

    @Test
    fun `fixture sprite — 2x samples match the host reference`() {
        val (oam, vram) = fixture()
        val decoded = decodeOam(oam)
        val sprite = decoded.sprites[0]
        val matrix = decoded.matrices[0]
        // (ox, oy, r, g, b) from oam-eval-reference.py.
        val expected = arrayOf(
            floatArrayOf(220f, 128f, 1.0f, 0.793313f, 0.822353f),
            floatArrayOf(232f, 128f, 1.0f, 0.743942f, 0.771175f),
            floatArrayOf(244f, 128f, 1.0f, 0.641293f, 0.664768f),
            floatArrayOf(208f, 136f, 1.0f, 0.134191f, 0.139103f),
            floatArrayOf(220f, 136f, 1.0f, 0.079462f, 0.082371f),
            floatArrayOf(232f, 136f, 1.0f, 0.024733f, 0.025639f),
            floatArrayOf(244f, 136f, 1.0f, 0.0f, 0.0f),
            floatArrayOf(208f, 144f, 0.905643f, 0.0f, 0.094357f),
            floatArrayOf(232f, 152f, 0.370842f, 0.0f, 0.629158f),
            floatArrayOf(244f, 152f, 1.0f, 0.671667f, 0.696255f),
            floatArrayOf(208f, 160f, 1.0f, 0.964686f, 1.0f),
            floatArrayOf(232f, 160f, 1.0f, 0.964686f, 1.0f),
            floatArrayOf(256f, 160f, 0.725468f, 0.699849f, 1.0f),
            floatArrayOf(244f, 168f, 1.0f, 0.900710f, 0.933681f),
            floatArrayOf(220f, 176f, 1.0f, 0.266170f, 0.275913f),
            floatArrayOf(232f, 120f, 1.0f, 0.964686f, 1.0f),
            floatArrayOf(232f, 183f, 1.0f, 0.0f, 0.0f),
        )
        for (e in expected) {
            val sample = evaluateAffineSpritePixel(
                sprite, matrix, vram, true, paletteLinear,
                e[0].toInt(), e[1].toInt(),
            )
            assertSample(sample, e[2], e[3], e[4])
        }
        // Outside the sprite: the shader passes the ScaleFX pixel
        // through (evaluated=false) — no black hole.
        for ((ox, oy) in arrayOf(
            Pair(208, 128), Pair(256, 128), Pair(256, 176),
            Pair(200, 120), Pair(263, 183), Pair(190, 150), Pair(270, 150),
        )) {
            val sample = evaluateAffineSpritePixel(
                sprite, matrix, vram, true, paletteLinear, ox, oy,
            )
            assertFalse("ox=$ox oy=$oy must pass through", sample.evaluated)
        }
    }

    @Test
    fun `identity matrix — bilinear mix by hand`() {
        // 8x8 sprite at (0,0), identity matrix: u = xs + 4, v = ys + 4.
        val vram = ByteArray(98304)
        // Tile 0: (4,4) red, (5,4) white, (4,5) blue, (5,5) green.
        putTexel(vram, 0, 4, 4, 1)
        putTexel(vram, 0, 5, 4, 2)
        putTexel(vram, 0, 4, 5, 3)
        putTexel(vram, 0, 5, 5, 4)
        val sprite = OamSprite(
            index = 0, y = 0, rotScale = true, doubleSize = false,
            mode = 0, mosaic = false, color256 = false, shape = 0,
            x = 0, matIndex = 0, hFlip = false, vFlip = false,
            size = 0, tile = 0, priority = 0, palette = 0,
        )
        val matrix = OamMatrix(256, 0, 0, 256)
        // ox=oy=10 -> xs=ys=4.75 -> u=v=4.75, fu=fv=0.75 (the
        // centre offsets cancel for a non-doubled sprite):
        // weights 0.0625 / 0.1875 / 0.1875 / 0.5625 over
        // red / white / blue / green.
        val sample = evaluateAffineSpritePixel(
            sprite, matrix, vram, true, paletteLinear, 10, 10,
        )
        assertSample(sample, 0.25f, 0.723515f, 0.375f)
    }

    @Test
    fun `transparent taps contribute nothing — weight renormalised, not black`() {
        // Same identity sprite, but (5,4) and (4,5) are transparent:
        // the two opaque taps carry the full weight. A black-blend
        // mutant would return (0.625, 0.542636, 0.5625) here.
        val vram = ByteArray(98304)
        putTexel(vram, 0, 4, 4, 1)
        putTexel(vram, 0, 5, 5, 2)
        val sprite = OamSprite(
            index = 0, y = 0, rotScale = true, doubleSize = false,
            mode = 0, mosaic = false, color256 = false, shape = 0,
            x = 0, matIndex = 0, hFlip = false, vFlip = false,
            size = 0, tile = 0, priority = 0, palette = 0,
        )
        val matrix = OamMatrix(256, 0, 0, 256)
        val sample = evaluateAffineSpritePixel(
            sprite, matrix, vram, true, paletteLinear, 10, 10,
        )
        // 0.1 * red + 0.9 * white.
        assertSample(sample, 1.0f, 0.868217f, 0.9f)
    }

    @Test
    fun `non-affine, mosaic, disabled and objwin sprites are never evaluated`() {
        val (oam, vram) = fixture()
        val decoded = decodeOam(oam)
        val matrix = decoded.matrices[0]
        // The fixture's normal sprite 1.
        val normal = decoded.sprites[1]
        val n = evaluateAffineSpritePixel(
            normal, matrix, vram, true, paletteLinear, 300, 200,
        )
        assertFalse(n.evaluated)
        // Mosaic affine.
        val mosaic = decoded.sprites[0].copy(mosaic = true)
        assertFalse(
            evaluateAffineSpritePixel(
                mosaic, matrix, vram, true, paletteLinear, 232, 152,
            ).evaluated,
        )
        // Disabled (bit 9, rot/scale off).
        val disabled = decoded.sprites[0].copy(rotScale = false, doubleSize = true)
        assertFalse(
            evaluateAffineSpritePixel(
                disabled, matrix, vram, true, paletteLinear, 232, 152,
            ).evaluated,
        )
        // OBJ-window affine.
        val objwin = decoded.sprites[0].copy(mode = 2)
        assertFalse(
            evaluateAffineSpritePixel(
                objwin, matrix, vram, true, paletteLinear, 232, 152,
            ).evaluated,
        )
    }

    @Test
    fun `tile fetch — the proof's fetch_texel, 1D and 2D`() {
        val (_, vram) = fixture()
        val sprite = decodeOam(fixture().first).sprites[0]
        val params1d = oamFetchParams(sprite, true)
        assertEquals(0, params1d.charBase)
        assertEquals(0x7FFE, params1d.maskLo)
        assertEquals(0, params1d.maskHi)
        assertEquals(16, params1d.stride)
        // The diagonal stripe: (0,0) blue, (1,0) white, (4,0) red.
        assertEquals(3, spriteTexelIndex(vram, 0, 0, params1d, false))
        assertEquals(2, spriteTexelIndex(vram, 1, 0, params1d, false))
        assertEquals(1, spriteTexelIndex(vram, 4, 0, params1d, false))
        assertEquals(3, spriteTexelIndex(vram, 7, 7, params1d, false))
        // 2D mapping: stride 0x80, maskLo 0x3FE.
        val params2d = oamFetchParams(sprite, false)
        assertEquals(0x80, params2d.stride)
        assertEquals(0x3FE, params2d.maskLo)
        // 256-colour, 2D, tile 32: charBase 0x400, maskHi 0x400.
        val wide = sprite.copy(color256 = true, tile = 32)
        val paramsWide = oamFetchParams(wide, false)
        assertEquals(0x400, paramsWide.charBase)
        assertEquals(0x400, paramsWide.maskHi)
        // Palette index: 16-colour uses the sprite's palette,
        // 256-colour ignores it.
        assertEquals(0x100 + 3, spritePaletteIndex(sprite, 3))
        assertEquals(0x100 + 5, spritePaletteIndex(wide, 5))
    }
}
