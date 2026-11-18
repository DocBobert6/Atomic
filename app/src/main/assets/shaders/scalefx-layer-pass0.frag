#version 300 es
precision highp float;
precision highp int;
// Atomic layer variant of ScaleFX pass 0 (alpha.23). Identical to
// scalefx-pass0.frag EXCEPT the five source samples are decoded
// from sRGB to linear light before the metric distances are taken:
// the layer chain is linear-light (the composite blends in linear
// light), and ScaleFX's distances are float comparisons, so decoding
// first is safe — unlike MMPX, which compares encoded texel values
// for exact equality. The metric output itself is unchanged in kind
// (four distances); the input alpha (the flag byte) is never read
// here — pass 4 is where the flag is carried through.
// SPDX-License-Identifier: MIT (ScaleFX, Sp00kyFox) + GPL-3.0-or-later (Atomic adaptation)

/*
	ScaleFX - Pass 0
	by Sp00kyFox, 2017-03-01

Filter:	Nearest
Scale:	1x

ScaleFX is an edge interpolation algorithm specialized in pixel art. It was
originally intended as an improvement upon Scale3x but became a new filter in
its own right.
ScaleFX interpolates edges up to level 6 and makes smooth transitions between
different slopes. The filtered picture will only consist of colours present
in the original.

Pass 0 prepares metric data for the next pass.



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


#ifdef GL_ES
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
#define COMPAT_PRECISION mediump
#else
#define COMPAT_PRECISION
#endif

#if __VERSION__ >= 130
#define COMPAT_VARYING in
#define COMPAT_TEXTURE texture
out COMPAT_PRECISION vec4 FragColor;
#else
#define COMPAT_VARYING varying
#define FragColor gl_FragColor
#define COMPAT_TEXTURE texture2D
#endif

uniform COMPAT_PRECISION int FrameDirection;
uniform COMPAT_PRECISION int FrameCount;
uniform COMPAT_PRECISION vec2 OutputSize;
uniform COMPAT_PRECISION vec2 TextureSize;
uniform COMPAT_PRECISION vec2 InputSize;
uniform sampler2D Texture;
COMPAT_VARYING vec4 TEX0;
COMPAT_VARYING vec4 t1;
COMPAT_VARYING vec4 t2;

// fragment compatibility #defines
#define Source Texture
#define vTexCoord TEX0.xy

#define SourceSize vec4(TextureSize, 1.0 / TextureSize) //either TextureSize or InputSize
#define outsize vec4(OutputSize, 1.0 / OutputSize)

// Reference: http://www.compuphase.com/cmetric.htm
float dist(vec3 A, vec3 B)
{
	float r = 0.5 * (A.r + B.r);
	vec3 d = A - B;
	vec3 c = vec3(2. + r, 4., 3. - r);

	return sqrt(dot(c*d, d)) / 3.;
}

// sRGB -> linear light (same function as layer-upscale-2x.frag and
// composite.frag). The layer textures hold sRGB; the chain is linear.
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

void main()
{
	/*	grid		metric

		A B C		x y z
		  E F		  o w
	*/

#ifdef GL_ES
#define TEX(x) COMPAT_TEXTURE(Source, x)
// read texels, decoded to linear light (see the header)
	vec3 A = srgbDecode(TEX(t1.xw).rgb);
	vec3 B = srgbDecode(TEX(t1.yw).rgb);
	vec3 C = srgbDecode(TEX(t1.zw).rgb);
	vec3 E = srgbDecode(TEX(t2.yw).rgb);
	vec3 F = srgbDecode(TEX(t2.zw).rgb);
#else
#define TEX(x, y) textureOffset(Source, vTexCoord, ivec2(x, y)).rgb
	// read texels, decoded to linear light (see the header)
	vec3 A = srgbDecode(TEX(-1,-1));
	vec3 B = srgbDecode(TEX( 0,-1));
	vec3 C = srgbDecode(TEX( 1,-1));
	vec3 E = srgbDecode(TEX( 0, 0));
	vec3 F = srgbDecode(TEX( 1, 0));
#endif
	// output
	FragColor = vec4(dist(E,A), dist(E,B), dist(E,C), dist(E,F));
} 

