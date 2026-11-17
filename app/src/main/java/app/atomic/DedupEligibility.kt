package app.atomic

// Atomic — tile-dedup per-layer eligibility (Phase 2.2, pure Kotlin).
//
// Decides, per BG layer and per frame, whether the layer may be
// stamped from the atlas or must keep its full-screen MMPX pass.
// Reads the raw 160x144 metadata the core captured (the same bytes
// the GL side uploads as a texture), so no ScanlineMeta objects are
// allocated on the hot path.
//
// Rules (plan §4 + the oracle's bitmap-frame-2 lesson):
// - The mode, the BG-mosaic size and each layer's enable bit must be
//   CONSTANT across all 160 scanlines. A mid-frame mode switch (the
//   bitmap ROM's frame 2: modes [0, 3] across scanlines) leaves a
//   layer buffer with bitmap content but an empty grid — deduping
//   from scanline-0 metadata would stamp one atlas entry over the
//   whole layer. Any mid-frame change falls back for the frame.
// - Any nonzero BG mosaic size in any scanline -> ALL BG layers fall
//   back for the frame (conservative; the metadata carries no
//   per-BG mosaic-enable, so a mosaic'd layer's screen tiles do not
//   correspond 1:1 to source tiles).
// - Mode matrix (mode constant across the frame):
//     mode 0: BG0-3 dedup (text) | OBJ full pass
//     mode 1: BG0/BG1 dedup (text) | BG2 affine full pass | BG3 not drawn
//     mode 2: BG2/BG3 affine full pass | BG0/BG1 not drawn
//     mode 3/4/5: BG2 bitmap full pass | the rest not drawn
//   OBJ always keeps its full-screen MMPX pass (§3.6) — it is not
//   part of this decision.
// - A layer whose enable bit is clear (or changes mid-frame) is not
//   eligible: its buffer is empty/stale and the grid holds nothing
//   for it.
// SPDX-License-Identifier: GPL-3.0-or-later

object DedupEligibility {
    private const val META_SIZE = 144
    private const val SCANLINES = 160

    /** Per-layer eligibility for this frame (index 0..3 = BG0..BG3). */
    fun eligibleLayers(metaBytes: ByteArray): BooleanArray {
        require(metaBytes.size >= META_SIZE * SCANLINES) {
            "metadata buffer too small for 160 scanlines"
        }
        val elig = BooleanArray(4)
        // Mode must be constant across the frame.
        var mode = -1
        var mosaicAny = false
        val enabledFirst = IntArray(4) { -1 }
        var enabledConstant = true
        for (y in 0 until SCANLINES) {
            val off = y * META_SIZE
            val m = u16(metaBytes, off) and 0x7
            if (mode < 0) mode = m else if (m != mode) return elig // mixed mode
            if ((u16(metaBytes, off + 10) and 0xFF) != 0) mosaicAny = true
            for (layer in 0 until 4) {
                val en = metaBytes[off + 86 + layer].toInt() and 0xFF
                if (enabledFirst[layer] < 0) enabledFirst[layer] = en
                else if (en != enabledFirst[layer]) enabledConstant = false
            }
        }
        if (mosaicAny) return elig // conservative mosaic rule
        if (!enabledConstant) return elig
        when (mode) {
            0 -> for (layer in 0 until 4) {
                elig[layer] = enabledFirst[layer] != 0
            }
            1 -> for (layer in 0 until 2) {
                elig[layer] = enabledFirst[layer] != 0
            }
            // Modes 2-5: affine / bitmap layers keep the full pass.
            else -> { /* all false */ }
        }
        return elig
    }

    private fun u16(bytes: ByteArray, off: Int): Int =
        (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8)
}
