#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;

// Atomic — affine BG layer 2x upscale (Phase 2.5).
//
// Evaluates one affine BG layer (Mode 1 BG2, Mode 2 BG2/BG3) per
// output pixel at 2x intermediate res (480x320), the HD Mode 7
// analogue: the GPU affine rasteriser the plan calls for. The core
// exports the raw inputs the software renderer already has — the
// game's VRAM, the per-scanline palette, and the per-scanline
// transform + map geometry (bgCnt) — and this shader replays the
// hardware's affine fetch (DrawBackgroundMode2 / MODE_2_LOOP /
// MODE_2_NO_MOSAIC) at sub-pixel screen positions, blending the
// four neighbouring texels in linear light (the Phase 2.4 rule).
//
// Inputs:
//   uLayer      — the 1x layer texture (colour RGB, flag byte in A).
//                 Only the parent pixel's flag byte is read from it.
//   uMeta       — the 160x144 metadata texture (36x160 RGBA8).
//   uVram       — the game's 96 KB VRAM as a 256x384 R8UI texture.
//   uPalette    — the per-scanline palette, 512x160 RGBA8 (one row
//                 per scanline; BG entries 0-255).
//   uLayerIndex — (uniform int) the BG layer index: 2 or 3.
//   uLayerSize  — the 2x target size (480x320).
//
// The 2x target is an FBO output, flipped vertically like every
// other 2x target; the composite already accounts for that. The
// pass follows the MMPX pass exactly (same common.vert, same quad,
// same vTexCoord), so it replaces the MMPX pass 1-for-1 per layer
// and the FBO-pass count stays even (RCAS flipV=false).
//
// Coverage: a 2x pixel is covered iff its 1x parent pixel was
// stored (the parent's flag byte has COVERED set) AND its bilinear
// sample has at least one in-range, nonzero neighbour texel. The
// parent rule matters: the core stores a layer pixel only when no
// sprite already claimed that row pixel, so re-covering from the
// transform alone would invent a layer pixel the core never stored
// and change blend-target behaviour under sprites. Uncovered
// output is black (the composite ignores it, and black keeps the
// bilinear colour sample in the 2x target from bleeding bright).
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uLayer;
uniform sampler2D uMeta;
uniform usampler2D uVram;
uniform sampler2D uPalette;
uniform int uLayerIndex;
uniform vec2 uLayerSize;

out vec4 FragColor;

// Flag-byte bits (the captured per-pixel flags; see composite.frag).
const int FB_COVERED = 0x80;

// The scanline this fragment rasterises (0-159), set in main().
int gY;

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

/**
 * The palette index of the texel at (tx, ty) in texels, or -1 when
 * out of range with wrapping off. [mapTexels] is the map edge in
 * texels; [mapWidthTiles] the map edge in tiles. Wrap is a
 * floor-mod per neighbour (the map is periodic); without wrap an
 * out-of-range neighbour is absent, not black.
 */
int fetchIndex(int tx, int ty, int charBase, int screenBase,
               int mapWidthTiles, int mapTexels, bool overflow) {
    int x = tx;
    int y = ty;
    if (overflow) {
        x = tx % mapTexels;
        if (x < 0) x += mapTexels;
        y = ty % mapTexels;
        if (y < 0) y += mapTexels;
    } else if (tx < 0 || tx >= mapTexels || ty < 0 || ty >= mapTexels) {
        return -1;
    }
    int mapIndex = (x >> 3) + (y >> 3) * mapWidthTiles;
    int mapData = vramByte(screenBase + mapIndex);
    int tileOff = (mapData << 6) + ((y & 7) << 3) + (x & 7);
    return vramByte(charBase + tileOff);
}

/**
 * Adds one neighbour texel's contribution to the running blend.
 * [idx] is the palette index (-1 = absent, 0 = transparent);
 * [w] its bilinear weight. Absent/transparent neighbours
 * contribute nothing — their weight is redistributed over the
 * present neighbours by the renormalisation in main(), not
 * blended as black.
 */
void addTap(int idx, float w, inout vec3 acc, inout float wsum) {
    if (idx <= 0 || w == 0.0) return;
    vec3 c = texelFetch(uPalette, ivec2(idx, gY), 0).rgb;
    acc += w * srgbDecode(c);
    wsum += w;
}

void main() {
    int ox = int(floor(vTexCoord.x * uLayerSize.x));
    int oy = int(floor(vTexCoord.y * uLayerSize.y));
    int y = oy / 2;
    int px = ox / 2;
    gY = y;
    int ai = uLayerIndex - 2;

    // The 1x parent pixel's flag byte (row y = scanline y, the
    // layer texture is uploaded unflipped).
    vec4 parent = texelFetch(uLayer, ivec2(px, y), 0);
    int parentFlags = int(parent.a * 255.0 + 0.5);
    bool parentCovered = (parentFlags & FB_COVERED) != 0;

    // Per-scanline transform + map geometry from the metadata.
    int bgCnt = metaU16(132 + 2 * ai);
    int sx = metaS32(28 + 4 * ai);
    int sy = metaS32(36 + 4 * ai);
    int pa = metaS16(60 + 2 * ai);
    int pb = metaS16(64 + 2 * ai);
    int pc = metaS16(68 + 2 * ai);
    int pd = metaS16(72 + 2 * ai);
    int mosaicReg = metaU16(10);

    int charBase = ((bgCnt >> 2) & 3) << 14;
    int screenBase = ((bgCnt >> 8) & 31) << 11;
    bool overflow = ((bgCnt >> 13) & 1) != 0;
    int size = (bgCnt >> 14) & 3;
    int mapTexels = 128 << size;
    int mapWidthTiles = 16 << size;

    // Screen position of this output pixel's sample (the
    // centre-aligned convention: (ox+0.5)/2 - 0.5), then mosaic
    // quantisation to the block origin when this layer has mosaic
    // on. With H=1 the hardware fetches every pixel, so the
    // sub-pixel position is used, not the pixel index.
    float xs = float(ox) * 0.5 - 0.25;
    bool mosaicOn = ((bgCnt >> 6) & 1) != 0;
    float qx = xs;
    if (mosaicOn) {
        int mosaicH = (mosaicReg & 15) + 1;
        if (mosaicH > 1) {
            qx = floor((xs + 0.5) / float(mosaicH)) * float(mosaicH);
        }
    }
    // Source point in texels (s8.8 / 256). The integer part is taken
    // AFTER the multiply-add, never before.
    float u = (float(sx) + qx * float(pa)) / 256.0;
    float v = (float(sy) + qx * float(pc)) / 256.0;
    if (mosaicOn) {
        int mosaicV = ((mosaicReg >> 4) & 15) + 1;
        if (mosaicV > 1) {
            float m = float(y % mosaicV);
            u -= m * float(pb) / 256.0;
            v -= m * float(pd) / 256.0;
        }
    }

    // Bilinear: the four neighbouring texels, each fetched through
    // the map/tile path and palette-resolved from this scanline's
    // palette row.
    int iu0 = int(floor(u));
    int iv0 = int(floor(v));
    float fu = u - float(iu0);
    float fv = v - float(iv0);
    int i00 = fetchIndex(iu0, iv0, charBase, screenBase,
        mapWidthTiles, mapTexels, overflow);
    int i10 = fetchIndex(iu0 + 1, iv0, charBase, screenBase,
        mapWidthTiles, mapTexels, overflow);
    int i01 = fetchIndex(iu0, iv0 + 1, charBase, screenBase,
        mapWidthTiles, mapTexels, overflow);
    int i11 = fetchIndex(iu0 + 1, iv0 + 1, charBase, screenBase,
        mapWidthTiles, mapTexels, overflow);
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    addTap(i00, (1.0 - fu) * (1.0 - fv), acc, wsum);
    addTap(i10, fu * (1.0 - fv), acc, wsum);
    addTap(i01, (1.0 - fu) * fv, acc, wsum);
    addTap(i11, fu * fv, acc, wsum);

    bool covered = parentCovered && wsum > 0.0;
    int flags = parentFlags & 127;
    if (covered) flags |= FB_COVERED;
    vec3 col = covered ? acc / wsum : vec3(0.0);
    FragColor = vec4(col, float(flags) / 255.0);
}
