package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — linear-light helper tests (Phase 2.4, pure Kotlin).
//
// The sRGB EOTF pair against independently computed reference values
// (Python, same formulas — see verify-alpha14/palette_proof.py),
// the 8-bit round-trip bound, monotonicity, and the composite's
// linear mix/fade spot values. The GLSL in layer-upscale-2x.frag
// and composite.frag mirrors LinearLight.kt; the host proof is the
// authority for the blend-delta numbers.
// SPDX-License-Identifier: GPL-3.0-or-later

class LinearLightTest {

    private val eps = 1e-9

    // ---- EOTF reference values (independent computation) ----

    @Test
    fun decodeEndpoints() {
        assertEquals(0.0, LinearLight.srgbDecode(0.0), eps)
        assertEquals(1.0, LinearLight.srgbDecode(1.0), eps)
        assertEquals(0.0, LinearLight.srgbEncode(0.0), eps)
        assertEquals(1.0, LinearLight.srgbEncode(1.0), eps)
    }

    @Test
    fun decodeMidGrey() {
        // decode(0.5) = ((0.5+0.055)/1.055)^2.4 = 0.214041140482.
        assertEquals(0.214041140482, LinearLight.srgbDecode(0.5), 1e-9)
    }

    @Test
    fun encodeMidLinear() {
        // encode(0.5) = 1.055*0.5^(1/2.4)-0.055 = 0.735356983052.
        // (The 50/50 black/white linear blend lands at 0.735, not
        // 0.5 — the whole point of blending in linear light.)
        assertEquals(0.735356983052, LinearLight.srgbEncode(0.5), 1e-9)
    }

    @Test
    fun toeContinuity() {
        // The two branches meet at the toes: decode(0.04045) is the
        // linear toe value 0.0031308, and encode of it is 0.04045.
        assertEquals(0.003130804954, LinearLight.srgbDecode(0.04045), 1e-9)
        assertEquals(0.04045, LinearLight.srgbEncode(0.0031308), 1e-6)
        // Just below the decode toe the linear branch applies:
        // decode(0.04) = 0.04/12.92.
        assertEquals(0.04 / 12.92, LinearLight.srgbDecode(0.04), eps)
    }

    @Test
    fun decodeOneEighth() {
        assertEquals(0.215860500114, LinearLight.srgbDecode(128.0 / 255.0), 1e-9)
    }

    // ---- Round-trip + monotonicity ----

    @Test
    fun roundTripAll256Levels() {
        // encode(decode(v)) == v within 0.5 LSB at 8-bit, every level.
        // (The host proof measured max error 0.0000 LSB in float64;
        // the bound here is the display quantum, not the float error.)
        for (v in 0..255) {
            val c = v / 255.0
            val rt = LinearLight.srgbEncode(LinearLight.srgbDecode(c)) * 255.0
            assertTrue("level $v round-trips to $rt", kotlin.math.abs(rt - v) < 0.5)
        }
    }

    @Test
    fun roundTripRgb565Levels() {
        // Every RGB565 level (32 R, 64 G, 32 B), through the bridge's
        // 8-bit expansion and back, within 0.5 LSB.
        for (r5 in 0..31) {
            val v = ((r5 shl 3) or (r5 shr 2)) / 255.0
            val rt = LinearLight.srgbEncode(LinearLight.srgbDecode(v)) * 255.0
            assertTrue("r5=$r5", kotlin.math.abs(rt - v * 255.0) < 0.5)
        }
        for (g6 in 0..63) {
            val v = ((g6 shl 2) or (g6 shr 4)) / 255.0
            val rt = LinearLight.srgbEncode(LinearLight.srgbDecode(v)) * 255.0
            assertTrue("g6=$g6", kotlin.math.abs(rt - v * 255.0) < 0.5)
        }
        for (b5 in 0..31) {
            val v = ((b5 shl 3) or (b5 shr 2)) / 255.0
            val rt = LinearLight.srgbEncode(LinearLight.srgbDecode(v)) * 255.0
            assertTrue("b5=$b5", kotlin.math.abs(rt - v * 255.0) < 0.5)
        }
    }

    @Test
    fun monotonic() {
        var prev = LinearLight.srgbDecode(0.0)
        for (v in 1..255) {
            val cur = LinearLight.srgbDecode(v / 255.0)
            assertTrue("decode monotonic at $v", cur > prev)
            prev = cur
        }
        var prevE = LinearLight.srgbEncode(0.0)
        for (v in 1..255) {
            val cur = LinearLight.srgbEncode(v / 255.0)
            assertTrue("encode monotonic at $v", cur > prevE)
            prevE = cur
        }
    }

    // ---- Composite mix / fade spot values ----

    @Test
    fun linearMixBlackWhite() {
        // EVA=12, EVB=4 (the raster dump's pair): linear mix of
        // black and white = encode(4/16) = 0.537098730483.
        // (The gamma-space integer mix5 lands at 0.25 — the delta
        // between the two is the measured blend change.)
        assertEquals(0.537098730483, LinearLight.linearMix(12, 0.0, 4, 1.0), 1e-9)
        // Equal weights: the 50/50 black/white blend is 0.7354.
        assertEquals(0.735356983052, LinearLight.linearMix(8, 0.0, 8, 1.0), 1e-9)
    }

    @Test
    fun linearMixMidTones() {
        // 50/50 of 0.25 and 0.75 in linear light.
        assertEquals(0.571873514072, LinearLight.linearMix(8, 0.25, 8, 0.75), 1e-9)
    }

    @Test
    fun linearFadeBrighten() {
        // Brighten black by 6/16 in linear light: encode(6/16).
        assertEquals(0.646076625909, LinearLight.linearFade(0.0, CompositeRules.BLEND_BRIGHTEN, 6), 1e-9)
        // Brighten mid-grey by 6/16.
        assertEquals(0.741107620434, LinearLight.linearFade(0.5, CompositeRules.BLEND_BRIGHTEN, 6), 1e-9)
    }

    @Test
    fun linearFadeDarken() {
        // Darken white by 6/16 in linear light.
        assertEquals(0.812366145162, LinearLight.linearFade(1.0, CompositeRules.BLEND_DARKEN, 6), 1e-9)
        // Darken mid-grey by 6/16.
        assertEquals(0.401292142716, LinearLight.linearFade(0.5, CompositeRules.BLEND_DARKEN, 6), 1e-9)
    }

    @Test
    fun linearFadeNoEffectUnchanged() {
        assertEquals(0.5, LinearLight.linearFade(0.5, CompositeRules.BLEND_NONE, 6), eps)
        assertEquals(0.5, LinearLight.linearFade(0.5, CompositeRules.BLEND_ALPHA, 6), eps)
        assertEquals(0.5, LinearLight.linearFade(0.5, CompositeRules.BLEND_BRIGHTEN, 0), eps)
        assertEquals(0.5, LinearLight.linearFade(0.5, CompositeRules.BLEND_DARKEN, 0), eps)
    }
}
