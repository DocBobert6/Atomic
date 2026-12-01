package app.atomic

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — alpha.72 (A): whole-chain static-frame skip (THERMAL-PLAN.md §A).
//
// When the emulated frame is provably identical to the last
// presented one, the entire GL chain is skipped and the last
// presented buffer is re-presented (RENDERMODE_WHEN_DIRTY: no
// request, no draw, zero GPU cost). The emulator keeps running
// (audio continues, input is watched); only the GL chain rests.
//
// The fingerprint is everything the layer chain's output is a
// function of: the five layer-plane pixels, the per-scanline
// metadata (which carries the BLDY fade), the palette history,
// the OAM data, the tile data, the resolved preset, and the
// surface size. The guards live OUTSIDE the fingerprint on
// purpose: a fade inhibits (its output animates even on static
// input), any input since the last frame forces a draw, an active
// M1 ablation toggle forces a draw (the measurement needs every
// frame), and a watchdog forces a full draw every 30 frames
// regardless — so even a fingerprint hole could only show a stale
// frame for half a second.
//
// Hashing is FNV-1a-64, the same hash the temporal-reuse tracker
// already trusts (TemporalReuse.kt): its step is a bijection in
// state, so a single-word difference — any 1-texel change, colour
// or flag — can NEVER collide. The plane hashes reuse
// [hashLayerPlane] itself, so the values are the oracle-pinned
// ones the reuse tracker already computes.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Watchdog: a full fresh draw at least this often, in frames. */
const val STATIC_SKIP_WATCHDOG_FRAMES = 30

/** FNV-1a-64 offset basis (also the hash of the empty input). */
const val FNV1A_64_OFFSET: Long = -3750763034362895579L // 0xcbf29ce484222325

private const val FNV1A_64_PRIME: Long = 1099511628211L // 0x100000001b3

/**
 * FNV-1a-64 over a buffer's bytes, in memory order. Runs on a
 * duplicate rewound to position 0 / limit capacity, so the
 * original buffer's position/limit are untouched — the caller
 * may pass a buffer uploadLayers has not normalised yet. The
 * byte sequence hashed is exactly the buffer's, so this equals
 * [hashLayerPlane] on a layer plane (pinned by test).
 */
fun fnv1a64(buf: ByteBuffer): Long {
    val dup = buf.duplicate().order(ByteOrder.nativeOrder())
    dup.position(0)
    dup.limit(dup.capacity())
    var h = FNV1A_64_OFFSET
    while (dup.hasRemaining()) {
        h = (h xor (dup.get().toLong() and 0xFFL)) * FNV1A_64_PRIME
    }
    return h
}

/** FNV-1a-64 over several buffers, fed in order. */
fun fnv1a64(vararg bufs: ByteBuffer): Long {
    var h = FNV1A_64_OFFSET
    for (buf in bufs) {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        dup.position(0)
        dup.limit(dup.capacity())
        while (dup.hasRemaining()) {
            h = (h xor (dup.get().toLong() and 0xFFL)) * FNV1A_64_PRIME
        }
    }
    return h
}

/** FNV-1a-64 over a byte array. */
fun fnv1a64(bytes: ByteArray): Long {
    var h = FNV1A_64_OFFSET
    for (b in bytes) {
        h = (h xor (b.toLong() and 0xFFL)) * FNV1A_64_PRIME
    }
    return h
}

/**
 * True when any scanline's metadata carries an ACTIVE fade: a
 * brightness fade (BLEND_BRIGHTEN / BLEND_DARKEN, CompositeRules)
 * with a non-zero BLDY. The fade animates over time even on static
 * input, so a frame with an active fade must never be skipped —
 * the meta bytes alone cannot prove the fade has stopped, because
 * the game may hold BLDY still for a frame and move it the next.
 * Reads the raw struct directly (ScanlineMeta layout: bldy u16 LE
 * at offset 6, blendEffect u8 at offset 76, stride 144) so the
 * renderer need not decode 160 structs to ask the question.
 */
fun metaHasActiveFade(meta: ByteBuffer): Boolean {
    val dup = meta.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    dup.position(0)
    dup.limit(dup.capacity())
    if (dup.remaining() < ScanlineMeta.FRAME_BYTES) return true
    // A meta buffer too short to read is malformed — the safe
    // direction is to inhibit, never to claim there is no fade.
    for (scanline in 0 until ScanlineMeta.SCANLINES) {
        val base = scanline * ScanlineMeta.SIZE_BYTES
        val bldy = dup.getShort(base + 6).toInt() and 0xFFFF
        if (bldy == 0) continue
        val effect = dup.get(base + 76).toInt() and 0xFF
        if (effect == CompositeRules.BLEND_BRIGHTEN || effect == CompositeRules.BLEND_DARKEN) {
            return true
        }
    }
    return false
}

/**
 * Everything the layer chain's output is a function of, for one
 * frame. A data class, so equality is content equality — except
 * [planeHashes], a List, which compares by content as well.
 * Hashes that are 0 with their `Present` flag false mean "no frame
 * of that kind arrived" (a fetch failure skips that frame's data):
 * absent on both sides compares equal, which is safe — the
 * fallback paths the renderer takes without that data are
 * deterministic functions of the same remaining inputs.
 */
data class StaticFrameFingerprint(
    /** FNV-1a-64 of each of the five layer planes, in order. */
    val planeHashes: List<Long>,
    /** FNV-1a-64 of the per-scanline metadata bytes. */
    val metaHash: Long,
    /** FNV-1a-64 of the affine palette history, or 0. */
    val paletteHash: Long,
    /** An affine frame arrived for this frame. */
    val affinePresent: Boolean,
    /** FNV-1a-64 of the OAM snapshot + sprite-index plane +
     *  generations, or 0. */
    val oamHash: Long,
    /** An OAM frame arrived for this frame. */
    val oamPresent: Boolean,
    /** FNV-1a-64 of the tile grid + versions, or 0. */
    val tileHash: Long,
    /** A tile frame arrived for this frame. */
    val tilePresent: Boolean,
    /** The resolved preset (colour profile, resolution, toggles). */
    val preset: PresetStore.ResolvedPreset,
    /** The surface size the frame is presented at. */
    val surfaceWidth: Int,
    val surfaceHeight: Int,
)

/**
 * The skip decision. Pure, so the rule is unit-testable
 * (see StaticFrameSkipTest).
 *
 * Skips exactly when every conjunct holds: a previous frame was
 * presented, the current frame's fingerprint equals it, the
 * watchdog has not fired, no fade is active, no input arrived
 * since the last frame, and no M1 ablation toggle is on. Any
 * single failure draws — the safe direction is always to draw.
 */
fun shouldSkipStaticFrame(
    previous: StaticFrameFingerprint?,
    current: StaticFrameFingerprint,
    framesSinceDraw: Int,
    fadeActive: Boolean,
    inputSinceLastFrame: Boolean,
    ablationActive: Boolean,
): Boolean {
    if (previous == null) return false
    if (previous != current) return false
    if (framesSinceDraw >= STATIC_SKIP_WATCHDOG_FRAMES) return false
    if (fadeActive) return false
    if (inputSinceLastFrame) return false
    if (ablationActive) return false
    return true
}
