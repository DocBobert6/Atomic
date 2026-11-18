package app.atomic

// Atomic — Phase 2.1 per-layer composite rules (pure Kotlin).
//
// A literal re-implementation of mGBA 0.11.0's software-renderer
// composite rules (src/gba/renderers/video-software.c,
// software-private.h, software-obj.c), mirroring the GLSL composite
// shader (composite.frag) and the host oracle (verify-alpha8/
// oracle.py). The oracle is the authority: this file ports its
// per-scanline simulation to one pixel, in the same integer math
// (mColorMix5Bit / _brighten / _darken treat green as 5-bit, mask
// 0x7C0), so CompositeRulesTest can verify the rules against the
// core's own dumps without a device.
//
// Row words are Long (32-bit unsigned values): the composite
// compares words unsigned (a higher-priority pixel has a larger
// word), and Kotlin Int is signed. Colours are 16-bit RGB565 Ints.
// Flag bytes are the core's format (bit7 covered, bits0-1 OBJ
// priority, bit2 target1, bit3 target2, bit4 semi-transparent,
// bit5 reblend).
// SPDX-License-Identifier: GPL-3.0-or-later

/** One captured layer pixel: the pre-blend RGB565 colour and the
 *  core's flag byte. Layers 0-3 are BG0-3, layer 4 is OBJ. */
data class LayerPixel(val color: Int, val flags: Int)

object CompositeRules {
    // Flag-word bits (the mGBA software renderer's row format).
    const val FLAG_UNWRITTEN: Long = 0xFC000000L
    const val FLAG_PRIORITY: Long = 0xC0000000L
    const val FLAG_IS_BACKGROUND: Long = 0x08000000L
    const val FLAG_REBLEND: Long = 0x04000000L
    const val FLAG_TARGET_1: Long = 0x02000000L
    const val FLAG_TARGET_2: Long = 0x01000000L
    const val FLAG_OBJWIN: Long = 0x01000000L

    // Flag-byte bits (the captured per-pixel flags).
    const val FB_COVERED = 0x80
    const val FB_MOSAIC = 0x40
    const val FB_REBLEND = 0x20
    const val FB_SEMITRANS = 0x10
    const val FB_TARGET_2 = 0x08
    const val FB_TARGET_1 = 0x04
    const val FB_OBJ_PRIO_MASK = 0x03

    const val BLEND_NONE = 0
    const val BLEND_ALPHA = 1
    const val BLEND_BRIGHTEN = 2
    const val BLEND_DARKEN = 3

    /** mGBA's RGB565 white (green LSB 0, not 0xFFFF). */
    const val COLOR_WHITE = 0xFFDF

    /** mColorMix5Bit, COLOR_16_BIT + COLOR_5_6_5 branch. */
    fun mix5(weightA: Int, colorA: Int, weightB: Int, colorB: Int): Int {
        var a = (colorA and 0xF81F).toLong()
        var b = (colorB and 0xF81F).toLong()
        a = a or ((colorA and 0x7C0).toLong() shl 16)
        b = b or ((colorB and 0x7C0).toLong() shl 16)
        var c = (a * weightA + b * weightB) / 16
        c = c and 0xFFFFFFFFL
        if (c and 0x08000000L != 0L) c = (c and 0x0FC00000L.inv()) or 0x07C00000L
        if (c and 0x0020L != 0L) c = (c and 0x003FL.inv()) or 0x001FL
        if (c and 0x10000L != 0L) c = (c and 0x1F800L.inv()) or 0xF800L
        c = (c and 0xF81FL) or ((c shr 16) and 0x07C0L)
        return (c and 0xFFFFL).toInt()
    }

    /** _brighten: move each channel toward white by y/16. */
    fun brighten(color: Int, y: Int): Int {
        var c = 0
        var a = color and 0x1F
        c = c or ((a + (0x1F - a) * y / 16) and 0x1F)
        a = color and 0x7C0
        c = c or ((a + (0x7C0 - a) * y / 16) and 0x7C0)
        a = color and 0xF800
        c = c or ((a + (0xF800 - a) * y / 16) and 0xF800)
        return c and 0xFFFF
    }

    /** _darken: move each channel toward black by y/16. */
    fun darken(color: Int, y: Int): Int {
        var c = 0
        var a = color and 0x1F
        c = c or ((a - a * y / 16) and 0x1F)
        a = color and 0x7C0
        c = c or ((a - a * y / 16) and 0x7C0)
        a = color and 0xF800
        c = c or ((a - a * y / 16) and 0xF800)
        return c and 0xFFFF
    }

    fun fade(color: Int, effect: Int, y: Int): Int = when (effect) {
        BLEND_BRIGHTEN -> brighten(color, y)
        BLEND_DARKEN -> darken(color, y)
        else -> color
    }

    // The four _composite* helpers (software-private.h). Each takes
    // the new pixel word and the current row word and returns the
    // new row word. "blend" = the effect is ALPHA and the pixel may
    // mix; "objwin" = the OBJ-window-aware variant.

    fun compBlendObjwin(color: Long, current: Long, blda: Int, bldb: Int): Long {
        var c = color
        if (c >= current) {
            c = if ((current and FLAG_TARGET_1) != 0L && (c and FLAG_TARGET_2) != 0L) {
                mix5(blda, (current and 0xFFFFL).toInt(), bldb, (c and 0xFFFFL).toInt()).toLong()
            } else {
                current and (0x00FFFFFFL or FLAG_REBLEND or FLAG_OBJWIN)
            }
        } else {
            c = (c and FLAG_TARGET_2.inv()) or (current and FLAG_OBJWIN)
        }
        return c and 0xFFFFFFFFL
    }

    fun compBlendNoobjwin(color: Long, current: Long, blda: Int, bldb: Int): Long {
        var c = color
        if (c >= current) {
            c = if ((current and FLAG_TARGET_1) != 0L && (c and FLAG_TARGET_2) != 0L) {
                mix5(blda, (current and 0xFFFFL).toInt(), bldb, (c and 0xFFFFL).toInt()).toLong()
            } else {
                current and (0x00FFFFFFL or FLAG_REBLEND or FLAG_OBJWIN)
            }
        } else {
            c = c and FLAG_TARGET_2.inv()
        }
        return c and 0xFFFFFFFFL
    }

    fun compNoblendObjwin(color: Long, current: Long): Long {
        var c = color
        if (c < current) {
            c = c or (current and FLAG_OBJWIN)
        } else {
            c = current and (0x00FFFFFFL or FLAG_REBLEND or FLAG_OBJWIN)
        }
        return c and 0xFFFFFFFFL
    }

    fun compNoblendNoobjwin(color: Long, current: Long): Long {
        var c = color
        if (c >= current) {
            c = current and (0x00FFFFFFL or FLAG_REBLEND or FLAG_OBJWIN)
        }
        return c and 0xFFFFFFFFL
    }

    /**
     * The mosaic block origin of game pixel ([x], [y]) for a mosaic
     * of size ([mh], [mv]): x' = (x / mh) * mh, y' = y - (y % mv).
     * Integer division; x, y >= 0. With size 1 the quantisation is
     * the identity. Mirrors the composite shader's quantisation.
     */
    fun mosaicOrigin(x: Int, y: Int, mh: Int, mv: Int): Pair<Int, Int> =
        Pair((x / mh) * mh, y - (y % mv))

    /**
     * The composited RGB565 colour of game pixel ([x], [gY]) under
     * Phase 2.6's mosaic re-application. [layers1x] are the five
     * 1x layer planes (indexed [layer][gY][x], row = scanline) — the
     * core's baked layers, mosaic included. For each BG layer i whose
     * mosaic-enable bit is set, the pixel is the baked texel at the
     * block origin; a mosaic-free layer takes the texel at (x, gY).
     * For OBJ the 1x texel at (x, gY) is read first: if its
     * FB_MOSAIC bit is set and the OBJ mosaic size is > 1, the
     * block-origin texel is used ONLY when it equals the
     * un-remapped texel on the full pixel (colour AND flags) — the
     * equality guard: the OBJ layer is a composite of sprites, so a
     * block origin can belong to a different sprite, or to no
     * sprite at all. Otherwise the pixel is the un-remapped texel.
     * The five resulting pixels are composited by [compositePixel].
     * BG sizes come from MOSAIC bits 0-3 (H) / 4-7 (V), OBJ sizes
     * from bits 8-11 (H) / 12-15 (V); each is the register field + 1.
     */
    fun compositeMosaicPixel(
        layers1x: Array<Array<Array<LayerPixel>>>,
        meta: ScanlineMeta,
        x: Int,
        gY: Int,
    ): Int {
        val bgMh = (meta.mosaic and 0xF) + 1
        val bgMv = ((meta.mosaic shr 4) and 0xF) + 1
        val objMh = ((meta.mosaic shr 8) and 0xF) + 1
        val objMv = ((meta.mosaic shr 12) and 0xF) + 1
        val (xq, yq) = mosaicOrigin(x, gY, bgMh, bgMv)
        val (oxq, oyq) = mosaicOrigin(x, gY, objMh, objMv)
        val pixels = Array(5) { LayerPixel(0, 0) }
        for (i in 0..3) {
            pixels[i] = if ((meta.mosaicEnable shr i) and 1 != 0) {
                layers1x[i][yq][xq]
            } else {
                layers1x[i][gY][x]
            }
        }
        val objSrc = layers1x[4][gY][x]
        pixels[4] = if ((objSrc.flags and FB_MOSAIC) != 0 && (objMh > 1 || objMv > 1)) {
            val remap = layers1x[4][oyq][oxq]
            if (remap == objSrc) remap else objSrc
        } else {
            objSrc
        }
        return compositePixel(pixels, meta, x)
    }

    /**
     * The composited RGB565 colour of pixel [x], from the five
     * captured layer pixels at [x] and the scanline metadata.
     * Layers 0-3 are BG0-3, layer 4 is OBJ. Mirrors the oracle's
     * Scanline.simulate() for one pixel, including the backdrop word,
     * the priority loop (sprite then BG0-3 per priority), and the
     * PostprocessBuffer (a) backdrop blend and (b) force-target-1
     * fade. Stereo (STEREOCNT green-swap) is NOT reproduced — the
     * layer path does not implement it, and no commercial game uses
     * it (see the metadata's stereo bit).
     */
    fun compositePixel(layers: Array<LayerPixel>, meta: ScanlineMeta, x: Int): Int {
        if (meta.forcedBlank != 0) return COLOR_WHITE
        val eva = meta.bldalpha and 0xFF
        val evb = (meta.bldalpha shr 8) and 0xFF
        val evy = meta.bldy and 0x1F
        val target1Bd = (meta.bldcnt shr 5) and 1
        val target2Bd = (meta.bldcnt shr 13) and 1
        val target1Obj = (meta.bldcnt shr 4) and 1

        // Backdrop word for this segment (faded when target1Bd and
        // the effect is brighten/darken and the window blends).
        var bd = meta.backdrop
        val seg = meta.segmentOf(x)
        if (target1Bd != 0 && (meta.blendEffect == BLEND_BRIGHTEN || meta.blendEffect == BLEND_DARKEN) &&
            meta.blendEnabled(meta.winControl[seg])
        ) {
            bd = fade(bd, meta.blendEffect, evy)
        }
        var row: Long = FLAG_UNWRITTEN or FLAG_PRIORITY or FLAG_IS_BACKGROUND or bd.toLong()
        if (meta.objwinBit(x) != 0) row = row or FLAG_OBJWIN

        // Priority loop: for each priority, the sprite, then BG0-3.
        for (p in 0..3) {
            // Sprite.
            val obj = layers[4]
            if ((obj.flags and FB_COVERED) != 0 && (obj.flags and FB_OBJ_PRIO_MASK) == p &&
                meta.objEnabled(meta.effectiveControl(x))
            ) {
                var col = obj.color
                if (spriteVariant(obj.flags, meta, x, target1Obj)) {
                    col = fade(col, meta.blendEffect, evy)
                }
                var word: Long = (p.toLong() shl 30) or col.toLong()
                if ((obj.flags and FB_TARGET_1) != 0) word = word or FLAG_TARGET_1
                if ((obj.flags and FB_TARGET_2) != 0) word = word or FLAG_TARGET_2
                if ((obj.flags and FB_REBLEND) != 0) word = word or FLAG_REBLEND
                row = if (meta.slow != 0) {
                    compBlendObjwin(word, row, eva, evb)
                } else {
                    compBlendNoobjwin(word, row, eva, evb)
                }
            }
            // Backgrounds.
            for (i in 0..3) {
                val bg = layers[i]
                if ((bg.flags and FB_COVERED) == 0) continue
                if (meta.bgPriority[i] != p) continue
                var col = bg.color
                if (bgVariant(i, meta, x)) col = fade(col, meta.blendEffect, evy)
                var word: Long = (meta.bgPriority[i].toLong() shl 30) or
                    (i.toLong() shl 28) or FLAG_IS_BACKGROUND or col.toLong()
                if ((bg.flags and FB_TARGET_1) != 0) word = word or FLAG_TARGET_1
                if ((bg.flags and FB_TARGET_2) != 0) word = word or FLAG_TARGET_2
                val (blend, objwin) = bgComposite(i, bg.flags, meta)
                row = when {
                    blend && objwin -> compBlendObjwin(word, row, eva, evb)
                    blend -> compBlendNoobjwin(word, row, eva, evb)
                    objwin -> compNoblendObjwin(word, row)
                    else -> compNoblendNoobjwin(word, row)
                }
            }
        }

        // PostprocessBuffer (a): surviving TARGET_1 pixels blend
        // with the backdrop when target2Bd.
        val anyBgTarget1 = (0..3).any { (meta.bldcnt shr it) and 1 != 0 }
        if ((meta.forceTarget1 != 0 || anyBgTarget1) && target2Bd != 0) {
            var bdA = meta.backdrop
            if (target1Bd != 0 && (meta.blendEffect == BLEND_BRIGHTEN || meta.blendEffect == BLEND_DARKEN) &&
                meta.blendEnabled(meta.winControl[seg])
            ) {
                bdA = fade(bdA, meta.blendEffect, evy)
            }
            if ((row and FLAG_TARGET_1) != 0L) {
                row = mix5(evb, bdA, eva, (row and 0xFFFFL).toInt()).toLong()
            }
        }

        // PostprocessBuffer (b): forceTarget1 brighten/darken pass.
        if (meta.forceTarget1 != 0 &&
            (meta.blendEffect == BLEND_BRIGHTEN || meta.blendEffect == BLEND_DARKEN)
        ) {
            var mask: Long = FLAG_REBLEND or FLAG_IS_BACKGROUND
            var match: Long = FLAG_REBLEND
            val objBlend = meta.blendEnabled(meta.objwinControl)
            val winBlend = meta.blendEnabled(meta.winControl[seg])
            var skip = false
            if (meta.slow != 0 && objBlend != winBlend) {
                mask = mask or FLAG_OBJWIN
                if (objBlend) match = match or FLAG_OBJWIN
            } else if (!winBlend) {
                skip = true
            }
            if (!skip && (row and mask) == match) {
                row = fade((row and 0xFFFFL).toInt(), meta.blendEffect, evy).toLong()
            }
        }
        return (row and 0xFFFFL).toInt()
    }

    /** True when BG [i]'s composite colour at [x] is the faded
     *  variant (background->variant / objwinPalette). */
    internal fun bgVariant(i: Int, meta: ScanlineMeta, x: Int): Boolean {
        if (meta.blendEffect != BLEND_BRIGHTEN && meta.blendEffect != BLEND_DARKEN) return false
        if (((meta.bldcnt shr i) and 1) == 0) return false
        val mode = meta.dispcnt and 0x7
        if (i == 2 && (mode == 3 || mode == 5)) {
            // Bitmap modes 3/5 fade by `variant` (window control)
            // even inside the OBJ window.
            return meta.blendEnabled(meta.winControl[meta.segmentOf(x)])
        }
        if (meta.slow != 0 && meta.objwinBit(x) != 0) {
            return meta.blendEnabled(meta.objwinControl)
        }
        return meta.blendEnabled(meta.winControl[meta.segmentOf(x)])
    }

    /** True when the OBJ pixel at [x] was drawn with the faded
     *  variant palette (PreprocessSprite). */
    internal fun spriteVariant(flags: Int, meta: ScanlineMeta, x: Int, target1Obj: Int): Boolean {
        if (meta.blendEffect != BLEND_BRIGHTEN && meta.blendEffect != BLEND_DARKEN) return false
        if (target1Obj == 0) return false
        val w = meta.segmentOf(x)
        if (!meta.blendEnabled(meta.winControl[w])) return false
        val semi = (flags and FB_SEMITRANS) != 0
        // PreprocessSprite's slow-path test compares a Get (0/1)
        // with an Is (0/0x20), so it is unequal unless BOTH blend
        // bits are clear: the slow path is taken whenever either is
        // set, not only when they differ.
        val slowSprite = meta.slow != 0 &&
            (meta.blendEnabled(meta.objwinControl) || meta.blendEnabled(meta.winControl[w]))
        val entered = semi || slowSprite
        if (entered) {
            val target2Bd = (meta.bldcnt shr 13) and 1
            val target2 = target2Bd != 0 || (0..3).any {
                ((meta.bldcnt shr (8 + it)) and 1) != 0 && meta.bgEnabled[it] != 0
            }
            if (target2) return false
        }
        return true
    }

    /** (blend, objwin) variant of the _composite call for BG [i]. */
    internal fun bgComposite(i: Int, flags: Int, meta: ScanlineMeta): Pair<Boolean, Boolean> {
        val mode = meta.dispcnt and 0x7
        if (i == 2 && (mode == 3 || mode == 5)) return Pair(true, true)
        if (i == 2 && mode == 4) return Pair(true, meta.slow != 0)
        return Pair((flags and FB_TARGET_2) != 0, meta.slow != 0)
    }
}
