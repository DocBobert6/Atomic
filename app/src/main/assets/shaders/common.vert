#version 300 es
precision highp float;
precision highp int;

// Atomic — shared passthrough vertex shader for Atomic's own passes
// (dedither, mmpx-2x). The adapted libretro passes keep their own
// vertex shaders, which precompute neighbour offsets; Atomic's own
// passes compute offsets in the fragment shader from uTexel instead.
//
// Attribute names match the libretro convention (VertexCoord/TexCoord)
// so the renderer binds attributes exactly once per program.
//
// Quad vertices are in clip space; texcoords are flipped vertically
// relative to clip space because Android Bitmaps upload top-row-first
// (GLUtils.texImage2D): clip-space top (y=+1) samples v=0, the top
// row of the bitmap. The renderer supplies the matching texcoords.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec4 VertexCoord;
in vec2 TexCoord;

out vec2 vTexCoord;

void main() {
    gl_Position = VertexCoord;
    vTexCoord = TexCoord;
}
