#version 300 es
precision highp float;
precision highp int;
// Atomic adaptation: split from the combined RetroArch slang source
// (jinc2-bilateral-xbr.slang, PR #700) into separate ES 3.00
// vertex/fragment files; `#version 450` replaced with `#version 300
// es`; RetroArch `#pragma parameter` lines removed (the in-code
// defaults are the shipped values); push constants replaced with
// #defines; the UBO's MVP replaced with the uniform the renderer
// sets (MVPMatrix). The vertex stage carries no size math — the
// original multiplies TexCoord by exactly 1.0000, so no nudge is
// applied here (unlike the 1.0001 in the xBR/b-spline ports).
// Shader bodies are otherwise unchanged from the original (see
// licence header below).
/*
    Jinc2-Bilateral shader - Hyllian 2025

    This is a modified jinc2 shader to perform bilateral filtering guided
    by another filter output, which will be used as the range domain
    (high frequencies), while jinc2 is performed in the space domain.
*/

/*
   Hyllian's jinc windowed-jinc 2-lobe with anti-ringing Shader

   Copyright (C) 2011-2014 Hyllian/Jararaca - sergiogdb@gmail.com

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
// SPDX-License-Identifier: GPL-2.0-or-later (Hyllian) + GPL-3.0-or-later (Atomic)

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

uniform mat4 MVPMatrix;
uniform COMPAT_PRECISION int FrameDirection;
uniform COMPAT_PRECISION int FrameCount;
uniform COMPAT_PRECISION vec2 OutputSize;
uniform COMPAT_PRECISION vec2 TextureSize;
uniform COMPAT_PRECISION vec2 InputSize;

void main()
{
   gl_Position = MVPMatrix * VertexCoord;
   vTexCoord = TexCoord * vec2(1.0000);
}
