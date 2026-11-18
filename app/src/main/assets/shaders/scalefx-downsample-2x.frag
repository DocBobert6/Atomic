#version 300 es
precision highp float;
precision highp int;
// Atomic — ScaleFX 3x -> 2x downsample (alpha.23). The layer chain
// runs ScaleFX 3x verbatim and downsamples to 2x: the layer path
// needs 2x, and ScaleFX's tag packing is built around 3x3
// sub-pixels, so adapting the shader to 2x would mean rewriting
// the tag scheme. The downsample is one cheap pass and itself
// smooths.
//
// RGB: a manual bilinear (4 texelFetch + weights), NOT texture().
// The 3x intermediate is a pool target, and the pool is NEAREST
// by default — texture() on it would return nearest samples and
// the smoothing would silently vanish. The manual fetch is
// filter-independent and implements the GL bilinear formula
// exactly (the same formula the host proof used).
//
// Alpha: NEAREST at the block-centre 3x texel. Each 1x texel's
// 3x3 block carries that texel's flag byte on all 9 sub-pixels
// (see scalefx-layer-pass4.frag), so the block-centre texel's
// alpha IS the centre texel's flag — exactly the invariant the
// composite needs (all 4 sub-pixels of a 2x2 block carry the
// centre texel's flag).
//
// Flip: the renderer draws this pass with flipV=true (six FBO
// passes is even, so without the flip the 2x texture would be
// unflipped and break the per-texture once-flipped invariant).
// The shader is flip-agnostic: every coordinate is derived from
// vTexCoord, which the flipped quad already mirrors.
//
// Ranges: vTexCoord at an output texel centre is (x+0.5)/480,
// (y+0.5)/320, so the bilinear position is (1.5x+0.75, 1.5y+0.75)
// and the four fetched texels are always in [0,719]x[0,479] —
// the clamps are belt-and-braces, not load-bearing.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uTexture;
uniform vec2 TextureSize; // the 3x input size (720x480)

out vec4 FragColor;

void main() {
    // RGB: manual bilinear at the output texel centre, in 3x
    // texel coordinates (texel centres at integer + 0.5).
    vec2 pos = vTexCoord * TextureSize;
    vec2 p = pos - 0.5;
    vec2 i0 = floor(p);
    vec2 f = fract(p);
    ivec2 maxTex = ivec2(TextureSize) - 1;
    ivec2 t00 = clamp(ivec2(i0), ivec2(0), maxTex);
    ivec2 t10 = clamp(ivec2(i0 + vec2(1.0, 0.0)), ivec2(0), maxTex);
    ivec2 t01 = clamp(ivec2(i0 + vec2(0.0, 1.0)), ivec2(0), maxTex);
    ivec2 t11 = clamp(ivec2(i0 + vec2(1.0, 1.0)), ivec2(0), maxTex);
    vec3 c00 = texelFetch(uTexture, t00, 0).rgb;
    vec3 c10 = texelFetch(uTexture, t10, 0).rgb;
    vec3 c01 = texelFetch(uTexture, t01, 0).rgb;
    vec3 c11 = texelFetch(uTexture, t11, 0).rgb;
    vec3 col = mix(mix(c00, c10, f.x), mix(c01, c11, f.x), f.y);

    // Alpha: the flag of the 1x texel this output texel belongs
    // to, read at its block-centre 3x texel (3p+1, 3q+1).
    vec2 one = TextureSize / 3.0; // the 1x size (240x160)
    vec2 pq = floor(vTexCoord * one);
    ivec2 centre = ivec2(3.0 * pq + 1.0);
    float flag = texelFetch(uTexture, clamp(centre, ivec2(0), maxTex), 0).a;

    FragColor = vec4(col, flag);
}
