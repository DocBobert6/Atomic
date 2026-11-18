package app.atomic

// Atomic — affine supersampling math (Phase 2.5, pure Kotlin).
//
// CPU-side mirror of the hardware affine evaluation the GPU shader
// (affine-upscale-2x.frag) performs per output pixel. The shader and
// this file implement the same arithmetic from the same sources —
// the core's software renderer (software-bg.c: DrawBackgroundMode2,
// MODE_2_LOOP, MODE_2_NO_MOSAIC) and the GBA hardware manual — so
// the unit tests here assert the exact values the dump proves.
//
// Conventions:
// - Source coordinates are s8.8 fixed point: the source point for
//   output pixel outX on scanline y is
//       (sx[y] + outX * pa, sy[y] + outX * pc)
//   where sx[y]/sy[y] are the scanline-start points the core
//   snapshots (bgSx/bgSy) and pa/pc are the matrix. The integer
//   part is taken AFTER the multiply-add, never before.
// - The scanline-start point advances per scanline by (pb, pd):
//       sx[y] = sx[0] + y * pb,  sy[y] = sy[0] + y * pd.
// - Mosaic quantises the SCREEN position to the block origin:
//   qx = (px / mosaicH) * mosaicH, px the 1x pixel index; and the
//   source point shifts by -(y % mosaicV) * (pb, pd). With H=1 the
//   hardware fetches every pixel, so no quantisation applies.
// - Map geometry comes from BGCNT: charBase = ((cnt>>2)&3)<<14,
//   screenBase = ((cnt>>8)&31)<<11, overflow = (cnt>>13)&1,
//   size = (cnt>>14)&3. The affine map is square:
//   mapTexels = 128<<size, mapWidthTiles = 16<<size,
//   sizeAdjusted = 0x8000<<size.
// - A texel at (tx, ty) in texels: mapIndex = (tx>>3) +
//   (ty>>3)*mapWidthTiles; mapData = vram[screenBase + mapIndex];
//   tileOff = (mapData<<6) + ((ty&7)<<3) + (tx&7);
//   texel = vram[charBase + tileOff].
// - Wrap ON (overflow bit set): tx, ty wrap mod mapTexels. Wrap
//   OFF: an out-of-range texel is transparent (no fetch).
// SPDX-License-Identifier: GPL-3.0-or-later

/** Map geometry decoded from one BGCNT register value. */
data class AffineGeometry(
    val charBase: Int,
    val screenBase: Int,
    val overflow: Boolean,
    val size: Int,
    val mapTexels: Int,
    val mapWidthTiles: Int,
    val sizeAdjusted: Int,
)

/** Decodes BGCNT into affine map geometry. */
fun decodeBgCnt(bgCnt: Int): AffineGeometry {
    val size = (bgCnt shr 14) and 3
    return AffineGeometry(
        charBase = ((bgCnt shr 2) and 3) shl 14,
        screenBase = ((bgCnt shr 8) and 31) shl 11,
        overflow = ((bgCnt shr 13) and 1) != 0,
        size = size,
        mapTexels = 128 shl size,
        mapWidthTiles = 16 shl size,
        sizeAdjusted = 0x8000 shl size,
    )
}

/**
 * The scanline-start source point for scanline [y]: the frame-start
 * point advanced by (pb, pd) once per scanline. [start] is sx[0] or
 * sy[0]; [perScanline] is pb or pd.
 */
fun scanlineStart(start: Int, perScanline: Int, y: Int): Int =
    start + y * perScanline

/**
 * The s8.8 source point for output pixel [outX] on a scanline whose
 * start point is (sx, sy) with matrix (pa, pc). Returns the pair
 * (sourceX, sourceY), still in s8.8 (divide by 256 for texels).
 */
fun sourcePoint(sx: Int, sy: Int, pa: Int, pc: Int, outX: Int): Pair<Int, Int> =
    Pair(sx + outX * pa, sy + outX * pc)

/**
 * Mosaic quantisation of a 1x screen pixel index: the block origin
 * containing [px] for a mosaic block width [mosaicH]. With H=1
 * every pixel is its own block, so the index is unchanged.
 */
fun mosaicQuantise(px: Int, mosaicH: Int): Int =
    if (mosaicH <= 1) px else (px / mosaicH) * mosaicH

/**
 * The vertical mosaic shift of the source point for scanline [y]:
 * -(y % mosaicV) * (pb, pd), in s8.8. With V=1 the shift is zero.
 */
fun mosaicVShift(y: Int, mosaicV: Int, pb: Int, pd: Int): Pair<Int, Int> {
    if (mosaicV <= 1) return Pair(0, 0)
    val m = -(y % mosaicV)
    return Pair(m * pb, m * pd)
}

/**
 * The palette index of the texel at (tx, ty) in texels, or -1 when
 * the texel is out of range and the map does not wrap (overflow
 * off). [vram] is the game's 96 KB VRAM, indexed by byte address.
 * Wrapping is a floor-mod by mapTexels, matching
 * MODE_2_COORD_OVERFLOW (x & (sizeAdjusted - 1) in s8.8).
 */
fun texelIndex(vram: ByteArray, geom: AffineGeometry, tx: Int, ty: Int): Int {
    val x = if (geom.overflow) Math.floorMod(tx, geom.mapTexels) else tx
    val y = if (geom.overflow) Math.floorMod(ty, geom.mapTexels) else ty
    if (x < 0 || x >= geom.mapTexels || y < 0 || y >= geom.mapTexels) return -1
    val mapIndex = (x shr 3) + (y shr 3) * geom.mapWidthTiles
    val mapData = vram[geom.screenBase + mapIndex].toInt() and 0xFF
    val tileOff = (mapData shl 6) + ((y and 7) shl 3) + (x and 7)
    return vram[geom.charBase + tileOff].toInt() and 0xFF
}
