package app.atomic

// Atomic — exact dither inversion from VRAM (Phase 3, item 5.2, pure Kotlin).
//
// In palette/index space a checkerboard dither is provable from tile +
// palette, so it can be replaced with the exact intended colour —
// deterministic, not guessed. The detector mirrors the host oracle
// (verify-alpha20/dither_proof.py `invert_layer`) exactly: per 2x2
// even-parity block, invert iff ALL of:
//   1. checker: A==D and B==C and A!=B (exact RGB565 equality);
//   2. same palette: pA==pB==pC==pD != SENTINEL (255);
//   3. field: >=3 of the 8 neighbouring blocks are checkers of the
//      same pair {A,B} (either phase);
//   4. baseline density: among the 8 sample blocks at +-8 / +-32 blocks
//      (+-16 / +-64 texels) in x and y, the voted A-fractions take >=3
//      distinct values spanning >=0.5. A sample votes its A-fraction
//      (# texels == A / 4) iff all four texels are A or B; else it
//      abstains.
// Replacement: every texel of an inverted block becomes the
// linear-light average of A and B (the 2.4 rule: sRGB-decode both,
// average, sRGB-encode, quantise back to RGB565).
//
// `palettePlane` is the 2.3 SS2.1 derivation (texel->tile lattice
// column + palette per tile key), ported 1:1 from the proof's
// `palette_plane` (which reuses tilegrid_proof.py's `lattice_col` /
// `pal_of_key`). The GL side calls it once per frame per eligible
// layer to upload the R8UI palette texture the shader samples; the
// detector itself runs in `dither-invert.frag`, which mirrors this
// file's logic — this Kotlin copy is the test oracle the pure tests
// pin the shader's behaviour to (via the E5 vectors and the E2
// fixture counts the host proof published).
//
// Route A (app-side palette plane, no fork change): the per-texel
// tile+palette identity comes from the already-exported grid + flags
// + per-scanline HOFS. The inversion's OUTPUT is the average of two
// colours already in the layer texture, so an index plane would add
// nothing to the output value — it could only change detection where
// two texels share an RGB but differ in index, which is invisible in
// the output either way.
//
// The 2.3 standing rule applies: palette/tile membership conditions
// detection here, so the brick test (alternating-palette brick wall:
// mortar-line rows 320/320, mortar px within 1% of current — host
// proof E2 #4/#5 and E6) must pass before shipping. It does.
// SPDX-License-Identifier: GPL-3.0-or-later

object DitherInversion {
    /** Palette id for uncovered / no-tile texels (plane is ByteArray). */
    const val DITHER_PALETTE_SENTINEL = 255

    /** 8bpp tiles read the whole 256-colour BG palette. */
    const val PALETTE_FULL_8BPP = 16

    const val PLANE_WIDTH = 240
    const val PLANE_HEIGHT = 160
    const val BLOCKS_Y = 80
    const val BLOCKS_X = 120

    /**
     * Lattice column k of the tile covering screen texel [x], given
     * this scanline's HOFS. s0 = span start; k = floor((s0+3)/8).
     * Ported 1:1 from tilegrid_proof.lattice_col — note the FLOOR
     * division: s0 can be negative (x < 7 with a large HOFS, the
     * tile covering the texel started off-screen left), and
     * Kotlin's `/` truncates toward zero where Python's `//`
     * floors, so Math.floorDiv is required, not `/`. (latticeCol(0,
     * 7) is -1, not 0: the covering tile is lattice column -1,
     * stored in grid column 0.)
     */
    fun latticeCol(x: Int, hofs: Int): Int {
        val s0 = x - ((x + hofs) % 8)
        return Math.floorDiv(s0 + 3, 8)
    }

    /**
     * Palette a tile key reads: key 0 -> 0 (real tile 0, palette 0;
     * the caller applies coverage), 8bpp -> 16 (whole palette),
     * 4bpp -> bits 17-20. Ported 1:1 from tilegrid_proof.pal_of_key.
     */
    fun palOfKey(key: Int): Int {
        if (key == 0) return 0
        if (key and TileKey.KEY_DEPTH_8BPP != 0) return PALETTE_FULL_8BPP
        return (key shr TileKey.KEY_PAL_SHIFT) and TileKey.KEY_PAL_MASK
    }

    /**
     * The palette plane for one BG layer: (160,240) palette ids per
     * covered texel, [DITHER_PALETTE_SENTINEL] elsewhere.
     * [grid] is the whole 20480-key grid, layer-major
     * ((layer*160 + y)*32 + (col+1)); [flags] is this layer's flag
     * plane (160*240 bytes, row-major; bit 0x80 = covered);
     * [bgHofs] is this layer's per-scanline HOFS (160 values).
     * Ported 1:1 from the proof's `palette_plane` (2.3 SS2.1).
     */
    fun palettePlane(
        grid: IntArray,
        flags: ByteArray,
        bgHofs: IntArray,
        layer: Int,
    ): ByteArray {
        val plane = ByteArray(PLANE_HEIGHT * PLANE_WIDTH) {
            DITHER_PALETTE_SENTINEL.toByte()
        }
        val base = layer * TileKey.ROWS * TileKey.COLS
        for (y in 0 until PLANE_HEIGHT) {
            val hofs = bgHofs[y]
            val rowBase = base + y * TileKey.COLS
            val flagRow = y * PLANE_WIDTH
            for (x in 0 until PLANE_WIDTH) {
                if (flags[flagRow + x].toInt() and TileKey.FLAG_COVERED == 0) continue
                val k = latticeCol(x, hofs).coerceIn(-1, 30)
                val key = grid[rowBase + k + 1]
                plane[flagRow + x] = palOfKey(key).toByte()
            }
        }
        return plane
    }

    /**
     * Linear-light average of two RGB565 colours, back to RGB565.
     * The 2.4 rule, via the 8-bit round trip the host proof uses:
     * expand each 565 channel to 8 bits (bit replication), sRGB
     * decode, average, sRGB encode, quantise back to 565. Rounding
     * is Math.rint (round-half-to-even), matching NumPy's rint in
     * the proof — avg(0xF800, 0x07E0) = 0xBDC0 exactly.
     */
    fun average565(a: Int, b: Int): Int {
        fun expand565(c: Int): IntArray {
            val r = (c shr 11) and 31
            val g = (c shr 5) and 63
            val bl = c and 31
            return intArrayOf(
                (r shl 3) or (r shr 2),
                (g shl 2) or (g shr 4),
                (bl shl 3) or (bl shr 2),
            )
        }
        val ra = expand565(a)
        val rb = expand565(b)
        val out8 = IntArray(3)
        for (i in 0..2) {
            val la = LinearLight.srgbDecode(ra[i] / 255.0)
            val lb = LinearLight.srgbDecode(rb[i] / 255.0)
            val enc = LinearLight.srgbEncode((la + lb) / 2.0)
            out8[i] = Math.rint(enc * 255.0).toInt().coerceIn(0, 255)
        }
        val r = Math.rint(out8[0] * 31.0 / 255.0).toInt().coerceIn(0, 31)
        val g = Math.rint(out8[1] * 63.0 / 255.0).toInt().coerceIn(0, 63)
        val bl = Math.rint(out8[2] * 31.0 / 255.0).toInt().coerceIn(0, 31)
        return (r shl 11) or (g shl 5) or bl
    }

    /**
     * The detector oracle: [rgb565] is a 160x240 plane of RGB565
     * colours (row-major), [pal] the matching palette plane from
     * [palettePlane] (0..16, or 255 sentinel). Returns the plane
     * with every inverted 2x2 block replaced by the linear-light
     * average of its two colours. Untouched texels are copied
     * exactly. Mirrors the proof's `invert_layer` block for block,
     * including the edge-clamped neighbour/sample reads.
     */
    fun ditherInvertPlane(rgb565: IntArray, pal: ByteArray): IntArray {
        val out = rgb565.copyOf()
        // Block texel values, (80,120,4) TL/TR/BL/BR — gathered once
        // so the field and baseline gates read the same values.
        fun texel(by: Int, bx: Int, corner: Int): Int {
            val y = by * 2 + (corner / 2)
            val x = bx * 2 + (corner % 2)
            return rgb565[y * PLANE_WIDTH + x]
        }
        fun palTexel(by: Int, bx: Int, corner: Int): Int {
            val y = by * 2 + (corner / 2)
            val x = bx * 2 + (corner % 2)
            return pal[y * PLANE_WIDTH + x].toInt() and 0xFF
        }
        for (by in 0 until BLOCKS_Y) {
            for (bx in 0 until BLOCKS_X) {
                val a = texel(by, bx, 0)
                val b = texel(by, bx, 1)
                val c = texel(by, bx, 2)
                val d = texel(by, bx, 3)
                // (1) exact 2x2 checker, either phase.
                if (!(a == d && b == c && a != b)) continue
                // (2) same palette, and covered (not sentinel).
                val pa = palTexel(by, bx, 0)
                val pb = palTexel(by, bx, 1)
                val pc = palTexel(by, bx, 2)
                val pd = palTexel(by, bx, 3)
                if (!(pa == pb && pb == pc && pc == pd && pa != DITHER_PALETTE_SENTINEL)) continue
                // (3) field: >=3 of the 8 neighbours are checkers
                // of the same pair {A, B} (either phase). Neighbours
                // are edge-clamped, exactly like the proof's
                // _shift_blocks (a clamped neighbour is the centre
                // block itself, which counts).
                var field = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dy == 0 && dx == 0) continue
                        val nby = (by + dy).coerceIn(0, BLOCKS_Y - 1)
                        val nbx = (bx + dx).coerceIn(0, BLOCKS_X - 1)
                        val na = texel(nby, nbx, 0)
                        val nb = texel(nby, nbx, 1)
                        val nc = texel(nby, nbx, 2)
                        val nd = texel(nby, nbx, 3)
                        val nchk = na == nd && nb == nc && na != nb
                        val samePair = (na == a && nb == b) || (na == b && nb == a)
                        if (nchk && samePair) field++
                    }
                }
                if (field < 3) continue
                // (4) baseline density: 8 sample blocks at +-8 / +-32
                // blocks in x and y, edge-clamped. A sample votes
                // its A-fraction (0..4) iff all four texels are A or
                // B; else it abstains. Invert iff the votes take >=3
                // distinct values spanning >=2 quarters (>=0.5).
                val votes = IntArray(8) { -1 }
                val offsets = arrayOf(
                    -32 to 0, -8 to 0, 8 to 0, 32 to 0,
                    0 to -32, 0 to -8, 0 to 8, 0 to 32,
                )
                for (i in offsets.indices) {
                    val (dy, dx) = offsets[i]
                    val sby = (by + dy).coerceIn(0, BLOCKS_Y - 1)
                    val sbx = (bx + dx).coerceIn(0, BLOCKS_X - 1)
                    var frac4 = 0
                    var allAb = true
                    for (corner in 0..3) {
                        val t = texel(sby, sbx, corner)
                        if (t == a) frac4++
                        else if (t != b) allAb = false
                    }
                    if (allAb) votes[i] = frac4
                }
                var distinct = 0
                var lo = 9
                var hi = -1
                for (k in 0..4) {
                    if (votes.contains(k)) {
                        distinct++
                        if (k < lo) lo = k
                        if (k > hi) hi = k
                    }
                }
                if (!(distinct >= 3 && hi - lo >= 2)) continue
                // All four conjuncts hold: replace the block.
                val avg = average565(a, b)
                out[(by * 2) * PLANE_WIDTH + bx * 2] = avg
                out[(by * 2) * PLANE_WIDTH + bx * 2 + 1] = avg
                out[(by * 2 + 1) * PLANE_WIDTH + bx * 2] = avg
                out[(by * 2 + 1) * PLANE_WIDTH + bx * 2 + 1] = avg
            }
        }
        return out
    }

    /**
     * Dither eligibility for this frame: exactly the dedup scope
     * (mode 0/1 text layers, mosaic-free, enabled, constant mode).
     * No new eligibility logic — a layer that is dedup-eligible is
     * exactly a text BG layer with a meaningful grid.
     */
    fun ditherEligibleLayers(metaBytes: ByteArray): BooleanArray =
        DedupEligibility.eligibleLayers(metaBytes)
}
