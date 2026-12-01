#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;

// Atomic — affine-sprite 2x upscale (alpha.63, item 17).
//
// Evaluates one affine sprite per output pixel at 2x intermediate res
// (480x320), the sprite analogue of the affine BG pass
// (affine-upscale-2x.frag): the GPU affine rasteriser the OAM export
// (item 26) enables. The core exports the raw inputs the software
// renderer already has — the raw OAM snapshot, the per-pixel winning
// sprite index, the per-scanline OAM generations, the game's VRAM and
// the per-scanline palette — and this shader replays the hardware's
// affine sprite fetch (software-obj.c: SPRITE_TRANSFORMED_LOOP) at
// sub-pixel screen positions, blending the four neighbouring texels
// in linear light (the Phase 2.4 rule).
//
// Inputs:
//   uScalefx    — the ScaleFX 2x OBJ texture (the pass-through: every
//                 pixel this shader does not re-evaluate is copied
//                 from here exactly). It is an FBO texture, written
//                 flipped once, so the fetch mirrors its row (see
//                 main); sampling it at (ox, oy) draws the
//                 pass-through upside down (alpha.65).
//   uLayer      — the 1x OBJ layer texture (colour RGB, flag byte in
//                 A). Only the parent pixel's flag byte is read.
//   uSpriteIndex — the winning sprite index, 240x160 R8UI (0-127 is
//                 the winning sprite's OAM index, 0xFF is none).
//   uOam        — the raw OAM snapshot, 1024 bytes as a 256x4 R8UI
//                 texture (byte-addressed).
//   uOamGen     — the per-scanline OAM generations, 160x1 R32UI.
//   uMeta       — the 160x144 metadata texture (36x160 RGBA8).
//   uVram       — the game's 96 KB VRAM as a 256x384 R8UI texture.
//   uPalette    — the per-scanline palette, 512x160 RGBA8 (one row
//                 per scanline; OBJ entries 256-511).
//   uLayerSize  — the 2x target size (480x320).
//
// The 2x target is an FBO output, flipped vertically like every other
// 2x target; the composite already accounts for that. The pass follows
// the affine BG pass exactly (same common.vert, same quad, same
// vTexCoord), so it runs after the OBJ layer's ScaleFX pass and writes
// the layer's 2x target 1-for-1.
//
// Coverage (the parent rule): a 2x pixel is re-evaluated only where
// its 1x parent was won by an affine sprite (the sprite-index plane
// names the winner). A 2x pixel just outside the 1x coverage that maps
// inside the sprite is not drawn — the host proof's E2 RMSE measures
// exactly what this rule costs, and it passes with the rule in place.
// A 2x pixel whose centre maps outside the sprite keeps the ScaleFX
// pixel (the proof's exploratory render writes black there; black
// would be a hole in the composite, the 1x colour is today's picture).
// Mosaic affine sprites fall back to the 1x plane in v1, as do
// scanlines whose OAM generation differs from scanline 0's (a
// mid-frame OAM rewrite — the snapshot is scanline 0's OAM).
// Non-affine sprites are untouched — same pixels as today.
//
// Two deliberate differences from the proof's exploratory render,
// both confined to pixels the proof's gate region excludes (the gate
// measures only fully-covered display pixels): out-of-range or
// transparent bilinear taps contribute nothing, their weight
// redistributed over the present taps (the affine BG shader's addTap
// rule) instead of blending as black.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uScalefx;
uniform sampler2D uLayer;
uniform usampler2D uSpriteIndex;
uniform usampler2D uOam;
uniform usampler2D uOamGen;
uniform sampler2D uMeta;
uniform usampler2D uVram;
uniform sampler2D uPalette;
uniform vec2 uLayerSize;

out vec4 FragColor;

// Flag-byte bits (the captured per-pixel flags; see composite.frag).
const int FB_COVERED = 0x80;
const int FB_MOSAIC = 0x40;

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

/** sRGB decode (EOTF): encoded -> linear light. Exact piecewise
 *  form; mirrors LinearLight.kt and affine-upscale-2x.frag. */
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

/** One OAM byte at byte address [addr] (0..1023). The OAM texture
 *  is 256 wide, so the address splits into (addr & 255, addr >> 8). */
int oamByte(int addr) {
    return int(texelFetch(uOam, ivec2(addr & 255, addr >> 8), 0).r);
}

int oamU16(int addr) {
    return oamByte(addr) | (oamByte(addr + 1) << 8);
}

int oamS16(int addr) {
    int v = oamU16(addr);
    return v >= 32768 ? v - 65536 : v;
}

/** One VRAM byte at byte address [addr] (0..98303). The VRAM
 *  texture is 256 wide, so the address splits into (addr & 255,
 *  addr >> 8). */
int vramByte(int addr) {
    return int(texelFetch(uVram, ivec2(addr & 255, addr >> 8), 0).r);
}

/** The sprite's size in texels from (shape, size), the hardware
 *  table (GBATEK). Shape 3 is prohibited — (0, 0). */
ivec2 spriteSize(int shape, int size) {
    if (shape == 0) {
        if (size == 0) return ivec2(8, 8);
        if (size == 1) return ivec2(16, 16);
        if (size == 2) return ivec2(32, 32);
        return ivec2(64, 64);
    }
    if (shape == 1) {
        if (size == 0) return ivec2(16, 8);
        if (size == 1) return ivec2(32, 8);
        if (size == 2) return ivec2(32, 16);
        return ivec2(64, 32);
    }
    if (shape == 2) {
        if (size == 0) return ivec2(8, 16);
        if (size == 1) return ivec2(8, 32);
        if (size == 2) return ivec2(16, 32);
        return ivec2(32, 64);
    }
    return ivec2(0, 0);
}

/**
 * The palette index of the texel at (tx, ty) in texels, or -1 when
 * out of range (a tap outside the sprite's tile area belongs to
 * another tile — never fetched). [charBase]/[maskLo]/[maskHi]/
 * [stride] are the sprite's fetch parameters (see main); the OBJ
 * tile area starts at VRAM+0x10000. Mirrors the core's
 * sprite-base fetch + LOAD_16 path and the proof's
 * fetch_texel.
 */
int fetchTexel(int tx, int ty, int charBase, int maskLo, int maskHi,
               int stride, bool color256) {
    int xBase;
    int yBase;
    int addr;
    int u16;
    if (color256) {
        xBase = (tx & ~7) * 8 + (tx & 6);
        yBase = (ty & ~7) * stride + (ty & 7) * 8 + maskHi;
        addr = (yBase + ((xBase + charBase) & maskLo)) & 0x7FFE;
        u16 = vramByte(0x10000 + addr) | (vramByte(0x10000 + addr + 1) << 8);
        return (u16 >> ((tx & 1) << 3)) & 0xFF;
    }
    xBase = (tx & ~7) * 4 + ((tx >> 1) & 2);
    yBase = (ty & ~7) * stride + (ty & 7) * 4 + maskHi;
    addr = (yBase + ((xBase + charBase) & maskLo)) & 0x7FFE;
    u16 = vramByte(0x10000 + addr) | (vramByte(0x10000 + addr + 1) << 8);
    return (u16 >> ((tx & 3) << 2)) & 0xF;
}

/**
 * Adds one neighbour texel's contribution to the running blend.
 * [texel] is the palette index offset (-1 = out of range, 0 =
 * transparent); [w] its bilinear weight. Absent/transparent
 * neighbours contribute nothing — their weight is redistributed
 * over the present neighbours by the renormalisation in main(),
 * not blended as black.
 */
void addTap(int tx, int ty, float w, int charBase, int maskLo,
            int maskHi, int stride, bool color256, int palBase,
            int wTex, int hTex, inout vec3 acc, inout float wsum) {
    if (w == 0.0) return;
    if (tx < 0 || tx >= wTex || ty < 0 || ty >= hTex) return;
    int texel = fetchTexel(tx, ty, charBase, maskLo, maskHi, stride, color256);
    if (texel <= 0) return;
    int palIndex = color256 ? 0x100 + texel : palBase + texel;
    vec3 c = texelFetch(uPalette, ivec2(palIndex, gY), 0).rgb;
    acc += w * srgbDecode(c);
    wsum += w;
}

void main() {
    int ox = int(floor(vTexCoord.x * uLayerSize.x));
    int oy = int(floor(vTexCoord.y * uLayerSize.y));
    int y = oy / 2;
    int px = ox / 2;
    gY = y;

    // The ScaleFX pixel: the pass-through for every pixel this
    // shader does not re-evaluate (copied exactly, colour + flags).
    // uScalefx is an FBO texture — the ScaleFX 2x output, written
    // flipped once by the downsample's flipV (layerScalefxSteps) —
    // so its memory row 0 is the picture's BOTTOM scanline, while
    // oy = 0 is the TOP. Sampling it at (ox, oy) reads the mirrored
    // scanline, and every pass-through pixel — the whole OBJ layer
    // except the re-evaluated affine sprites — draws upside down
    // (alpha.65: the kart and the HUD sprites, which are ordinary
    // non-affine sprites, drew mirrored; the affine tree itself was
    // correct). Mirror the row here. The re-evaluation below uses oy
    // only through y = oy / 2 (the 1x scanline, read from the
    // unflipped uploads) and is untouched by this.
    vec4 sfx = texelFetch(uScalefx,
                          ivec2(ox, int(uLayerSize.y) - 1 - oy), 0);

    // The 1x parent pixel's flag byte (row y = scanline y, the
    // layer texture is uploaded unflipped).
    vec4 parent = texelFetch(uLayer, ivec2(px, y), 0);
    int parentFlags = int(parent.a * 255.0 + 0.5);
    bool parentCovered = (parentFlags & FB_COVERED) != 0;
    if (!parentCovered) {
        FragColor = sfx;
        return;
    }

    // The 1x parent's winner (0xFF = no sprite won the pixel).
    int winner = int(texelFetch(uSpriteIndex, ivec2(px, y), 0).r);
    if (winner == 0xFF) {
        FragColor = sfx;
        return;
    }

    // Mid-frame OAM rewrite: a scanline whose generation differs
    // from scanline 0's was drawn from different OAM than the
    // snapshot holds — fall back to the 1x plane there.
    uint genY = texelFetch(uOamGen, ivec2(y, 0), 0).r;
    uint gen0 = texelFetch(uOamGen, ivec2(0, 0), 0).r;
    if (genY != gen0) {
        FragColor = sfx;
        return;
    }

    // The winner's attributes (three little-endian u16s).
    int a0 = oamU16(winner * 8);
    int a1 = oamU16(winner * 8 + 2);
    int a2 = oamU16(winner * 8 + 4);
    bool rotScale = ((a0 >> 8) & 1) != 0;
    bool doubleSize = ((a0 >> 9) & 1) != 0;
    int mode = (a0 >> 10) & 3;
    bool mosaic = ((a0 >> 12) & 1) != 0;
    bool color256 = ((a0 >> 13) & 1) != 0;
    int shape = (a0 >> 14) & 3;
    int size = (a1 >> 14) & 3;
    // Not affine, an OBJ-window sprite, or mosaic: the 1x plane
    // stands (v1). A disabled sprite cannot be a winner at all (the
    // core never stores one, and non-affine winners pass through
    // here) — the affine check covers it. OBJ-window winners cannot
    // occur either; the check is defence in depth.
    if (!rotScale || mode == 2 || mosaic) {
        FragColor = sfx;
        return;
    }
    ivec2 wh = spriteSize(shape, size);
    int w = wh.x;
    int h = wh.y;
    if (w == 0 || h == 0) {
        FragColor = sfx;
        return;
    }
    int totalW = doubleSize ? w * 2 : w;
    int totalH = doubleSize ? h * 2 : h;
    int cx = totalW / 2;
    int cy = totalH / 2;
    int sprXRaw = a1 & 0x1FF;
    int sprX = sprXRaw >= 256 ? sprXRaw - 512 : sprXRaw;
    int sprY = a0 & 0xFF;
    // Vertical wrap, as the core draws it: a sprite past the bottom
    // edge wraps to the top (see OamDecode.effectiveTop).
    int top = sprY > 160 ? sprY - 256 : sprY;
    int matIndex = (a1 >> 9) & 31;
    int tile = a2 & 0x3FF;
    int palette = (a2 >> 12) & 0xF;

    // The affine matrix: strided 8 bytes apart (GBAOAMMatrix pads
    // each int16 to 4) — a at group+6, b at +14, c at +22, d at +30.
    // A consecutive int16 read decodes garbage.
    int matBase = 0x06 + matIndex * 32;
    int ma = oamS16(matBase);
    int mb = oamS16(matBase + 8);
    int mc = oamS16(matBase + 16);
    int md = oamS16(matBase + 24);

    // DISPCNT bit 6 (offset 0 in the metadata): 1D OBJ mapping.
    bool mode1d = ((metaU16(0) >> 6) & 1) != 0;
    int align = (color256 && !mode1d) ? 1 : 0;
    int charBase = (tile & ~align) * 0x20;
    int maskLo = mode1d ? 0x7FFE : 0x3FE;
    int maskHi = mode1d ? 0 : (charBase & 0x7C00);
    int stride = mode1d ? (w >> (color256 ? 0 : 1)) : 0x80;
    int palBase = 0x100 + (palette << 4);

    // Screen position of this output pixel's sample (the
    // centre-aligned convention: (ox+0.5)/2 - 0.5), then the core's
    // forward map (the -1 in the initial accumulator cancels with
    // the loop's pre-increment, so the effective map has no -1).
    // Source point in texels (s8.8 / 256). The integer part is
    // taken AFTER the multiply-add, never before.
    float xs = float(ox) * 0.5 - 0.25;
    float ys = float(oy) * 0.5 - 0.25;
    float u = ((xs - float(sprX) - float(cx)) * float(ma) +
               (ys - float(top) - float(cy)) * float(mb)) / 256.0 +
              float(w) * 0.5;
    float v = ((xs - float(sprX) - float(cx)) * float(mc) +
               (ys - float(top) - float(cy)) * float(md)) / 256.0 +
              float(h) * 0.5;
    if (u < 0.0 || u >= float(w) || v < 0.0 || v >= float(h)) {
        FragColor = sfx;
        return;
    }

    // Bilinear: the four neighbouring texels, each fetched through
    // the tile path and palette-resolved from this scanline's
    // palette row (OBJ entries 256-511).
    int iu0 = int(floor(u));
    int iv0 = int(floor(v));
    float fu = u - float(iu0);
    float fv = v - float(iv0);
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    addTap(iu0, iv0, (1.0 - fu) * (1.0 - fv), charBase, maskLo, maskHi,
           stride, color256, palBase, w, h, acc, wsum);
    addTap(iu0 + 1, iv0, fu * (1.0 - fv), charBase, maskLo, maskHi,
           stride, color256, palBase, w, h, acc, wsum);
    addTap(iu0, iv0 + 1, (1.0 - fu) * fv, charBase, maskLo, maskHi,
           stride, color256, palBase, w, h, acc, wsum);
    addTap(iu0 + 1, iv0 + 1, fu * fv, charBase, maskLo, maskHi,
           stride, color256, palBase, w, h, acc, wsum);
    if (wsum == 0.0) {
        FragColor = sfx;
        return;
    }
    vec3 col = acc / wsum;
    FragColor = vec4(col, float(parentFlags) / 255.0);
}
