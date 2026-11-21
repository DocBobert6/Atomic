#version 300 es
precision highp float;
precision highp int;

// Atomic — per-layer composite (Phase 2.1).
//
// Composites the five captured layers (BG0-3, OBJ) once, at the
// output (internal game-area) resolution, in float. A literal port
// of CompositeRules.kt (and the host oracle), which is itself a
// literal port of mGBA 0.11.0's software-renderer composite rules
// (video-software.c, software-private.h, software-obj.c). The
// integer mColorMix5Bit / _brighten / _darken are approximated in
// float here (linear mix per channel; the fade in sRGB space since
// alpha.62 — the hardware fades the encoded value, see fadeF);
// the result is within a few LSB of the core's integer composite —
// the device A/B is the gate, not bit-exactness.
//
// Inputs: five 2x layer textures (colour in RGB, the core's flag
// byte in A, normalised) and one metadata texture (RGBA8, 36 texels
// wide x 160 rows = the 144-byte AtomicScanlineMeta per scanline).
//
// Phase 2.4: the layer colours arrive in LINEAR light (the 2x
// shader decodes the selected palette colour at output), so the
// hardware bilinear resample and every blend/fade in this shader
// happen in linear light, and the output is encoded back to sRGB
// at the end. The word tiebreaker (rgb565Of) encodes first, so
// priority/word comparisons stay mGBA-compatible. The flags stay
// nearest (texelFetch) and the 2.7 UV snap is untouched — the snap
// is a UV offset, the linear change is a colour-space transform,
// and the host proof (verify-alpha14/palette_proof.py E5) shows E
// still collapses to 0.000000000 in linear light.
//
// Orientation: the layer textures are FBO outputs of the upscale
// pass, so they are flipped vertically (v=0 is scanline 159). The
// fragment at v samples scanline y = 159 - floor(v * 160), and the
// metadata row y is read for that scanline. The metadata texture
// itself is uploaded directly (row y = scanline y), read with
// texelFetch. The composite's output (the game-area FBO) is
// un-flipped again after this even-numbered FBO pass, so the final
// RCAS pass needs no flip.
// SPDX-License-Identifier: GPL-3.0-or-later

in vec2 vTexCoord;

uniform sampler2D uLayer0;
uniform sampler2D uLayer1;
uniform sampler2D uLayer2;
uniform sampler2D uLayer3;
uniform sampler2D uLayer4;
// Phase 2.6: the 1x layer textures (the core's baked layers),
// for the mosaic branch — bound on texture units 6-10.
uniform sampler2D uSrc0;
uniform sampler2D uSrc1;
uniform sampler2D uSrc2;
uniform sampler2D uSrc3;
uniform sampler2D uSrc4;
uniform sampler2D uMeta;
uniform vec2 uLayerSize; // 2x layer size, e.g. 480x320
uniform vec2 uTargetSize; // composite target size, e.g. 1620x1080
// Alpha.44 (shape b): 1 = sample the layer colours point
// (texelFetch at the 2x texel) instead of bilinearly — the
// composite runs at the 2x grid and the JINC2 resample pass
// does the only resample, to the game area. 0 = the shipped
// bilinear sample (the composite resamples to the game area
// itself). The 2.7 phase snap is inert under point sampling:
// it only moves a bilinear sample's UV, and texelFetch ignores
// the UV — at 1:1 there is no fractional resample to de-shimmer
// here (see INSPECTION.md: scroll shimmer in the JINC2 pass is
// an open device-gate question).
uniform int uPointSample;
// Alpha.44 (shape b): 1 = output linear light (the JINC2
// resample pass encodes to sRGB, and RCAS expects sRGB); 0 =
// encode here, as before. The priority/word logic is
// unaffected — rgb565Of already encodes for the comparison.
uniform int uLinearOutput;

out vec4 FragColor;

// Flag-word bits (the mGBA row format), as in CompositeRules.kt.
const uint FLAG_UNWRITTEN    = 0xFC000000u;
const uint FLAG_PRIORITY      = 0xC0000000u;
const uint FLAG_IS_BACKGROUND = 0x08000000u;
const uint FLAG_REBLEND       = 0x04000000u;
const uint FLAG_TARGET_1      = 0x02000000u;
const uint FLAG_TARGET_2      = 0x01000000u;
const uint FLAG_OBJWIN        = 0x01000000u;

// Flag-byte bits (the captured per-pixel flags).
const int FB_COVERED   = 0x80;
const int FB_MOSAIC    = 0x40; // Phase 2.6: OBJ mosaic flag bit.
const int FB_REBLEND   = 0x20;
const int FB_SEMITRANS = 0x10;
const int FB_TARGET_2  = 0x08;
const int FB_TARGET_1  = 0x04;

const int BLEND_NONE     = 0;
const int BLEND_ALPHA    = 1;
const int BLEND_BRIGHTEN = 2;
const int BLEND_DARKEN   = 3;

// The scanline this fragment composites (0-159), set in main().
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

/** RGB565 (as an int) to normalised float, the same expansion the
 *  bridge uses (r5<<3|r5>>2, g6<<2|g6>>4, b5<<3|b5>>2). */
vec3 rgb565ToFloat(int c) {
    int r5 = (c >> 11) & 31;
    int g6 = (c >> 5) & 63;
    int b5 = c & 31;
    return vec3(
        float((r5 << 3) | (r5 >> 2)),
        float((g6 << 2) | (g6 >> 4)),
        float((b5 << 3) | (b5 >> 2))) / 255.0;
}

/** sRGB decode (EOTF): encoded -> linear light. Exact piecewise
 *  form; mirrors LinearLight.kt and layer-upscale-2x.frag. */
vec3 srgbDecode(vec3 c) {
    return vec3(
        c.r <= 0.04045 ? c.r / 12.92 : pow((c.r + 0.055) / 1.055, 2.4),
        c.g <= 0.04045 ? c.g / 12.92 : pow((c.g + 0.055) / 1.055, 2.4),
        c.b <= 0.04045 ? c.b / 12.92 : pow((c.b + 0.055) / 1.055, 2.4));
}

/** sRGB encode (inverse EOTF): linear light -> encoded. Exact
 *  piecewise form; mirrors LinearLight.kt. */
vec3 srgbEncode(vec3 c) {
    return vec3(
        c.r <= 0.0031308 ? 12.92 * c.r : 1.055 * pow(c.r, 1.0 / 2.4) - 0.055,
        c.g <= 0.0031308 ? 12.92 * c.g : 1.055 * pow(c.g, 1.0 / 2.4) - 0.055,
        c.b <= 0.0031308 ? 12.92 * c.b : 1.055 * pow(c.b, 1.0 / 2.4) - 0.055);
}

/** Quantise a LINEAR-light colour back to RGB565, for the word
 *  comparison's low 16 bits (a tiebreaker when priority, index and
 *  flags are all equal). The colour is encoded to sRGB first, so
 *  the word matches mGBA's integer comparison on the encoded
 *  colour — the row words are the one place in this shader where
 *  the colour must be the gamma-space value, not the linear one. */
uint rgb565Of(vec3 linearColour) {
    vec3 c = srgbEncode(linearColour);
    int r5 = int(clamp(c.r, 0.0, 1.0) * 31.0 + 0.5);
    int g6 = int(clamp(c.g, 0.0, 1.0) * 63.0 + 0.5);
    int b5 = int(clamp(c.b, 0.0, 1.0) * 31.0 + 0.5);
    return uint((r5 << 11) | (g6 << 5) | b5);
}

/** Float mix5: (a*wa + b*wb)/16 per channel. Phase 2.4: the inputs
 *  are linear-light colours, so the blend is a linear-light blend;
 *  the weights are the hardware EVA/EVB values, unchanged. */
vec3 mix5f(float wa, vec3 a, float wb, vec3 b) {
    return (a * wa + b * wb) / 16.0;
}

vec3 brightenF(vec3 c, int y) {
    float f = float(y) / 16.0;
    return c + (vec3(1.0) - c) * f;
}

vec3 darkenF(vec3 c, int y) {
    float f = float(y) / 16.0;
    return c * (1.0 - f);
}

// Alpha.62 — integer-fade fidelity: the hardware fades the
// sRGB/RGB565 value (mGBA's integer _brighten/_darken operate on
// the 5-bit channels), and the faded value is then decoded to
// linear. Fading in linear light (as before) over-brightens fades:
// the host proof (verify-alpha14/palette_proof.py E3b) measures
// integer fade vs linear-light fade at mean 23.53 LSB, max 77 LSB
// over 540 samples. So fadeF encodes to sRGB, fades there with the
// unchanged brightenF/darkenF shape, and decodes back. All five
// fade sites (backdrop, sprite variant, BG variant, postprocess
// (a) backdrop, postprocess (b) row) go through fadeF, so this one
// change fixes them all. Non-fade frames are untouched, and the
// alpha blend (mix5f) is deliberately unchanged — fades only.
vec3 fadeF(vec3 c, int effect, int y) {
    if (effect == BLEND_BRIGHTEN) return srgbDecode(brightenF(srgbEncode(c), y));
    if (effect == BLEND_DARKEN) return srgbDecode(darkenF(srgbEncode(c), y));
    return c;
}

// Phase 2.7: scroll-phase de-shimmer. The reference implementation
// is ScrollPhase.kt; the host proof (verify-alpha10/shimmer_proof.py)
// proves the formula and the signs.
//
// The composite's fractional bilinear resample (3.375x at 1080p,
// 6.75x at 4K) is the shimmer source: one GBA px of scroll moves
// content by a non-integer number of output px, so a tile feature
// cycles through different bilinear weights frame to frame. Snapping
// each text BG layer's colour sample to the layer's tile-space phase
// (from that scanline's bgHofs/bgVofs) makes the resampled frames
// exact integer translates of each other, so the phase — and the
// brightness — stops cycling. Anchored at h=0, so tile-aligned scroll
// is bit-identical to today; only off-phase scroll moves, by
// < 1 output px. Flags stay unshifted (texelFetch in main); OBJ is
// never snapped.
//
// Signs (host proof, unique 1080p winners): u is sampled at
// (u - dx) and v at (v + dy) — OPPOSITE signs, because v increases
// upward on screen in texture space (layer textures are FBO outputs,
// v=0 is scanline 159) while u increases rightward.
const float PHASE_SIGN_X = -1.0;
const float PHASE_SIGN_Y = 1.0;

/** Phase offset for one scroll value, in output px (plan §3). */
float phaseDeltaOut(int scroll, float s) {
    float phi = fract((-2.0 * float(scroll % 8) + 0.5) * s - 0.5);
    float phi0 = fract(0.5 * s - 0.5);
    return fract(phi0 - phi);
}

/** One layer's colour sample: bilinear at [uv] normally, the
 *  exact 2x texel under alpha.44 point sampling. */
vec3 layerColor(sampler2D tex, vec2 uv, ivec2 texel) {
    if (uPointSample != 0) return texelFetch(tex, texel, 0).rgb;
    return texture(tex, uv).rgb;
}

/** Snapped colour-sample UV for BG layer [layer] (0..3) on this
 *  fragment's scanline (gY). [sScale] is the composite scale in
 *  2x-texels -> output px (uTargetSize / uLayerSize). */
vec2 snappedLayerUV(vec2 baseUV, int layer, vec2 sScale) {
    float dx = phaseDeltaOut(metaU16(44 + 2 * layer), sScale.x) / sScale.x;
    float dy = phaseDeltaOut(metaU16(52 + 2 * layer), sScale.y) / sScale.y;
    return baseUV + vec2(PHASE_SIGN_X * dx / uLayerSize.x,
                         PHASE_SIGN_Y * dy / uLayerSize.y);
}

// Row state (the current row word + its float colour).
uint gRowWord;
vec3 gRowColor;

bool blendEnabled(int ctrl) {
    return (ctrl & 0x20) != 0;
}

int segmentOf(int x) {
    // The first of the nWindows segments whose end is past x;
    // otherwise the last segment (or 0 when there are none).
    int n = metaByte(80);
    for (int w = 0; w < 5; w++) {
        if (w >= n) break;
        if (x < metaByte(90 + w)) return w;
    }
    return max(n - 1, 0);
}

int objwinBit(int x) {
    int byteVal = metaByte(102 + (x >> 3));
    return (byteVal >> (x & 7)) & 1;
}

int effectiveControl(int x, int seg) {
    if (objwinBit(x) != 0) return metaByte(101);
    return metaByte(95 + seg);
}

bool objEnabled(int ctrl) {
    return (ctrl & 0x10) != 0;
}

// The four _composite* helpers, operating on the row globals.
// Each takes the new pixel's word and float colour; the colour
// argument is the pre-blend (unfaded) colour, already faded by
// the variant rule before the call when applicable.
void compBlendObjwin(uint word, vec3 col, float eva, float evb) {
    if (word >= gRowWord) {
        if ((gRowWord & FLAG_TARGET_1) != 0u && (word & FLAG_TARGET_2) != 0u) {
            gRowColor = mix5f(eva, gRowColor, evb, col);
            gRowWord = rgb565Of(gRowColor);
        } else {
            gRowWord = gRowWord & (0x00FFFFFFu | FLAG_REBLEND | FLAG_OBJWIN);
            // Colour unchanged (the current row colour stands).
        }
    } else {
        gRowWord = (word & ~FLAG_TARGET_2) | (gRowWord & FLAG_OBJWIN);
        gRowColor = col;
    }
}

void compBlendNoobjwin(uint word, vec3 col, float eva, float evb) {
    if (word >= gRowWord) {
        if ((gRowWord & FLAG_TARGET_1) != 0u && (word & FLAG_TARGET_2) != 0u) {
            gRowColor = mix5f(eva, gRowColor, evb, col);
            gRowWord = rgb565Of(gRowColor);
        } else {
            gRowWord = gRowWord & (0x00FFFFFFu | FLAG_REBLEND | FLAG_OBJWIN);
        }
    } else {
        gRowWord = word & ~FLAG_TARGET_2;
        gRowColor = col;
    }
}

void compNoblendObjwin(uint word, vec3 col) {
    if (word < gRowWord) {
        gRowWord = word | (gRowWord & FLAG_OBJWIN);
        gRowColor = col;
    } else {
        gRowWord = gRowWord & (0x00FFFFFFu | FLAG_REBLEND | FLAG_OBJWIN);
    }
}

void compNoblendNoobjwin(uint word, vec3 col) {
    if (word >= gRowWord) {
        gRowWord = gRowWord & (0x00FFFFFFu | FLAG_REBLEND | FLAG_OBJWIN);
    } else {
        // The new pixel wins outright (its word is the row now).
        gRowWord = word;
        gRowColor = col;
    }
}

void main() {
    // Game coordinates for this output pixel.
    int x = int(clamp(floor(vTexCoord.x * 240.0), 0.0, 239.0));
    gY = int(clamp(159.0 - floor(vTexCoord.y * 160.0), 0.0, 159.0));

    int dispcnt = metaU16(0);
    int bldcnt = metaU16(2);
    int bldalpha = metaU16(4);
    int bldy = metaU16(6);
    int backdrop565 = metaU16(8);
    int mode = dispcnt & 7;
    int blendEffect = metaByte(76);
    int forceTarget1 = metaByte(77);
    int forcedBlank = metaByte(78);
    int slow = (dispcnt >> 15) & 1;
    int seg = segmentOf(x);

    if (forcedBlank != 0) {
        vec3 blank = rgb565ToFloat(0xFFDF);
        FragColor = vec4(uLinearOutput != 0 ? srgbDecode(blank) : blank, 1.0);
        return;
    }

    float eva = float(bldalpha & 0xFF);
    float evb = float((bldalpha >> 8) & 0xFF);
    int evy = bldy & 0x1F;
    int target1Bd = (bldcnt >> 5) & 1;
    int target2Bd = (bldcnt >> 13) & 1;
    int target1Obj = (bldcnt >> 4) & 1;

    // Backdrop word for this segment (faded when target1Bd and
    // the effect is brighten/darken and the window blends).
    // Phase 2.4: the backdrop is decoded to linear light here, so
    // its fade and its blends happen in linear light like the
    // layers'; rgb565Of encodes it back for the word.
    vec3 bd = srgbDecode(rgb565ToFloat(backdrop565));
    if (target1Bd != 0 && (blendEffect == BLEND_BRIGHTEN || blendEffect == BLEND_DARKEN) &&
        blendEnabled(metaByte(95 + seg))) {
        bd = fadeF(bd, blendEffect, evy);
    }
    gRowWord = FLAG_UNWRITTEN | FLAG_PRIORITY | FLAG_IS_BACKGROUND | rgb565Of(bd);
    if (objwinBit(x) != 0) gRowWord = gRowWord | FLAG_OBJWIN;
    gRowColor = bd;

    // Sample the five layers: colour linear, flags nearest.
    // Phase 2.7: each text BG layer's colour sample is snapped to
    // the layer's tile-space phase (see ScrollPhase.kt). The snap is
    // gated per fragment on the mode and that layer's mosaic-enable
    // bit (plan §4: mode 0 -> BG0-3, mode 1 -> BG0/BG1, modes 2-5 ->
    // none; a mosaic'd layer does not snap, a mosaic-free layer on
    // the same scanline keeps snapping — Phase 2.6).
    // OBJ keeps the unshifted sample. Flags stay unshifted
    // (texelFetch below) — they are per-texel rule bits.
    // Phase 2.6: mosaic re-applied at output resolution. The
    // MOSAIC register (metadata offset 10) gives the sizes: BG
    // H/V from bits 0-3/4-7, OBJ H/V from bits 8-11/12-15, each
    // +1; the per-BG enable byte is metadata offset 136 (bit i =
    // BGCNT[i] bit 6). The core baked each mosaic block's origin
    // texel into the 1x layer texture, so a mosaic'd BG layer
    // samples the 1x texture at the block origin (nearest) instead
    // of the 2x texture: every output pixel in a block gets the
    // exact hardware colour and the block edge is a single
    // output-pixel step. The 1x colours are sRGB-encoded (the
    // core's baked RGB565), so the sample is decoded to linear
    // light like the 2x path's. The snap gate is per-layer now
    // (ScrollPhase.kt): a mosaic'd layer stops snapping, a
    // mosaic-free layer on the same scanline keeps snapping — the
    // snap only feeds the 2x path, so it is skipped exactly for
    // the layers taking the mosaic branch. The 1x textures are
    // uploaded every layer frame before the upscale passes and are
    // never a render target in the same frame, so there is no
    // feedback loop. OBJ uses the same 1x sample behind the
    // equality guard (see below).
    int mosaicReg = metaU16(10);
    int enable = metaByte(136);
    int bgMh = (mosaicReg & 15) + 1;
    int bgMv = ((mosaicReg >> 4) & 15) + 1;
    int objMh = ((mosaicReg >> 8) & 15) + 1;
    int objMv = ((mosaicReg >> 12) & 15) + 1;
    // Block origin for this fragment's game pixel (x, gY). With
    // size 1 the quantisation is the identity, so engaging on the
    // enable bit alone is safe.
    int xq = (x / bgMh) * bgMh;
    int yq = gY - (gY % bgMv);
    int oxq = (x / objMh) * objMh;
    int oyq = gY - (gY % objMv);
    ivec2 texel = ivec2(
        int(clamp(floor(vTexCoord.x * uLayerSize.x), 0.0, uLayerSize.x - 1.0)),
        int(clamp(floor(vTexCoord.y * uLayerSize.y), 0.0, uLayerSize.y - 1.0)));
    vec2 sScale = uTargetSize / uLayerSize;
    vec2 uv0 = vTexCoord;
    vec2 uv1 = vTexCoord;
    vec2 uv2 = vTexCoord;
    vec2 uv3 = vTexCoord;
    if (mode == 0 || mode == 1) {
        if ((enable & 1) == 0) uv0 = snappedLayerUV(vTexCoord, 0, sScale);
        if ((enable & 2) == 0) uv1 = snappedLayerUV(vTexCoord, 1, sScale);
        if (mode == 0) {
            if ((enable & 4) == 0) uv2 = snappedLayerUV(vTexCoord, 2, sScale);
            if ((enable & 8) == 0) uv3 = snappedLayerUV(vTexCoord, 3, sScale);
        }
    }
    vec3 col0;
    vec3 col1;
    vec3 col2;
    vec3 col3;
    vec3 col4;
    int fl0;
    int fl1;
    int fl2;
    int fl3;
    int fl4;
    if ((enable & 1) != 0) {
        vec4 s0 = texelFetch(uSrc0, ivec2(xq, yq), 0);
        col0 = srgbDecode(s0.rgb);
        fl0 = int(s0.a * 255.0 + 0.5);
    } else {
        col0 = layerColor(uLayer0, uv0, texel);
        fl0 = int(texelFetch(uLayer0, texel, 0).a * 255.0 + 0.5);
    }
    if ((enable & 2) != 0) {
        vec4 s1 = texelFetch(uSrc1, ivec2(xq, yq), 0);
        col1 = srgbDecode(s1.rgb);
        fl1 = int(s1.a * 255.0 + 0.5);
    } else {
        col1 = layerColor(uLayer1, uv1, texel);
        fl1 = int(texelFetch(uLayer1, texel, 0).a * 255.0 + 0.5);
    }
    if ((enable & 4) != 0) {
        vec4 s2 = texelFetch(uSrc2, ivec2(xq, yq), 0);
        col2 = srgbDecode(s2.rgb);
        fl2 = int(s2.a * 255.0 + 0.5);
    } else {
        col2 = layerColor(uLayer2, uv2, texel);
        fl2 = int(texelFetch(uLayer2, texel, 0).a * 255.0 + 0.5);
    }
    if ((enable & 8) != 0) {
        vec4 s3 = texelFetch(uSrc3, ivec2(xq, yq), 0);
        col3 = srgbDecode(s3.rgb);
        fl3 = int(s3.a * 255.0 + 0.5);
    } else {
        col3 = layerColor(uLayer3, uv3, texel);
        fl3 = int(texelFetch(uLayer3, texel, 0).a * 255.0 + 0.5);
    }
    // OBJ: read the 1x texel at (x, gY) first. If its mosaic bit
    // is set and the OBJ mosaic size is > 1, remap to the block
    // origin and use the remapped texel ONLY if it equals the
    // un-remapped texel on the full RGBA value (the equality guard
    // — the OBJ layer is a composite of sprites, so a block origin
    // can belong to a different sprite, or to no sprite at all).
    // Otherwise the 2x path, as today.
    vec4 objSrc = texelFetch(uSrc4, ivec2(x, gY), 0);
    int fl4src = int(objSrc.a * 255.0 + 0.5);
    col4 = layerColor(uLayer4, vTexCoord, texel);
    fl4 = int(texelFetch(uLayer4, texel, 0).a * 255.0 + 0.5);
    if ((fl4src & FB_MOSAIC) != 0 && (objMh > 1 || objMv > 1)) {
        vec4 objRemap = texelFetch(uSrc4, ivec2(oxq, oyq), 0);
        if (objRemap == objSrc) {
            col4 = srgbDecode(objRemap.rgb);
            fl4 = int(objRemap.a * 255.0 + 0.5);
        }
    }
    vec3 cols[5] = vec3[5](col0, col1, col2, col3, col4);
    int fls[5] = int[5](fl0, fl1, fl2, fl3, fl4);

    int winCtrl = metaByte(95 + seg);
    int objwinCtrl = metaByte(101);
    int effCtrl = effectiveControl(x, seg);

    // Priority loop: for each priority, the sprite, then BG0-3.
    for (int p = 0; p < 4; p++) {
        // Sprite.
        int ofl = fls[4];
        if ((ofl & FB_COVERED) != 0 && (ofl & 3) == p && objEnabled(effCtrl)) {
            vec3 col = cols[4];
            // spriteVariant: faded when the variant rule holds.
            if ((blendEffect == BLEND_BRIGHTEN || blendEffect == BLEND_DARKEN) &&
                target1Obj != 0 && blendEnabled(winCtrl)) {
                bool semi = (ofl & FB_SEMITRANS) != 0;
                bool slowSprite = slow != 0 &&
                    (blendEnabled(objwinCtrl) || blendEnabled(winCtrl));
                bool entered = semi || slowSprite;
                bool variant = true;
                if (entered) {
                    bool target2 = target2Bd != 0;
                    if (!target2) {
                        for (int i = 0; i < 4; i++) {
                            if (((bldcnt >> (8 + i)) & 1) != 0 && metaByte(86 + i) != 0) {
                                target2 = true;
                            }
                        }
                    }
                    if (target2) variant = false;
                }
                if (variant) col = fadeF(col, blendEffect, evy);
            }
            uint word = (uint(p) << 30) | rgb565Of(col);
            if ((ofl & FB_TARGET_1) != 0) word = word | FLAG_TARGET_1;
            if ((ofl & FB_TARGET_2) != 0) word = word | FLAG_TARGET_2;
            if ((ofl & FB_REBLEND) != 0) word = word | FLAG_REBLEND;
            if (slow != 0) {
                compBlendObjwin(word, col, eva, evb);
            } else {
                compBlendNoobjwin(word, col, eva, evb);
            }
        }
        // Backgrounds.
        for (int i = 0; i < 4; i++) {
            int bfl = fls[i];
            if ((bfl & FB_COVERED) == 0) continue;
            if (metaByte(82 + i) != p) continue;
            vec3 col = cols[i];
            // bgVariant: faded when the variant rule holds.
            if ((blendEffect == BLEND_BRIGHTEN || blendEffect == BLEND_DARKEN) &&
                ((bldcnt >> i) & 1) != 0) {
                bool variant = false;
                if (i == 2 && (mode == 3 || mode == 5)) {
                    variant = blendEnabled(winCtrl);
                } else if (slow != 0 && objwinBit(x) != 0) {
                    variant = blendEnabled(objwinCtrl);
                } else {
                    variant = blendEnabled(winCtrl);
                }
                if (variant) col = fadeF(col, blendEffect, evy);
            }
            uint word = (uint(p) << 30) | (uint(i) << 28) |
                FLAG_IS_BACKGROUND | rgb565Of(col);
            if ((bfl & FB_TARGET_1) != 0) word = word | FLAG_TARGET_1;
            if ((bfl & FB_TARGET_2) != 0) word = word | FLAG_TARGET_2;
            // bgComposite: (blend, objwin).
            bool blend = false;
            bool objwin = false;
            if (i == 2 && (mode == 3 || mode == 5)) {
                blend = true; objwin = true;
            } else if (i == 2 && mode == 4) {
                blend = true; objwin = slow != 0;
            } else {
                blend = (bfl & FB_TARGET_2) != 0; objwin = slow != 0;
            }
            if (blend && objwin) {
                compBlendObjwin(word, col, eva, evb);
            } else if (blend) {
                compBlendNoobjwin(word, col, eva, evb);
            } else if (objwin) {
                compNoblendObjwin(word, col);
            } else {
                compNoblendNoobjwin(word, col);
            }
        }
    }

    // PostprocessBuffer (a): surviving TARGET_1 pixels blend with
    // the backdrop when target2Bd.
    bool anyBgTarget1 = false;
    for (int i = 0; i < 4; i++) {
        if (((bldcnt >> i) & 1) != 0) anyBgTarget1 = true;
    }
    if ((forceTarget1 != 0 || anyBgTarget1) && target2Bd != 0) {
        vec3 bdA = srgbDecode(rgb565ToFloat(backdrop565));
        if (target1Bd != 0 && (blendEffect == BLEND_BRIGHTEN || blendEffect == BLEND_DARKEN) &&
            blendEnabled(winCtrl)) {
            bdA = fadeF(bdA, blendEffect, evy);
        }
        if ((gRowWord & FLAG_TARGET_1) != 0u) {
            gRowColor = mix5f(evb, bdA, eva, gRowColor);
            gRowWord = rgb565Of(gRowColor);
        }
    }

    // PostprocessBuffer (b): forceTarget1 brighten/darken pass.
    if (forceTarget1 != 0 &&
        (blendEffect == BLEND_BRIGHTEN || blendEffect == BLEND_DARKEN)) {
        uint mask = FLAG_REBLEND | FLAG_IS_BACKGROUND;
        uint match = FLAG_REBLEND;
        bool objBlend = blendEnabled(objwinCtrl);
        bool winBlend = blendEnabled(winCtrl);
        bool skip = false;
        if (slow != 0 && objBlend != winBlend) {
            mask = mask | FLAG_OBJWIN;
            if (objBlend) match = match | FLAG_OBJWIN;
        } else if (!winBlend) {
            skip = true;
        }
        if (!skip && (gRowWord & mask) == match) {
            gRowColor = fadeF(gRowColor, blendEffect, evy);
            gRowWord = rgb565Of(gRowColor);
        }
    }

    // Phase 2.4: gRowColor is linear light; encode it back to sRGB
    // for the game target (which holds sRGB exactly as before, so
    // RCAS is untouched) — unless alpha.44 asked for linear
    // output, in which case the JINC2 resample pass encodes it.
    // The forced-blank early return above still returns the
    // encoded white directly (or the linear white, in linear mode).
    FragColor = vec4(uLinearOutput != 0 ? gRowColor : srgbEncode(gRowColor), 1.0);
}
