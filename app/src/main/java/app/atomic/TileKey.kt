package app.atomic

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — tile-dedup atlas keys (Phase 2.2, pure Kotlin).
//
// Mirrors the host oracle (verify-alpha9/dedup_check.py `cell_key`)
// byte for byte: the same 36 grid keys, coverage mask, patch
// alignment, palette/VRAM versions and epoch, hashed with FNV-1a
// 64-bit. The Kotlin and Python keys MUST agree on the same inputs —
// TileKeyTest checks the Kotlin keys against vectors the oracle
// computed on the scroll-ROM corpus, so a drift in either
// implementation is caught, not shipped.
//
// Key layout (u32, from the fork's atomic-tiles.h): bits 0-16 VRAM
// char byte-address; 17-20 palette; 21 depth (0=4bpp, 1=8bpp);
// 22 HFLIP; 23 VFLIP; 24 BG/OBJ tag (always 0 for BG tiles).
// Key 0 = "no tile here" (uncovered cell, affine layer, bitmap mode).
//
// The atlas key is hash64(36 grid keys || 12x12 coverage mask ||
// patch alignment || palette versions || VRAM versions || epoch).
// The alignment (the §2.1 correction, oracle-proved) is what makes
// the key complete: a patch texel's colour comes from its tile at a
// within-tile position ((x+HOFS)%8, (y+VOFS)%8), so two cells with
// the same tile context but different alignment have different
// patches. Per patch row r (buffer row y_r, clamped):
// rowOff[r] = (y_r+VOFS(y_r))%8, hofsMod[r] = HOFS(y_r)%8, plus the
// horizontal clamp amounts (left/right, 0 or 2).
// SPDX-License-Identifier: GPL-3.0-or-later

object TileKey {
    const val LAYERS = 4
    const val ROWS = 160
    const val COLS = 32 // grid columns per row (lattice col -1..30, stored +1)
    const val GRID_CELLS = LAYERS * ROWS * COLS // 20480 u32 keys
    const val GRID_BYTES = GRID_CELLS * 4 // 81920
    const val PALETTE_GENS = 32
    const val VRAM_SLOTS = 3072
    const val VERSIONS_U32 = PALETTE_GENS + VRAM_SLOTS + 2 // + epoch + flags
    const val VERSIONS_BYTES = VERSIONS_U32 * 4 // 12424
    const val EPOCH_INDEX = PALETTE_GENS + VRAM_SLOTS
    const val FLAGS_INDEX = EPOCH_INDEX + 1
    const val FLAG_GRID_OVERFLOW = 1

    const val CELLS_X = 30
    const val CELLS_Y = 20
    const val FLAG_COVERED = 0x80

    const val KEY_ADDR_MASK = 0x1FFFF
    const val KEY_PAL_SHIFT = 17
    const val KEY_PAL_MASK = 0xF
    const val KEY_DEPTH_8BPP = 1 shl 21

    private const val FNV_OFFSET = -3750763034362895579L // 0xCBF29CE484222325
    private const val FNV_PRIME = 0x100_0000_01B3L

    /** VRAM 32-byte slots a tile key occupies (8bpp tiles span two). */
    fun tileSlots(key: Int): IntArray {
        val addr = key and KEY_ADDR_MASK
        return if (key and KEY_DEPTH_8BPP != 0) {
            intArrayOf(addr shr 5, (addr shr 5) + 1)
        } else {
            intArrayOf(addr shr 5)
        }
    }

    /** BG palette numbers a tile key reads (8bpp reads all 16). */
    fun tilePalettes(key: Int): IntArray {
        return if (key and KEY_DEPTH_8BPP != 0) {
            IntArray(16) { it }
        } else {
            intArrayOf((key shr KEY_PAL_SHIFT) and KEY_PAL_MASK)
        }
    }

    /**
     * The atlas key for one screen cell (cx in 0..29, cy in 0..19)
     * of BG [layer]. [grid] is the whole 20480-key grid (layer-major:
     * ((layer*160 + y)*32 + (col+1))). [flags] is this layer's flag
     * plane (160*240 bytes, row-major; bit 0x80 = covered).
     * [palGen]/[vramGen] are the current generations, [epoch] the
     * global epoch. [bgHofs]/[bgVofs] are this layer's per-scanline
     * scroll (160 values each, from the metadata).
     */
    fun cellKey(
        grid: IntArray,
        flags: ByteArray,
        palGen: IntArray,
        vramGen: IntArray,
        epoch: Int,
        bgHofs: IntArray,
        bgVofs: IntArray,
        layer: Int,
        cx: Int,
        cy: Int,
    ): Long {
        // 36 grid keys: 12 patch rows x 3 cols, rows clamped to
        // [0, 159] exactly like the colour patch (CLAMP_TO_EDGE).
        val rows = IntArray(12) { r -> (cy * 8 - 2 + r).coerceIn(0, 159) }
        val gkeys = IntArray(36)
        var gi = 0
        val base = layer * ROWS * COLS
        for (y in rows) {
            val rowBase = base + y * COLS
            for (c in cx - 1..cx + 1) {
                gkeys[gi++] = grid[rowBase + c + 1]
            }
        }
        // 12x12 coverage mask from the flag plane, clamped exactly
        // like the colour patch.
        val mask = ByteArray(18)
        for (r in 0 until 12) {
            val y = rows[r]
            val flagRow = y * 240
            for (c in 0 until 12) {
                val x = (cx * 8 - 2 + c).coerceIn(0, 239)
                if (flags[flagRow + x].toInt() and FLAG_COVERED != 0) {
                    val bit = r * 12 + c
                    mask[bit shr 3] = (mask[bit shr 3].toInt() or (1 shl (bit and 7))).toByte()
                }
            }
        }
        // Patch alignment (the §2.1 correction).
        val rowOff = ByteArray(12) { r -> ((rows[r] + bgVofs[rows[r]]) and 7).toByte() }
        val hofsMod = ByteArray(12) { r -> (bgHofs[rows[r]] and 7).toByte() }
        val leftClamp = maxOf(0, 2 - cx * 8)
        val rightClamp = maxOf(0, cx * 8 + 9 - 239)

        // Versions for exactly the palettes/slots the patch's tiles
        // use (distinct non-zero grid keys only, sorted).
        var palMask = 0
        val slots = IntArray(72)
        var nSlots = 0
        val seen = IntArray(36)
        var nSeen = 0
        for (k in gkeys) {
            if (k == 0) continue
            var dup = false
            for (i in 0 until nSeen) if (seen[i] == k) { dup = true; break }
            if (dup) continue
            seen[nSeen++] = k
            for (p in tilePalettes(k)) palMask = palMask or (1 shl p)
            for (s in tileSlots(k)) {
                var sDup = false
                for (i in 0 until nSlots) if (slots[i] == s) { sDup = true; break }
                if (!sDup) slots[nSlots++] = s
            }
        }
        slots.sort(0, nSlots)
        val palPairs = IntArray(16) { -1 }
        val palVers = IntArray(16)
        var nPals = 0
        for (p in 0 until 16) {
            if (palMask and (1 shl p) != 0) {
                palPairs[nPals] = p
                palVers[nPals] = palGen[p]
                nPals++
            }
        }
        val slotVers = IntArray(nSlots) { i -> vramGen[slots[i]] }
        return hashKey(
            gkeys, mask, rowOff, hofsMod, leftClamp, rightClamp,
            palPairs.copyOf(nPals), palVers.copyOf(nPals),
            slots.copyOf(nSlots), slotVers, epoch,
        )
    }

    /**
     * The FNV-1a hash core over the key parts, in the oracle's byte
     * order: 36 grid keys (LE u32) || 18 mask bytes || 12 rowOff ||
     * 12 hofsMod || leftClamp || rightClamp || (pal, version) pairs
     * (sorted by pal) || (slot, version) pairs (sorted by slot) ||
     * epoch (LE u32). Exposed so TileKeyTest can verify it against
     * vectors the host oracle computed on real dumps.
     */
    fun hashKey(
        gkeys: IntArray,
        mask: ByteArray,
        rowOff: ByteArray,
        hofsMod: ByteArray,
        leftClamp: Int,
        rightClamp: Int,
        palIds: IntArray,
        palVers: IntArray,
        slotIds: IntArray,
        slotVers: IntArray,
        epoch: Int,
    ): Long {
        var h = FNV_OFFSET
        fun putByte(b: Int) {
            h = (h xor (b and 0xFF).toLong()) * FNV_PRIME
        }
        fun putInt(v: Int) {
            putByte(v)
            putByte(v shr 8)
            putByte(v shr 16)
            putByte(v shr 24)
        }
        for (k in gkeys) putInt(k)
        for (b in mask) putByte(b.toInt())
        for (b in rowOff) putByte(b.toInt())
        for (b in hofsMod) putByte(b.toInt())
        putByte(leftClamp)
        putByte(rightClamp)
        for (i in palIds.indices) {
            putInt(palIds[i])
            putInt(palVers[i])
        }
        for (i in slotIds.indices) {
            putInt(slotIds[i])
            putInt(slotVers[i])
        }
        putInt(epoch)
        return h
    }
}

/**
 * Reusable scratch for [TileFrameData.from]: the same arrays,
 * refilled every frame, so the GL thread stops allocating ~900 KB
 * of transient garbage per layer frame (P2). A [TileFrameData]
 * built from a scratch BORROWS its arrays: the data is only valid
 * until the next [TileFrameData.from] call on the same scratch — no
 * consumer may retain a TileFrameData across frames. Nothing does:
 * GlRenderer builds one per frame in onDrawFrame and consumes it
 * synchronously inside runLayerChain (dedup stamp, dither, deband
 * eligibility); the motion tracker keeps its own copies. The
 * no-scratch `from` path allocates a fresh scratch (the old
 * behaviour) and is what tests use when they need a long-lived
 * value.
 */
class TileFrameScratch {
    val grid = IntArray(TileKey.GRID_CELLS)
    val versions = IntArray(TileKey.VERSIONS_U32)
    val palGen = IntArray(TileKey.PALETTE_GENS)
    val vramGen = IntArray(TileKey.VRAM_SLOTS)
    val flags = Array(TileKey.LAYERS) { ByteArray(160 * 240) }
    val rgba = Array(TileKey.LAYERS) { ByteArray(LayerFrame.LAYER_BYTES) }
    val metaBytes = ByteArray(LayerFrame.META_BYTES)
    val bgHofs = Array(TileKey.LAYERS) { IntArray(160) }
    val bgVofs = Array(TileKey.LAYERS) { IntArray(160) }
}

/**
 * One frame of tile-dedup data, bulk-copied out of the session's
 * direct ByteBuffers into plain arrays the key code can index
 * without a bounds-checked ByteBuffer call per texel. Built once
 * per frame on the GL thread, from the TileFrame the session
 * delivered and the LayerFrame it arrived with.
 */
class TileFrameData(
    val grid: IntArray, // 20480 u32 keys, layer-major
    val flags: Array<ByteArray>, // per BG layer, 160*240 flag bytes
    val palGen: IntArray, // 32 palette generations
    val vramGen: IntArray, // 3072 VRAM-slot generations
    val epoch: Int,
    val gridOverflow: Boolean, // core flags bit 0: drop dedup for the frame
    val bgHofs: Array<IntArray>, // per BG layer, 160 per-scanline values
    val bgVofs: Array<IntArray>, // per BG layer, 160 per-scanline values
    val metaBytes: ByteArray, // raw 160x144 metadata, for eligibility
) {
    companion object {
        /**
         * Builds the frame data from a delivered TileFrame +
         * LayerFrame. With [scratch] the big arrays are refilled in
         * place and the returned value borrows them (see
         * [TileFrameScratch]); without it a fresh scratch is
         * allocated, the old behaviour.
         */
        fun from(
            tileFrame: TileFrame,
            layerFrame: LayerFrame,
            scratch: TileFrameScratch? = null,
        ): TileFrameData {
            val s = scratch ?: TileFrameScratch()
            tileFrame.grid.duplicate().order(ByteOrder.nativeOrder())
                .asIntBuffer().get(s.grid)
            tileFrame.versions.duplicate().order(ByteOrder.nativeOrder())
                .asIntBuffer().get(s.versions)
            s.versions.copyInto(s.palGen, 0, 0, TileKey.PALETTE_GENS)
            s.versions.copyInto(
                s.vramGen, 0,
                TileKey.PALETTE_GENS, TileKey.PALETTE_GENS + TileKey.VRAM_SLOTS,
            )
            val epoch = s.versions[TileKey.EPOCH_INDEX]
            val gridOverflow =
                s.versions[TileKey.FLAGS_INDEX] and TileKey.FLAG_GRID_OVERFLOW != 0
            // Flag planes: the alpha channel of each layer's RGBA8888
            // buffer (the core's flag byte rides in A, Phase 2.1).
            // The RGBA plane is read into the scratch and only the
            // alpha bytes are kept — the colour bytes are never used
            // here (the GL upload reads the layer buffers directly).
            val flags = s.flags
            for (layer in 0 until TileKey.LAYERS) {
                val rgba = s.rgba[layer]
                layerFrame.layers[layer].duplicate().get(rgba)
                val plane = flags[layer]
                for (p in plane.indices) {
                    plane[p] = rgba[p * 4 + 3]
                }
            }
            // Per-scanline scroll + the raw metadata (eligibility).
            layerFrame.meta.duplicate().get(s.metaBytes)
            val bgHofs = s.bgHofs
            val bgVofs = s.bgVofs
            for (y in 0 until 160) {
                val off = y * ScanlineMeta.SIZE_BYTES
                for (layer in 0 until TileKey.LAYERS) {
                    bgHofs[layer][y] = u16(s.metaBytes, off + 44 + layer * 2)
                    bgVofs[layer][y] = u16(s.metaBytes, off + 52 + layer * 2)
                }
            }
            return TileFrameData(
                s.grid, flags, s.palGen, s.vramGen, epoch, gridOverflow,
                bgHofs, bgVofs, s.metaBytes,
            )
        }

        private fun u16(bytes: ByteArray, off: Int): Int =
            (bytes[off].toInt() and 0xFF) or
                ((bytes[off + 1].toInt() and 0xFF) shl 8)
    }
}
