package app.atomic

// Atomic — tile-dedup atlas slot table (Phase 2.2, pure Kotlin).
//
// One shared GPU atlas (1024x1024 RGBA8, 16x16 slots -> 4,096
// slots) for all BG layers. This class is the CPU-side slot table:
// which atlas key lives in which slot, LRU eviction, and the
// per-frame fill cap. It holds no GL state — the renderer owns the
// texture and does the fills/stamps; this table only decides.
//
// Invalidation (§3.4 truth table):
// - Palette / VRAM write: LAZY. The key carries the palette and
//   VRAM versions the patch uses, so a write changes the key and
//   the lookup misses — no sweep, no explicit eviction. (The core
//   bumps a per-palette generation and a per-32-byte-slot
//   generation on every write; the key is rebuilt from the current
//   generations each frame.)
// - Save-state load / renderer reset: the core bumps a global epoch
//   (in every key). The renderer watches the epoch and calls
//   [dropAll] when it changes — the old entries are orphaned and
//   would only be evicted by LRU, so dropping is cleaner.
// - Colour-correction toggle: the layer colours the bridge delivers
//   change globally. The renderer watches the resolved CC strength
//   and calls [dropAll] when it changes.
// - Layers toggle off/on: the renderer calls [dropAll] on enable —
//   never serve entries filled under a different toggle state.
// - GL context loss: the renderer drops the atlas texture with the
//   other GL objects and calls [dropAll].
// - Scroll, sprite movement, mode switch to another text mode: NOT
//   invalidations. Scroll moves stamp positions only; sprites
//   don't touch BG entries; mode switches are per-layer
//   eligibility (DedupEligibility), not atlas drops.
// - Grid-overflow flag (core): the renderer drops DEDUP FOR THE
//   FRAME (falls back to the full pass), not the atlas — the
//   entries are still valid, the frame's grid is not.
// SPDX-License-Identifier: GPL-3.0-or-later

class TileAtlas {
    companion object {
        const val ATLAS_SIZE = 1024
        const val SLOT_PX = 16
        const val SLOTS_PER_ROW = ATLAS_SIZE / SLOT_PX // 64
        const val SLOT_COUNT = SLOTS_PER_ROW * SLOTS_PER_ROW // 4096
        const val FILL_CAP_PER_FRAME = 256
        const val MISS = -1
    }

    private val slotKey = LongArray(SLOT_COUNT) { 0L }
    private val slotUsed = BooleanArray(SLOT_COUNT)
    private val slotLastFrame = IntArray(SLOT_COUNT)
    private val byKey = HashMap<Long, Int>(SLOT_COUNT * 2)

    /** Fills used so far this frame (reset by [beginFrame]). */
    var fillsUsed: Int = 0
        private set

    private var frameNumber: Int = 0

    /** Starts a frame: resets the fill cap. [frame] is a
     *  monotonically increasing frame counter (for LRU). */
    fun beginFrame(frame: Int) {
        frameNumber = frame
        fillsUsed = 0
    }

    /** Returns the slot holding [key], or [MISS]. A hit refreshes
     *  the slot's last-used frame. */
    fun lookup(key: Long): Int {
        val slot = byKey[key] ?: return MISS
        slotLastFrame[slot] = frameNumber
        return slot
    }

    /**
     * Allocates a slot for [key] (the caller fills it on the GPU
     * immediately after). Returns [MISS] when the per-frame fill cap
     * is reached — the caller must then fall back to the full-screen
     * MMPX pass for that layer this frame (the picture stays
     * correct; the atlas catches up over following frames).
     * Prefers a free slot; otherwise evicts the least-recently-used
     * slot. If [key] is already present, returns its slot (no fill).
     */
    fun allocate(key: Long): Int {
        byKey[key]?.let { slot ->
            slotLastFrame[slot] = frameNumber
            return slot
        }
        if (fillsUsed >= FILL_CAP_PER_FRAME) return MISS
        var slot = -1
        for (i in 0 until SLOT_COUNT) {
            if (!slotUsed[i]) { slot = i; break }
        }
        if (slot < 0) {
            // Full: evict the least-recently-used slot.
            var oldest = Int.MAX_VALUE
            for (i in 0 until SLOT_COUNT) {
                if (slotLastFrame[i] < oldest) {
                    oldest = slotLastFrame[i]
                    slot = i
                }
            }
            byKey.remove(slotKey[slot])
        }
        slotKey[slot] = key
        slotUsed[slot] = true
        slotLastFrame[slot] = frameNumber
        byKey[key] = slot
        fillsUsed++
        return slot
    }

    /** Drops every entry (epoch / CC / layers-toggle / context loss). */
    fun dropAll() {
        byKey.clear()
        slotUsed.fill(false)
        slotLastFrame.fill(0)
        fillsUsed = 0
    }

    /** Number of slots currently occupied. */
    fun usedSlots(): Int = byKey.size

    /** The atlas pixel origin (sx, sy) of [slot]. */
    fun slotOrigin(slot: Int): Pair<Int, Int> =
        Pair((slot % SLOTS_PER_ROW) * SLOT_PX, (slot / SLOTS_PER_ROW) * SLOT_PX)
}
