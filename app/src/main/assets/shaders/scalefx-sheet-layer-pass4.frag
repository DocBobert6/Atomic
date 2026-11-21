#version 300 es
precision highp float;
precision highp int;
// Atomic sheet layer variant of ScaleFX pass 4 (alpha.59): the
// batched ScaleFX stamp's pass 4 (see
// fill-cap/ALPHA59-BRIEF.md §4.3). Identical to
// scalefx-layer-pass4.frag EXCEPT the two PassPrev5Texture
// samples (sel, flag) read the LAYER texture at the layer UVs
// (TEX1, the cell rect) with res scaled by
// PassPrev5TextureSize: the tag texture (p3 sheet) and the
// layer texture are different sizes, so res / SourceSize
// (the shipped form, correct only because the full chain's
// tag and layer are both 240x160) would step the wrong
// distance. The fragment DECLARES PassPrev5TextureSize (the
// shipped layer fragment does not — the renderer sets it
// but the shader never sees it). The t1–t4 varyings are
// dropped (dead in the layer fragment).
// Atomic layer variant of ScaleFX pass 4 (alpha.23). Identical to
// scalefx-pass4.frag EXCEPT:
//  (1) the selected colour is decoded from sRGB to linear light —
//      the layer chain is linear (the composite blends in linear
//      light), and ScaleFX selects a neighbouring source texel, it
//      never blends, so decoding the selected colour is exact;
//  (2) the output alpha is the CENTRE texel's flag byte, not the
//      selected texel's — exactly like layer-upscale-2x.frag. All
//      9 sub-pixels of a 3x3 block carry the centre texel's flag,
//      so the downsample's nearest alpha at the block centre is
//      that flag, and the composite's priority logic (which reads
//      the flag bytes, never the colours) is unchanged. RAA is NOT
//      used here: it blends colours and hardcodes alpha 1.0, which
//      would wipe the flags.
// SPDX-License-Identifier: MIT (ScaleFX, Sp00kyFox) + GPL-3.0-or-later (Atomic adaptation)

/*
	ScaleFX - Pass 4
	by Sp00kyFox, 2017-03-01

Filter:	Nearest
Scale:	3x

ScaleFX is an edge interpolation algorithm specialized in pixel art. It was
originally intended as an improvement upon Scale3x but became a new filter in
its own right.
ScaleFX interpolates edges up to level 6 and makes smooth transitions between
different slopes. The filtered picture will only consist of colours present
in the original.

Pass 4 outputs subpixels based on previously calculated tags.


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
uniform COMPAT_PRECISION vec2 PassPrev5TextureSize;
uniform sampler2D Texture;
uniform sampler2D PassPrev5Texture;
COMPAT_VARYING vec4 TEX0;
COMPAT_VARYING vec4 TEX1;

// fragment compatibility #defines
#define Source Texture
#define vTexCoord TEX0.xy
#define vTexCoord2 TEX1.xy

#define SourceSize vec4(TextureSize, 1.0 / TextureSize) //either TextureSize or InputSize
#define outsize vec4(OutputSize, 1.0 / OutputSize)

// extract corners
vec4 loadCrn(vec4 x){
	return floor(mod(x*80. + 0.5, 9.));
}

// extract mids
vec4 loadMid(vec4 x){
	return floor(mod(x*8.888888 + 0.055555, 9.));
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
	/*	grid		corners		mids

		  B		x   y	  	  x
		D E F				w   y
		  H		w   z	  	  z
	*/


	// read data
	vec4 E = COMPAT_TEXTURE(Source, vTexCoord);

	// extract data
	vec4 crn = loadCrn(E);
	vec4 mid = loadMid(E);

	// determine subpixel
	vec2 fp = floor(3.0 * fract(vTexCoord * SourceSize.xy));
	float sp = fp.y == 0. ? (fp.x == 0. ? crn.x : fp.x == 1. ? mid.x : crn.y) : (fp.y == 1. ? (fp.x == 0. ? mid.w : fp.x == 1. ? 0. : mid.y) : (fp.x == 0. ? crn.w : fp.x == 1. ? mid.z : crn.z));

	// output coordinate - 0 = E, 1 = D, 2 = D0, 3 = F, 4 = F0, 5 = B, 6 = B0, 7 = H, 8 = H0
	vec2 res = sp == 0. ? vec2(0.,0.) : sp == 1. ? vec2(-1.,0.) : sp == 2. ? vec2(-2.,0.) : sp == 3. ? vec2(1.,0.) : sp == 4. ? vec2(2.,0.) : sp == 5. ? vec2(0,-1) : sp == 6. ? vec2(0.,-2.) : sp == 7. ? vec2(0.,1.) : vec2(0.,2.);

	// ouput: the selected source texel's colour, decoded to linear
	// light, with the CENTRE texel's flag byte as alpha (the source
	// texture is NEAREST, so sampling it at vTexCoord — the centre
	// of this tag texel — reads exactly the centre texel). The
	// selected texel may be a neighbour; its flag is deliberately
	// NOT carried — the composite reads the flag of the texel the
	// sub-pixel belongs to.
	// The layer UVs (vTexCoord2) are the cell rect; res is in
	// layer texels, so it scales by the LAYER size — not by
	// SourceSize (the tag sheet), which differs here.
	vec4 sel = COMPAT_TEXTURE(PassPrev5Texture, vTexCoord2 + res / PassPrev5TextureSize);
	float flag = COMPAT_TEXTURE(PassPrev5Texture, vTexCoord2).a;
	FragColor = vec4(srgbDecode(sel.rgb), flag);
}

