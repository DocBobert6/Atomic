package app.atomic

import kotlin.math.floor

// Atomic — affine-sprite 2x evaluation (alpha.63, item 17; pure Kotlin).
//
// CPU mirror of the GPU shader (oam-affine-upscale-2x.frag): per-output-
// pixel evaluation of one affine sprite at 2x (480x320), bilinear fetch
// in linear light. The shader and this file implement the same
// arithmetic from the same sources — the core's software renderer
// (software-obj.c: SPRITE_TRANSFORMED_LOOP) and the host proof's
// render_sprite_affine (verify-alpha63/sprite_proof.py) — so the unit
// tests here assert the exact values the proof proves.
//
// Two deliberate differences from the proof's exploratory render,
// both confined to pixels the proof's gate region excludes (the gate
// measures only fully-covered display pixels):
//   * A 2x pixel whose centre maps outside the sprite is NOT
//     evaluated here (evaluated=false — the shader passes the ScaleFX
//     pixel through). The proof's render writes black there; black
//     would be a hole in the composite, the 1x colour is today's
//     picture.
//   * A bilinear tap that is out of range or transparent contributes
//     NOTHING, its weight redistributed over the present taps (the
//     affine BG shader's addTap rule). The proof blends transparent
//     taps as black; renormalising avoids a dark fringe where the
//     sprite's own transparent texels neighbour opaque ones.
//
// Conventions (the shader's, shared with AffineMath.kt):
// - The forward map is the core's, with the -1 in the initial
//   accumulator cancelled by the loop's pre-increment, so the
//   effective map has no -1:
//       u = ((X - x - cx) * a + (Y - top - cy) * b) / 256 + w / 2
//       v = ((X - x - cx) * c + (Y - top - cy) * d) / 256 + h / 2
//   where (X, Y) is the 1x screen position, centre-aligned
//   ((ox + 0.5) / 2 - 0.5), (x, top) the sprite's screen origin,
//   (cx, cy) = (totalW / 2, totalH / 2), (w, h) the un-doubled size,
//   and (a, b, c, d) the s8.8 matrix.
// - Tile fetch is the core's SPRITE_XBASE / SPRITE_YBASE + LOAD_16
//   path (see [spriteTexelIndex]): OBJ tile area at VRAM+0x10000,
//   1D vs 2D mapping from DISPCNT bit 6 ([mode1d]).
// SPDX-License-Identifier: GPL-3.0-or-later

/** The tile-fetch parameters for one sprite (from its attributes + DISPCNT). */
data class OamFetchParams(
    val charBase: Int,
    val maskLo: Int,
    val maskHi: Int,
    val stride: Int,
)

/** Derives [OamFetchParams] from a sprite and the 1D-mapping bit. */
fun oamFetchParams(sprite: OamSprite, mode1d: Boolean): OamFetchParams {
    val (w, _) = spriteSize(sprite.shape, sprite.size)
    val align = if (sprite.color256 && !mode1d) 1 else 0
    val charBase = (sprite.tile and align.inv()) * 0x20
    val maskLo = if (mode1d) 0x7FFE else 0x3FE
    val maskHi = if (mode1d) 0 else charBase and 0x7C00
    val stride = if (mode1d) (w shr (if (sprite.color256) 0 else 1)) else 0x80
    return OamFetchParams(charBase, maskLo, maskHi, stride)
}

/**
 * One palette index from the OBJ tile area (VRAM+0x10000).
 * Transliterates SPRITE_XBASE / SPRITE_YBASE + LOAD_16 + the nibble
 * / byte select of the DRAW_PIXEL macros, exactly as the proof's
 * fetch_texel does.
 */
fun spriteTexelIndex(
    vram: ByteArray,
    localX: Int,
    localY: Int,
    params: OamFetchParams,
    color256: Boolean,
): Int {
    val addr: Int
    val u16: Int
    if (color256) {
        val xBase = (localX and 0x7.inv()) * 8 + (localX and 6)
        val yBase = (localY and 0x7.inv()) * params.stride + (localY and 0x7) * 8 + params.maskHi
        addr = (yBase + ((xBase + params.charBase) and params.maskLo)) and 0x7FFE
        u16 = (vram[0x10000 + addr].toInt() and 0xFF) or
            ((vram[0x10000 + addr + 1].toInt() and 0xFF) shl 8)
        return (u16 shr ((localX and 1) shl 3)) and 0xFF
    }
    val xBase = (localX and 0x7.inv()) * 4 + ((localX shr 1) and 2)
    val yBase = (localY and 0x7.inv()) * params.stride + (localY and 0x7) * 4 + params.maskHi
    addr = (yBase + ((xBase + params.charBase) and params.maskLo)) and 0x7FFE
    u16 = (vram[0x10000 + addr].toInt() and 0xFF) or
        ((vram[0x10000 + addr + 1].toInt() and 0xFF) shl 8)
    return (u16 shr ((localX and 3) shl 2)) and 0xF
}

/** The palette index (0-511) of a texel: OBJ entries live at 0x100+. */
fun spritePaletteIndex(sprite: OamSprite, texel: Int): Int =
    if (sprite.color256) 0x100 + texel else 0x100 + (sprite.palette shl 4) + texel

/** One evaluated 2x pixel: linear-light RGB, or [evaluated] = false
 *  when the shader passes the ScaleFX pixel through. */
data class OamSpriteSample(
    val r: Float,
    val g: Float,
    val b: Float,
    val evaluated: Boolean,
)

/**
 * Evaluates one affine sprite at one 2x output pixel ([ox], [oy] in
 * 480x320 space). [paletteLinear] resolves a palette index (0-511) to
 * linear-light RGB — the test injects it; the shader reads the same
 * entries from the per-scanline palette history.
 *
 * Returns evaluated=false when the sprite is not affine, is disabled
 * or mosaic or an OBJ-window sprite, when the pixel's centre maps
 * outside the sprite, or when every bilinear tap is out of range or
 * transparent (nothing to renormalise over).
 */
fun evaluateAffineSpritePixel(
    sprite: OamSprite,
    matrix: OamMatrix,
    vram: ByteArray,
    mode1d: Boolean,
    paletteLinear: (Int) -> FloatArray,
    ox: Int,
    oy: Int,
): OamSpriteSample {
    val none = OamSpriteSample(0f, 0f, 0f, false)
    if (!sprite.rotScale || isDisabled(sprite) || sprite.mode == 2 || sprite.mosaic) return none
    val (w, h) = spriteSize(sprite.shape, sprite.size)
    if (w == 0 || h == 0) return none
    val (totalW, totalH) = spriteTotalSize(sprite)
    val cx = totalW shr 1
    val cy = totalH shr 1
    val top = effectiveTop(sprite)
    // 1x screen position, centre-aligned (the shader's (ox+0.5)/2-0.5).
    val xs = ox * 0.5f - 0.25f
    val ys = oy * 0.5f - 0.25f
    // Source point in texels (s8.8 / 256); the integer part is taken
    // AFTER the multiply-add, never before.
    val u = ((xs - sprite.x - cx) * matrix.a + (ys - top - cy) * matrix.b) / 256f + w / 2f
    val v = ((xs - sprite.x - cx) * matrix.c + (ys - top - cy) * matrix.d) / 256f + h / 2f
    if (u < 0f || u >= w || v < 0f || v >= h) return none
    val params = oamFetchParams(sprite, mode1d)
    val iu0 = floor(u).toInt()
    val iv0 = floor(v).toInt()
    val fu = u - iu0
    val fv = v - iv0
    // Bilinear: the four neighbouring texels, each fetched through the
    // tile path and palette-resolved. Out-of-range or transparent taps
    // contribute nothing; their weight is redistributed over the
    // present taps by the renormalisation below (the affine BG
    // shader's addTap rule).
    var accR = 0f
    var accG = 0f
    var accB = 0f
    var wsum = 0f
    val taps = arrayOf(
        Triple(iu0, iv0, (1f - fu) * (1f - fv)),
        Triple(iu0 + 1, iv0, fu * (1f - fv)),
        Triple(iu0, iv0 + 1, (1f - fu) * fv),
        Triple(iu0 + 1, iv0 + 1, fu * fv),
    )
    for ((tx, ty, weight) in taps) {
        if (weight == 0f) continue
        if (tx < 0 || tx >= w || ty < 0 || ty >= h) continue
        val texel = spriteTexelIndex(vram, tx, ty, params, sprite.color256)
        if (texel == 0) continue
        val c = paletteLinear(spritePaletteIndex(sprite, texel))
        accR += weight * c[0]
        accG += weight * c[1]
        accB += weight * c[2]
        wsum += weight
    }
    if (wsum == 0f) return none
    return OamSpriteSample(accR / wsum, accG / wsum, accB / wsum, true)
}
