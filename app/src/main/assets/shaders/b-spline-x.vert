#version 300 es
precision highp float;
precision highp int;
// Atomic adaptation: split from the combined RetroArch slang source
// (b-spline-x.slang, PR #700's support shader) into separate ES 3.00
// vertex/fragment files; `#version 450` replaced with `#version 300
// es`; push constants replaced with the uniforms the renderer sets
// (TextureSize/OutputSize). Shader bodies are otherwise unchanged
// from the MIT-licensed original (see licence header below).
/*
   b-spline-x Shader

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

   vec2 ps = vec2(SourceSize.z, SourceSize.w);
    float dx = ps.x;
    float dy = ps.y;

        vTexCoord = TexCoord * 1.0004 - vec2(0.5, 0.0)*ps;

    t1 = vTexCoord.xyxy + vec4( -dx, 0.0,    0.0, 0.0);
    t2 = vTexCoord.xyxy + vec4(  dx, 0.0, 2.0*dx, 0.0);

}
