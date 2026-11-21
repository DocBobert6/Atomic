package app.atomic

import kotlin.math.pow

// Atomic — linear-light colour helpers (Phase 2.4, pure Kotlin).
//
// The sRGB EOTF pair the layer-path shaders use, in Double. The GLSL
// in layer-upscale-2x.frag (srgbDecode) and composite.frag
// (srgbDecode / srgbEncode) mirrors these formulas exactly; the host
// proof (verify-alpha14/palette_proof.py) is the authority for the
// numbers — it grid-searched the theoretical maximum blend delta
// (73.21 LSB) and measured the shipped delta against it. From
// alpha.62 the composite's fadeF mirrors hardwareFade (fade the
// encoded value, then decode); linearFade is the retired
// pre-alpha.62 reading, kept so IntegerFadeTest can pin how far it
// sat from the hardware fade.
//
// Why sRGB and not the CC LUT's gamma 2.2: the display pipeline
// presents the game target as sRGB (Android SurfaceFlinger, sRGB
// framebuffer), so the sRGB EOTF is the correct decode for what the
// eye sees. The CC LUT targets gamma 2.2; the host proof's E4
// measured the difference between the two decodes at most 2.17 LSB
// over the 256 levels — flagged as a judgement call for Robert's
// end-of-build A/B, not a blocker.
//
// Precision note: the GLSL runs these in highp float (pow), this
// file in Double (Math.pow). The two agree to float precision
// (~1e-7 relative, < 0.001 LSB at 8-bit) — the tests below assert
// the formulas against independently computed reference values, not
// against the shader, and the round-trip bound is 0.5 LSB at 8-bit.
// SPDX-License-Identifier: GPL-3.0-or-later

object LinearLight {
    /**
     * sRGB decode (EOTF): an sRGB-encoded value in [0,1] to linear
     * light. Exact piecewise form: c/12.92 below the 0.04045 toe,
     * ((c+0.055)/1.055)^2.4 above it.
     */
    fun srgbDecode(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    /**
     * sRGB encode (inverse EOTF): a linear-light value in [0,1] to
     * sRGB. Exact piecewise form: 12.92*c below the 0.0031308 toe,
     * 1.055*c^(1/2.4)-0.055 above it.
     */
    fun srgbEncode(c: Double): Double =
        if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055

    /**
     * Linear-light blend of two sRGB-encoded colours, as the
     * composite does it: decode both, mix with weights [wa]/16 and
     * [wb]/16 (the BLDCNT EVA/EVB weights), encode the result.
     * Returns the sRGB-encoded blend in [0,1].
     */
    fun linearMix(wa: Int, a: Double, wb: Int, b: Double): Double =
        srgbEncode((srgbDecode(a) * wa + srgbDecode(b) * wb) / 16.0)

    /**
     * Linear-light fade of one sRGB-encoded colour toward white
     * (brighten) or black (darken) by [y]/16, as the composite's
     * BLDY fade did it before alpha.62 — decode, fade in linear
     * light, encode back. Retired reading: the hardware fades the
     * encoded value, so this sat up to 83 LSB from the integer fade
     * on the full RGB565 grid (see IntegerFadeTest). Kept so the
     * test can pin the old divergence; the shader no longer uses
     * it. [effect] is CompositeRules.BLEND_BRIGHTEN or BLEND_DARKEN;
     * anything else returns [c] unchanged.
     */
    fun linearFade(c: Double, effect: Int, y: Int): Double {
        val lin = srgbDecode(c)
        val out = when (effect) {
            CompositeRules.BLEND_BRIGHTEN -> lin + (1.0 - lin) * (y / 16.0)
            CompositeRules.BLEND_DARKEN -> lin * (1.0 - y / 16.0)
            else -> return c
        }
        return srgbEncode(out)
    }

    /**
     * Hardware fade of one sRGB-encoded colour toward white
     * (brighten) or black (darken) by [y]/16, as mGBA's integer
     * _brighten/_darken do it on the RGB565 value: the fade is
     * applied to the encoded value, and the result is decoded to
     * linear only afterwards. This is what the composite shader's
     * fadeF does from alpha.62 (srgbEncode, fade, srgbDecode).
     * [effect] is CompositeRules.BLEND_BRIGHTEN or BLEND_DARKEN;
     * anything else returns [c] unchanged.
     */
    fun hardwareFade(c: Double, effect: Int, y: Int): Double = when (effect) {
        CompositeRules.BLEND_BRIGHTEN -> c + (1.0 - c) * (y / 16.0)
        CompositeRules.BLEND_DARKEN -> c * (1.0 - y / 16.0)
        else -> c
    }
}
