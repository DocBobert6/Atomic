#version 300 es
precision highp float;
precision highp int;

// Atomic — per-layer 2x upscale (Phase 2.1).
//
// MMPX for the colour (the same rules as mmpx-2x.frag: output
// colours come only from the source, sharp corners and single-pixel
// features survive) and a nearest passthrough for the flag byte.
// The source texture is one captured layer: colour in RGB, the
// core's flag byte in A (normalised). The flags must NEVER be
// interpolated — they are per-pixel rule bits (covered, priority,
// target1/target2, semi-transparent, reblend) — so the alpha is
// taken from the centre texel only, while the colour follows the
// MMPX 2x2 sub-pixel rules.
//
// The source texture uses NEAREST filtering (the MMPX == comparisons
// need exact texel values). Output is 2x (480x320 from a GBA layer);
// the composite pass takes it from there to the display size.
//
// Phase 2.4: the 2x output is stored in LINEAR light. The MMPX
// comparisons above run on the encoded texel values (exact equality,
// never float-compared — decoding before comparing would break ==
// on float error); only the SELECTED colour is decoded, at output.
// The composite then resamples and blends in linear light and
// encodes back to sRGB, so the invented colours of the fractional
// resample are linear-light blends of exact palette colours. The
// atlas fill runs this same shader, so the atlas stores linear
// values too, and the stamp copies them 1:1 (stamp.frag does no
// colour math). The flag byte is untouched by all of this.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uTexture;
uniform vec2 uTexel; // 1 / source size

out vec4 FragColor;

/** sRGB decode (EOTF): encoded -> linear light. Exact piecewise
 *  form; mirrors LinearLight.kt. The display pipeline presents the
 *  game target as sRGB, so the sRGB EOTF is the decode for what the
 *  eye sees (the CC LUT targets gamma 2.2; the host proof's E4
 *  measured that difference at most 2.17 LSB). */
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

void main() {
    // Which of the four 2x2 sub-pixels this fragment is.
    vec2 fp = floor(2.0 * fract(vTexCoord / uTexel));

    vec3 g = texture(uTexture, vTexCoord + vec2(-uTexel.x, -uTexel.y)).rgb;
    vec3 h = texture(uTexture, vTexCoord + vec2(0.0, -uTexel.y)).rgb;
    vec3 i = texture(uTexture, vTexCoord + vec2( uTexel.x, -uTexel.y)).rgb;
    vec3 l = texture(uTexture, vTexCoord + vec2(-uTexel.x, 0.0)).rgb;
    vec3 e = texture(uTexture, vTexCoord).rgb;
    vec3 m = texture(uTexture, vTexCoord + vec2( uTexel.x, 0.0)).rgb;
    vec3 p = texture(uTexture, vTexCoord + vec2(-uTexel.x,  uTexel.y)).rgb;
    vec3 q = texture(uTexture, vTexCoord + vec2(0.0,  uTexel.y)).rgb;
    vec3 r = texture(uTexture, vTexCoord + vec2( uTexel.x,  uTexel.y)).rgb;
    // Outer ring, for the slope-continuation rules.
    vec3 b = texture(uTexture, vTexCoord + vec2(-uTexel.x, -2.0 * uTexel.y)).rgb;
    vec3 f = texture(uTexture, vTexCoord + vec2(-2.0 * uTexel.x, -uTexel.y)).rgb;
    vec3 d = texture(uTexture, vTexCoord + vec2( uTexel.x, -2.0 * uTexel.y)).rgb;
    vec3 j = texture(uTexture, vTexCoord + vec2( 2.0 * uTexel.x, -uTexel.y)).rgb;
    vec3 o = texture(uTexture, vTexCoord + vec2(-2.0 * uTexel.x,  uTexel.y)).rgb;
    vec3 u = texture(uTexture, vTexCoord + vec2(-uTexel.x,  2.0 * uTexel.y)).rgb;
    vec3 s = texture(uTexture, vTexCoord + vec2( 2.0 * uTexel.x,  uTexel.y)).rgb;
    vec3 w = texture(uTexture, vTexCoord + vec2( uTexel.x,  2.0 * uTexel.y)).rgb;

    vec3 col = e;
    if (fp.y == 0.0) {
        if (fp.x == 0.0) {
            if ((l == h && l != q && h != m) || (l == g && f == l && l != m && l != q)) col = l;
            else if (h == g && b == h && h != l && h != q) col = h;
        } else {
            if ((h == m && h != l && m != q) || (m == i && j == m && m != l && m != q)) col = m;
            else if (h == i && d == h && h != m && h != q) col = h;
        }
    } else {
        if (fp.x == 0.0) {
            if ((l == q && l != h && q != m) || (l == p && o == l && l != h && l != m)) col = l;
            else if (q == p && u == q && q != l && q != m) col = q;
        } else {
            if ((q == m && q != l && m != h) || (m == r && s == m && m != l && m != h)) col = m;
            else if (q == r && w == q && q != m && q != l) col = q;
        }
    }
    // Flags: the centre texel's alpha, unfiltered. Never the
    // interpolated alpha — a blended flag byte is meaningless.
    // Phase 2.4: the colour is decoded to linear light here; the
    // comparisons above stayed on the encoded texel values, so the
    // selected colour is still exactly a source palette colour.
    float flagA = texture(uTexture, vTexCoord).a;
    FragColor = vec4(srgbDecode(col), flagA);
}
