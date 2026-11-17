#version 300 es
precision highp float;
precision highp int;

// Atomic — tile-dedup stamp pass (Phase 2.2).
//
// Copies one 16x16 atlas slot into the layer's 2x target (480x320),
// one cell at a time (the vertex buffer holds one quad per cell).
// Two samplers, both NEAREST:
//   uAtlas: the shared 1024x1024 atlas — colour only. The stamp
//     copies it 1:1 (one atlas texel per output pixel); the atlas
//     slot holds the MMPX output the fill rendered, so the colour
//     is exactly what the full-screen MMPX pass would have written.
//   uLayer: the 1x layer texture (240x160) — flag byte only. The
//     alpha is taken from the centre texel's flag, exactly as
//     layer-upscale-2x.frag does with flagA. The atlas alpha is NOT
//     used: flags are position-dependent (the flag plane varies per
//     scanline — blend targets, priority, semi-transparency), and
//     two cells sharing one atlas slot can carry different flags.
//     The stamp overwrites alpha from the 1x flag plane, so the
//     composite reads bit-identical flags to the MMPX pass.
// Output RGBA = (atlas colour, 1x flag). The composite cannot tell
// whether a 2x target came from the MMPX pass or this stamp pass.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vAtlasCoord;
in vec2 vLayerCoord;

uniform sampler2D uAtlas;
uniform sampler2D uLayer;

out vec4 FragColor;

void main() {
    vec3 col = texture(uAtlas, vAtlasCoord).rgb;
    float flag = texture(uLayer, vLayerCoord).a;
    FragColor = vec4(col, flag);
}
