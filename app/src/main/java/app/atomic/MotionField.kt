package app.atomic

// Atomic — per-scanline motion field (Phase 3, item 5.10, pure Kotlin).
//
// The correctness layer underneath the temporal ideas (5.5 temporal
// stabilisation, 5.2 dither inversion, 5.4 palette-aware
// reconstruction): the per-scanline, per-layer displacement and
// change between this frame and the previous one, diffed from the
// per-scanline snapshots the core already delivers — scroll,
// palette, affine and window registers (see the coverage table in
// PHASE-3-5-10-PLAN.md §1.1). The host proof
// (verify-alpha18/motion_proof.py, exit 0: 66 passed) is the
// authority for every rule below; this file mirrors its oracle
// exactly (same offsets, same mod-512 wrap, same conservatism).
// The oracle caught two bugs during the proof — a missing
// scroll-change flag in the text branch, and a wrong affine base
// value in a fixture — so the Kotlin port does not repeat them:
// a nonzero scroll delta ALWAYS sets changed (see diffMotion).
//
// Conservatism (normative — 5.5 must not invent a narrower test):
// `changed` is true if ANY input that could affect the layer's
// picture changed on that scanline — the layer's own scroll /
// affine parameters / BGCNT / priority / enabled / mosaic-enable,
// OR any global input (mode, DISPCNT enables, BLDCNT/BLDALPHA/BLDY,
// MOSAIC, window segments/controls, backdrop, forced blank). Global
// changes mark ALL layers changed on that scanline: over-marking
// costs a re-render, under-marking would freeze a changed layer.
// The field NEVER under-marks on register inputs. Unknown means
// changed: the first frame after start is all-changed, and a frame
// that arrives without palette history is all-changed (see
// [combine] and [MotionFieldTracker]).
//
// What the field does NOT contain: no per-sprite vectors (OAM is not
// snapshotted — plan §5; OBJ gets dx=dy=0 and `changed` from global
// inputs + palette only), no tile-grid diff (the grid is already
// versioned per slot + palette), no VRAM diff (versions cover it at
// slot granularity).
// SPDX-License-Identifier: GPL-3.0-or-later

/** Exact raw affine-parameter deltas for one scanline, in the core's
 *  own units: sx/sy in s8.8 fixed point, pa/pb/pc/pd as s16. A
 *  consumer evaluates the displacement at any output x as
 *  (dsx + x*dpa, dsy + x*dpc) in s8.8. */
data class AffineDelta(
    val dsx: Int,
    val dsy: Int,
    val dpa: Int,
    val dpb: Int,
    val dpc: Int,
    val dpd: Int,
)

/** One layer on one scanline: its motion since the previous frame
 *  and whether any input that could affect its picture changed.
 *  Text layers carry dx/dy as the HOFS/VOFS register deltas mod 512
 *  in (-256, 256]; affine/bitmap layers carry dx/dy as the
 *  scanline-start source-point deltas in whole texels (truncated
 *  toward zero — the sub-texel remainder lives in [affineDelta]);
 *  OBJ carries dx=dy=0 and affineDelta=null (no scroll register
 *  exists for sprites). */
data class LayerMotion(
    val dx: Int,
    val dy: Int,
    val changed: Boolean,
    val affineDelta: AffineDelta?,
)

/** The motion field for one frame: 160 scanlines x 5 layers (BG0-3
 *  + OBJ), plus the frame rollup. [staticLayers] is the 5.5
 *  reuse-gate input: true when the layer is unchanged on ALL 160
 *  scanlines (changed false and dx/dy zero everywhere). */
data class MotionField(
    val perScanline: Array<Array<LayerMotion>>,
    val staticLayers: BooleanArray,
    val anyMotion: Boolean,
) {
    // Data-class equality on arrays needs content comparison; only
    // used by tests, so keep it explicit.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MotionField) return false
        if (!staticLayers.contentEquals(other.staticLayers)) return false
        if (anyMotion != other.anyMotion) return false
        if (perScanline.size != other.perScanline.size) return false
        for (y in perScanline.indices) {
            if (!perScanline[y].contentEquals(other.perScanline[y])) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = staticLayers.contentHashCode()
        result = 31 * result + anyMotion.hashCode()
        for (row in perScanline) result = 31 * result + row.contentHashCode()
        return result
    }
}

/** Per-scanline palette change, split BG/OBJ (palette entries 0-255
 *  are BG, 256-511 are OBJ). A row differs iff any entry differs. */
data class PaletteChange(
    val changedBg: BooleanArray,
    val changedObj: BooleanArray,
)

const val MOTION_SCANLINES = 160
const val MOTION_LAYERS = 5
const val MOTION_PALETTE_ROWS = 160
const val MOTION_PALETTE_COLS = 512
const val MOTION_PALETTE_ENTRY_BYTES = 4 // RGBA8888 history entries
const val MOTION_PALETTE_HISTORY_BYTES =
    MOTION_PALETTE_ROWS * MOTION_PALETTE_COLS * MOTION_PALETTE_ENTRY_BYTES

private fun metaU16At(bytes: ByteArray, off: Int): Int =
    (bytes[off].toInt() and 0xFF) or
        ((bytes[off + 1].toInt() and 0xFF) shl 8)

private fun metaS16At(bytes: ByteArray, off: Int): Int {
    val v = metaU16At(bytes, off)
    return if (v >= 32768) v - 65536 else v
}

private fun metaS32At(bytes: ByteArray, off: Int): Int =
    (bytes[off].toInt() and 0xFF) or
        ((bytes[off + 1].toInt() and 0xFF) shl 8) or
        ((bytes[off + 2].toInt() and 0xFF) shl 16) or
        (bytes[off + 3].toInt() shl 24)

/** Register delta mod 512 in (-256, 256]: a VOFS wrap 510 -> 2 is
 *  dy=+4, not -508. floorMod semantics (Kotlin's Math.floorMod,
 *  like Python's % on the oracle side). */
internal fun wrap512(d: Int): Int = Math.floorMod(d + 256, 512) - 256

/** Whether [layer] is a text BG in display [mode]: mode 0 -> all,
 *  mode 1 -> BG0/BG1 only, modes 2-5 -> none (affine/bitmap). */
private fun isTextLayer(mode: Int, layer: Int): Boolean = when (mode) {
    0 -> layer in 0..3
    1 -> layer in 0..1
    else -> false
}

/** True if any frame-global input changed on scanline [y]: the whole
 *  DISPCNT register, BLDCNT/BLDALPHA/BLDY, backdrop, MOSAIC, the
 *  blend/blank/stereo bytes, nWindows, the window segments/controls
 *  and the OBJWIN mask. */
private fun globalChanged(prev: ByteArray, curr: ByteArray, y: Int): Boolean {
    val po = y * ScanlineMeta.SIZE_BYTES
    val co = y * ScanlineMeta.SIZE_BYTES
    if (metaU16At(prev, po + 0) != metaU16At(curr, co + 0)) return true
    for (off in intArrayOf(2, 4, 6, 8, 10)) {
        if (metaU16At(prev, po + off) != metaU16At(curr, co + off)) return true
    }
    for (off in 76..80) {
        if (prev[po + off] != curr[co + off]) return true
    }
    for (off in 90..101) {
        if (prev[po + off] != curr[co + off]) return true
    }
    for (off in 102..131) {
        if (prev[po + off] != curr[co + off]) return true
    }
    return false
}

/**
 * The register-only motion field between two frames' raw metadata
 * (160 x 144 bytes each — no ScanlineMeta objects are allocated on
 * the hot path, same pattern as [affineEligibleLayers]). The mode
 * comes from the CURRENT frame's DISPCNT; a mode change is itself a
 * global change, so the layer kind is the current mode's. A layer
 * that is not drawn in this mode gets dx=dy=0 and `changed` from
 * global inputs only.
 */
fun diffMotion(prevMeta: ByteArray, currMeta: ByteArray): MotionField {
    require(prevMeta.size >= ScanlineMeta.FRAME_BYTES &&
        currMeta.size >= ScanlineMeta.FRAME_BYTES) {
        "metadata buffer too small for 160 scanlines"
    }
    val perScanline = Array(MOTION_SCANLINES) { Array(MOTION_LAYERS) {
        LayerMotion(0, 0, false, null)
    } }
    for (y in 0 until MOTION_SCANLINES) {
        val po = y * ScanlineMeta.SIZE_BYTES
        val co = y * ScanlineMeta.SIZE_BYTES
        val mode = metaU16At(currMeta, co + 0) and 0x7
        val glob = globalChanged(prevMeta, currMeta, y)
        for (layer in 0 until 4) {
            var dx = 0
            var dy = 0
            var aff: AffineDelta? = null
            var own = false
            if (isTextLayer(mode, layer)) {
                val dh = wrap512(
                    metaU16At(currMeta, co + 44 + 2 * layer) -
                        metaU16At(prevMeta, po + 44 + 2 * layer))
                val dv = wrap512(
                    metaU16At(currMeta, co + 52 + 2 * layer) -
                        metaU16At(prevMeta, po + 52 + 2 * layer))
                // The oracle bug, pinned here: a nonzero scroll
                // delta MUST set changed (the proof's E2.2/E2.3/E3
                // caught the oracle forgetting this).
                if (dh != 0 || dv != 0) own = true
                // bgCntText[2]: BG0CNT at 138, BG1CNT at 140.
                // 0 is a legitimate value, not "unknown" — 0->0 is
                // unchanged, 0->nonzero is changed (plan §1.2).
                if (layer in 0..1 &&
                    metaU16At(currMeta, co + 138 + 2 * layer) !=
                    metaU16At(prevMeta, po + 138 + 2 * layer)
                ) own = true
                dx = dh
                dy = dv
            } else if (isAffineLayer(mode, layer) || isBitmapLayer(mode, layer)) {
                val ai = layer - 2 // 0 for BG2, 1 for BG3
                val dsx = metaS32At(currMeta, co + 28 + 4 * ai) -
                    metaS32At(prevMeta, po + 28 + 4 * ai)
                val dsy = metaS32At(currMeta, co + 36 + 4 * ai) -
                    metaS32At(prevMeta, po + 36 + 4 * ai)
                val dpa = metaS16At(currMeta, co + 60 + 2 * ai) -
                    metaS16At(prevMeta, po + 60 + 2 * ai)
                val dpb = metaS16At(currMeta, co + 64 + 2 * ai) -
                    metaS16At(prevMeta, po + 64 + 2 * ai)
                val dpc = metaS16At(currMeta, co + 68 + 2 * ai) -
                    metaS16At(prevMeta, po + 68 + 2 * ai)
                val dpd = metaS16At(currMeta, co + 72 + 2 * ai) -
                    metaS16At(prevMeta, po + 72 + 2 * ai)
                val drx = metaS32At(currMeta, co + 12 + 4 * ai) -
                    metaS32At(prevMeta, po + 12 + 4 * ai)
                val dry = metaS32At(currMeta, co + 20 + 4 * ai) -
                    metaS32At(prevMeta, po + 20 + 4 * ai)
                // Kotlin Int division truncates toward zero, matching
                // the oracle's trunc_div256.
                dx = dsx / 256
                dy = dsy / 256
                aff = AffineDelta(dsx, dsy, dpa, dpb, dpc, dpd)
                if (dsx != 0 || dsy != 0 || dpa != 0 || dpb != 0 ||
                    dpc != 0 || dpd != 0 || drx != 0 || dry != 0
                ) own = true
                // bgCnt[2] (affine map geometry); bitmap layers too
                // (conservative: any BGCNT change marks the layer).
                if (metaU16At(currMeta, co + 132 + 2 * ai) !=
                    metaU16At(prevMeta, po + 132 + 2 * ai)
                ) own = true
            }
            // The layer's own decoded fields: priority, enabled,
            // mosaic-enable bit. Checked for every BG layer,
            // including one not drawn in this mode (conservative).
            if (prevMeta[po + 82 + layer] != currMeta[co + 82 + layer]) own = true
            if (prevMeta[po + 86 + layer] != currMeta[co + 86 + layer]) own = true
            if (((prevMeta[po + 136].toInt() and 0xFF) shr layer) and 1 !=
                ((currMeta[co + 136].toInt() and 0xFF) shr layer) and 1
            ) own = true
            perScanline[y][layer] = LayerMotion(dx, dy, glob || own, aff)
        }
        // OBJ: no scroll register exists; global inputs only.
        perScanline[y][4] = LayerMotion(0, 0, glob, null)
    }
    val staticLayers = BooleanArray(MOTION_LAYERS) { layer ->
        (0 until MOTION_SCANLINES).all { y ->
            val m = perScanline[y][layer]
            !m.changed && m.dx == 0 && m.dy == 0
        }
    }
    return MotionField(
        perScanline, staticLayers,
        staticLayers.any { !it },
    )
}

/**
 * Per-scanline palette change between two per-scanline palette
 * histories (160 rows x 512 RGBA8888 entries each). Entries 0-255
 * are BG, 256-511 are OBJ. A row differs iff any entry differs.
 */
fun paletteChangedRows(prevHist: ByteArray, currHist: ByteArray): PaletteChange {
    require(prevHist.size >= MOTION_PALETTE_HISTORY_BYTES &&
        currHist.size >= MOTION_PALETTE_HISTORY_BYTES) {
        "palette history buffer too small for 160x512 entries"
    }
    val rowBytes = MOTION_PALETTE_COLS * MOTION_PALETTE_ENTRY_BYTES
    val bgHalf = 256 * MOTION_PALETTE_ENTRY_BYTES
    val changedBg = BooleanArray(MOTION_SCANLINES)
    val changedObj = BooleanArray(MOTION_SCANLINES)
    for (y in 0 until MOTION_SCANLINES) {
        val o = y * rowBytes
        changedBg[y] = rangeDiffers(prevHist, o, currHist, o, bgHalf)
        changedObj[y] = rangeDiffers(
            prevHist, o + bgHalf, currHist, o + bgHalf, rowBytes - bgHalf)
    }
    return PaletteChange(changedBg, changedObj)
}

/** True iff the two byte ranges differ (early exit on first diff;
 *  no allocation — the palette diff runs once per layer frame). */
private fun rangeDiffers(
    a: ByteArray, aOff: Int, b: ByteArray, bOff: Int, len: Int,
): Boolean {
    for (i in 0 until len) {
        if (a[aOff + i] != b[bOff + i]) return true
    }
    return false
}

/**
 * Folds palette change into a register-only field. [pal] == null
 * (no palette history arrived for this frame) means the palette is
 * assumed CHANGED everywhere: a missed palette change would freeze
 * a palette-animated layer, while a false positive only re-renders.
 * This is the 5.5 change-test rule, decided here so 5.5 does not
 * re-decide it: the change test MUST include palette RAM.
 */
fun combine(motion: MotionField, pal: PaletteChange?): MotionField {
    val perScanline = Array(MOTION_SCANLINES) { y ->
        Array(MOTION_LAYERS) { layer ->
            val m = motion.perScanline[y][layer]
            val changed = when {
                pal == null -> true
                layer < 4 && pal.changedBg[y] -> true
                layer == 4 && pal.changedObj[y] -> true
                else -> m.changed
            }
            if (changed == m.changed) m else m.copy(changed = true)
        }
    }
    val staticLayers = BooleanArray(MOTION_LAYERS) { layer ->
        (0 until MOTION_SCANLINES).all { y ->
            val m = perScanline[y][layer]
            !m.changed && m.dx == 0 && m.dy == 0
        }
    }
    return MotionField(
        perScanline, staticLayers,
        staticLayers.any { !it },
    )
}

/**
 * Retains the previous frame's metadata (+ palette history, when
 * delivered) and returns the motion field for each new frame. The
 * first update after start returns everything `changed` (no previous
 * frame exists to diff against). A frame that arrives WITHOUT palette
 * history clears the retained history, so the next delivery is
 * treated as a fresh pairing (all-changed) rather than compared
 * against a stale history — a palette change that appears and
 * reverts entirely inside a no-delivery gap is invisible, but a
 * failed fetch is in practice persistent (core unavailable), not
 * transient, and the consequence is one all-changed frame, never a
 * frozen layer. Holds no GL state, so no reset is needed on context
 * loss: the diff stays meaningful across it.
 */
class MotionFieldTracker {
    private var prevMeta: ByteArray? = null
    private var prevPal: ByteArray? = null
    // Retained-history buffers, reused across frames: the retained
    // state is still a COPY of the delivered bytes — never an alias
    // of a live input buffer — the copy just lands in a private
    // buffer instead of a fresh array each frame (P2). The buffers
    // are only ever read by the diff above and written here, so no
    // consumer can observe a stale or overwritten copy.
    private var prevMetaBuf: ByteArray? = null
    private var prevPalBuf: ByteArray? = null

    fun update(metaBytes: ByteArray, paletteHistoryBytes: ByteArray?): MotionField {
        val prev = prevMeta
        val field = if (prev == null) {
            allChangedField()
        } else {
            val pal = if (paletteHistoryBytes != null && prevPal != null) {
                paletteChangedRows(prevPal!!, paletteHistoryBytes)
            } else {
                null
            }
            combine(diffMotion(prev, metaBytes), pal)
        }
        prevMeta = retain(metaBytes, prevMetaBuf)
        prevMetaBuf = prevMeta
        // Null clears: never pair a history with the wrong frame.
        prevPal = paletteHistoryBytes?.let { retain(it, prevPalBuf) }
        prevPalBuf = prevPal
        return field
    }

    /** Copies [src] into [buf] (a fresh array when [buf] is null or
     *  the wrong size — e.g. the first frame, or a palette history
     *  whose size changed). The caller keeps the returned array as
     *  the buffer for the next frame. */
    private fun retain(src: ByteArray, buf: ByteArray?): ByteArray {
        val dst = if (buf == null || buf.size != src.size) ByteArray(src.size) else buf
        src.copyInto(dst)
        return dst
    }

    fun reset() {
        prevMeta = null
        prevPal = null
    }

    private fun allChangedField(): MotionField {
        val perScanline = Array(MOTION_SCANLINES) {
            Array(MOTION_LAYERS) { LayerMotion(0, 0, true, null) }
        }
        return MotionField(perScanline, BooleanArray(MOTION_LAYERS), true)
    }
}
