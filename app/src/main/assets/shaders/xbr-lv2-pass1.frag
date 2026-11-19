#version 300 es
precision highp float;
precision highp int;
// Atomic adaptation: split from the combined RetroArch slang source
// (xbr-lv2-pass1.slang, PR #700's xbr-lv2-multipass) into separate ES
// 3.00 vertex/fragment files; `#version 450` replaced with
// `#version 300 es`; RetroArch `#pragma parameter` lines removed (the
// in-code defaults are the shipped values); push constants replaced
// with #defines; the UBO's SourceSize/OutputSize replaced with the
// uniforms the renderer sets (TextureSize/OutputSize). Shader bodies
// are otherwise unchanged from the MIT-licensed original (see
// licence header below).
//
// Sampler mapping (the slang's two inputs): Source is the pass-0
// info texture — the pass's main input, bound as Texture on unit
// 0. XbrSource is the original composite colours — the pass's
// extra input, bound as PassPrev2Texture on unit 1 (the renderer
// binds that name to the extra texture; see GlRenderer
// bindAndDraw). Both are the 480x320 composite grid, so
// TextureSize serves for both.
//
// The unpack defect is carried AS SPECIFIED (proof §7a):
// unpack_info(i.w) returns the remainder after three halvings,
// not a single bit — do NOT "fix" it. The speckle check is
// Robert's eye's job.
/*
   Hyllian's xBR-lv2 - pass1 Shader

   Copyright (C) 2011-2022 Hyllian - sergiogdb@gmail.com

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
// SPDX-License-Identifier: MIT (Hyllian) + GPL-3.0-or-later (Atomic)

// Shipped parameter (hybrid-jinc2-xbr-lv2.slangp, carried exactly):
// XBR_BLENDING=1.0.
#define XBR_BLENDING 1.0

// Alpha.47: this block must stay above the out declaration — the out line uses COMPAT_PRECISION.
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
uniform sampler2D PassPrev2Texture;
COMPAT_VARYING vec2 vTexCoord;
COMPAT_VARYING vec4 t1;
COMPAT_VARYING vec4 t2;
COMPAT_VARYING float aa_factor;

// fragment compatibility #defines
#define Source Texture
#define XbrSource PassPrev2Texture
#define SourceSize vec4(TextureSize, 1.0 / TextureSize)
#define outsize vec4(OutputSize, 1.0 / OutputSize)

#define saturate(c)  clamp(c, 0.0, 1.0)
// (The slang defines round() as floor(X+0.5); GLSL ES 3.00 already
// has round(), identical for the non-negative values used here.)

const vec4 low       = vec4(  0.0,   0.0,   0.0,   0.0);
const vec4 high      = vec4(255.0, 255.0, 255.0, 255.0);
const vec3 Y = vec3(0.2627, 0.6780, 0.0593);

const  vec4 Ao = vec4( 1.0, -1.0, -1.0, 1.0 );
const  vec4 Bo = vec4( 1.0,  1.0, -1.0,-1.0 );
const  vec4 Co = vec4( 1.5,  0.5, -0.5, 0.5 );
const  vec4 Ax = vec4( 1.0, -1.0, -1.0, 1.0 );
const  vec4 Bx = vec4( 0.5,  2.0, -0.5,-2.0 );
const  vec4 Cx = vec4( 1.0,  1.0, -0.5, 0.0 );
const  vec4 Ay = vec4( 1.0, -1.0, -1.0, 1.0 );
const  vec4 By = vec4( 2.0,  0.5, -2.0,-0.5 );
const  vec4 Cy = vec4( 2.0,  0.0, -1.0, 0.5 );
const  vec4 Ci = vec4(0.25, 0.25, 0.25, 0.25);

// Return if A components are less than or equal B ones.
vec4 LTE(vec4 A, vec4 B)
{
    return step(A, B);
}

// Return if A components are less than B ones.
vec4 LT(vec4 A, vec4 B)
{
    return vec4(lessThan(A, B));
}

float dist(vec3 A, vec3 B)
{
    return dot(abs(A-B), Y);
}

// Calculate color distance between two vectors of four pixels
vec4 dist4(mat4x3 A, mat4x3 B)
{
    return vec4(dist(A[0],B[0]), dist(A[1],B[1]), dist(A[2],B[2]), dist(A[3],B[3]));
}

vec4 remapFrom01(vec4 v, vec4 low, vec4 high)
{
    return round(mix(low, high, v));
}

vec4 unpack_info(float i)
{
    vec4 info;
    float ip;
    info.x = round(modf(i/2.0, ip)); i = ip;
    info.y = round(modf(i/2.0, ip)); i = ip;
    info.z = round(modf(i/2.0, ip)); i = ip;
    info.w = i;

    return info;
}

/*
mat4 unpack_info(vec4 i)
{
    mat4 info;
    info[0] = round(modf(i/2.0, i));
    info[1] = round(modf(i/2.0, i));
    info[2] = round(modf(i/2.0, i));
    info[3] = i;

    return transpose(info);
}*/

mat2x4 unpack_info2(float i)
{
    mat2x4 info;
    float ip;
    info[0].x = round(modf(i/2.0, ip)); i = ip;
    info[0].y = round(modf(i/2.0, ip)); i = ip;
    info[0].z = round(modf(i/2.0, ip)); i = ip;
    info[0].w = round(modf(i/2.0, ip)); i = ip;
    info[1].x = round(modf(i/2.0, ip)); i = ip;
    info[1].y = round(modf(i/2.0, ip)); i = ip;
    info[1].z = round(modf(i/2.0, ip)); i = ip;
    info[1].w = i;

    return info;
}

void main()
{
    vec4 edri, edr, edr_l, edr_u, px; // px = pixel, edr = edge detection rule
    vec4 fx, fx_l, fx_u; // inequations of straight lines.
    vec3 res1, res2;
    vec4 fx45i, fx45, fx30, fx60;

    vec2 fp = fract(vTexCoord*SourceSize.xy);

    vec3 B  = COMPAT_TEXTURE(XbrSource, t1.xy).rgb;
    vec3 D  = COMPAT_TEXTURE(XbrSource, t2.xw).rgb;
    vec3 E  = COMPAT_TEXTURE(XbrSource, t2.yw).rgb;
    vec3 F  = COMPAT_TEXTURE(XbrSource, t2.zw).rgb;
    vec3 H  = COMPAT_TEXTURE(XbrSource, t1.xw).rgb;

    mat4x3 e  = mat4x3(E, E, E, E);
    mat4x3 f  = mat4x3(F, B, D, H);
    mat4x3 h  = mat4x3(H, F, B, D);

    // These inequations define the line below which interpolation occurs.
    fx   = (Ao*fp.y+Bo*fp.x);
    fx_l = (Ax*fp.y+Bx*fp.x);
    fx_u = (Ay*fp.y+By*fp.x);

    if (XBR_BLENDING == 1.0) {
        vec4 delta  = vec4(aa_factor);
        vec4 deltaL = vec4(0.5, 1.0, 0.5, 1.0) * aa_factor;
        vec4 deltaU = deltaL.yxwz;

        fx45  = saturate( 0.5 + (fx   - Co     ) / delta  );
        fx30  = saturate( 0.5 + (fx_l - Cx     ) / deltaL );
        fx60  = saturate( 0.5 + (fx_u - Cy     ) / deltaU );
        fx45i = saturate( 0.5 + (fx   - Co - Ci) / delta  );
    }
    else {
        fx45  = LT(      Co, fx   );
        fx30  = LT(      Cx, fx_l );
        fx60  = LT(      Cy, fx_u );
        fx45i = LT( Co + Ci, fx   );
    }

    vec4 info  = COMPAT_TEXTURE(Source, vTexCoord);

    vec4 i = remapFrom01(info, low, high);

    mat2x4 edx = unpack_info2(i.x);
    mat2x4 edy = unpack_info2(i.y);
    mat2x4 edz = unpack_info2(i.z);

    edr    = edx[0];
    edr_l  = edy[0];
    edr_u  = edz[0];
    edri   = unpack_info(i.w);
    px     = edz[1];

    fx45i = edri   * fx45i;
    fx45  = edr    * fx45;
    fx30  = edr_l  * fx30;
    fx60  = edr_u  * fx60;

    vec4 maximos = max(max(fx30, fx60), max(fx45, fx45i));

    res1 = mix(E, mix(H, F, px.x), maximos.x);
    res2 = mix(E, mix(B, D, px.z), maximos.z);

    vec3 res1a = mix(res1, res2, step(dist(E, res1), dist(E, res2)));

    res1 = mix(E, mix(F, B, px.y), maximos.y);
    res2 = mix(E, mix(D, H, px.w), maximos.w);

    vec3 res1b = mix(res1, res2, step(dist(E, res1), dist(E, res2)));

    vec3 res = mix(res1a, res1b, step(dist(E, res1a), dist(E, res1b)));


    FragColor = vec4(res, 1.0);
}
