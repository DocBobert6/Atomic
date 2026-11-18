#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;

// Atomic — exact dither inversion from VRAM (Phase 3, item 5.2).
//
// In palette/index space a checkerboard dither is provable from tile
// + palette, so it is replaced with the exact intended colour —
// deterministic, not guessed. This pass mirrors DitherInversion.kt
// (the host oracle in verify-alpha20/dither_proof.py `invert_layer`)
// exactly: per 2x2 even-parity block, invert iff ALL of:
//   1. checker: A==D and B==C and A!=B (exact texel equality);
//   2. same palette: pA==pB==pC==pD != 255 (sentinel = uncovered);
//   3. field: >=3 of the 8 neighbouring blocks are checkers of the
//      same pair {A,B} (either phase);
//   4. baseline density: among the 8 sample blocks at +-8 / +-32
//      blocks (+-16 / +-64 texels) in x and y, the voted A-fractions
//      take >=3 distinct values spanning >=0.5. A sample votes its
//      A-fraction (# texels == A / 4) iff all four texels are A or B;
//      else it abstains.
// Replacement: every texel of an inverted block becomes the
// linear-light average of A and B (the 2.4 rule: sRGB-decode both,
// average, sRGB-encode). The flag byte (alpha) is the centre texel's,
// untouched — the composite reads flags per texel, and inversion
// must never invent a flag.
//
// Sampling is all texelFetch (exact texels, no filtering — the
// == comparisons need exact values, the same rule MMPX relies on).
// Neighbour and sample blocks are edge-clamped (CLAMP_TO_EDGE
// semantics: a clamped neighbour is the centre block itself).
// Orientation: the pass draws the same unflipped quad as the layer
// chain, so gl_FragCoord counts from the FBO bottom, which is texel
// row 0 in the upload — block parity in gl_FragCoord space equals
// block parity in texel space (see the plan SS4). No flipV.
// SPDX-License-Identifier: GPL-3.0-or-later

uniform sampler2D uTexture;   // layer RGB + flag in A, NEAREST
uniform usampler2D uPalette;  // R8UI palette plane, NEAREST

out vec4 FragColor;

/** sRGB decode (EOTF): encoded -> linear light. Mirrors
 *  LinearLight.kt and layer-upscale-2x.frag exactly. */
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

/** sRGB encode (inverse EOTF): linear light -> encoded. */
vec3 srgbEncode(vec3 c) {
    return vec3(
        c.r <= 0.0031308 ? 12.92 * c.r : 1.055 * pow(c.r, 1.0 / 2.4) - 0.055,
        c.g <= 0.0031308 ? 12.92 * c.g : 1.055 * pow(c.g, 1.0 / 2.4) - 0.055,
        c.b <= 0.0031308 ? 12.92 * c.b : 1.055 * pow(c.b, 1.0 / 2.4) - 0.055);
}

vec3 tex(ivec2 p) {
    return texelFetch(uTexture, p, 0).rgb;
}

uint pal(ivec2 p) {
    return texelFetch(uPalette, p, 0).r;
}

bool isChecker(vec3 a, vec3 b, vec3 c, vec3 d) {
    return all(equal(a, d)) && all(equal(b, c)) && !all(equal(a, b));
}

bool samePair(vec3 na, vec3 nb, vec3 a, vec3 b) {
    return (all(equal(na, a)) && all(equal(nb, b))) ||
           (all(equal(na, b)) && all(equal(nb, a)));
}

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    // The fragment's own 2x2 block, top-left at even parity.
    ivec2 b = (xy / 2) * 2;
    vec3 a = tex(b);
    vec3 bb = tex(b + ivec2(1, 0));
    vec3 c = tex(b + ivec2(0, 1));
    vec3 d = tex(b + ivec2(1, 1));
    vec4 centre = texelFetch(uTexture, xy, 0);

    bool invert = false;
    if (isChecker(a, bb, c, d)) {
        uint pa = pal(b);
        uint pb = pal(b + ivec2(1, 0));
        uint pc = pal(b + ivec2(0, 1));
        uint pd = pal(b + ivec2(1, 1));
        if (pa == pb && pb == pc && pc == pd && pa != 255u) {
            // Field gate: >=3 of the 8 neighbours are checkers of
            // the same pair (either phase), edge-clamped.
            int field = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dy == 0 && dx == 0) continue;
                    ivec2 nb = clamp(b + ivec2(dx * 2, dy * 2),
                                     ivec2(0), ivec2(238, 158));
                    vec3 na = tex(nb);
                    vec3 nbb = tex(nb + ivec2(1, 0));
                    vec3 nc = tex(nb + ivec2(0, 1));
                    vec3 nd = tex(nb + ivec2(1, 1));
                    if (isChecker(na, nbb, nc, nd) && samePair(na, nbb, a, bb)) field++;
                }
            }
            if (field >= 3) {
                // Baseline-density gate: 8 sample blocks at +-8 /
                // +-32 blocks in x and y, edge-clamped. A sample
                // votes its A-fraction (0..4) iff all four texels
                // are A or B; else it abstains (-1).
                const ivec2 SAMPLES[8] = ivec2[8](
                    ivec2(-64, 0), ivec2(-16, 0), ivec2(16, 0), ivec2(64, 0),
                    ivec2(0, -64), ivec2(0, -16), ivec2(0, 16), ivec2(0, 64));
                int votes[8];
                for (int i = 0; i < 8; i++) {
                    ivec2 s = clamp(b + SAMPLES[i], ivec2(0), ivec2(238, 158));
                    vec3 t0 = tex(s);
                    vec3 t1 = tex(s + ivec2(1, 0));
                    vec3 t2 = tex(s + ivec2(0, 1));
                    vec3 t3 = tex(s + ivec2(1, 1));
                    bool allAB =
                        (all(equal(t0, a)) || all(equal(t0, bb))) &&
                        (all(equal(t1, a)) || all(equal(t1, bb))) &&
                        (all(equal(t2, a)) || all(equal(t2, bb))) &&
                        (all(equal(t3, a)) || all(equal(t3, bb)));
                    int frac = 0;
                    if (all(equal(t0, a))) frac++;
                    if (all(equal(t1, a))) frac++;
                    if (all(equal(t2, a))) frac++;
                    if (all(equal(t3, a))) frac++;
                    votes[i] = allAB ? frac : -1;
                }
                int distinct = 0;
                int lo = 9;
                int hi = -1;
                for (int k = 0; k <= 4; k++) {
                    bool present = false;
                    for (int i = 0; i < 8; i++) {
                        if (votes[i] == k) present = true;
                    }
                    if (present) {
                        distinct++;
                        lo = min(lo, k);
                        hi = max(hi, k);
                    }
                }
                invert = distinct >= 3 && (hi - lo) >= 2;
            }
        }
    }

    if (invert) {
        vec3 avg = srgbEncode((srgbDecode(a) + srgbDecode(bb)) * 0.5);
        FragColor = vec4(avg, centre.a);
    } else {
        FragColor = centre;
    }
}
