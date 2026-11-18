package app.atomic

// Atomic — scroll-phase de-shimmer (Phase 2.7, pure Kotlin).
//
// Reference implementation of the plan §3 phase formula and the §4
// eligibility gate, mirroring composite.frag exactly (same pattern as
// CompositeRules.kt vs composite.frag). The GLSL mirrors this file;
// the host proof (verify-alpha10/shimmer_proof.py) proves the formula
// and the signs below.
//
// Formula (plan §3). Let s = composite scale in 2x-texels -> output
// px (27/8 at 1080p, 27/4 at 4K). Per BG layer, per scanline, with
// h = bgHofs and v = bgVofs for that scanline:
//     phi(x)  = frac((-2*(x mod 8) + 0.5)*s - 0.5)
//     deltaOut(x) = (phi(0) - phi(x)) mod 1   // in [0,1) output px
//     deltaTex(x) = deltaOut(x) / s           // in 2x texels
// Anchored at h=0, so tile-aligned scroll (h ≡ 0 mod 4 @1080p,
// mod 2 @4K) has delta = 0 and is bit-identical to today; only
// off-phase scroll moves, by < 1 output px.
//
// Signs (host proof, verify-alpha10/shimmer_proof.py — the plan §3.1
// sign authority). The composite samples the layer texture in GL
// texture space, where v increases UPWARD on screen (drawComposite
// uses the unflipped quadBuffer, clip-top -> v=0; the layer textures
// are FBO outputs with v=0 = scanline 159; gY = 159 - floor(v*160)).
// In that space +h scroll moves content toward smaller u by 2h
// texels and +v scroll moves content toward larger v by 2v texels,
// so the two axes take OPPOSITE signs — the plan §3/§3.1 claim that
// "x and y take the same sign form" is wrong in vTexCoord space
// (it holds only in screen space, y down from the top). The proof
// is exact: at 1080p the winning signs collapse the
// translation-invariance error E to exactly 0.000000000, while the
// opposite signs leave E at/above the before value.
//     sample u at (u + SIGN_X * deltaTex(h) / 480)   // SIGN_X = -1
//     sample v at (v + SIGN_Y * deltaTex(v) / 320)   // SIGN_Y = +1
// (At 4K deltaOut is in {0, 0.5}, so +0.5 == -0.5 mod 1 and both
// signs phase-lock identically; 1080p is the sign authority and the
// shader uses one sign pair at all resolutions.)
//
// Eligibility (§4, per scanline): mode 0 -> BG0-3 snap, mode 1 ->
// BG0/BG1 only, modes 2-5 -> none; a layer whose mosaic-enable bit
// (metadata offset 136, Phase 2.6) is set does not snap — but a
// mosaic-free layer on the same scanline keeps snapping. OBJ is
// never snapped (no per-sprite scroll register exists); there is no
// OBJ entry here by design.
// SPDX-License-Identifier: GPL-3.0-or-later

object ScrollPhase {
    /** Composite scale in 2x-texels -> output px: 27/8 at 1080p. */
    const val SCALE_1080P = 27.0 / 8.0

    /** Composite scale in 2x-texels -> output px: 27/4 at 4K. */
    const val SCALE_4K = 27.0 / 4.0

    /**
     * Sign with which deltaTex enters the composite's u sample:
     * the colour is sampled at (u + SIGN_X * deltaTex / 480).
     * Host-proof winner at 1080p (unique; the opposite sign leaves
     * the shimmer in place).
     */
    const val SIGN_X = -1.0

    /**
     * Sign with which deltaTex enters the composite's v sample:
     * the colour is sampled at (v + SIGN_Y * deltaTex / 320).
     * Host-proof winner at 1080p (unique; the opposite sign leaves
     * the shimmer in place). Opposite to SIGN_X because v increases
     * upward on screen in texture space (see the file header).
     */
    const val SIGN_Y = 1.0

    /**
     * Phase offset for one scroll value (a bgHofs or bgVofs), in
     * output px. In [0,1); 0 when the scroll is tile-aligned
     * (scroll ≡ 0 mod 4 @1080p, mod 2 @4K). [scroll] is the 9-bit
     * HOFS/VOFS value (0..511); the formula is periodic mod 8, so
     * any integer gives the same result as its residue mod 8.
     */
    fun deltaOut(scroll: Int, scale: Double): Double {
        val phi = frac((-2.0 * (scroll % 8) + 0.5) * scale - 0.5)
        val phi0 = frac(0.5 * scale - 0.5)
        return frac(phi0 - phi)
    }

    /** [deltaOut] converted to 2x texels: deltaTex = deltaOut / s. */
    fun deltaTex(scroll: Int, scale: Double): Double =
        deltaOut(scroll, scale) / scale

    /**
     * (deltaXTex, deltaYTex) for one BG layer on one scanline, from
     * that scanline's bgHofs/bgVofs. The per-scanline inputs make
     * this raster-correct by construction: a mid-frame HOFS change
     * gets that scanline's own snap.
     */
    fun phaseOffset(h: Int, v: Int, scale: Double): Pair<Double, Double> =
        Pair(deltaTex(h, scale), deltaTex(v, scale))

    /**
     * Whether BG layer [layer] (0..3) is snapped on a scanline with
     * this DISPCNT mode and this per-BG mosaic-enable byte (the
     * u8 at metadata offset 136 for that scanline; bit i set means
     * BG layer i has mosaic on). The snap is per-layer now (Phase
     * 2.6): a mosaic'd layer stops snapping, a mosaic-free layer on
     * the same scanline keeps snapping. Mode matrix mirrors
     * DedupEligibility (§4): mode 0 -> BG0-3, mode 1 -> BG0/BG1
     * only, modes 2-5 -> none (affine/bitmap). The shader's gate
     * must agree with this function exactly (see composite.frag).
     */
    fun snapEligible(mode: Int, mosaicEnable: Int, layer: Int): Boolean {
        if ((mosaicEnable shr layer) and 1 != 0) return false
        return when (mode) {
            0 -> layer in 0..3
            1 -> layer in 0..1
            else -> false
        }
    }

    private fun frac(x: Double): Double = x - kotlin.math.floor(x)
}
