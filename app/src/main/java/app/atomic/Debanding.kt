package app.atomic

// Atomic — debanding in palette space (Phase 3, gated, pure Kotlin).
//
// A true gradient is a run of solid bands whose colours step by at
// most 1 LSB per channel in a consistent direction, coherent across
// many lines — a sky, a fade. Only such a region is smoothed, by a
// linear-light endpoint ramp (the 2.4 rule); everything else passes
// through byte-identical. The detector mirrors the host oracle
// (verify-alpha21/deband_proof.py `deband8` — the 8-bit mode, tol
// (12, 6, 12), span (32, 16, 32)) exactly, conjunct by conjunct:
//
//   1. Solid runs — a band is a maximal run of identical colour,
//      >= 2 texels wide; 1-texel runs (text, detail, noise) break a
//      sequence. Uncovered texels (flag byte & 0x80 == 0) break runs.
//   2. Step sequence — >= 5 consecutive bands, per-channel monotone
//      steps, each step |d| <= tol (12 R/B, 6 G in 8-bit units), total
//      span >= spanMin (32 R/B, 16 G) in at least one channel. A
//      direction reversal restarts the sequence at the previous band.
//   3. Region coherence — adjacent lines carry the same colour
//      sequence, band boundaries within +-2 texels of the first
//      line's, >= 16 lines, area >= 1,000 texels; PLUS the
//      full-extent rule: if the immediately neighbouring line
//      carries a sequence with the same colour list (necessarily
//      with drifted boundaries), the group is only a locally-straight
//      span of a longer drifting feature and is rejected. This is
//      what saves the sinusoidal cylinder (E2 #10b): its boundaries
//      hold +-2 for 40+ rows near a sine peak, but the sequence
//      continues past the group with drifted boundaries.
//   4. No checker overlap — no texel of the region belongs to a 2x2
//      exact checker block (5.2's claim). A ramp's 2x2 blocks are
//      never checkers, and checker texels are never inside a band
//      mask, so debanding and dither inversion are disjoint by
//      construction (E5a) and compose sequentially: deband first on
//      the raw plane, dither-invert second on the debanded texture.
//
// The plane is the layer's RGBA8 texture contents, one packed int
// per texel (R = v & 0xFF, G = (v >> 8) & 0xFF, B = (v >> 16) &
// 0xFF, flag byte in A — the native-order int read of the RGBA8
// buffer). The app works on CC'd 8-bit values, so the detector uses
// the 8-bit tolerance (E7 proved the 8-bit verdicts warp-identical
// to the RGB565 verdicts under gamma 0.9/1.1).
//
// What it does NOT do (documented misses, E2 #18 and E5b): diagonal
// gradients (their bands drift past the coherence bound) and
// stacking after dither inversion (a partially-inverted checker
// field still contains raw checker texels that break solid runs, so
// the detector never fires on it — the residual banding after 5.2
// inversion is a question for 5.2's device A/B, not this phase).
//
// Scope is the dither scope: mode 0 BG0-3 / mode 1 BG0/1, mosaic-free,
// constant mode (DedupEligibility). Dedup-stamped layers skip
// debanding in v1 (same limitation as 5.2 section 3.2).
// SPDX-License-Identifier: GPL-3.0-or-later

object Debanding {
    const val PLANE_WIDTH = 240
    const val PLANE_HEIGHT = 160

    /** Minimum bands in a step sequence (conjunct 2). */
    const val MIN_BANDS = 5

    /** Minimum band width in texels; 1-texel runs break a sequence. */
    const val MIN_BAND_W = 2

    /** Minimum lines in a coherent region (conjunct 3). */
    const val MIN_LINES = 16

    /** Minimum region area in texels (conjunct 3). */
    const val MIN_AREA = 1000

    /** Band-boundary drift allowed across a whole region, in texels. */
    const val COH_TOL = 2

    /** Per-channel step tolerance, 8-bit units (R, G, B). */
    val TOL = intArrayOf(12, 6, 12)

    /** Per-channel minimum total span, 8-bit units (R, G, B). */
    val SPAN_MIN = intArrayOf(32, 16, 32)

    enum class Axis { VERTICAL, HORIZONTAL }

    /** One detected gradient region. [mask] covers exactly the
     * sequence texels (row-major, 240x160). [start]/[end] are the
     * first line's sequence colours, 8-bit (R, G, B). */
    data class GradientRegion(
        val axis: Axis,
        val y0: Int,
        val y1: Int,
        val x0: Int,
        val x1: Int,
        val start: IntArray,
        val end: IntArray,
        val mask: BooleanArray,
    )

    /** A maximal run of identical colour along one line. [s1] is
     * inclusive; colour is 8-bit (R, G, B). */
    private data class Band(val s0: Int, val s1: Int, val r: Int, val g: Int, val b: Int) {
        fun colour(k: Int): Int = when (k) { 0 -> r; 1 -> g; else -> b }
    }

    private fun rgbOf(packed: Int, k: Int): Int = when (k) {
        0 -> packed and 0xFF
        1 -> (packed shr 8) and 0xFF
        else -> (packed shr 16) and 0xFF
    }

    private fun covered(packed: Int): Boolean = (packed shr 24) and 0x80 != 0

    /**
     * Per-line step sequences along one axis. [transpose] false
     * scans columns (sequences run along y, one per column x);
     * true scans rows (sequences run along x, one per row y).
     * Returns, per line, the kept sequences (each >= MIN_BANDS
     * bands with a span >= SPAN_MIN in at least one channel).
     */
    private fun seqsPerLine(rgba: IntArray, transpose: Boolean): List<List<List<Band>>> {
        // Sequence direction length N, line count M.
        val n = if (transpose) PLANE_WIDTH else PLANE_HEIGHT
        val m = if (transpose) PLANE_HEIGHT else PLANE_WIDTH
        val perLine = ArrayList<List<List<Band>>>(m)
        for (line in 0 until m) {
            fun at(pos: Int): Int =
                if (transpose) rgba[line * PLANE_WIDTH + pos]
                else rgba[pos * PLANE_WIDTH + line]
            // Maximal runs of identical colour over covered texels.
            val runs = ArrayList<Band>()
            var pos = 0
            while (pos < n) {
                if (!covered(at(pos))) { pos++; continue }
                val first = at(pos)
                val n0 = pos
                while (pos + 1 < n && covered(at(pos + 1)) &&
                    (at(pos + 1) and 0x00FFFFFF) == (first and 0x00FFFFFF)
                ) pos++
                runs.add(Band(n0, pos, rgbOf(first, 0), rgbOf(first, 1), rgbOf(first, 2)))
                pos++
            }
            // Group runs into step sequences.
            val seqs = ArrayList<List<Band>>()
            var cur = ArrayList<Band>()
            var dirs = IntArray(3)
            fun flush() {
                if (cur.size >= MIN_BANDS) seqs.add(cur.toList())
                cur = ArrayList()
                dirs = IntArray(3)
            }
            for (band in runs) {
                if (band.s1 - band.s0 + 1 < MIN_BAND_W) {
                    flush()
                    continue
                }
                if (cur.isEmpty()) {
                    cur.add(band)
                    dirs = IntArray(3)
                    continue
                }
                val prev = cur.last()
                if (band.s0 != prev.s1 + 1) {
                    flush()
                    cur.add(band)
                    continue
                }
                val d = IntArray(3) { band.colour(it) - prev.colour(it) }
                if (d.indices.any { kotlin.math.abs(d[it]) > TOL[it] }) {
                    flush()
                    cur.add(band)
                    continue
                }
                // Direction consistency per channel. On a reversal,
                // restart at the PREVIOUS band: [prev, cur, ...] may
                // itself be a valid sequence in the new direction.
                var bad = false
                val nd = dirs.copyOf()
                for (k in 0..2) {
                    if (d[k] > 0) {
                        if (dirs[k] < 0) { bad = true; break }
                        nd[k] = 1
                    } else if (d[k] < 0) {
                        if (dirs[k] > 0) { bad = true; break }
                        nd[k] = -1
                    }
                }
                if (bad) {
                    flush()
                    cur = arrayListOf(prev, band)
                    dirs = IntArray(3) { if (d[it] > 0) 1 else if (d[it] < 0) -1 else 0 }
                    continue
                }
                dirs = nd
                cur.add(band)
            }
            flush()
            val kept = seqs.filter { s ->
                val first = s.first()
                val last = s.last()
                (0..2).any { kotlin.math.abs(last.colour(it) - first.colour(it)) >= SPAN_MIN[it] }
            }
            perLine.add(kept)
        }
        return perLine
    }

    private fun seqMatch(s: List<Band>, ref: List<Band>): Boolean {
        if (s.size != ref.size) return false
        for (i in s.indices) {
            if (s[i].r != ref[i].r || s[i].g != ref[i].g || s[i].b != ref[i].b) return false
            if (kotlin.math.abs(s[i].s0 - ref[i].s0) > COH_TOL) return false
        }
        return true
    }

    /** Does [lineIdx] carry a sequence with the SAME colour list as
     * [refSeq]? (Boundaries necessarily differ — a matching sequence
     * would have been absorbed by the group.) A same-colour sequence
     * just outside a group means the gradient continues there with
     * drifted boundaries: the group is only a locally-straight span
     * of a curved feature, not a true gradient region. */
    private fun continuation(
        perLine: List<List<List<Band>>>,
        lineIdx: Int,
        refSeq: List<Band>,
    ): Boolean {
        if (lineIdx < 0 || lineIdx >= perLine.size) return false
        val refCols = refSeq.map { Triple(it.r, it.g, it.b) }
        for (s in perLine[lineIdx]) {
            if (s.map { Triple(it.r, it.g, it.b) } == refCols) return true
        }
        return false
    }

    private class Group(val lines: MutableList<Pair<Int, List<Band>>>, val seq: List<Band>)

    /** Group consecutive lines carrying the same sequence. With
     * filtering (conjunct 3): >= MIN_LINES lines, area >= MIN_AREA,
     * AND no same-colour continuation in the neighbouring lines
     * (the full-extent rule). */
    private fun groupLines(
        perLine: List<List<List<Band>>>,
        filterGroups: Boolean,
    ): List<Group> {
        val groups = ArrayList<Group>()
        var cur: Group? = null
        for (line in perLine.indices) {
            val seqs = perLine[line]
            var matched: List<Band>? = null
            if (cur != null) {
                for (s in seqs) {
                    if (seqMatch(s, cur.seq)) { matched = s; break }
                }
            }
            if (matched != null) {
                cur!!.lines.add(line to matched)
            } else {
                if (cur != null) groups.add(cur)
                cur = null
                if (seqs.isNotEmpty()) {
                    cur = Group(arrayListOf(line to seqs[0]), seqs[0])
                }
            }
        }
        if (cur != null) groups.add(cur)
        if (!filterGroups) return groups
        val out = ArrayList<Group>()
        for (g in groups) {
            if (g.lines.size < MIN_LINES) continue
            var area = 0
            for ((_, s) in g.lines) area += s.last().s1 - s.first().s0 + 1
            if (area < MIN_AREA) continue
            val first = g.lines.first().first
            val last = g.lines.last().first
            if (continuation(perLine, first - 1, g.seq)) continue
            if (continuation(perLine, last + 1, g.seq)) continue
            out.add(g)
        }
        return out
    }

    /** Texels belonging to an exact 2x2 checker block (either
     * phase), at block granularity — 5.2's claim. Colours are
     * compared RGB-only; coverage is not consulted (the region mask
     * only ever contains covered texels, so an uncovered checker
     * texel cannot intersect it). */
    fun checkerMask(rgba: IntArray): BooleanArray {
        val mask = BooleanArray(PLANE_WIDTH * PLANE_HEIGHT)
        for (by in 0 until PLANE_HEIGHT / 2) {
            for (bx in 0 until PLANE_WIDTH / 2) {
                val y = by * 2
                val x = bx * 2
                val a = rgba[y * PLANE_WIDTH + x] and 0x00FFFFFF
                val b = rgba[y * PLANE_WIDTH + x + 1] and 0x00FFFFFF
                val c = rgba[(y + 1) * PLANE_WIDTH + x] and 0x00FFFFFF
                val d = rgba[(y + 1) * PLANE_WIDTH + x + 1] and 0x00FFFFFF
                if (a == d && b == c && a != b) {
                    mask[y * PLANE_WIDTH + x] = true
                    mask[y * PLANE_WIDTH + x + 1] = true
                    mask[(y + 1) * PLANE_WIDTH + x] = true
                    mask[(y + 1) * PLANE_WIDTH + x + 1] = true
                }
            }
        }
        return mask
    }

    /**
     * Detect the gradient regions of one layer plane. Vertical
     * first, then horizontal; a later region's mask is masked out by
     * already-claimed texels, and dropped if empty.
     */
    fun detectRegions(rgba: IntArray): List<GradientRegion> {
        val checker = checkerMask(rgba)
        val regions = ArrayList<GradientRegion>()
        val claimed = BooleanArray(PLANE_WIDTH * PLANE_HEIGHT)
        for (transpose in listOf(false, true)) {
            val perLine = seqsPerLine(rgba, transpose)
            for (g in groupLines(perLine, filterGroups = true)) {
                val seq = g.seq
                val lines = g.lines.map { it.first }
                val mask = BooleanArray(PLANE_WIDTH * PLANE_HEIGHT)
                val axis: Axis
                val y0: Int
                val y1: Int
                val x0: Int
                val x1: Int
                if (!transpose) {
                    // Sequences run along y; lines are columns.
                    axis = Axis.VERTICAL
                    x0 = lines.min()
                    x1 = lines.max()
                    y0 = g.lines.minOf { it.second.first().s0 }
                    y1 = g.lines.maxOf { it.second.last().s1 }
                    for ((line, s) in g.lines) {
                        for (y in s.first().s0..s.last().s1) {
                            mask[y * PLANE_WIDTH + line] = true
                        }
                    }
                } else {
                    // Sequences run along x; lines are rows.
                    axis = Axis.HORIZONTAL
                    y0 = lines.min()
                    y1 = lines.max()
                    x0 = g.lines.minOf { it.second.first().s0 }
                    x1 = g.lines.maxOf { it.second.last().s1 }
                    for ((line, s) in g.lines) {
                        for (x in s.first().s0..s.last().s1) {
                            mask[line * PLANE_WIDTH + x] = true
                        }
                    }
                }
                if (mask.indices.any { mask[it] && checker[it] }) continue
                var any = false
                for (i in mask.indices) {
                    mask[i] = mask[i] && !claimed[i]
                    if (mask[i]) any = true
                }
                if (!any) continue
                regions.add(
                    GradientRegion(
                        axis = axis,
                        y0 = y0,
                        y1 = y1,
                        x0 = x0,
                        x1 = x1,
                        start = intArrayOf(seq.first().r, seq.first().g, seq.first().b),
                        end = intArrayOf(seq.last().r, seq.last().g, seq.last().b),
                        mask = mask,
                    ),
                )
                for (i in mask.indices) if (mask[i]) claimed[i] = true
            }
        }
        return regions
    }

    /**
     * The ramp: every texel of a region becomes the linear-light
     * lerp between the region's first and last band colours at its
     * fractional position along the gradient axis (the 2.4 rule:
     * sRGB-decode, lerp, sRGB-encode, Math.rint — the proof's
     * `ramp_plane`). Texels outside any region are copied exactly;
     * A (the flag byte) is never touched.
     */
    fun rampPlane(rgba: IntArray, regions: List<GradientRegion>): IntArray {
        return rampPlaneInto(rgba, regions, rgba.copyOf())
    }

    /**
     * The ramp writing into [out] instead of a fresh array (P2):
     * the caller reuses one plane scratch for detection and
     * ramping, so the deband path stops allocating two fresh
     * 153,600-byte planes per layer per frame. May be called
     * in place (`out === rgba`): the loop only ever reads the
     * alpha byte of each texel, which the ramp never modifies, so
     * in-place output is byte-identical to the fresh-array output.
     * Texels outside any region are copied from [rgba] exactly.
     */
    fun rampPlaneInto(
        rgba: IntArray,
        regions: List<GradientRegion>,
        out: IntArray,
    ): IntArray {
        require(out.size == rgba.size) {
            "rampPlaneInto: out must hold the whole plane"
        }
        rgba.copyInto(out)
        for (r in regions) {
            val ls = DoubleArray(3) { LinearLight.srgbDecode(r.start[it] / 255.0) }
            val le = DoubleArray(3) { LinearLight.srgbDecode(r.end[it] / 255.0) }
            for (y in 0 until PLANE_HEIGHT) {
                for (x in 0 until PLANE_WIDTH) {
                    val i = y * PLANE_WIDTH + x
                    if (!r.mask[i]) continue
                    val t = if (r.axis == Axis.VERTICAL) {
                        (y - r.y0).toDouble() / maxOf(r.y1 - r.y0, 1)
                    } else {
                        (x - r.x0).toDouble() / maxOf(r.x1 - r.x0, 1)
                    }
                    var packed = out[i] and 0xFF000000.toInt()
                    for (k in 0..2) {
                        val v = LinearLight.srgbEncode(ls[k] * (1.0 - t) + le[k] * t)
                        val q = Math.rint(v * 255.0).toInt().coerceIn(0, 255)
                        packed = packed or (q shl (8 * k))
                    }
                    out[i] = packed
                }
            }
        }
        return out
    }

    /**
     * Debanding eligibility for this frame: exactly the dedup scope
     * (mode 0/1 text layers, mosaic-free, enabled, constant mode).
     * No new eligibility logic — a layer that is dedup-eligible is
     * exactly a text BG layer with a meaningful grid.
     */
    fun debandEligibleLayers(metaBytes: ByteArray): BooleanArray =
        DedupEligibility.eligibleLayers(metaBytes)
}
