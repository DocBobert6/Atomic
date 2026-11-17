#version 300 es
precision highp float;
precision highp int;

// Atomic — MMPX-style 2x upscaler (Atomic's own code).
//
// After McGuire & Gagiu, "MMPX: A New Pixel Art Magnification Filter"
// (JCGT 2021): a 2x magnification that predicts what the artist would
// have drawn at 2x, preserving the palette exactly — output colours
// come only from the source — and preserving sharp corners and
// single-pixel features. Written from the paper's published rule
// description; not a port of any MMPX implementation.
//
// Rules, evaluated per source pixel E with 3x3 neighbours
//     g h i
//     l E m
//     p q r
// and a 5x5 outer ring (b above h, f left of g, and so on) for the
// slope-continuation cases:
//   * Base EPX/Scale2x corner rules: a corner sub-pixel takes the
//     neighbour colour when the two neighbours forming that corner
//     agree with each other and disagree with the other two
//     neighbours touching the corner. (E.g. top-left takes l when
//     l == h, l != q, h != m.)
//   * Slope-continuation rules (the MMPX idea, Atomic's own form):
//     a corner also takes a neighbour colour when the colour runs
//     two steps in the same direction — the diagonal colour continues
//     through the outer ring (e.g. top-left takes l when l == g and
//     f == l, even if h differs) — which is how 2:1 slopes get drawn
//     instead of stepping. All three agreeing pixels are required,
//     so an isolated match cannot fire.
//   * Otherwise the sub-pixel stays E. No new colours are ever
//     invented, so 1px text, eyes and highlights survive, and dither
//     is preserved as-is (de-dithering is the previous pass's job).
//
// Output is 2x (480x320 from a GBA frame); the JINC2 pass takes it
// from there to the display size. One pass, NEAREST sampling.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uTexture;
uniform vec2 uTexel; // 1 / source size

out vec4 FragColor;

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
            // Top-left: corner of l and h, or l running down-left.
            if ((l == h && l != q && h != m) || (l == g && f == l && l != m && l != q)) col = l;
            else if (h == g && b == h && h != l && h != q) col = h;
        } else {
            // Top-right: corner of h and m, or m running up-right.
            if ((h == m && h != l && m != q) || (m == i && j == m && m != l && m != q)) col = m;
            else if (h == i && d == h && h != m && h != q) col = h;
        }
    } else {
        if (fp.x == 0.0) {
            // Bottom-left: corner of l and q, or l running down-left.
            if ((l == q && l != h && q != m) || (l == p && o == l && l != h && l != m)) col = l;
            else if (q == p && u == q && q != l && q != m) col = q;
        } else {
            // Bottom-right: corner of q and m, or m running down-right.
            if ((q == m && q != l && m != h) || (m == r && s == m && m != l && m != h)) col = m;
            else if (q == r && w == q && q != m && q != l) col = q;
        }
    }
    FragColor = vec4(col, 1.0);
}
