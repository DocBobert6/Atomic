#version 300 es
precision highp float;
precision highp int;
// Atomic adaptation: split from the combined RetroArch slang source
// (deblur-fast.slang, PR #700's support shader) into separate ES
// 3.00 vertex/fragment files; `#version 450` replaced with
// `#version 300 es`; RetroArch `#pragma parameter` lines removed (the
// in-code defaults are the shipped values); push constants replaced
// with #defines. Shader bodies are otherwise unchanged from the
// original (see licence header below) — except the final line: this
// is the last linear-light pass of the hybrid final stage, so it
// sRGB-encodes its output, the encode the retired jinc2-resample
// pass used to do (RCAS expects sRGB). The encode is the exact
// piecewise form from jinc2-resample.frag.
/*

  Deblur-fast shader - Hyllian 2025.

  Based on awesome guest's deblur (license below) shader.

*/

/*
   Deblur Shader

   Copyright (C) 2005 - 2019 guest(r) - guest.r@gmail.com

   This program is free software; you can redistribute it and/or
   modify it under the terms of the GNU General Public License
   as published by the Free Software Foundation; either version 2
   of the License, or (at your option) any later version.

   This program is distributed in the hope that it will be useful,
   but WITHOUT ANY WARRANTY; without even the implied warranty of
   MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
   GNU General Public License for more details.

   You should have received a copy of the GNU General Public License
   along with this program; if not, write to the Free Software
   Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
*/
// SPDX-License-Identifier: GPL-2.0-or-later (guest) + GPL-3.0-or-later (Atomic)

// Shipped parameters (hybrid-jinc2-xbr-lv2.slangp, carried exactly):
// OFFSET_F=0.5, DEBLUR_F=5.0, SMART_F=0.5.
#define OFFSET_F 0.5
#define DEBLUR_F 5.0
#define SMART_F 0.5

#define OFFSET OFFSET_F
#define DEBLUR DEBLUR_F
#define SMART  SMART_F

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
COMPAT_VARYING vec2 vTexCoord;
COMPAT_VARYING vec4 t1;
COMPAT_VARYING vec4 t2;
COMPAT_VARYING vec4 t3;

// fragment compatibility #defines
#define Source Texture
#define SourceSize vec4(TextureSize, 1.0 / TextureSize)
#define outsize vec4(OutputSize, 1.0 / OutputSize)

const vec3 Y   = vec3(0.2627, 0.6780, 0.0593);
const vec3 dtt = vec3(0.0001, 0.0001, 0.0001);

vec3 weight(vec3 c1, vec3 c2)
{
    return vec3(clamp(DEBLUR*max(dot(c1, Y), dot(c2, Y)), 2.0-SMART, 10.0));
}

/** sRGB encode (inverse EOTF): linear light -> encoded. Exact
 *  piecewise form; mirrors LinearLight.kt and composite.frag. */
vec3 srgbEncode(vec3 c) {
    return vec3(
        c.r <= 0.0031308 ? 12.92 * c.r : 1.055 * pow(c.r, 1.0 / 2.4) - 0.055,
        c.g <= 0.0031308 ? 12.92 * c.g : 1.055 * pow(c.g, 1.0 / 2.4) - 0.055,
        c.b <= 0.0031308 ? 12.92 * c.b : 1.055 * pow(c.b, 1.0 / 2.4) - 0.055);
}

void main()
{
    vec3 A = COMPAT_TEXTURE(Source, t1.xw).xyz;
    vec3 B = COMPAT_TEXTURE(Source, t1.yw).xyz;
    vec3 C = COMPAT_TEXTURE(Source, t1.zw).xyz;
    vec3 D = COMPAT_TEXTURE(Source, t2.xw).xyz;
    vec3 E = COMPAT_TEXTURE(Source, t2.yw).xyz;
    vec3 F = COMPAT_TEXTURE(Source, t2.zw).xyz;
    vec3 G = COMPAT_TEXTURE(Source, t3.xw).xyz;
    vec3 H = COMPAT_TEXTURE(Source, t3.yw).xyz;
    vec3 I = COMPAT_TEXTURE(Source, t3.zw).xyz;

    vec3 mn1 = min(A, min(B, C));
    vec3 mn2 = min(D, min(E, F));
    vec3 mn3 = min(G, min(H, I));
    vec3 mx1 = max(A, max(B, C));
    vec3 mx2 = max(D, max(E, F));
    vec3 mx3 = max(G, max(H, I));

    vec3 Cmin = min(mn1, min(mn2, mn3));
    vec3 Cmax = max(mx1, max(mx2, mx3));

    vec3 Dmin = abs(E - Cmin) + dtt;
    vec3 Dmax = abs(E - Cmax) + dtt;

    vec3 vexp = weight(Dmin, Dmax);

    Dmin = pow(Dmin, vexp);
    Dmax = pow(Dmax, vexp);

    vec3 color = ( Dmin*Cmax + Dmax*Cmin )/( Dmin + Dmax );

    // sRGB-encode: the composite fed this stage linear light, and
    // RCAS (and the screen) expect sRGB — the only line that
    // differs from deblur-fast.slang.
    FragColor = vec4(srgbEncode(color), 1.0);
}
