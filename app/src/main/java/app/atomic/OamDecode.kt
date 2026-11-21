package app.atomic

// Atomic — OAM decode (alpha.63, item 26; pure Kotlin).
//
// CPU mirror of the GBA OAM layout the fork exports raw (1024 bytes:
// 128 sprites x attr0/1/2 + fill) through atomic_oam_get_snapshot.
// Mirrors the host proof's decode_oam (verify-alpha63/sprite_proof.py)
// exactly, including the two traps the proof found:
//
//   * STRIDED MATRICES: the affine matrix elements are NOT
//     consecutive int16s. GBAOAMMatrix pads each int16 to 4, so a/b/c/d
//     live at group+6/+14/+22/+30 (group base grp*32). A consecutive
//     <hhhh read decodes garbage (it reads neighbouring sprites'
//     attributes as matrix elements).
//   * DISABLE BIT: a sprite with attr0 bit 9 set and rot/scale bit 8
//     clear is DISABLED (draws nothing) — Mario Kart parks 109 unused
//     entries at (0,0) with a0=0x0200. The core draws none of them,
//     and the winning-sprite-index plane never names one, so the
//     decode must skip them too (see [isDisabled]).
//
// SPDX-License-Identifier: GPL-3.0-or-later

/** One sprite's decoded attributes, in OAM order (index 0-127). */
data class OamSprite(
    val index: Int,
    /** Raw attr0 bits 0-7 (0-255). The on-screen top is
     *  [effectiveTop]: sprites wrap past the bottom edge. */
    val y: Int,
    /** attr0 bit 8: rotation/scaling on. */
    val rotScale: Boolean,
    /** attr0 bit 9: double-size when rot/scale is on, DISABLE when
     *  it is off (see [isDisabled]). */
    val doubleSize: Boolean,
    /** attr0 bits 10-11: 0 normal, 1 semi-transparent, 2 OBJ window. */
    val mode: Int,
    /** attr0 bit 12. */
    val mosaic: Boolean,
    /** attr0 bit 13: 256-colour (8bpp) when set, 16-colour (4bpp) else. */
    val color256: Boolean,
    /** attr0 bits 14-15: 0 square, 1 horizontal, 2 vertical, 3 invalid. */
    val shape: Int,
    /** Signed 9-bit attr1 bits 0-8: -256..255 (the core sign-extends). */
    val x: Int,
    /** attr1 bits 9-13: affine matrix group 0-31. */
    val matIndex: Int,
    /** attr1 bit 12 (ignored for affine sprites). */
    val hFlip: Boolean,
    /** attr1 bit 13 (ignored for affine sprites). */
    val vFlip: Boolean,
    /** attr1 bits 14-15. */
    val size: Int,
    /** attr2 bits 0-9. */
    val tile: Int,
    /** attr2 bits 10-11. */
    val priority: Int,
    /** attr2 bits 12-15 (16-colour sprites only). */
    val palette: Int,
)

/** One affine matrix group: s8.8 int16s, OAM order (a, b, c, d). */
data class OamMatrix(val a: Int, val b: Int, val c: Int, val d: Int)

/** A decoded OAM snapshot: 128 sprites + 32 affine matrices. */
data class OamDecoded(val sprites: List<OamSprite>, val matrices: List<OamMatrix>)

/**
 * The sprite's size in texels from (shape, size), the hardware table
 * (GBATEK). Shape 3 is prohibited by the hardware — (0, 0), so such
 * a sprite is never onscreen (see [isOnScreen]).
 */
fun spriteSize(shape: Int, size: Int): Pair<Int, Int> = when (shape) {
    0 -> when (size) {
        0 -> Pair(8, 8)
        1 -> Pair(16, 16)
        2 -> Pair(32, 32)
        else -> Pair(64, 64)
    }
    1 -> when (size) {
        0 -> Pair(16, 8)
        1 -> Pair(32, 8)
        2 -> Pair(32, 16)
        else -> Pair(64, 32)
    }
    2 -> when (size) {
        0 -> Pair(8, 16)
        1 -> Pair(8, 32)
        2 -> Pair(16, 32)
        else -> Pair(32, 64)
    }
    else -> Pair(0, 0)
}

/** Total (double-size aware) extent of an affine sprite. */
fun spriteTotalSize(sprite: OamSprite): Pair<Int, Int> {
    val (w, h) = spriteSize(sprite.shape, sprite.size)
    return if (sprite.rotScale && sprite.doubleSize) Pair(w * 2, h * 2) else Pair(w, h)
}

/**
 * True when the sprite draws nothing: attr0 bit 9 set while
 * rot/scale is off (GBATEK: the disable flag). Mario Kart parks its
 * unused entries this way; the core skips them and the index plane
 * never names one.
 */
fun isDisabled(sprite: OamSprite): Boolean = !sprite.rotScale && sprite.doubleSize

/**
 * The sprite's on-screen top edge, with the hardware's vertical wrap.
 * The core wraps a sprite past the bottom edge back to the top: for
 * affine sprites inY < 0 gains 256, for plain sprites y + h >= 256
 * does the same. Both reduce to the same top: y - 256 whenever
 * y > 160, else y. A wrapped range that lies entirely offscreen
 * (e.g. y=200, small extent) is rejected by [isOnScreen] exactly as
 * the core rejects it — the rule is exact in every case, not an
 * approximation.
 */
fun effectiveTop(sprite: OamSprite): Int =
    if (sprite.y > 160) sprite.y - 256 else sprite.y

/** True when any part of the sprite's extent is on the 240x160 screen. */
fun isOnScreen(sprite: OamSprite): Boolean {
    if (isDisabled(sprite)) return false
    val (w, h) = spriteSize(sprite.shape, sprite.size)
    if (w == 0 || h == 0) return false
    val (totalW, totalH) = spriteTotalSize(sprite)
    val top = effectiveTop(sprite)
    return sprite.x + totalW > 0 && sprite.x < GAME_WIDTH &&
        top + totalH > 0 && top < GAME_HEIGHT
}

/**
 * True when the sprite can be the winner of a 2x affine re-evaluation:
 * affine, not disabled, not an OBJ-window sprite (those draw into the
 * window mask, never a colour — the index plane never names one),
 * not mosaic (mosaic affine sprites fall back to the 1x plane in v1),
 * and onscreen. The GL pass is skipped entirely on frames where no
 * sprite passes this test.
 */
fun isRenderableAffineSprite(sprite: OamSprite): Boolean =
    sprite.rotScale && !isDisabled(sprite) && sprite.mode != 2 &&
        !sprite.mosaic && isOnScreen(sprite)

/** True when the frame holds at least one renderable affine sprite. */
fun hasRenderableAffineSprite(decoded: OamDecoded): Boolean =
    decoded.sprites.any { isRenderableAffineSprite(it) }

private fun u16le(oam: ByteArray, off: Int): Int =
    (oam[off].toInt() and 0xFF) or ((oam[off + 1].toInt() and 0xFF) shl 8)

private fun s16le(oam: ByteArray, off: Int): Int {
    val v = u16le(oam, off)
    return if (v >= 32768) v - 65536 else v
}

/**
 * Decodes a raw 1024-byte OAM snapshot. Mirrors the proof's
 * decode_oam: attributes are three little-endian u16s per sprite;
 * matrix elements are strided 8 bytes apart (group base 0x06 +
 * grp*32: a at +0, b at +8, c at +16, d at +24).
 */
fun decodeOam(oam: ByteArray): OamDecoded {
    require(oam.size >= 1024) { "OAM snapshot must hold 1024 bytes, got ${oam.size}" }
    val sprites = ArrayList<OamSprite>(128)
    for (i in 0 until 128) {
        val a0 = u16le(oam, i * 8)
        val a1 = u16le(oam, i * 8 + 2)
        val a2 = u16le(oam, i * 8 + 4)
        val xRaw = a1 and 0x1FF
        sprites += OamSprite(
            index = i,
            y = a0 and 0xFF,
            rotScale = ((a0 shr 8) and 1) != 0,
            doubleSize = ((a0 shr 9) and 1) != 0,
            mode = (a0 shr 10) and 3,
            mosaic = ((a0 shr 12) and 1) != 0,
            color256 = ((a0 shr 13) and 1) != 0,
            shape = (a0 shr 14) and 3,
            x = if (xRaw >= 256) xRaw - 512 else xRaw,
            matIndex = (a1 shr 9) and 31,
            hFlip = ((a1 shr 12) and 1) != 0,
            vFlip = ((a1 shr 13) and 1) != 0,
            size = (a1 shr 14) and 3,
            tile = a2 and 0x3FF,
            priority = (a2 shr 10) and 3,
            palette = (a2 shr 12) and 0xF,
        )
    }
    val matrices = ArrayList<OamMatrix>(32)
    for (g in 0 until 32) {
        val base = 0x06 + g * 32
        matrices += OamMatrix(
            a = s16le(oam, base),
            b = s16le(oam, base + 8),
            c = s16le(oam, base + 16),
            d = s16le(oam, base + 24),
        )
    }
    return OamDecoded(sprites, matrices)
}
