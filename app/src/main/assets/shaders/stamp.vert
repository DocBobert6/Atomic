#version 300 es
precision highp float;
precision highp int;

// Atomic — tile-dedup stamp vertex shader (Phase 2.2).
//
// One quad per screen cell (16x16 in the 2x target). Two UV sets:
//   TexCoord: the atlas slot rect, vertically flipped relative to
//     the standard quad convention. The fill renders into the atlas
//     FBO (which flips once, like every FBO pass), so the slot's
//     memory row 0 holds the cell's BOTTOM logical row; the stamp
//     must sample it flipped so the target ends up holding exactly
//     what the full-screen MMPX pass would have written (one flip).
//     The vertex buffer carries the flipped UVs precomputed.
//   TexCoord2: the 1x layer texture, in the standard convention
//     (clip-top samples v=0, the top of the layer). The fragment
//     shader samples it NEAREST for the flag byte; the UVs are the
//     MMPX pass's own vTexCoord at the cell's edges, so each output
//     pixel reads its centre texel's flag — the 2x2 replication the
//     MMPX pass performs with flagA.
// Attribute names follow the renderer's convention (VertexCoord /
// TexCoord); TexCoord2 is bound by the stamp draw alongside them.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec4 VertexCoord;
in vec2 TexCoord;
in vec2 TexCoord2;

out vec2 vAtlasCoord;
out vec2 vLayerCoord;

void main() {
    gl_Position = VertexCoord;
    vAtlasCoord = TexCoord;
    vLayerCoord = TexCoord2;
}
