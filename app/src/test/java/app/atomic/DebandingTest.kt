package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

// Atomic — debanding detector tests (Phase 3, gated, pure Kotlin).
//
// The E2 truth table from the host proof (verify-alpha21/
// deband_proof.py `run_e2`), ported to the 8-bit RGBA8 domain the
// app works in. Fixtures are built directly in 8-bit: rgb565(r, g,
// b) expands to 8-bit exactly as the proof's `channels8_from565`
// does (bit replication), and the packed int is R | G<<8 | B<<16 |
// 0x80<<24 (covered). E7 proved the 8-bit verdicts match the RGB565
// verdicts on every fixture, so the same gates apply: positives
// mask >= 0.90 of the expected sky with 0 untouched texels hit;
// negatives change 0 texels and mask 0.
//
// The brick test here is the detector-level brick test (0 changed
// texels on the 2.3 brick plane); the 2x mortar metric (rows
// 320/320, mortar px within 1%) is host-side (proof E2 #14).
// SPDX-License-Identifier: GPL-3.0-or-later

class DebandingTest {

    // ---------------------------------------------------------- helpers

    private fun px(r8: Int, g8: Int, b8: Int, covered: Boolean = true): Int =
        r8 or (g8 shl 8) or (b8 shl 16) or ((if (covered) 0x80 else 0x00) shl 24)

    /** RGB565 (r5, g6, b5) expanded to 8-bit by bit replication. */
    private fun px565(r5: Int, g6: Int, b5: Int): Int =
        px((r5 shl 3) or (r5 shr 2), (g6 shl 2) or (g6 shr 4), (b5 shl 3) or (b5 shr 2))

    private fun plane(fill: Int): IntArray = IntArray(160 * 240) { fill }

    private fun at(p: IntArray, y: Int, x: Int): Int = p[y * 240 + x]

    private fun setAt(p: IntArray, y: Int, x: Int, v: Int) { p[y * 240 + x] = v }

    /** Union mask over all regions, as a texel count. */
    private fun maskedCount(regions: List<Debanding.GradientRegion>): Int {
        val seen = BooleanArray(160 * 240)
        var n = 0
        for (r in regions) for (i in r.mask.indices) {
            if (r.mask[i] && !seen[i]) { seen[i] = true; n++ }
        }
        return n
    }

    /** Texels of [expected] covered by any region mask. */
    private fun maskedOf(
        regions: List<Debanding.GradientRegion>,
        expected: BooleanArray,
    ): Int {
        val seen = BooleanArray(160 * 240)
        for (r in regions) for (i in r.mask.indices) if (r.mask[i]) seen[i] = true
        var n = 0
        for (i in expected.indices) if (expected[i] && seen[i]) n++
        return n
    }

    /** Texels of [untouched] covered by any region mask. */
    private fun maskedUntouched(
        regions: List<Debanding.GradientRegion>,
        untouched: BooleanArray,
    ): Int = maskedOf(regions, untouched)

    /** Number of texels whose value differs between [a] and [b]. */
    private fun changedCount(a: IntArray, b: IntArray): Int {
        var n = 0
        for (i in a.indices) if (a[i] != b[i]) n++
        return n
    }

    /** Detect + ramp. Returns (regions, debanded plane). */
    private fun deband(p: IntArray): Pair<List<Debanding.GradientRegion>, IntArray> {
        val regions = Debanding.detectRegions(p)
        return regions to Debanding.rampPlane(p, regions)
    }

    // ---------------------------------------------------------- fixtures

    /** #1 vertical sky: 8 horizontal bands x 20 rows, B +1 LSB. */
    private fun skyV(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 8) {
            for (y in k * 20 until (k + 1) * 20) {
                for (x in 0 until 240) setAt(p, y, x, px565(8, 12, 10 + k))
            }
        }
        return p
    }

    /** #2 horizontal gradient: 8 vertical bands x 30 cols, R +1 LSB. */
    private fun skyH(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 8) {
            for (x in k * 30 until (k + 1) * 30) {
                for (y in 0 until 160) setAt(p, y, x, px565(10 + k, 12, 8))
            }
        }
        return p
    }

    /** #3 gentle sky: 16 bands x 10 rows, B +1 LSB. */
    private fun gentle(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 16) {
            for (y in k * 10 until (k + 1) * 10) {
                for (x in 0 until 240) setAt(p, y, x, px565(8, 12, 10 + k))
            }
        }
        return p
    }

    /** #4 sunset: 8 bands x 20 rows, R +1 and B -1 per band. */
    private fun sunset(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 8) {
            for (y in k * 20 until (k + 1) * 20) {
                for (x in 0 until 240) setAt(p, y, x, px565(8 + k, 12, 28 - k))
            }
        }
        return p
    }

    /** #5 narrow bands: 8 bands x 4 rows over solid below. */
    private fun narrow(): IntArray {
        val p = plane(px565(8, 12, 10))
        for (k in 0 until 8) {
            for (y in k * 4 until (k + 1) * 4) {
                for (x in 0 until 240) setAt(p, y, x, px565(8, 12, 10 + k))
            }
        }
        return p
    }

    /** #6 wide bands: 5 bands x 32 rows (minimum step count). */
    private fun wide(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 5) {
            for (y in k * 32 until (k + 1) * 32) {
                for (x in 0 until 240) setAt(p, y, x, px565(8, 12, 10 + k))
            }
        }
        return p
    }

    /** #7 four bands only (below the >= 5 minimum). */
    private fun fourBands(): IntArray {
        val p = IntArray(160 * 240)
        for (k in 0 until 4) {
            for (y in k * 40 until (k + 1) * 40) {
                for (x in 0 until 240) setAt(p, y, x, px565(8, 12, 10 + k))
            }
        }
        return p
    }

    /** #8 unequal widths: 8 bands of 6/10/20/8/30/12/16/24 rows. */
    private fun unequal(): IntArray {
        val widths = intArrayOf(6, 10, 20, 8, 30, 12, 16, 24)
        val p = plane(px565(8, 12, 10))
        var y = 0
        for (k in widths.indices) {
            for (row in y until y + widths[k]) {
                for (x in 0 until 240) setAt(p, row, x, px565(8, 12, 10 + k))
            }
            y += widths[k]
        }
        return p
    }

    /** #9 cel-shaded disc: 3 tones stepping by 4 LSB, curved rings. */
    private fun celDisc(): IntArray {
        val p = plane(px565(8, 12, 10))
        for (y in 0 until 160) for (x in 0 until 240) {
            val r = kotlin.math.sqrt(
                ((y - 80.0) * (y - 80.0) + (x - 120.0) * (x - 120.0)),
            )
            when {
                r < 13 -> setAt(p, y, x, px565(8, 12, 22))
                r < 27 -> setAt(p, y, x, px565(8, 12, 18))
                r < 40 -> setAt(p, y, x, px565(8, 12, 14))
            }
        }
        return p
    }

    /** #10/#10b cel-shaded cylinder: 5 vertical bands, boundaries
     * drifting linearly (1 texel per 4 rows) or sinusoidally
     * (amp 8). The hard negative: same step size and count as a
     * true gradient, but curved. */
    private fun cylinder(sine: Boolean): IntArray {
        val p = plane(px565(4, 6, 20))
        for (y in 0 until 160) {
            val shift = if (sine) {
                Math.rint(8.0 * sin(y / 40.0)).toInt()
            } else {
                y / 4
            }
            for (x in 0 until 240) {
                for (k in 0 until 5) {
                    val lo = 40 + k * 24 + shift
                    val hi = 40 + (k + 1) * 24 + shift
                    if (x in lo until hi) setAt(p, y, x, px565(8, 12, 10 + k))
                }
            }
        }
        return p
    }

    /** #11 uniform 2x2 checkerboard dither (5.2's claim). */
    private fun checkerboard(): IntArray {
        val a = px565(8, 12, 10)
        val b = px565(20, 20, 20)
        val p = IntArray(160 * 240)
        for (y in 0 until 160) for (x in 0 until 240) {
            setAt(p, y, x, if ((x + y) % 2 == 0) a else b)
        }
        return p
    }

    /** #11 density ramp: checkerboard whose A-fraction rises with x
     * (5.2's ramp fixture, in 2x2 blocks). */
    private fun densityRamp(): IntArray {
        val a = px565(8, 12, 10)
        val b = px565(20, 20, 20)
        val p = IntArray(160 * 240)
        for (by in 0 until 80) for (bx in 0 until 120) {
            val frac = (bx * 2 + 1) / 240.0
            val nA = (frac * 4.0).toInt().coerceIn(0, 4)
            // A texels fill TL, TR, BL, BR in order.
            val cells = booleanArrayOf(nA > 0, nA > 1, nA > 2, nA > 3)
            for (c in 0 until 4) {
                val y = by * 2 + c / 2
                val x = bx * 2 + c % 2
                setAt(p, y, x, if (cells[c]) a else b)
            }
        }
        return p
    }

    /** #12 text glyphs on solid bg: white 3x5 blocks. */
    private fun textGlyphs(): IntArray {
        val p = plane(px565(8, 12, 10))
        val glyphs = listOf(
            20 to 30, 20 to 40, 20 to 50, 60 to 100, 60 to 110,
            100 to 170, 100 to 180, 140 to 50, 140 to 60,
        )
        for ((y0, x0) in glyphs) {
            for (y in y0 until y0 + 5) for (x in x0 until x0 + 3) {
                setAt(p, y, x, px(255, 255, 255))
            }
        }
        return p
    }

    /** #13 text glyphs overlaid on the #1 sky. Returns the plane
     * plus the glyph mask (untouched) and the expected sky mask
     * (sky texels in glyph-free columns). */
    private fun textOnSky(): Triple<IntArray, BooleanArray, BooleanArray> {
        val p = skyV()
        val glyphMask = BooleanArray(160 * 240)
        val glyphs = listOf(
            20 to 30, 60 to 100, 100 to 170, 140 to 50,
        )
        for ((y0, x0) in glyphs) {
            for (y in y0 until y0 + 5) for (x in x0 until x0 + 3) {
                setAt(p, y, x, px(255, 255, 255))
                glyphMask[y * 240 + x] = true
            }
        }
        val colHasGlyph = BooleanArray(240)
        for (x in 0 until 240) {
            for (y in 0 until 160) if (glyphMask[y * 240 + x]) colHasGlyph[x] = true
        }
        val expected = BooleanArray(160 * 240)
        for (y in 0 until 160) for (x in 0 until 240) {
            if (!colHasGlyph[x] && !glyphMask[y * 240 + x]) expected[y * 240 + x] = true
        }
        return Triple(p, glyphMask, expected)
    }

    /** #14 brick wall (2.3 fixture): repeating 8x8 tile, light
     * interior, dark mortar on the right column + bottom row. Both
     * palette forms share the same RGB values, so one plane. */
    private fun brick(): IntArray {
        val light = px565(20, 16, 12)
        val mortar = px565(4, 4, 4)
        val p = IntArray(160 * 240)
        for (y in 0 until 160) for (x in 0 until 240) {
            val v = if (x % 8 == 7 || y % 8 == 7) mortar else light
            setAt(p, y, x, v)
        }
        return p
    }

    /** #15 solid flat + 40 isolated 1-px noise dots. */
    private fun noise(): IntArray {
        val p = plane(px565(8, 12, 10))
        var s = 7L
        fun next(n: Int): Int {
            s = (s * 6364136223846793005L + 1442695040888963407L) and 0xFFFFFFFFFFFFL
            return ((s shr 16) % n).toInt()
        }
        repeat(40) {
            setAt(p, next(160), next(240), px565(20, 20, 20))
        }
        return p
    }

    /** #16 1-px bands: 8 bands of 1 row each (below min band width). */
    private fun onePxBands(): IntArray {
        val p = plane(px565(8, 12, 10))
        for (k in 0 until 8) {
            for (x in 0 until 240) setAt(p, k, x, px565(8, 12, 10 + k))
        }
        return p
    }

    /** #17 dark silhouette over the #1 sky. Returns the plane plus
     * the silhouette mask (untouched) and the expected sky mask
     * (sky outside the silhouette columns). */
    private fun silhouette(): Triple<IntArray, BooleanArray, BooleanArray> {
        val p = skyV()
        val unt = BooleanArray(160 * 240)
        for (y in 40..120) for (x in 60..179) {
            setAt(p, y, x, px565(2, 2, 2))
            unt[y * 240 + x] = true
        }
        val expected = BooleanArray(160 * 240)
        for (y in 0 until 160) for (x in 0 until 240) {
            if (x !in 60..179) expected[y * 240 + x] = true
        }
        return Triple(p, unt, expected)
    }

    /** #18 diagonal gradient: bands as diagonal strips (documented
     * miss — recorded, not gated). */
    private fun diagonal(): IntArray {
        val p = IntArray(160 * 240)
        for (y in 0 until 160) for (x in 0 until 240) {
            val k = ((x + y) / 20) % 8
            setAt(p, y, x, px565(8, 12, 10 + k))
        }
        return p
    }

    /** #19 two flats with a single 1-LSB step between them. */
    private fun twoFlats(): IntArray {
        val p = plane(px565(8, 12, 10))
        for (y in 0 until 160) for (x in 120 until 240) {
            setAt(p, y, x, px565(8, 12, 11))
        }
        return p
    }

    // ---------------------------------------------------------- E2 positives

    private fun assertPositive(
        label: String,
        p: IntArray,
        expected: BooleanArray,
        untouched: BooleanArray,
    ) {
        val (regions, out) = deband(p)
        val nExp = expected.count { it }
        val hit = maskedOf(regions, expected)
        val frac = if (nExp == 0) 0.0 else hit.toDouble() / nExp
        val bad = maskedUntouched(regions, untouched)
        assertTrue(
            "$label: masked $hit/$nExp ($frac), untouched-hit $bad, regions ${regions.size}",
            frac >= 0.90 && bad == 0,
        )
        // The ramp never touches an untouched texel's value either.
        for (i in untouched.indices) {
            if (untouched[i]) assertEquals("$label untouched texel $i", p[i], out[i])
        }
    }

    private fun assertSilent(label: String, p: IntArray) {
        val (regions, out) = deband(p)
        assertEquals("$label: regions", 0, regions.size)
        assertEquals("$label: masked", 0, maskedCount(regions))
        assertEquals("$label: changed", 0, changedCount(p, out))
    }

    @Test
    fun skyVerticalFires() {
        val p = skyV()
        val expected = BooleanArray(160 * 240) { true }
        assertPositive("#1 sky-v", p, expected, BooleanArray(160 * 240))
    }

    @Test
    fun skyHorizontalFires() {
        val p = skyH()
        val expected = BooleanArray(160 * 240) { true }
        assertPositive("#2 sky-h", p, expected, BooleanArray(160 * 240))
    }

    @Test
    fun gentleSkyFires() {
        val p = gentle()
        val expected = BooleanArray(160 * 240) { true }
        assertPositive("#3 gentle", p, expected, BooleanArray(160 * 240))
    }

    @Test
    fun sunsetFires() {
        val p = sunset()
        val expected = BooleanArray(160 * 240) { true }
        assertPositive("#4 sunset", p, expected, BooleanArray(160 * 240))
    }

    @Test
    fun narrowBandsFireOnlyOnTheRamp() {
        val p = narrow()
        val expected = BooleanArray(160 * 240) { it < 32 * 240 }
        val unt = BooleanArray(160 * 240) { it >= 32 * 240 }
        assertPositive("#5 narrow", p, expected, unt)
    }

    @Test
    fun wideBandsFireAtTheMinimum() {
        val p = wide()
        val expected = BooleanArray(160 * 240) { true }
        assertPositive("#6 wide", p, expected, BooleanArray(160 * 240))
    }

    @Test
    fun unequalWidthsFire() {
        val p = unequal()
        val expected = BooleanArray(160 * 240) { it < 126 * 240 }
        val unt = BooleanArray(160 * 240) { it >= 126 * 240 }
        assertPositive("#8 unequal", p, expected, unt)
    }

    @Test
    fun textOnSkyFiresAroundTheGlyphs() {
        val (p, glyphMask, expected) = textOnSky()
        assertPositive("#13 text-on-sky", p, expected, glyphMask)
    }

    @Test
    fun silhouetteFiresAroundTheShape() {
        val (p, unt, expected) = silhouette()
        assertPositive("#17 silhouette", p, expected, unt)
    }

    // ---------------------------------------------------------- E2 negatives

    @Test
    fun fourBandsStaySilent() {
        assertSilent("#7 four-bands", fourBands())
    }

    @Test
    fun celDiscStaysSilent() {
        assertSilent("#9 cel-disc", celDisc())
    }

    @Test
    fun cylinderLinearStaysSilent() {
        // 160 sequences >= 5 bands, but the groups are ~12 lines
        // each and the full-extent rule rejects them: same step size
        // and count as a true gradient, but curved.
        assertSilent("#10 cylinder-linear", cylinder(sine = false))
    }

    @Test
    fun cylinderSineStaysSilent() {
        // Boundaries hold +-2 for 40+ rows near the sine peak, but
        // the sequence continues past the group with drifted
        // boundaries — the full-extent rule rejects it.
        assertSilent("#10b cylinder-sine", cylinder(sine = true))
    }

    @Test
    fun checkerboardStaysSilent() {
        assertSilent("#11 checker-chess", checkerboard())
        assertSilent("#11 checker-ramp", densityRamp())
    }

    @Test
    fun textStaysSilent() {
        assertSilent("#12 text", textGlyphs())
    }

    @Test
    fun brickStaysSilent() {
        // Both palette forms share the same RGB plane.
        assertSilent("#14 brick", brick())
    }

    @Test
    fun noiseStaysSilent() {
        assertSilent("#15 noise", noise())
    }

    @Test
    fun onePxBandsStaySilent() {
        assertSilent("#16 1px-bands", onePxBands())
    }

    @Test
    fun twoFlatsStaySilent() {
        assertSilent("#19 two-flats", twoFlats())
    }

    @Test
    fun diagonalIsADocumentedMiss() {
        // E2 #18: 0 regions. Diagonal bands drift past the
        // coherence bound. Recorded, not gated — pinned here so a
        // future change to the miss is deliberate, not accidental.
        val (regions, out) = deband(diagonal())
        assertEquals(0, regions.size)
        assertEquals(0, changedCount(diagonal(), out))
    }

    // ---------------------------------------------------------- checker mask

    @Test
    fun checkerMaskMarksExactCheckersOnly() {
        val p = plane(px565(8, 12, 10))
        // A 2x2 checker at (10, 20): TL=A, TR=B, BL=B, BR=A.
        val a = px565(8, 12, 10)
        val b = px565(20, 20, 20)
        setAt(p, 10, 20, a); setAt(p, 10, 21, b)
        setAt(p, 11, 20, b); setAt(p, 11, 21, a)
        // A solid 2x2 block elsewhere.
        setAt(p, 30, 40, b); setAt(p, 30, 41, b)
        setAt(p, 31, 40, b); setAt(p, 31, 41, b)
        val mask = Debanding.checkerMask(p)
        assertTrue(mask[10 * 240 + 20])
        assertTrue(mask[10 * 240 + 21])
        assertTrue(mask[11 * 240 + 20])
        assertTrue(mask[11 * 240 + 21])
        assertTrue(!mask[30 * 240 + 40])
        assertTrue(!mask[30 * 240 + 41])
        assertTrue(!mask[31 * 240 + 40])
        assertTrue(!mask[31 * 240 + 41])
        assertEquals(4, mask.count { it })
    }

    // ---------------------------------------------------------- the ramp

    @Test
    fun rampEndpointsAndMonotonicity() {
        val p = skyV()
        val regions = Debanding.detectRegions(p)
        assertEquals(1, regions.size)
        val r = regions[0]
        assertEquals(Debanding.Axis.VERTICAL, r.axis)
        // Start/end are the first line's sequence colours, 8-bit.
        assertEquals(82, r.start[2])
        assertEquals(140, r.end[2])
        assertEquals(66, r.start[0])
        assertEquals(66, r.end[0])
        val out = Debanding.rampPlane(p, regions)
        fun b8(v: Int): Int = (v shr 16) and 0xFF
        fun r8(v: Int): Int = v and 0xFF
        fun g8(v: Int): Int = (v shr 8) and 0xFF
        // t=0 at the top row, t=1 at the bottom row.
        assertEquals(82, b8(out[0 * 240 + 100]))
        assertEquals(140, b8(out[159 * 240 + 100]))
        // R and G are constant across the region: untouched.
        for (y in 0 until 160) {
            assertEquals(66, r8(out[y * 240 + 100]))
            assertEquals(48, g8(out[y * 240 + 100]))
        }
        // B is monotone non-decreasing down every column.
        for (x in 0 until 240) {
            var prev = -1
            for (y in 0 until 160) {
                val b = b8(out[y * 240 + x])
                assertTrue("x=$x y=$y b=$b prev=$prev", b >= prev)
                prev = b
            }
        }
        // The mid texel equals the independently computed lerp.
        val y = 80
        val t = y.toDouble() / 159.0
        val ls = LinearLight.srgbDecode(82.0 / 255.0)
        val le = LinearLight.srgbDecode(140.0 / 255.0)
        val expected = Math.rint(LinearLight.srgbEncode(ls * (1.0 - t) + le * t) * 255.0).toInt()
        assertEquals(expected, b8(out[y * 240 + 100]))
        // A (the flag byte) is never touched.
        for (i in p.indices) {
            assertEquals(p[i] shr 24, out[i] shr 24)
        }
    }

    @Test
    fun rampWithNoRegionsIsIdentity() {
        val p = plane(px565(8, 12, 10))
        val out = Debanding.rampPlane(p, emptyList())
        assertEquals(0, changedCount(p, out))
    }

    @Test
    fun uncoveredTexelsBreakRuns() {
        // The sky with a 2-row uncovered gap at rows 79..80: the
        // sequence splits into two 4-band halves, both below the
        // minimum — no region.
        val p = skyV()
        for (y in 79..80) for (x in 0 until 240) {
            setAt(p, y, x, px(66, 48, 114, covered = false))
        }
        assertSilent("uncovered gap", p)
    }

    // ---------------------------------------------------------- eligibility

    /** Builds 160 scanlines of metadata (the DedupEligibilityTest
     * shape): mode per scanline, mosaic per scanline, enable bits. */
    private fun meta(
        mode: (Int) -> Int = { 0 },
        mosaic: (Int) -> Int = { 0 },
        enabled: (Int) -> BooleanArray = { booleanArrayOf(true, true, true, true) },
    ): ByteArray {
        val bytes = ByteArray(160 * 144)
        for (y in 0 until 160) {
            val off = y * 144
            val dispcnt = mode(y)
            bytes[off] = (dispcnt and 0xFF).toByte()
            bytes[off + 1] = ((dispcnt shr 8) and 0xFF).toByte()
            val m = mosaic(y)
            bytes[off + 10] = (m and 0xFF).toByte()
            bytes[off + 11] = ((m shr 8) and 0xFF).toByte()
            val en = enabled(y)
            for (layer in 0 until 4) {
                bytes[off + 86 + layer] = if (en[layer]) 1 else 0
            }
        }
        return bytes
    }

    @Test
    fun eligibilityIsTheDitherScope() {
        assertTrue(
            Debanding.debandEligibleLayers(meta()).contentEquals(
                booleanArrayOf(true, true, true, true),
            ),
        )
        assertTrue(
            Debanding.debandEligibleLayers(meta(mode = { 1 })).contentEquals(
                booleanArrayOf(true, true, false, false),
            ),
        )
        assertTrue(
            Debanding.debandEligibleLayers(meta(mode = { 2 })).contentEquals(
                booleanArrayOf(false, false, false, false),
            ),
        )
        assertTrue(
            Debanding.debandEligibleLayers(meta(mosaic = { 1 })).contentEquals(
                booleanArrayOf(false, false, false, false),
            ),
        )
        assertTrue(
            Debanding.debandEligibleLayers(
                meta(enabled = { booleanArrayOf(true, false, true, true) }),
            ).contentEquals(booleanArrayOf(true, false, true, true)),
        )
    }
}
