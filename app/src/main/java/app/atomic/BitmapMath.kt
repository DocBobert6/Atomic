package app.atomic

// Atomic — bitmap-mode supersampling math (Phase 2.8, pure Kotlin).
//
// CPU-side mirror of the hardware bitmap evaluation the GPU shader
// (bitmap-upscale-2x.frag) performs per output pixel. The shader and
// this file implement the same arithmetic from the same sources —
// the core's software renderer (software-bg.c:
// DrawBackgroundMode3/4/5, BACKGROUND_BITMAP_INIT) and the GBA
// hardware manual — so the unit tests here assert the exact values
// the host proof (verify-alpha17/bitmap_proof.py, E2) proves.
//
// Conventions:
// - The bitmap is BG2 only, in modes 3/4/5. Mode 3: 240x160 direct
//   BGR555 (u16 per pixel). Mode 4: 240x160 indexed (u8 per pixel,
//   palette row per scanline; index 0 is transparent, and the core
//   stores a pixel only for a nonzero index). Mode 5: 160x128
//   direct BGR555 (u16 per pixel). There is no map, no tiles, no
//   wrap — an out-of-range source point is transparent.
// - Source coordinates are s8.8 fixed point: the source point for
//   output pixel outX on scanline y is
//       (sx[y] + outX * pa, sy[y] + outX * pc)
//   where sx[y]/sy[y] are the per-scanline start points the core
//   snapshots (bgSx/bgSy) and pa/pc are the matrix. The integer
//   part is taken AFTER the multiply-add, never before. The
//   scanline-start point advances per scanline by (pb, pd), but the
//   metadata already carries the per-scanline values, so neither
//   this file nor the shader re-derives them.
// - The 2x sample position is centre-aligned, the same convention
//   as the affine shader: xs = ox * 0.5 - 0.25 for output pixel
//   ox at 2x (i.e. (ox + 0.5) / 2 - 0.5).
// - Identity matrix (pa=256, pb=pc=0, pd=256) means the bitmap is
//   drawn 1:1 — those frames keep the MMPX pass (see
//   [bitmapEligibleLayers]); only a non-identity matrix on at
//   least one scanline qualifies for the bitmap pass.
// - Colours: a direct BGR555 texel expands to RGB565 exactly as
//   the core's mColorFrom555 (see [bitmapColor565]); the shader
//   decodes the RGB565 channels to sRGB the same way the host
//   proof's rgb565_to_lin does (r5/31, g6/63, b5/31 — note the
//   5-bit green maps to 6-bit by doubling, LSB 0, so 555 white
//   becomes 565 0xFFDF, not 0xFFFF).
// - Frame select (mode 4 only): DISPCNT bit 4 picks the second
//   240x160 framebuffer at VRAM offset 0xA000.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Whether [mode] is a bitmap mode (3, 4 or 5 — BG2 is a bitmap). */
fun isBitmapMode(mode: Int): Boolean = mode in 3..5

/** The bitmap size (width, height) in texels for [mode]. */
fun bitmapSize(mode: Int): Pair<Int, Int> {
    require(isBitmapMode(mode)) { "not a bitmap mode: $mode" }
    return if (mode == 5) Pair(160, 128) else Pair(240, 160)
}

/** Whether the BG2 matrix is the identity (1:1, no transform). */
fun bitmapMatrixIdentity(pa: Int, pb: Int, pc: Int, pd: Int): Boolean =
    pa == 256 && pb == 0 && pc == 0 && pd == 256

/**
 * The s8.8 source point for output pixel [outX] on a scanline whose
 * start point is (sx, sy) with matrix (pa, pc). Returns the pair
 * (sourceX, sourceY), still in s8.8 (divide by 256 for texels).
 * Same convention as [AffineMath.sourcePoint].
 */
fun bitmapSourcePoint(sx: Int, sy: Int, pa: Int, pc: Int, outX: Int): Pair<Int, Int> =
    Pair(sx + outX * pa, sy + outX * pc)

/**
 * The centre-aligned 2x sample position (in 1x screen pixels) for
 * output pixel [ox] at 2x: (ox + 0.5) / 2 - 0.5. Matches the affine
 * shader's `float(ox) * 0.5 - 0.25` and the host proof's
 * `(ox + 0.5) / S - 0.5`.
 */
fun bitmapScreenX(ox: Int): Float = ox * 0.5f - 0.25f

/**
 * The source point in texels (float) for a 2x output pixel whose
 * centre-aligned screen position is [xs] on a scanline whose start
 * point is (sx, sy) with matrix (pa, pc).
 */
fun bitmapSourceUV(sx: Int, sy: Int, pa: Int, pc: Int, xs: Float): Pair<Float, Float> =
    Pair((sx + xs * pa) / 256f, (sy + xs * pc) / 256f)

/**
 * The VRAM byte address of the texel at (tx, ty), or -1 when it is
 * out of range (bitmap modes have no wrap — out-of-range is
 * transparent). Mode 3: u16 at 2*(x + 240*y). Mode 4: u8 index at
 * (frameSelect ? 0xA000 : 0) + (x + 240*y) — the caller checks the
 * index is nonzero. Mode 5: u16 at 2*(x + 160*y).
 */
fun bitmapByteAddress(mode: Int, frameSelect: Int, tx: Int, ty: Int): Int {
    if (!isBitmapMode(mode)) return -1
    val (w, h) = bitmapSize(mode)
    if (tx < 0 || tx >= w || ty < 0 || ty >= h) return -1
    return when (mode) {
        3 -> 2 * (tx + 240 * ty)
        4 -> (if (frameSelect != 0) 0xA000 else 0) + (tx + 240 * ty)
        else -> 2 * (tx + 160 * ty)
    }
}

/**
 * The core's mColorFrom555 expansion of a BGR555 texel value to
 * RGB565: bits 0-4 (R) -> bits 11-15, bits 5-9 (G) -> bits 6-10
 * (doubled, LSB 0), bits 10-14 (B) -> bits 0-4.
 */
fun bitmapColor565(v555: Int): Int =
    ((v555 and 0x1F) shl 11) or ((v555 and 0x3E0) shl 1) or ((v555 and 0x7C00) shr 10)

/**
 * The sRGB channels (0..1) of an RGB565 colour, as the shader
 * decodes them before srgbDecode: r5/31, g6/63, b5/31.
 */
fun bitmapSrgb(v565: Int): Triple<Float, Float, Float> = Triple(
    ((v565 shr 11) and 31) / 31f,
    ((v565 shr 5) and 63) / 63f,
    (v565 and 31) / 31f,
)
