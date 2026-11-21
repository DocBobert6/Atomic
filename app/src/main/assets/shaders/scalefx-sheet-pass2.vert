#version 300 es
precision highp float;
precision highp int;
// Atomic sheet variant of ScaleFX pass 2 (alpha.59): the batched
// ScaleFX stamp renders all of a frame's fills on patch sheets
// (see fill-cap/ALPHA59-BRIEF.md §4.1). Identical to
// scalefx-pass2.vert EXCEPT the metric UVs come from a second
// attribute (TexCoord2, the p0-sheet rect) instead of the
// whole-texture mirror: the metric texture is a different sheet
// from the strength texture, so mirroring across the whole
// texture would land in the wrong grid block. The m-offsets
// are in p0-sheet texel units (PassPrev2TextureSize) with
// inverted y-signs (m1 uses +dy, m3 uses -dy) because the
// metric UVs are y-flipped relative to the strength UVs.
// Atomic adaptation: split from the combined RetroArch GLSL source into
// separate ES 3.00 vertex/fragment files; `#version 130` replaced with
// `#version 300 es`; RetroArch `#pragma parameter` lines removed (the
// in-code defaults are the shipped values). Shader bodies are otherwise
// unchanged from the MIT-licensed original (see licence header below).

/*
	ScaleFX - Pass 2
	by Sp00kyFox, 2017-03-01

Filter:	Nearest
Scale:	1x

ScaleFX is an edge interpolation algorithm specialized in pixel art. It was
originally intended as an improvement upon Scale3x but became a new filter in
its own right.
ScaleFX interpolates edges up to level 6 and makes smooth transitions between
different slopes. The filtered picture will only consist of colours present
in the original.

Pass 2 resolves ambiguous configurations of corner candidates at pixel junctions.



Copyright (c) 2016 Sp00kyFox - ScaleFX@web.de

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.

*/


#if __VERSION__ >= 130
#define COMPAT_VARYING out
#define COMPAT_ATTRIBUTE in
#define COMPAT_TEXTURE texture
#else
#define COMPAT_VARYING varying 
#define COMPAT_ATTRIBUTE attribute 
#define COMPAT_TEXTURE texture2D
#endif

#ifdef GL_ES
#define COMPAT_PRECISION mediump
#else
#define COMPAT_PRECISION
#endif

COMPAT_ATTRIBUTE vec4 VertexCoord;
COMPAT_ATTRIBUTE vec4 COLOR;
COMPAT_ATTRIBUTE vec4 TexCoord;
COMPAT_ATTRIBUTE vec4 TexCoord2;
COMPAT_VARYING vec4 COL0;
COMPAT_VARYING vec4 TEX0;

uniform mat4 MVPMatrix;
uniform COMPAT_PRECISION int FrameDirection;
uniform COMPAT_PRECISION int FrameCount;
uniform COMPAT_PRECISION vec2 OutputSize;
uniform COMPAT_PRECISION vec2 TextureSize;
uniform COMPAT_PRECISION vec2 InputSize;
uniform COMPAT_PRECISION vec2 PassPrev2TextureSize;
COMPAT_VARYING vec4 t1;
COMPAT_VARYING vec4 t2;
COMPAT_VARYING vec4 t3;
// Alpha.45 metric-flip fix: the metric texture (pass 0 output) is
// flipped once vs the strength texture (pass 1 output), so pass 2
// must sample the metric at the vertically mirrored texcoords.
// m1/m2/m3 flip the y of t1/t2/t3 individually, which flips the
// base v AND the ±dy neighbour offsets (m1.y = 1−y+dy,
// m2.y = 1−y, m3.y = 1−y−dy).
COMPAT_VARYING vec4 m1;
COMPAT_VARYING vec4 m2;
COMPAT_VARYING vec4 m3;

// vertex compatibility #defines
#define vTexCoord TEX0.xy
#define SourceSize vec4(TextureSize, 1.0 / TextureSize) //either TextureSize or InputSize
#define outsize vec4(OutputSize, 1.0 / OutputSize)

void main()
{
    gl_Position = MVPMatrix * VertexCoord;
    COL0 = COLOR;
    TEX0.xy = TexCoord.xy;
	float dx = SourceSize.z, dy = SourceSize.w;
	
	t1 = TEX0.xxxy + vec4(  -dx,   0., dx,  -dy);	// A, B, C
	t2 = TEX0.xxxy + vec4(  -dx,   0., dx,    0.);	// D, E, F
	t3 = TEX0.xxxy + vec4(  -dx,   0., dx,   dy);	// G, H, I
	// Sheet metric UVs: TexCoord2 is the p0-sheet rect, already
	// y-flipped relative to the strength UVs, so the metric
	// neighbours are the same layer rows as the strength
	// neighbours — the y-offsets invert (m1 +dy, m3 -dy) and
	// the steps are p0-sheet texels, not strength texels.
	float dx2 = 1.0 / PassPrev2TextureSize.x;
	float dy2 = 1.0 / PassPrev2TextureSize.y;
	m1 = TexCoord2.xxxy + vec4( -dx2,   0., dx2,  dy2);	// A, B, C
	m2 = TexCoord2.xxxy + vec4( -dx2,   0., dx2,    0.);	// D, E, F
	m3 = TexCoord2.xxxy + vec4( -dx2,   0., dx2, -dy2);	// G, H, I
}
