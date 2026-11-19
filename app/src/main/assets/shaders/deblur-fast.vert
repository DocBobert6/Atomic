#version 300 es
precision highp float;
precision highp int;
// Atomic adaptation: split from the combined RetroArch slang source
// (deblur-fast.slang, PR #700's support shader) into separate ES
// 3.00 vertex/fragment files; `#version 450` replaced with
// `#version 300 es`; RetroArch `#pragma parameter` lines removed (the
// in-code defaults are the shipped values); push constants replaced
// with #defines; the UBO's SourceSize/OutputSize/OriginalSize
// replaced with the uniforms the renderer sets (TextureSize/
// OutputSize) and the composite size below. Shader bodies are
// otherwise unchanged from the original (see licence header below).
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
COMPAT_ATTRIBUTE vec2 TexCoord;
COMPAT_VARYING vec2 vTexCoord;
COMPAT_VARYING vec4 t1;
COMPAT_VARYING vec4 t2;
COMPAT_VARYING vec4 t3;

uniform mat4 MVPMatrix;
uniform COMPAT_PRECISION int FrameDirection;
uniform COMPAT_PRECISION int FrameCount;
uniform COMPAT_PRECISION vec2 OutputSize;
uniform COMPAT_PRECISION vec2 TextureSize;
uniform COMPAT_PRECISION vec2 InputSize;

// vertex compatibility #defines
#define SourceSize vec4(TextureSize, 1.0 / TextureSize)
#define outsize vec4(OutputSize, 1.0 / OutputSize)

void main()
{
    gl_Position = MVPMatrix * VertexCoord;
    vTexCoord   = TexCoord * 1.0001;

    // d = OFFSET * OutputSize.xy * OriginalSize.zw * SourceSize.zw
    // (slang). In the proof's translation OriginalSize is the 2x
    // composite (480x320) and SourceSize is the viewport, so the
    // OutputSize/SourceSize ratio cancels and d = OFFSET / (480,
    // 320) in texcoord units — +/-1.6875 output px at 1080p — at
    // any render resolution. The 480x320 here is the composite
    // grid (layerCompositeTargetSize), not a magic number.
    vec2 d = OFFSET * OutputSize * vec2(1.0 / 480.0, 1.0 / 320.0) / TextureSize;

    t1 = vTexCoord.xxxy + vec4( -d.x, 0.0, d.x, -d.y ); //  A  B  C
    t2 = vTexCoord.xxxy + vec4( -d.x, 0.0, d.x,  0.0 ); //  D  E  F
    t3 = vTexCoord.xxxy + vec4( -d.x, 0.0, d.x,  d.y ); //  G  H  I
}
