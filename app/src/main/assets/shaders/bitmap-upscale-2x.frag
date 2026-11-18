#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;

// Atomic — bitmap BG2 layer 2x upscale (Phase 2.8).
//
// Evaluates the bitmap BG2 (modes 3/4/5) per output pixel at 2x
// intermediate res (480x320): the GPU bitmap rasteriser the plan
// calls for. The core exports the raw inputs the software renderer
// already has — the game's VRAM, the per-scanline palette, and the
// per-scanline transform (bgSx/bgSy + bgPa/bgPc) — and this shader
// replays the hardware's bitmap fetch (DrawBackgroundMode3/4/5,
// BACKGROUND_BITMAP_INIT) at sub-pixel screen positions, blending
// the four neighbouring texels in linear light (the Phase 2.4
// rule). There is no map, no tiles and no wrap: an out-of-range
// source point is transparent.
//
// Inputs:
//   uLayer      — the 1x layer texture (colour RGB, flag byte in A).
//                 Only the parent pixel's flag byte is read from it.
//   uMeta       — the 160x144 metadata texture (36x160 RGBA8).
//   uVram       — the game's 96 KB VRAM as a 256x384 R8UI texture.
//   uPalette    — the per-scanline palette, 512x160 RGBA8 (one row
//                 per scanline; BG entries 0-255).
//   uLayerSize  — the 2x target size (480x320).
//
// The 2x target is an FBO output, flipped vertically like every
// other 2x target; the composite already accounts for that. The
// pass follows the affine pass exactly (same common.vert, same
// quad, same vTexCoord), so it replaces the MMPX pass 1-for-1 for
// this layer and the FBO-pass count stays even (RCAS flipV=false).
// It runs only for bitmap-eligible frames (see
// bitmapEligibleLayers): mode constant 3/4/5, BG2 enabled, the
// BG2 matrix non-identity on at least one scanline, BG2 mosaic
// off. Identity-matrix frames keep the MMPX pass; mosaic-on
// frames fall back to MMPX + the 2.6 composite mosaic
// re-application — this shader does no in-shader mosaic handling.
//
// Coverage: a 2x pixel is covered iff its 1x parent pixel was
// stored (the parent's flag byte has COVERED set) AND its bilinear
// sample has at least one in-range neighbour texel — any in-range
// neighbour for modes 3/5, only nonzero-index neighbours for mode
// 4 (index 0 is transparent, and the core stores a mode-4 pixel
// only for a nonzero index). The parent rule matters: the core
// stores a layer pixel only when no sprite already claimed that
// row pixel, so re-covering from the transform alone would invent
// a layer pixel the core never stored and change blend-target
// behaviour under sprites. Uncovered output is black (the
// composite ignores it, and black keeps the bilinear colour sample
// in the 2x target from bleeding bright).
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uLayer;
uniform sampler2D uMeta;
uniform usampler2D uVram;
uniform sampler2D uPalette;
uniform vec2 uLayerSize;

out vec4 FragColor;

// Flag-byte bits (the captured per-pixel flags; see composite.frag).
const int FB_COVERED = 0x80;

// The scanline this fragment rasterises (0-159), the bitmap mode
// (3/4/5) and the mode-4 frame select (0/1), set in main().
int gY;
int gMode;
int gFsel;

int metaByte(int offset) {
    ivec2 t = ivec2(offset / 4, gY);
    vec4 tex = texelFetch(uMeta, t, 0);
    int ch = offset % 4;
    float v = ch == 0 ? tex.r : ch == 1 ? tex.g : ch == 2 ? tex.b : tex.a;
    return int(v * 255.0 + 0.5);
}

int metaU16(int offset) {
    return metaByte(offset) | (metaByte(offset + 1) << 8);
}

int metaS16(int offset) {
    int v = metaU16(offset);
    return v >= 32768 ? v - 65536 : v;
}

/** Signed 32-bit little-endian metadata word. Assembled as two
 *  signed 16-bit halves (hi * 65536 + lo) so no shift ever runs on
 *  a negative value and no conversion ever overflows: hi in
 *  [-32768, 32767] keeps the sum inside [INT_MIN, INT_MAX]. */
int metaS32(int offset) {
    int lo = metaU16(offset);
    int hi = metaU16(offset + 2);
    if (hi >= 32768) hi -= 65536;
    return hi * 65536 + lo;
}

/** sRGB decode (EOTF): encoded -> linear light. Exact piecewise
 *  form; mirrors LinearLight.kt and layer-upscale-2x.frag. */
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

/** One VRAM byte at byte address [addr] (0..98303). The VRAM
 *  texture is 256 wide, so the address splits into (addr & 255,
 *  addr >> 8). */
int vramByte(int addr) {
    return int(texelFetch(uVram, ivec2(addr & 255, addr >> 8), 0).r);
}

/** The core's mColorFrom555 expansion of a BGR555 texel value to
 *  RGB565: bits 0-4 (R) -> bits 11-15, bits 5-9 (G) -> bits 6-10
 *  (doubled, LSB 0), bits 10-14 (B) -> bits 0-4. Mirrors
 *  BitmapMath.bitmapColor565. */
int color565(int v555) {
    return ((v555 & 31) << 11) | ((v555 & 0x3E0) << 1) | ((v555 & 0x7C00) >> 10);
}

/**
 * The linear-light colour of the bitmap texel at (tx, ty), or
 * vec3(-1.0) when the texel is absent (out of range — bitmap modes
 * have no wrap — or, for mode 4, index 0). Modes 3/5 read a u16
 * BGR555 texel and expand it exactly as the core's mColorFrom555;
 * mode 4 reads a u8 palette index and resolves it from this
 * scanline's palette row.
 */
vec3 fetchBitmap(int tx, int ty) {
    int w = gMode == 5 ? 160 : 240;
    int h = gMode == 5 ? 128 : 160;
    if (tx < 0 || tx >= w || ty < 0 || ty >= h) return vec3(-1.0);
    if (gMode == 4) {
        int addr = (gFsel != 0 ? 0xA000 : 0) + (tx + 240 * ty);
        int idx = vramByte(addr);
        if (idx == 0) return vec3(-1.0);
        return srgbDecode(texelFetch(uPalette, ivec2(idx, gY), 0).rgb);
    }
    int addr = gMode == 5 ? 2 * (tx + 160 * ty) : 2 * (tx + 240 * ty);
    int v555 = vramByte(addr) | (vramByte(addr + 1) << 8);
    int v565 = color565(v555);
    vec3 srgb = vec3(
        float((v565 >> 11) & 31) / 31.0,
        float((v565 >> 5) & 63) / 63.0,
        float(v565 & 31) / 31.0);
    return srgbDecode(srgb);
}

/**
 * Adds one neighbour texel's contribution to the running blend.
 * [c] is the texel's linear colour, or vec3(-1.0) when absent;
 * [w] its bilinear weight. Absent neighbours contribute nothing
 * — their weight is redistributed over the present neighbours by
 * the renormalisation in main(), not blended as black.
 */
void addTap(vec3 c, float w, inout vec3 acc, inout float wsum) {
    if (c.r < 0.0 || w == 0.0) return;
    acc += w * c;
    wsum += w;
}

void main() {
    int ox = int(floor(vTexCoord.x * uLayerSize.x));
    int oy = int(floor(vTexCoord.y * uLayerSize.y));
    int y = oy / 2;
    int px = ox / 2;
    gY = y;

    // The 1x parent pixel's flag byte (row y = scanline y, the
    // layer texture is uploaded unflipped).
    vec4 parent = texelFetch(uLayer, ivec2(px, y), 0);
    int parentFlags = int(parent.a * 255.0 + 0.5);
    bool parentCovered = (parentFlags & FB_COVERED) != 0;

    // Mode + frame select from DISPCNT (offset 0); per-scanline
    // transform from the metadata. bgSx/bgSy are the per-scanline
    // start points the core snapshots, so no (pb, pd) advance is
    // needed here — same as the affine shader.
    int dispcnt = metaU16(0);
    gMode = dispcnt & 7;
    gFsel = (dispcnt >> 4) & 1;
    int sx = metaS32(28);
    int sy = metaS32(36);
    int pa = metaS16(60);
    int pc = metaS16(68);

    // Screen position of this output pixel's sample (the
    // centre-aligned convention: (ox+0.5)/2 - 0.5), then the source
    // point in texels (s8.8 / 256). The integer part is taken AFTER
    // the multiply-add, never before.
    float xs = float(ox) * 0.5 - 0.25;
    float u = (float(sx) + xs * float(pa)) / 256.0;
    float v = (float(sy) + xs * float(pc)) / 256.0;

    // Bilinear: the four neighbouring texels, each fetched from
    // VRAM (direct BGR555 for modes 3/5, palette-resolved for
    // mode 4) and blended in linear light.
    int iu0 = int(floor(u));
    int iv0 = int(floor(v));
    float fu = u - float(iu0);
    float fv = v - float(iv0);
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    addTap(fetchBitmap(iu0, iv0), (1.0 - fu) * (1.0 - fv), acc, wsum);
    addTap(fetchBitmap(iu0 + 1, iv0), fu * (1.0 - fv), acc, wsum);
    addTap(fetchBitmap(iu0, iv0 + 1), (1.0 - fu) * fv, acc, wsum);
    addTap(fetchBitmap(iu0 + 1, iv0 + 1), fu * fv, acc, wsum);

    bool covered = parentCovered && wsum > 0.0;
    int flags = parentFlags & 127;
    if (covered) flags |= FB_COVERED;
    vec3 col = covered ? acc / wsum : vec3(0.0);
    FragColor = vec4(col, float(flags) / 255.0);
}
