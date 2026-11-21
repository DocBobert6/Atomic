package app.atomic

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — temporal stabilisation of static layers (Phase 3, item 5.5).
//
// A layer's 2x upscale output may be reused from the previous frame
// iff the toggle is on AND the 5.10 motion field says the layer is
// static (registers + palette, BG/OBJ split) AND its 1x plane hash
// equals the previous frame's AND its 2x producer is the same as the
// previous frame's AND (for affine/bitmap producers) the global VRAM
// version and epoch are unchanged. The conservative direction is
// fixed: unknown => changed, any single failing condition =>
// re-render. The picture is pixel-identical ON vs OFF by
// construction: reuse returns the exact previous 2x texture, and the
// gate proves its inputs unchanged; the composite re-reads current
// metadata + current 1x textures every frame (the 2.7 de-shimmer
// phase snap lives in composite.frag, not the upscale).
//
// The plane hash is what closes the two holes the motion field
// cannot see: OAM motion (a sprite that moved leaves no register
// trace — the field reports OBJ static whenever the globals are
// steady) and tile-pixel rewrites (char data changes neither a
// register nor the palette). The hash covers the captured plane
// exactly as the app sees it, INCLUDING the sprite-shaped holes the
// fork's BG capture punches where a higher-priority sprite wins the
// row pixel (software-bg.c: a BG pixel is stored only when the BG
// actually draws it) — a moving sprite over a BG layer blocks that
// layer's reuse, conservatively and correctly: the 2x texture is
// built from the holed plane, so the hash must include the holes or
// reuse could serve a texture whose holes are in the wrong place.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One 240x160 RGBA8888 layer plane, in bytes. */
const val TEMPORAL_PLANE_BYTES = 240 * 160 * 4 // 153,600

/** FNV-1a-64 constants (same as TileKey.kt). */
private const val FNV_OFFSET = -3750763034362895579L // 0xCBF29CE484222325
private const val FNV_PRIME = 0x100_0000_01B3L

/** The 2x producer that rendered a layer (see the 5.5 contract). */
const val PRODUCER_SCALEFX = 0
const val PRODUCER_STAMP = 1
const val PRODUCER_AFFINE = 2
const val PRODUCER_BITMAP = 3
/** Phase 3, 5.2: the layer was dither-inverted before its ScaleFX pass.
 *  Inversion state is part of the producer identity — a toggle flip
 *  or eligibility flip changes the producer, so 5.5 can never serve
 *  a texture rendered under the other inversion state. */
const val PRODUCER_SCALEFX_DITHER = 4

/** Phase 3, debanding: the layer was debanded (CPU ramp) before its
 *  ScaleFX pass. Debanding state is part of the producer identity, the
 *  same argument as dither: a toggle flip or a region appearing /
 *  disappearing changes the producer, so 5.5 can never serve a
 *  texture rendered under the other debanding state. */
const val PRODUCER_SCALEFX_DEBAND = 5

/** Phase 3, debanding + dither: the layer was debanded first and
 *  then dither-inverted before its ScaleFX pass. The two passes are
 *  disjoint by construction (E5a) and compose sequentially. */
const val PRODUCER_SCALEFX_DITHER_DEBAND = 6

/** Alpha.63: the OBJ layer was rendered by the affine-sprite 2x
 *  pass (OAM export, item 17) after its ScaleFX pass. The pass
 *  reads the raw OAM and the VRAM, so its output depends on the
 *  OAM snapshot and the VRAM as well as the plane — see
 *  [TemporalReuseTracker.update]'s [oamVersion] guard. */
const val PRODUCER_OAM_AFFINE = 7

/**
 * FNV-1a-64 over a layer plane's bytes, in memory order. Read as
 * u64 words (`duplicate().asLongBuffer()`, 19,200 words) with each
 * word's bytes fed least-significant first, so the byte sequence is
 * exactly the buffer's — the oracle (verify-alpha19/
 * temporal_proof.py E1) hashes the same bytes and pins the values.
 * The original buffer's position/limit are untouched (the hash runs
 * on a duplicate). The buffer must hold exactly one plane
 * ([TEMPORAL_PLANE_BYTES] bytes remaining); anything else is a
 * caller bug and fails loudly instead of hashing a prefix.
 *
 * Strength (plan §1.4): FNV-1a-64's step is a bijection in state,
 * so a single-word difference — any 1-texel change, colour or flag
 * — can NEVER collide. A multi-word difference could in principle
 * collide (64-bit birthday bound), but the gate's other conjuncts
 * (field + producer + versions) would have to fail silently too.
 */
fun hashLayerPlane(buf: ByteBuffer): Long {
    require(buf.remaining() == TEMPORAL_PLANE_BYTES) {
        "layer plane must be exactly $TEMPORAL_PLANE_BYTES bytes, got ${buf.remaining()}"
    }
    val longs = buf.duplicate().order(ByteOrder.nativeOrder()).asLongBuffer()
    var h = FNV_OFFSET
    while (longs.hasRemaining()) {
        var v = longs.get()
        repeat(8) {
            h = (h xor (v and 0xFFL)) * FNV_PRIME
            v = v ushr 8
        }
    }
    return h
}

/**
 * Retains the previous layer frame's reuse inputs and decides, per
 * layer, whether the previous frame's 2x output may be reused.
 * Pure Kotlin, no GLES — unit-testable through the pure-test runner.
 *
 * The renderer calls [update] once per layer frame, BEFORE the
 * per-layer loop, with the PREDICTED producers; after each dynamic
 * (non-reused) layer's pass it calls [noteActualProducer] with the
 * producer that actually rendered, so the next frame compares
 * against the stored texture's real producer — a predicted stamp
 * that fell back to ScaleFX (fill-cap exhaustion) must be recorded as
 * ScaleFX, or the next frame would reuse a stamp-labelled ScaleFX
 * texture. Reused layers need no correction: their texture (and
 * its producer) is unchanged.
 */
class TemporalReuseTracker {
    private var prevHashes: LongArray? = null
    private var prevProducers: IntArray? = null
    private var prevVramVersion: Int? = null
    private var prevEpoch: Int? = null
    private var prevOamVersion: Int? = null
    private var lastEnabled: Boolean? = null

    /**
     * Reuse decisions for this frame. [field] is the 5.10 motion
     * field (null only before the first layer frame — treated as
     * all-changed). [hashes]/[producers] are this frame's per-layer
     * plane hashes and PREDICTED producers. [vramVersion]/[epoch]
     * are the current affine frame's versions (null when no affine
     * frame arrived — then no affine/bitmap producer exists, so the
     * guard is vacuous). [oamVersion] is the current OAM frame's
     * generation at the last scanline (null when no OAM frame
     * arrived — then no OAM-affine producer exists, so the guard
     * is vacuous). [enabled] is the resolved toggle.
     */
    fun update(
        field: MotionField?,
        hashes: LongArray,
        producers: IntArray,
        vramVersion: Int?,
        epoch: Int?,
        enabled: Boolean,
        oamVersion: Int? = null,
    ): BooleanArray {
        require(hashes.size == MOTION_LAYERS) { "hashes must hold 5 layers" }
        require(producers.size == MOTION_LAYERS) { "producers must hold 5 layers" }
        val out = BooleanArray(MOTION_LAYERS)
        val flipped = lastEnabled != null && enabled != lastEnabled
        lastEnabled = enabled
        if (!enabled) {
            // Toggle off: nothing reuses, and the retained state is
            // dropped — a later re-enable starts from a fresh
            // baseline (the renderer re-renders every layer anyway,
            // since reuseValid is cleared on the flip).
            clearRetained()
            return out
        }
        val prevH = prevHashes
        val prevP = prevProducers
        if (flipped || prevH == null || prevP == null) {
            // First frame, or a toggle flip: establish the baseline
            // from this frame; everything renders fresh this frame.
            record(hashes, producers, vramVersion, epoch, baseline = true, oamVersion = oamVersion)
            return out
        }
        for (i in 0 until MOTION_LAYERS) {
            out[i] = decide(i, field, hashes[i], producers[i], vramVersion, epoch, prevH, prevP, oamVersion)
        }
        // Retain this frame's inputs for the next frame. Reused
        // layers keep their previous producer (the stored texture
        // is unchanged, and its producer equals the prediction —
        // the decision above just proved it); dynamic layers take
        // the prediction provisionally, corrected after the pass by
        // [noteActualProducer]. Hashes are equal where reused, new
        // where dynamic — either way the current hash is retained.
        record(hashes, producers, vramVersion, epoch, baseline = false, decisions = out, oamVersion = oamVersion)
        return out
    }

    /** Record the producer that actually rendered [layer]. */
    fun noteActualProducer(layer: Int, producer: Int) {
        prevProducers?.set(layer, producer)
    }

    /** Drop all retained state (context loss, layers-off, toggle flip). */
    fun reset() {
        clearRetained()
        lastEnabled = null
    }

    private fun clearRetained() {
        prevHashes = null
        prevProducers = null
        prevVramVersion = null
        prevEpoch = null
        prevOamVersion = null
    }

    private fun record(
        hashes: LongArray,
        producers: IntArray,
        vramVersion: Int?,
        epoch: Int?,
        baseline: Boolean,
        decisions: BooleanArray? = null,
        oamVersion: Int? = null,
    ) {
        val prevH = prevHashes ?: LongArray(MOTION_LAYERS).also { prevHashes = it }
        val prevP = prevProducers ?: IntArray(MOTION_LAYERS).also { prevProducers = it }
        for (i in 0 until MOTION_LAYERS) {
            prevH[i] = hashes[i]
            // Baseline: every layer renders fresh, so every
            // producer is provisional (corrected after the pass).
            // Steady state: reused layers keep their producer.
            if (baseline || decisions?.get(i) == false) {
                prevP[i] = producers[i]
            }
        }
        prevVramVersion = vramVersion
        prevEpoch = epoch
        prevOamVersion = oamVersion
    }

    private fun decide(
        i: Int,
        field: MotionField?,
        hash: Long,
        producer: Int,
        vramVersion: Int?,
        epoch: Int?,
        prevH: LongArray,
        prevP: IntArray,
        oamVersion: Int?,
    ): Boolean {
        // The 5.10 floor: registers + palette (BG/OBJ split).
        if (field == null || !field.staticLayers[i]) return false
        // Content: the plane hash (OAM motion + tile rewrites).
        if (hash != prevH[i]) return false
        // Algorithm switch: a different producer may produce a
        // different 2x output from the same 1x plane.
        if (producer != prevP[i]) return false
        // Minification hole (affine/bitmap only): the 2x pass can
        // sample texels the 1x plane skips, so a VRAM write or a
        // save-state load invalidates the texture even when the
        // plane hash is unchanged. Unknown versions mean changed.
        if (producer == PRODUCER_AFFINE || producer == PRODUCER_BITMAP) {
            if (vramVersion == null || epoch == null) return false
            if (vramVersion != prevVramVersion || epoch != prevEpoch) return false
        }
        // Minification hole, OAM-affine only: the sprite pass reads
        // the raw OAM snapshot AND the VRAM, so an OAM write or a
        // VRAM write invalidates the texture even when the plane
        // hash is unchanged (the winning sprite's matrix can change
        // while its 1x pixels stay identical — a rotated sprite at
        // the same position covers the same 1x pixels — and a tile
        // rewrite can change texels the 1x plane skips). [oamVersion]
        // is the generation at the last scanline: it changes whenever
        // OAM was written at any point up to the end of the frame,
        // and no writes at all means the OAM is identical (the plane
        // hash covers content changes). Unknown versions mean
        // changed.
        if (producer == PRODUCER_OAM_AFFINE) {
            if (oamVersion == null) return false
            if (oamVersion != prevOamVersion) return false
            if (vramVersion == null || epoch == null) return false
            if (vramVersion != prevVramVersion || epoch != prevEpoch) return false
        }
        return true
    }
}
