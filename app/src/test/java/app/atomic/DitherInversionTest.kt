package app.atomic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — exact dither inversion tests (Phase 3, item 5.2, pure Kotlin).
//
// The E2 truth table is the host oracle's gate
// (verify-alpha20/dither_proof.py E2, 15 rows, exit 0) ported to the
// Kotlin detector, with the fixtures rebuilt from the same
// construction rules the proof uses — the proof's published numbers
// are the assertions, so a drift in either implementation is caught,
// not shipped. The E5 average vectors are the proof's avg565 values.
// The brick test here is the detector-level brick test (0 inverted
// texels on both palette variants); the 2x mortar metric (rows
// 320/320, mortar px within 1%) is host-side (proof E2 #4/#5, E6) —
// there is no Kotlin MMPX port to run it against.
// SPDX-License-Identifier: GPL-3.0-or-later

class DitherInversionTest {

    companion object {
        const val A = 0xF800
        const val B = 0x07E0
        const val FG = 0xFFFF
        const val BG = 0x0000
        const val BRICK_LIGHT = 0x7BEF
        const val BRICK_MORTAR = 0x18C3
    }

    // ---------------------------------------------------------- fixtures

    /** 8x8 tile of 2x2 ABAB cells (phase 0: TL=A). */
    private fun checkerTile(a: Int, b: Int, phase: Int = 0): IntArray {
        val tile = IntArray(64)
        for (r in 0 until 8) for (c in 0 until 8) {
            val even = (r + c) % 2 == 0
            tile[r * 8 + c] = if (phase == 0) {
                if (even) a else b
            } else {
                if (even) b else a
            }
        }
        return tile
    }

    /** 8x8 tile whose 2x2 cells each hold [nB] B texels (0..4). */
    private fun mixedTile(a: Int, b: Int, nB: Int): IntArray {
        val cell = when (nB) {
            0 -> intArrayOf(a, a, a, a)
            1 -> intArrayOf(b, a, a, a)
            3 -> intArrayOf(b, b, a, b)
            4 -> intArrayOf(b, b, b, b)
            else -> throw IllegalArgumentException("nB=$nB")
        }
        val tile = IntArray(64)
        for (r in 0 until 8) for (c in 0 until 8) {
            tile[r * 8 + c] = cell[(r % 2) * 2 + (c % 2)]
        }
        return tile
    }

    /** Paints tile ids (20x30) from [pats] into a 160x240 colour plane. */
    private fun tilesToColors(ids: Array<IntArray>, pats: Map<Int, IntArray>): IntArray {
        val colors = IntArray(160 * 240)
        for (cy in 0 until 20) for (cx in 0 until 30) {
            val tile = pats.getValue(ids[cy][cx])
            for (r in 0 until 8) for (c in 0 until 8) {
                colors[(cy * 8 + r) * 240 + cx * 8 + c] = tile[r * 8 + c]
            }
        }
        return colors
    }

    /** make_key from tilegrid_proof.py: addr + palette (or depth bit). */
    private fun makeKey(addr: Int, pal: Int, depth8: Boolean = false): Int {
        var k = addr and 0x1FFFF
        if (depth8) k = k or TileKey.KEY_DEPTH_8BPP
        else k = k or ((pal and 0xF) shl 17)
        return k
    }

    /** grid_from_cellpals: (20,30) palette per cell -> layer-0 grid. */
    private fun gridFromCellpals(cellpals: Array<IntArray>, depth8: Boolean = false): IntArray {
        val grid = IntArray(TileKey.GRID_CELLS)
        for (cy in 0 until 20) for (cx in 0 until 30) {
            val addr = 0x20 + (cy * 30 + cx) * 0x20
            val key = makeKey(addr, cellpals[cy][cx], depth8)
            for (y in 0 until 160) grid[y * 32 + cx + 1] = key
        }
        return grid
    }

    private fun zeroCellpals(): Array<IntArray> = Array(20) { IntArray(30) }

    private fun flagsAllCovered(): ByteArray =
        ByteArray(160 * 240) { TileKey.FLAG_COVERED.toByte() }

    private fun zeroHofs(): IntArray = IntArray(160)

    /** Palette plane for a fixture: all-covered flags, zero HOFS. */
    private fun planeFor(cellpals: Array<IntArray>, depth8: Boolean = false): ByteArray =
        DitherInversion.palettePlane(
            gridFromCellpals(cellpals, depth8), flagsAllCovered(), zeroHofs(), 0,
        )

    /** Steep ramp: solid A | 3:1 | 1:1 | 1:3 | solid B (tile columns). */
    private fun rampColors(depth8: Boolean = false): IntArray {
        val pats = mapOf(
            0 to IntArray(64) { A },
            1 to mixedTile(A, B, 1),
            2 to checkerTile(A, B),
            3 to mixedTile(A, B, 3),
            4 to IntArray(64) { B },
        )
        val ids = Array(20) { IntArray(30) }
        for (cy in 0 until 20) for (cx in 0 until 30) {
            ids[cy][cx] = when (cx) {
                in 0 until 6 -> 0
                in 6 until 12 -> 1
                in 12 until 18 -> 2
                in 18 until 24 -> 3
                else -> 4
            }
        }
        return tilesToColors(ids, pats)
    }

    private fun chessColors(): IntArray {
        val pats = mapOf(0 to checkerTile(A, B))
        return tilesToColors(Array(20) { IntArray(30) }, pats)
    }

    /** Horizontal band: solid A rows, checker rows, solid B rows. */
    private fun bandColors(first: Int, last: Int): IntArray {
        val pats = mapOf(
            0 to IntArray(64) { A },
            1 to checkerTile(A, B),
            2 to IntArray(64) { B },
        )
        val ids = Array(20) { IntArray(30) }
        for (cy in 0 until 20) for (cx in 0 until 30) {
            ids[cy][cx] = when {
                cy < first -> 0
                cy < last -> 1
                else -> 2
            }
        }
        return tilesToColors(ids, pats)
    }

    /** Bayer-ordered gentle ramp: tile column tx has B-density tx/29. */
    private fun gentleRampColors(): IntArray {
        val bayer = arrayOf(
            intArrayOf(0, 32, 8, 40, 2, 34, 10, 42),
            intArrayOf(48, 16, 56, 24, 50, 18, 58, 26),
            intArrayOf(12, 44, 4, 36, 14, 46, 6, 38),
            intArrayOf(60, 28, 52, 20, 62, 30, 54, 22),
            intArrayOf(3, 35, 11, 43, 1, 33, 9, 41),
            intArrayOf(51, 19, 59, 27, 49, 17, 57, 25),
            intArrayOf(15, 47, 7, 39, 13, 45, 5, 37),
            intArrayOf(63, 31, 55, 23, 61, 29, 53, 21),
        )
        val colors = IntArray(160 * 240)
        for (tx in 0 until 30) {
            val thr = Math.round(64.0 * tx / 29).toInt()
            for (r in 0 until 8) for (c in 0 until 8) {
                val v = if (bayer[r][c] < thr) B else A
                for (cy in 0 until 20) colors[(cy * 8 + r) * 240 + tx * 8 + c] = v
            }
        }
        return colors
    }

    /** 1px glyphs (thin + diagonal + bold with solid stems) on solid
     *  bg, plus a solid-fg block nearby (the bold-title trap). */
    private fun textColors(): IntArray {
        val tileBg = IntArray(64) { BG }
        val h = tileBg.copyOf()
        for (r in 0 until 8) { h[r * 8 + 1] = FG; h[r * 8 + 6] = FG }
        for (c in 1 until 7) h[3 * 8 + c] = FG
        val d = tileBg.copyOf()
        for (i in 0 until 8) d[i * 8 + i] = FG
        val b = tileBg.copyOf()
        for (r in 0 until 8) {
            b[r * 8 + 1] = FG; b[r * 8 + 2] = FG
            b[r * 8 + 5] = FG; b[r * 8 + 6] = FG
        }
        for (c in 1 until 7) { b[3 * 8 + c] = FG; b[4 * 8 + c] = FG }
        val s = IntArray(64) { FG }
        val pats = mapOf(0 to tileBg, 1 to h, 2 to d, 3 to b, 4 to s)
        val ids = Array(20) { IntArray(30) }
        for (cy in 2 until 6) for (cx in 2 until 6) ids[cy][cx] = 1
        for (cy in 2 until 6) for (cx in 8 until 12) ids[cy][cx] = 2
        for (cy in 2 until 6) for (cx in 14 until 18) ids[cy][cx] = 3
        for (cy in 8 until 12) for (cx in 2 until 6) ids[cy][cx] = 4
        for (cy in 8 until 12) for (cx in 8 until 12) ids[cy][cx] = 2
        return tilesToColors(ids, pats)
    }

    /** Uniform checker texture (10x10 tiles) abutting solid A on the
     *  left, unrelated art on the right. */
    private fun textureBorderColors(): IntArray {
        val c = 0x001F
        val d = 0x7BEF
        val art = IntArray(64) { c }
        for (r in 0 until 8 step 2) for (cc in 0 until 8 step 2) art[r * 8 + cc] = d
        val pats = mapOf(
            0 to IntArray(64) { A },
            1 to checkerTile(A, B),
            2 to art,
        )
        val ids = Array(20) { IntArray(30) }
        for (cy in 0 until 20) for (cx in 0 until 30) {
            ids[cy][cx] = when (cx) {
                in 0 until 10 -> 0
                in 10 until 20 -> 1
                else -> 2
            }
        }
        return tilesToColors(ids, pats)
    }

    /** Repeating brick tile: light interior, dark mortar on the
     *  right + bottom edges. Tiles alternate palettes 0/1 in a
     *  checkerboard when [alternate]; both palettes share the same
     *  brick and mortar RGB values. */
    private fun brickColors(alternate: Boolean): Pair<IntArray, Array<IntArray>> {
        val tile = IntArray(64) { BRICK_LIGHT }
        for (r in 0 until 8) tile[r * 8 + 7] = BRICK_MORTAR
        for (c in 0 until 8) tile[7 * 8 + c] = BRICK_MORTAR
        val colors = IntArray(160 * 240)
        for (cy in 0 until 20) for (cx in 0 until 30) {
            for (r in 0 until 8) for (c in 0 until 8) {
                colors[(cy * 8 + r) * 240 + cx * 8 + c] = tile[r * 8 + c]
            }
        }
        val cellpals = Array(20) { IntArray(30) }
        if (alternate) {
            for (cy in 0 until 20) for (cx in 0 until 30) {
                cellpals[cy][cx] = (cx + cy) and 1
            }
        }
        return colors to cellpals
    }

    // ---------------------------------------------------------- helpers

    /** Number of texels the detector changed (out != in). */
    private fun invertedCount(colors: IntArray, pal: ByteArray): Int {
        val out = DitherInversion.ditherInvertPlane(colors, pal)
        var n = 0
        for (i in colors.indices) if (out[i] != colors[i]) n++
        return n
    }

    /** Number of texels belonging to exact 2x2 checker blocks. */
    private fun checkerTexels(colors: IntArray): Int {
        var blocks = 0
        for (by in 0 until 80) for (bx in 0 until 120) {
            val a = colors[(by * 2) * 240 + bx * 2]
            val b = colors[(by * 2) * 240 + bx * 2 + 1]
            val c = colors[(by * 2 + 1) * 240 + bx * 2]
            val d = colors[(by * 2 + 1) * 240 + bx * 2 + 1]
            if (a == d && b == c && a != b) blocks++
        }
        return blocks * 4
    }

    /** Inverted texels inside a rectangle (rows/cols in texels). */
    private fun invertedInRect(
        colors: IntArray, pal: ByteArray,
        y0: Int, y1: Int, x0: Int, x1: Int,
    ): Int {
        val out = DitherInversion.ditherInvertPlane(colors, pal)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            if (out[y * 240 + x] != colors[y * 240 + x]) n++
        }
        return n
    }

    // ---------------------------------------------------------- E1: plane

    @Test
    fun latticeColMatchesOracle() {
        // Floor division, including the negative-s0 case (tile
        // covering the texel started off-screen left).
        assertEquals(0, DitherInversion.latticeCol(0, 0))
        assertEquals(0, DitherInversion.latticeCol(7, 0))
        assertEquals(1, DitherInversion.latticeCol(8, 0))
        assertEquals(0, DitherInversion.latticeCol(5, 4))
        assertEquals(-1, DitherInversion.latticeCol(0, 7))
        assertEquals(-1, DitherInversion.latticeCol(0, 4))
        assertEquals(29, DitherInversion.latticeCol(239, 0))
    }

    @Test
    fun palOfKeyMatchesOracle() {
        assertEquals(0, DitherInversion.palOfKey(0))
        assertEquals(3, DitherInversion.palOfKey(makeKey(0x20, 3)))
        assertEquals(16, DitherInversion.palOfKey(makeKey(0x20, 0, depth8 = true)))
    }

    @Test
    fun palettePlaneUsesEachRowsOwnHofs() {
        // The proof's E1 per-row-HOFS unit check: cell palettes
        // alternate per column; rows 0..79 use HOFS 0, rows 80..159
        // use HOFS 4. A derivation that wrongly used scanline-0
        // HOFS for every row mismatches every row >= 80.
        val cellpals = Array(20) { IntArray(30) }
        for (cy in 0 until 20) for (cx in 0 until 30) cellpals[cy][cx] = cx and 1
        val grid = gridFromCellpals(cellpals)
        val hofs = IntArray(160) { y -> if (y < 80) 0 else 4 }
        val plane = DitherInversion.palettePlane(grid, flagsAllCovered(), hofs, 0)
        for (y in listOf(0, 40, 80, 120, 159)) {
            for (x in 0 until 240) {
                val k = DitherInversion.latticeCol(x, hofs[y]).coerceIn(-1, 30)
                val exp = if (k < 0 || k > 29) 0 else cellpals[y / 8][k]
                assertEquals(
                    "y=$y x=$x", exp,
                    plane[y * 240 + x].toInt() and 0xFF,
                )
            }
        }
    }

    @Test
    fun palettePlaneMarksUncoveredSentinel() {
        // A sprite-shaped hole in the flags (flag 0) reads sentinel,
        // so no inversion happens under a sprite — the holed plane
        // is what ScaleFX sees too.
        val flags = flagsAllCovered()
        for (y in 40 until 80) for (x in 60 until 120) flags[y * 240 + x] = 0
        val plane = DitherInversion.palettePlane(
            gridFromCellpals(zeroCellpals()), flags, zeroHofs(), 0,
        )
        assertEquals(0, plane[0].toInt() and 0xFF)
        assertEquals(255, plane[60 * 240 + 90].toInt() and 0xFF)
        assertEquals(0, plane[100 * 240 + 200].toInt() and 0xFF)
    }

    @Test
    fun palettePlane8bppReadsWholePalette() {
        val plane = planeFor(zeroCellpals(), depth8 = true)
        for (i in plane.indices) assertEquals(16, plane[i].toInt() and 0xFF)
    }

    // ---------------------------------------------------------- E5: average

    @Test
    fun averageMatchesOracleVectors() {
        // The proof's E5 vectors (avg565, linear-light average).
        assertEquals(0xBDC0, DitherInversion.average565(0xF800, 0x07E0))
        assertEquals(0xBDC0, DitherInversion.average565(0x07E0, 0xF800))
        assertEquals(0xBDD7, DitherInversion.average565(0xFFFF, 0x0000))
        assertEquals(0x05D7, DitherInversion.average565(0x07E0, 0x001F))
        assertEquals(0x630C, DitherInversion.average565(0x8410, 0x18C3))
        assertEquals(0xF800, DitherInversion.average565(0xF800, 0xF800))
    }

    // ---------------------------------------------------------- E2: truth table

    @Test
    fun steepRampInvertsFullyAndSolidsUntouched() {
        val colors = rampColors()
        val out = DitherInversion.ditherInvertPlane(colors, planeFor(zeroCellpals()))
        val nchk = checkerTexels(colors)
        var inv = 0
        for (i in colors.indices) if (out[i] != colors[i]) inv++
        assertEquals(7680, nchk)
        assertEquals(7680, inv)
        // Solids untouched: cols 0..47 solid A, cols 192..239 solid B.
        for (y in 0 until 160) {
            for (x in 0 until 48) assertEquals(A, out[y * 240 + x])
            for (x in 192 until 240) assertEquals(B, out[y * 240 + x])
        }
    }

    @Test
    fun uniformChessboardDoesNotInvert() {
        assertEquals(0, invertedCount(chessColors(), planeFor(zeroCellpals())))
    }

    @Test
    fun uniformChessboard8bppDoesNotInvert() {
        assertEquals(0, invertedCount(chessColors(), planeFor(zeroCellpals(), depth8 = true)))
    }

    @Test
    fun brickWallDoesNotInvert() {
        // The detector-level brick test, both palette variants.
        // (The 2x mortar metric is host-side: proof E2 #4/#5, E6.)
        for (alt in listOf(true, false)) {
            val (colors, cellpals) = brickColors(alt)
            assertEquals(
                "alt=$alt", 0,
                invertedCount(colors, planeFor(cellpals)),
            )
        }
    }

    @Test
    fun textDoesNotInvert() {
        assertEquals(0, invertedCount(textColors(), planeFor(zeroCellpals())))
    }

    @Test
    fun isolatedCheckerDoesNotInvert() {
        val colors = IntArray(160 * 240) { A }
        colors[80 * 240 + 100] = A
        colors[80 * 240 + 101] = B
        colors[81 * 240 + 100] = B
        colors[81 * 240 + 101] = A
        assertEquals(0, invertedCount(colors, planeFor(zeroCellpals())))
    }

    @Test
    fun noiseDotsDoNotInvert() {
        // 40 deterministic B dots on a solid A field (the proof's
        // #8 used a seeded RNG; the property — no inversion — does
        // not depend on the exact dot positions).
        val colors = IntArray(160 * 240) { A }
        for (i in 0 until 40) {
            val y = (i * 53 + 7) % 160
            val x = (i * 97 + 13) % 240
            colors[y * 240 + x] = B
        }
        assertEquals(0, invertedCount(colors, planeFor(zeroCellpals())))
    }

    @Test
    fun oddHofsRampInvertsFully() {
        // The proof's #9: roll the ramp colours left by HOFS (the
        // grid stays fixed; every tile is palette 0, so the plane
        // is 0 everywhere either way). Phase independence.
        for (hofs in listOf(1, 3, 7)) {
            val base = rampColors()
            val colors = IntArray(160 * 240)
            for (y in 0 until 160) for (x in 0 until 240) {
                colors[y * 240 + x] = base[y * 240 + (x + hofs) % 240]
            }
            val nchk = checkerTexels(colors)
            val inv = invertedCount(colors, planeFor(zeroCellpals()))
            assertEquals(7360, nchk)
            assertEquals(7360, inv)
        }
    }

    @Test
    fun ramp8bppInvertsFully() {
        val colors = rampColors(depth8 = true)
        val nchk = checkerTexels(colors)
        val inv = invertedCount(colors, planeFor(zeroCellpals(), depth8 = true))
        assertEquals(7680, nchk)
        assertEquals(7680, inv)
    }

    @Test
    fun bandInvertsAndSolidsUntouched() {
        val colors = bandColors(8, 12)
        val pal = planeFor(zeroCellpals())
        assertEquals(7680, invertedInRect(colors, pal, 64, 96, 0, 240))
        val out = DitherInversion.ditherInvertPlane(colors, pal)
        for (y in 0 until 64) for (x in 0 until 240) assertEquals(A, out[y * 240 + x])
        for (y in 96 until 160) for (x in 0 until 240) assertEquals(B, out[y * 240 + x])
    }

    @Test
    fun duplicateRgbSolidFieldDoesNotInvert() {
        val colors = IntArray(160 * 240) { A }
        assertEquals(0, invertedCount(colors, planeFor(zeroCellpals())))
    }

    @Test
    fun tallBandInvertsFully() {
        val colors = bandColors(6, 14)
        val pal = planeFor(zeroCellpals())
        assertEquals(15360, invertedInRect(colors, pal, 48, 112, 0, 240))
    }

    @Test
    fun checkerTextureAbuttingSolidDoesNotInvert() {
        assertEquals(0, invertedCount(textureBorderColors(), planeFor(zeroCellpals())))
    }

    @Test
    fun gentleRampInvertsDenseBand() {
        // The proof's #15: 0.844 overall (bar >= 0.80), dense band
        // (tile B-density 0.35-0.65) >= 0.99. The misses are isolated
        // single cells on the ramp's shoulders, where the field gate
        // correctly refuses lone specks.
        val colors = gentleRampColors()
        val pal = planeFor(zeroCellpals())
        val out = DitherInversion.ditherInvertPlane(colors, pal)
        val nchk = checkerTexels(colors)
        var inv = 0
        for (i in colors.indices) if (out[i] != colors[i]) inv++
        assertEquals(9280, nchk)
        assertTrue("overall rate ${inv.toDouble() / nchk}", inv.toDouble() / nchk >= 0.80)
        // Dense band: checker blocks in tile columns whose B-density
        // is in [0.35, 0.65] invert ~100%.
        var denseChk = 0
        var denseInv = 0
        for (tx in 0 until 30) {
            var bCount = 0
            for (r in 0 until 8) for (c in 0 until 8) {
                if (colors[r * 240 + tx * 8 + c] == B) bCount++
            }
            val density = bCount / 64.0
            if (density < 0.35 || density > 0.65) continue
            for (by in 0 until 80) for (bx in tx * 4 until (tx + 1) * 4) {
                val a = colors[(by * 2) * 240 + bx * 2]
                val b = colors[(by * 2) * 240 + bx * 2 + 1]
                val c = colors[(by * 2 + 1) * 240 + bx * 2]
                val d = colors[(by * 2 + 1) * 240 + bx * 2 + 1]
                if (a == d && b == c && a != b) {
                    denseChk++
                    val avg = DitherInversion.average565(a, b)
                    if (out[(by * 2) * 240 + bx * 2] == avg) denseInv++
                }
            }
        }
        assertTrue(
            "dense-band rate ${denseInv.toDouble() / denseChk}",
            denseInv.toDouble() / denseChk >= 0.99,
        )
    }

    // ---------------------------------------------------------- eligibility

    @Test
    fun ditherEligibilityIsDedupEligibility() {
        // The dither scope IS the dedup scope, by construction.
        val meta = metaBytes(mode = 0, enabled = booleanArrayOf(true, true, true, true))
        assertArrayEquals(
            booleanArrayOf(true, true, true, true),
            DitherInversion.ditherEligibleLayers(meta),
        )
        val mode1 = metaBytes(mode = 1, enabled = booleanArrayOf(true, true, true, true))
        assertArrayEquals(
            booleanArrayOf(true, true, false, false),
            DitherInversion.ditherEligibleLayers(mode1),
        )
        val mosaic = metaBytes(mode = 0, mosaic = 1, enabled = booleanArrayOf(true, true, true, true))
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DitherInversion.ditherEligibleLayers(mosaic),
        )
    }

    @Test
    fun producerConstantIsDistinct() {
        assertEquals(4, PRODUCER_SCALEFX_DITHER)
        assertTrue(PRODUCER_SCALEFX_DITHER != PRODUCER_SCALEFX)
        assertTrue(PRODUCER_SCALEFX_DITHER != PRODUCER_STAMP)
        assertTrue(PRODUCER_SCALEFX_DITHER != PRODUCER_AFFINE)
        assertTrue(PRODUCER_SCALEFX_DITHER != PRODUCER_BITMAP)
    }

    /** Builds 160 scanlines of metadata (the DedupEligibilityTest pattern). */
    private fun metaBytes(
        mode: Int = 0,
        mosaic: Int = 0,
        enabled: BooleanArray = booleanArrayOf(true, true, true, true),
    ): ByteArray {
        val bytes = ByteArray(160 * 144)
        for (y in 0 until 160) {
            val off = y * 144
            bytes[off] = (mode and 0xFF).toByte()
            bytes[off + 1] = ((mode shr 8) and 0xFF).toByte()
            bytes[off + 10] = (mosaic and 0xFF).toByte()
            bytes[off + 11] = ((mosaic shr 8) and 0xFF).toByte()
            for (layer in 0 until 4) {
                bytes[off + 86 + layer] = if (enabled[layer]) 1 else 0
            }
        }
        return bytes
    }
}
