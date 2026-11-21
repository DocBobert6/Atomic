package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.abs

// Atomic — integer-fade fidelity (alpha.62, pure Kotlin).
//
// The composite shader used to fade in linear light; the hardware
// (mGBA's integer _brighten/_darken) fades the sRGB/RGB565 value.
// This suite pins the fix three ways: the new float fade
// (LinearLight.hardwareFade) lands within the integer fade's
// quantisation step over the full RGB565 grid; the old linear fade
// demonstrably does NOT — mid colours and dark saturated blues
// diverge by tens of LSB; and the shipped composite.frag carries
// the encode-fade-decode shape in fadeF.
//
// Numbers measured with the faithful replica
// (verify-alpha62/fade-numbers.py, full 65536-colour grid x
// y in {1,2,4,6,8,12,15,16} x brighten/darken): the new sRGB fade
// sits at most 13 LSB from the integer fade — the integer path's
// 5-bit-green quantisation step (green is masked 0x7C0, so its
// LSB is dropped); the old linear fade sits at most 83 LSB away
// (host proof E3b measured mean 23.53, max 77 over its 540-sample
// subset). The test bounds below carry margin under those
// measurements, not under the brief's narrower figures.
// SPDX-License-Identifier: GPL-3.0-or-later

class IntegerFadeTest {

    /** The bridge's RGB565 expansion (r5<<3|r5>>2, g6<<2|g6>>4,
     *  b5<<3|b5>>2), as normalised doubles — mirrors rgb565ToFloat
     *  in composite.frag and the bridge. */
    private fun expand565(c: Int): DoubleArray {
        val r5 = (c shr 11) and 31
        val g6 = (c shr 5) and 63
        val b5 = c and 31
        return doubleArrayOf(
            ((r5 shl 3) or (r5 shr 2)) / 255.0,
            ((g6 shl 2) or (g6 shr 4)) / 255.0,
            ((b5 shl 3) or (b5 shr 2)) / 255.0,
        )
    }

    /** Quantise normalised sRGB channels back to RGB565, rounding
     *  to nearest — mirrors rgb565Of in composite.frag. */
    private fun quant565(rgb: DoubleArray): Int {
        val r5 = (rgb[0].coerceIn(0.0, 1.0) * 31.0 + 0.5).toInt().coerceIn(0, 31)
        val g6 = (rgb[1].coerceIn(0.0, 1.0) * 63.0 + 0.5).toInt().coerceIn(0, 63)
        val b5 = (rgb[2].coerceIn(0.0, 1.0) * 31.0 + 0.5).toInt().coerceIn(0, 31)
        return (r5 shl 11) or (g6 shl 5) or b5
    }

    /** Max per-channel |diff| in 8-bit LSB between two RGB565
     *  colours, after the bridge expansion. */
    private fun distLsb(a: Int, b: Int): Double {
        val ea = expand565(a)
        val eb = expand565(b)
        return (0..2).maxOf { abs(ea[it] - eb[it]) * 255.0 }
    }

    /** Fade RGB565 [c] with the float reading: [hardware] selects
     *  the new sRGB-space fade, else the old linear-light fade.
     *  Both readings take the encoded value and quantise back to
     *  RGB565, as the shader's rgb565Of does for the row word. */
    private fun fadeFloat(c: Int, effect: Int, y: Int, hardware: Boolean): Int {
        val e = expand565(c)
        val out = DoubleArray(3) { i ->
            if (hardware) LinearLight.hardwareFade(e[i], effect, y)
            else LinearLight.linearFade(e[i], effect, y)
        }
        return quant565(out)
    }

    @Test
    fun hardwareFadeMatchesIntegerFade() {
        // Full RGB565 grid, both effects, every non-zero EVY the
        // proof sampled plus the endpoints. Measured max 13 LSB
        // (the integer path's 5-bit-green step); the bound carries
        // 3 LSB of margin. If this fails, the new fade is not the
        // hardware fade.
        var worst = 0.0
        var worstCase = ""
        for (c in 0..0xFFFF) {
            for (y in intArrayOf(1, 2, 4, 6, 8, 12, 15, 16)) {
                for (effect in intArrayOf(
                    CompositeRules.BLEND_BRIGHTEN,
                    CompositeRules.BLEND_DARKEN,
                )) {
                    val ref = CompositeRules.fade(c, effect, y)
                    val got = fadeFloat(c, effect, y, hardware = true)
                    val d = distLsb(ref, got)
                    if (d > worst) {
                        worst = d
                        worstCase = "c=0x%04X effect=%d y=%d".format(c, effect, y)
                    }
                }
            }
        }
        assertTrue("worst $worst LSB at $worstCase, bound 16", worst <= 16.0)
    }

    @Test
    fun linearFadeDivergesFromHardware() {
        // The old reading, pinned: it is NOT within the hardware
        // reading, so the pre-alpha.62 shader was wrong on fades.
        // Measured (replica): mid grey darken y=6 is 25 LSB off,
        // y=8 is 33 off; pure-blue brighten y=6 is 77 off, y=8 is
        // 66 off. The bounds sit below the measurements.
        val midGrey = (16 shl 11) or (32 shl 5) or 16
        val pureBlue = 0x001F
        val midDark6 = distLsb(
            CompositeRules.fade(midGrey, CompositeRules.BLEND_DARKEN, 6),
            fadeFloat(midGrey, CompositeRules.BLEND_DARKEN, 6, hardware = false),
        )
        assertTrue("mid grey darken y=6 diverges $midDark6 LSB", midDark6 >= 20.0)
        val midDark8 = distLsb(
            CompositeRules.fade(midGrey, CompositeRules.BLEND_DARKEN, 8),
            fadeFloat(midGrey, CompositeRules.BLEND_DARKEN, 8, hardware = false),
        )
        assertTrue("mid grey darken y=8 diverges $midDark8 LSB", midDark8 >= 25.0)
        val blueBright6 = distLsb(
            CompositeRules.fade(pureBlue, CompositeRules.BLEND_BRIGHTEN, 6),
            fadeFloat(pureBlue, CompositeRules.BLEND_BRIGHTEN, 6, hardware = false),
        )
        assertTrue("pure blue brighten y=6 diverges $blueBright6 LSB", blueBright6 >= 60.0)
        val blueBright8 = distLsb(
            CompositeRules.fade(pureBlue, CompositeRules.BLEND_BRIGHTEN, 8),
            fadeFloat(pureBlue, CompositeRules.BLEND_BRIGHTEN, 8, hardware = false),
        )
        assertTrue("pure blue brighten y=8 diverges $blueBright8 LSB", blueBright8 >= 50.0)
        // And the new reading is close on exactly those cases.
        assertTrue(
            "mid grey darken y=6, new fade",
            distLsb(
                CompositeRules.fade(midGrey, CompositeRules.BLEND_DARKEN, 6),
                fadeFloat(midGrey, CompositeRules.BLEND_DARKEN, 6, hardware = true),
            ) <= 16.0,
        )
        assertTrue(
            "pure blue brighten y=6, new fade",
            distLsb(
                CompositeRules.fade(pureBlue, CompositeRules.BLEND_BRIGHTEN, 6),
                fadeFloat(pureBlue, CompositeRules.BLEND_BRIGHTEN, 6, hardware = true),
            ) <= 16.0,
        )
    }

    @Test
    fun hardwareFadeEndpoints() {
        assertEquals(0.5, LinearLight.hardwareFade(0.0, CompositeRules.BLEND_BRIGHTEN, 8), 1e-12)
        assertEquals(0.5, LinearLight.hardwareFade(1.0, CompositeRules.BLEND_DARKEN, 8), 1e-12)
        assertEquals(1.0, LinearLight.hardwareFade(1.0, CompositeRules.BLEND_BRIGHTEN, 16), 1e-12)
        assertEquals(0.0, LinearLight.hardwareFade(0.0, CompositeRules.BLEND_DARKEN, 16), 1e-12)
        assertEquals(0.5, LinearLight.hardwareFade(0.5, CompositeRules.BLEND_BRIGHTEN, 0), 1e-12)
        assertEquals(0.5, LinearLight.hardwareFade(0.5, CompositeRules.BLEND_DARKEN, 0), 1e-12)
        assertEquals(0.5, LinearLight.hardwareFade(0.5, CompositeRules.BLEND_NONE, 6), 1e-12)
        assertEquals(0.5, LinearLight.hardwareFade(0.5, CompositeRules.BLEND_ALPHA, 6), 1e-12)
    }

    private fun shaderFile(name: String): File {
        val candidates = listOf(
            name,
            "src/main/assets/shaders/$name",
            "app/src/main/assets/shaders/$name",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("$name not found under any known path", false)
        error("unreachable")
    }

    @Test
    fun shaderFadesInSrgbSpace() {
        // The shipped composite.frag must fade the encoded value:
        // fadeF encodes, fades with the unchanged brightenF /
        // darkenF shape, and decodes back. The bare linear forms
        // must be gone — they are the pre-alpha.62 shader.
        val src = shaderFile("composite.frag").readText()
        assertTrue(
            "fadeF brightens the encoded value",
            "srgbDecode(brightenF(srgbEncode(c), y))" in src,
        )
        assertTrue(
            "fadeF darkens the encoded value",
            "srgbDecode(darkenF(srgbEncode(c), y))" in src,
        )
        assertFalse("no bare linear brighten", "return brightenF(c, y);" in src)
        assertFalse("no bare linear darken", "return darkenF(c, y);" in src)
    }
}
