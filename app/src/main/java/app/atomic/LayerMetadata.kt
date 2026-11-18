package app.atomic

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — Phase 2.1 per-scanline metadata (pure Kotlin).
//
// Decodes the 144-byte AtomicScanlineMeta the core captures per
// scanline (see the fork's atomic-layers.h for the layout; the host
// oracle decodes the same struct). The struct is little-endian with
// no padding: 32-bit fields first, then 16-bit, then 8-bit.
//
// Offsets (bytes): 0 dispcnt u16, 2 bldcnt u16, 4 bldalpha u16,
// 6 bldy u16, 8 backdrop u16, 10 mosaic u16, 12 bgRefX[2] s32,
// 20 bgRefY[2] s32, 28 bgSx[2] s32, 36 bgSy[2] s32, 44 bgHofs[4] u16,
// 52 bgVofs[4] u16, 60 bgPa[2] s16, 64 bgPb[2] s16, 68 bgPc[2] s16,
// 72 bgPd[2] s16, 76 blendEffect u8, 77 forceTarget1 u8,
// 78 forcedBlank u8, 79 stereo u8, 80 nWindows u8, 81 reserved0 u8,
// 82 bgPriority[4] u8, 86 bgEnabled[4] u8, 90 winEndX[5] u8,
// 95 winControl[5] u8, 100 winoutControl u8, 101 objwinControl u8,
// 102 objwinMask[30] u8 (LSB-first: bit x&7 of byte x>>3),
// 132 bgCnt[2] u16 (Phase 2.5: BG2CNT/BG3CNT map geometry),
// 136 mosaicEnable u8 (Phase 2.6: per-BG mosaic enable, bit i =
// BGCNT[i] bit 6), 137 reserved u8, 138 bgCntText[2] u16 (Phase 3,
// 5.10: BG0CNT/BG1CNT map geometry), 142 reserved[2] u8.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One scanline's metadata, decoded from 144 bytes. */
data class ScanlineMeta(
    val dispcnt: Int,
    val bldcnt: Int,
    val bldalpha: Int,
    val bldy: Int,
    val backdrop: Int,
    val mosaic: Int,
    val bgRefX: IntArray,
    val bgRefY: IntArray,
    val bgSx: IntArray,
    val bgSy: IntArray,
    val bgHofs: IntArray,
    val bgVofs: IntArray,
    val bgPa: IntArray,
    val bgPb: IntArray,
    val bgPc: IntArray,
    val bgPd: IntArray,
    val blendEffect: Int,
    val forceTarget1: Int,
    val forcedBlank: Int,
    val stereo: Int,
    val nWindows: Int,
    val bgPriority: IntArray,
    val bgEnabled: IntArray,
    val winEndX: IntArray,
    val winControl: IntArray,
    val winoutControl: Int,
    val objwinControl: Int,
    val objwinMask: ByteArray,
    /** BG2CNT/BG3CNT (Phase 2.5): the affine map geometry. Zero
     *  means "unknown" (an old dump, or a scanline never
     *  snapshotted) — an affine layer with bgCnt 0 falls back to
     *  the MMPX pass (see [affineEligibleLayers]). Defaults to
     *  unknown, so test-constructed metas need not pass it. */
    val bgCnt: IntArray = IntArray(2),
    /** Per-BG mosaic enable (Phase 2.6, metadata offset 136):
     *  bit i = BGCNT[i] bit 6 for that scanline. Zero means "no
     *  mosaic info" (an old dump, or a scanline never snapshotted)
     *  — the composite renders today's picture for that scanline.
     *  Defaults to 0, so test-constructed metas need not pass it. */
    val mosaicEnable: Int = 0,
    /** BG0CNT/BG1CNT (Phase 3, 5.10: metadata offsets 138/140).
     *  The text map geometry for that scanline — charBase,
     *  screenBase, size, colour depth, decoded like [bgCnt] (see
     *  [decodeBgCnt]). Zero is a LEGITIMATE register value here
     *  (charBase 0, screenBase 0, 32x32, 4bpp), NOT an "unknown"
     *  marker like bgCnt's 0: an old dump's 0 is indistinguishable
     *  from a real 0, so consumers read 0 as geometry-0 and the
     *  motion diff treats 0→0 as unchanged (correct-or-conservative
     *  in every case — see PHASE-3-5-10-PLAN.md §1.2). Defaults to
     *  0, so test-constructed metas need not pass it. */
    val bgCntText: IntArray = IntArray(2),
) {
    /** DISPCNT bit 15: the OBJWIN slow path is in use. */
    val slow: Int get() = (dispcnt shr 15) and 1

    /** Window segment index containing pixel [x]. */
    fun segmentOf(x: Int): Int {
        for (w in 0 until nWindows) {
            if (x < winEndX[w]) return w
        }
        return (nWindows - 1).coerceAtLeast(0)
    }

    /** Blend-enable bit (bit 5) of a window control byte. */
    fun blendEnabled(control: Int): Boolean = ((control shr 5) and 1) != 0

    /** OBJ-enable bit (bit 4) of a window control byte. */
    fun objEnabled(control: Int): Boolean = ((control shr 4) and 1) != 0

    /** OBJWIN mask bit for pixel [x] (1 = inside the OBJ window). */
    fun objwinBit(x: Int): Int = (objwinMask[x shr 3].toInt() shr (x and 7)) and 1

    /** The window control in force at [x]: the OBJWIN control inside
     *  the OBJ window, else the segment's control. */
    fun effectiveControl(x: Int): Int =
        if (objwinBit(x) != 0) objwinControl else winControl[segmentOf(x)]

    companion object {
        const val SIZE_BYTES = 144
        const val SCANLINES = 160
        const val FRAME_BYTES = SIZE_BYTES * SCANLINES

        /** Decodes one struct at [offset] in [bytes] (little-endian). */
        fun decode(bytes: ByteArray, offset: Int = 0): ScanlineMeta {
            require(bytes.size - offset >= SIZE_BYTES) {
                "metadata buffer too small for one ScanlineMeta"
            }
            val b = ByteBuffer.wrap(bytes, offset, SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
            val dispcnt = b.short.toInt() and 0xFFFF
            val bldcnt = b.short.toInt() and 0xFFFF
            val bldalpha = b.short.toInt() and 0xFFFF
            val bldy = b.short.toInt() and 0xFFFF
            val backdrop = b.short.toInt() and 0xFFFF
            val mosaic = b.short.toInt() and 0xFFFF
            val bgRefX = IntArray(2) { b.int }
            val bgRefY = IntArray(2) { b.int }
            val bgSx = IntArray(2) { b.int }
            val bgSy = IntArray(2) { b.int }
            val bgHofs = IntArray(4) { b.short.toInt() and 0xFFFF }
            val bgVofs = IntArray(4) { b.short.toInt() and 0xFFFF }
            val bgPa = IntArray(2) { b.short.toInt() }
            val bgPb = IntArray(2) { b.short.toInt() }
            val bgPc = IntArray(2) { b.short.toInt() }
            val bgPd = IntArray(2) { b.short.toInt() }
            val blendEffect = b.get().toInt() and 0xFF
            val forceTarget1 = b.get().toInt() and 0xFF
            val forcedBlank = b.get().toInt() and 0xFF
            val stereo = b.get().toInt() and 0xFF
            val nWindows = b.get().toInt() and 0xFF
            b.get() // reserved0
            val bgPriority = IntArray(4) { b.get().toInt() and 0xFF }
            val bgEnabled = IntArray(4) { b.get().toInt() and 0xFF }
            val winEndX = IntArray(5) { b.get().toInt() and 0xFF }
            val winControl = IntArray(5) { b.get().toInt() and 0xFF }
            val winoutControl = b.get().toInt() and 0xFF
            val objwinControl = b.get().toInt() and 0xFF
            val objwinMask = ByteArray(30)
            b.get(objwinMask)
            // Phase 2.5: bgCnt[2] at offset 132. Phase 2.6:
            // mosaicEnable at offset 136; byte 137 is reserved.
            // Phase 3, 5.10: bgCntText[2] (BG0CNT/BG1CNT) at
            // offsets 138/140; bytes 142-143 stay reserved.
            val bgCnt = IntArray(2) { b.short.toInt() and 0xFFFF }
            val mosaicEnable = b.get().toInt() and 0xFF
            b.get() // reserved byte 137
            val bgCntText = IntArray(2) { b.short.toInt() and 0xFFFF }
            return ScanlineMeta(
                dispcnt, bldcnt, bldalpha, bldy, backdrop, mosaic,
                bgRefX, bgRefY, bgSx, bgSy, bgHofs, bgVofs,
                bgPa, bgPb, bgPc, bgPd,
                blendEffect, forceTarget1, forcedBlank, stereo, nWindows,
                bgPriority, bgEnabled, winEndX, winControl,
                winoutControl, objwinControl, objwinMask, bgCnt,
                mosaicEnable, bgCntText,
            )
        }
    }

    // Data-class equality on arrays needs content comparison; the
    // generated equals/hashCode would compare array identity. These
    // are only used by tests, so keep them explicit and cheap.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScanlineMeta) return false
        return dispcnt == other.dispcnt && bldcnt == other.bldcnt &&
            bldalpha == other.bldalpha && bldy == other.bldy &&
            backdrop == other.backdrop && mosaic == other.mosaic &&
            bgRefX.contentEquals(other.bgRefX) &&
            bgRefY.contentEquals(other.bgRefY) &&
            bgSx.contentEquals(other.bgSx) &&
            bgSy.contentEquals(other.bgSy) &&
            bgHofs.contentEquals(other.bgHofs) &&
            bgVofs.contentEquals(other.bgVofs) &&
            bgPa.contentEquals(other.bgPa) &&
            bgPb.contentEquals(other.bgPb) &&
            bgPc.contentEquals(other.bgPc) &&
            bgPd.contentEquals(other.bgPd) &&
            blendEffect == other.blendEffect &&
            forceTarget1 == other.forceTarget1 &&
            forcedBlank == other.forcedBlank &&
            stereo == other.stereo && nWindows == other.nWindows &&
            bgPriority.contentEquals(other.bgPriority) &&
            bgEnabled.contentEquals(other.bgEnabled) &&
            winEndX.contentEquals(other.winEndX) &&
            winControl.contentEquals(other.winControl) &&
            winoutControl == other.winoutControl &&
            objwinControl == other.objwinControl &&
            objwinMask.contentEquals(other.objwinMask) &&
            bgCnt.contentEquals(other.bgCnt) &&
            mosaicEnable == other.mosaicEnable &&
            bgCntText.contentEquals(other.bgCntText)
    }

    override fun hashCode(): Int {
        var result = dispcnt
        result = 31 * result + bldcnt
        result = 31 * result + bldalpha
        result = 31 * result + bldy
        result = 31 * result + backdrop
        result = 31 * result + mosaic
        result = 31 * result + bgRefX.contentHashCode()
        result = 31 * result + bgRefY.contentHashCode()
        result = 31 * result + bgSx.contentHashCode()
        result = 31 * result + bgSy.contentHashCode()
        result = 31 * result + bgHofs.contentHashCode()
        result = 31 * result + bgVofs.contentHashCode()
        result = 31 * result + bgPa.contentHashCode()
        result = 31 * result + bgPb.contentHashCode()
        result = 31 * result + bgPc.contentHashCode()
        result = 31 * result + bgPd.contentHashCode()
        result = 31 * result + blendEffect
        result = 31 * result + forceTarget1
        result = 31 * result + forcedBlank
        result = 31 * result + stereo
        result = 31 * result + nWindows
        result = 31 * result + bgPriority.contentHashCode()
        result = 31 * result + bgEnabled.contentHashCode()
        result = 31 * result + winEndX.contentHashCode()
        result = 31 * result + winControl.contentHashCode()
        result = 31 * result + winoutControl
        result = 31 * result + objwinControl
        result = 31 * result + objwinMask.contentHashCode()
        result = 31 * result + bgCnt.contentHashCode()
        result = 31 * result + mosaicEnable
        result = 31 * result + bgCntText.contentHashCode()
        return result
    }
}

/** Which draw path the renderer takes for a frame. Pure, so the
 *  layer toggle is unit-testable (see LayerToggleTest). */
enum class LayerMode {
    /** Layers off in the preset: the Phase 1 chain, as in alpha.7. */
    OFF,

    /** Layers on and the core delivered a layer frame: the GPU
     *  per-layer composite. */
    LAYERS,

    /** Layers on but no layer frame arrived (core unavailable):
     *  the Phase 1 chain — the picture stays correct. */
    FALLBACK,
}

/**
 * Resolves the draw path for a frame. [layersEnabled] is the
 * resolved preset; [layersAvailable] is what the core reported
 * (nativeLayersAvailable); [hasLayerFrame] is whether a layer frame
 * was delivered for this frame. Layers win only when all three
 * hold; anything else is the Phase 1 chain.
 */
fun resolveLayerMode(
    layersEnabled: Boolean,
    layersAvailable: Boolean,
    hasLayerFrame: Boolean,
): LayerMode = when {
    !layersEnabled -> LayerMode.OFF
    layersAvailable && hasLayerFrame -> LayerMode.LAYERS
    else -> LayerMode.FALLBACK
}

/** Whether [layer] is an affine BG layer in display [mode]:
 *  mode 1 → BG2 only (BG3 is not drawn); mode 2 → BG2 and BG3.
 *  Modes 3/4/5 use a bitmap BG2, not an affine one (the bitmap
 *  variant is Phase 2.8 — see [isBitmapLayer]). */
fun isAffineLayer(mode: Int, layer: Int): Boolean = when (mode) {
    1 -> layer == 2
    2 -> layer == 2 || layer == 3
    else -> false
}

/**
 * Affine supersampling eligibility (Phase 2.5), per BG layer for
 * this frame. Reads the raw 160x144 metadata, like
 * [DedupEligibility.eligibleLayers], so no ScanlineMeta objects
 * are allocated on the hot path.
 *
 * Rules (plan §4 + the 2.2 homogeneity rule):
 * - The mode must be CONSTANT across all 160 scanlines. A
 *   mid-frame mode switch falls back for the frame.
 * - The layer's enable bit must be constant across the frame and
 *   set — a layer that flips mid-frame, or is off, is not
 *   eligible.
 * - The layer's bgCnt must be nonzero on EVERY scanline. Zero
 *   means "unknown geometry" (an old dump, or a scanline never
 *   snapshotted) — the shader would read geometry 0 and produce
 *   garbage for that scanline, so the layer falls back to the
 *   MMPX pass for the frame.
 * - Only the mode's affine layers qualify (see [isAffineLayer]).
 *   A layer that is not eligible keeps its full-screen MMPX pass
 *   — the layer is never lost, only its supersample.
 */
fun affineEligibleLayers(metaBytes: ByteArray): BooleanArray {
    require(metaBytes.size >= ScanlineMeta.SIZE_BYTES * ScanlineMeta.SCANLINES) {
        "metadata buffer too small for 160 scanlines"
    }
    val elig = BooleanArray(4)
    var mode = -1
    val enabledFirst = IntArray(4) { -1 }
    var enabledConstant = true
    // bgCnt[2] lives at offset 132 (BG2) and 134 (BG3).
    val bgCntZero = BooleanArray(4)
    for (y in 0 until ScanlineMeta.SCANLINES) {
        val off = y * ScanlineMeta.SIZE_BYTES
        val m = metaU16At(metaBytes, off) and 0x7
        if (mode < 0) mode = m else if (m != mode) return elig // mixed mode
        for (layer in 0 until 4) {
            val en = metaBytes[off + 86 + layer].toInt() and 0xFF
            if (enabledFirst[layer] < 0) enabledFirst[layer] = en
            else if (en != enabledFirst[layer]) enabledConstant = false
        }
        if (metaU16At(metaBytes, off + 132) == 0) bgCntZero[2] = true
        if (metaU16At(metaBytes, off + 134) == 0) bgCntZero[3] = true
    }
    if (!enabledConstant) return elig
    for (layer in 0 until 4) {
        elig[layer] = isAffineLayer(mode, layer) &&
            enabledFirst[layer] != 0 && !bgCntZero[layer]
    }
    return elig
}

/** Whether [layer] is the bitmap BG layer in display [mode]:
 *  modes 3/4/5 use a bitmap BG2 (layer 2); every other mode and
 *  layer is not a bitmap layer. */
fun isBitmapLayer(mode: Int, layer: Int): Boolean =
    mode in 3..5 && layer == 2

/**
 * Bitmap supersampling eligibility (Phase 2.8), for the BG2 layer
 * of this frame. Reads the raw 160x144 metadata, like
 * [affineEligibleLayers], so no ScanlineMeta objects are allocated
 * on the hot path. Mirrors the host proof's bitmap_eligible
 * (verify-alpha17/bitmap_proof.py, E5).
 *
 * Rules (plan §4):
 * - The mode must be CONSTANT across all 160 scanlines and a
 *   bitmap mode (3, 4 or 5). A mid-frame mode switch falls back
 *   for the frame.
 * - BG2's enable bit must be constant across the frame and set.
 * - The BG2 matrix must be NON-IDENTITY on at least one scanline
 *   (pa=256, pb=pc=0, pd=256 is 1:1 — those frames keep the MMPX
 *   pass, which is already exact there).
 * - BG2 mosaic must be OFF on every scanline (mosaicEnable byte,
 *   offset 136, bit 2 clear). A mosaic-on frame falls back to the
 *   MMPX pass + the 2.6 composite mosaic re-application; the
 *   bitmap shader does no in-shader mosaic handling.
 * - bgCnt is NOT required: the bitmap path needs no map geometry
 *   (the test ROM sets BG2CNT=0 legitimately, and E2 proves the
 *   1x port exact with bgCnt 0 on every scanline).
 * A layer that is not eligible keeps its full-screen MMPX pass —
 * the layer is never lost, only its supersample.
 */
fun bitmapEligibleLayers(metaBytes: ByteArray): BooleanArray {
    require(metaBytes.size >= ScanlineMeta.SIZE_BYTES * ScanlineMeta.SCANLINES) {
        "metadata buffer too small for 160 scanlines"
    }
    val elig = BooleanArray(4)
    var mode = -1
    var enabledFirst = -1
    var enabledConstant = true
    var nonIdentity = false
    var mosaicOn = false
    for (y in 0 until ScanlineMeta.SCANLINES) {
        val off = y * ScanlineMeta.SIZE_BYTES
        val m = metaU16At(metaBytes, off) and 0x7
        if (mode < 0) mode = m else if (m != mode) return elig // mixed mode
        val en = metaBytes[off + 86 + 2].toInt() and 0xFF
        if (enabledFirst < 0) enabledFirst = en
        else if (en != enabledFirst) enabledConstant = false
        val pa = metaS16At(metaBytes, off + 60)
        val pb = metaS16At(metaBytes, off + 64)
        val pc = metaS16At(metaBytes, off + 68)
        val pd = metaS16At(metaBytes, off + 72)
        if (!bitmapMatrixIdentity(pa, pb, pc, pd)) nonIdentity = true
        if ((metaBytes[off + 136].toInt() and 0xFF) and 0x04 != 0) mosaicOn = true
    }
    if (!enabledConstant) return elig
    elig[2] = isBitmapLayer(mode, 2) && enabledFirst != 0 &&
        nonIdentity && !mosaicOn
    return elig
}

private fun metaS16At(bytes: ByteArray, off: Int): Int {
    val v = metaU16At(bytes, off)
    return if (v >= 32768) v - 65536 else v
}

private fun metaU16At(bytes: ByteArray, off: Int): Int =
    (bytes[off].toInt() and 0xFF) or
        ((bytes[off + 1].toInt() and 0xFF) shl 8)

