package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — scroll-phase formula tests (Phase 2.7, pure Kotlin).
//
// The plan §3 formula vectors, bounds, periodicity and per-scanline
// independence, plus the host-proof sign constants. The GLSL in
// composite.frag mirrors ScrollPhase.kt; the host proof
// (verify-alpha10/shimmer_proof.py) is the authority for the signs.
// SPDX-License-Identifier: GPL-3.0-or-later

class ScrollPhaseTest {

    private val eps = 1e-9

    // ---- §3 formula table vectors ----

    @Test
    fun table1080pDeltaOut() {
        // (h mod 4, s=27/8) -> deltaOut px: 0, 0.75, 0.50, 0.25.
        assertEquals(0.0, ScrollPhase.deltaOut(0, ScrollPhase.SCALE_1080P), eps)
        assertEquals(0.75, ScrollPhase.deltaOut(1, ScrollPhase.SCALE_1080P), eps)
        assertEquals(0.50, ScrollPhase.deltaOut(2, ScrollPhase.SCALE_1080P), eps)
        assertEquals(0.25, ScrollPhase.deltaOut(3, ScrollPhase.SCALE_1080P), eps)
    }

    @Test
    fun table1080pDeltaTex() {
        // deltaTex = deltaOut / s: 0, 2/9, 4/27, 2/27 texels.
        assertEquals(0.0, ScrollPhase.deltaTex(0, ScrollPhase.SCALE_1080P), eps)
        assertEquals(2.0 / 9.0, ScrollPhase.deltaTex(1, ScrollPhase.SCALE_1080P), eps)
        assertEquals(4.0 / 27.0, ScrollPhase.deltaTex(2, ScrollPhase.SCALE_1080P), eps)
        assertEquals(2.0 / 27.0, ScrollPhase.deltaTex(3, ScrollPhase.SCALE_1080P), eps)
    }

    @Test
    fun table4kDeltaOutAndTex() {
        // (h mod 2, s=27/4) -> deltaOut px: 0, 0.50; deltaTex: 0, 2/27.
        assertEquals(0.0, ScrollPhase.deltaOut(0, ScrollPhase.SCALE_4K), eps)
        assertEquals(0.50, ScrollPhase.deltaOut(1, ScrollPhase.SCALE_4K), eps)
        assertEquals(0.0, ScrollPhase.deltaTex(0, ScrollPhase.SCALE_4K), eps)
        assertEquals(2.0 / 27.0, ScrollPhase.deltaTex(1, ScrollPhase.SCALE_4K), eps)
    }

    // ---- Tile-aligned scroll is bit-identical to today (delta = 0) ----

    @Test
    fun tileAlignedScrollHasZeroDelta() {
        for (h in 0..511 step 4) {
            assertEquals("1080p h=$h", 0.0, ScrollPhase.deltaOut(h, ScrollPhase.SCALE_1080P), eps)
        }
        for (h in 0..511 step 2) {
            assertEquals("4K h=$h", 0.0, ScrollPhase.deltaOut(h, ScrollPhase.SCALE_4K), eps)
        }
    }

    // ---- Bounds over the 9-bit scroll range ----

    @Test
    fun bounds1080p() {
        for (h in 0..511) {
            val out = ScrollPhase.deltaOut(h, ScrollPhase.SCALE_1080P)
            assertTrue("deltaOut h=$h: $out", out >= 0.0 && out < 1.0)
            val tex = ScrollPhase.deltaTex(h, ScrollPhase.SCALE_1080P)
            assertTrue("deltaTex h=$h: $tex", tex >= 0.0 && tex < 0.296)
        }
    }

    @Test
    fun bounds4k() {
        for (h in 0..511) {
            val out = ScrollPhase.deltaOut(h, ScrollPhase.SCALE_4K)
            assertTrue("deltaOut h=$h: $out", out >= 0.0 && out < 1.0)
            val tex = ScrollPhase.deltaTex(h, ScrollPhase.SCALE_4K)
            assertTrue("deltaTex h=$h: $tex", tex >= 0.0 && tex < 0.148)
        }
    }

    // ---- Periodicity ----

    @Test
    fun periodicity1080p() {
        for (h in 0..511) {
            assertEquals("deltaOut($h) vs ($h+4)",
                ScrollPhase.deltaOut(h, ScrollPhase.SCALE_1080P),
                ScrollPhase.deltaOut(h + 4, ScrollPhase.SCALE_1080P), eps)
            assertEquals("deltaOut($h) vs ($h+8)",
                ScrollPhase.deltaOut(h, ScrollPhase.SCALE_1080P),
                ScrollPhase.deltaOut(h + 8, ScrollPhase.SCALE_1080P), eps)
        }
    }

    @Test
    fun periodicity4k() {
        for (h in 0..511) {
            assertEquals("deltaOut($h) vs ($h+2)",
                ScrollPhase.deltaOut(h, ScrollPhase.SCALE_4K),
                ScrollPhase.deltaOut(h + 2, ScrollPhase.SCALE_4K), eps)
            assertEquals("deltaOut($h) vs ($h+8)",
                ScrollPhase.deltaOut(h, ScrollPhase.SCALE_4K),
                ScrollPhase.deltaOut(h + 8, ScrollPhase.SCALE_4K), eps)
        }
    }

    // ---- Per-scanline independence + vertical form ----

    @Test
    fun perScanlineIndependence() {
        // deltaX depends only on this scanline's h; deltaY only on v.
        // (5 and 9 would be the same phase — the period is 4 — so use
        // adjacent phases here: 5 vs 6, 1 vs 2.)
        val a = ScrollPhase.phaseOffset(1, 5, ScrollPhase.SCALE_1080P)
        val b = ScrollPhase.phaseOffset(1, 6, ScrollPhase.SCALE_1080P)
        assertEquals("same h -> same deltaX", a.first, b.first, eps)
        assertTrue("different v -> different deltaY", a.second != b.second)
        val c = ScrollPhase.phaseOffset(2, 5, ScrollPhase.SCALE_1080P)
        assertTrue("different h -> different deltaX", a.first != c.first)
        assertEquals("same v -> same deltaY", a.second, c.second, eps)
        // Pure function: repeated calls agree (no hidden state).
        assertEquals(a, ScrollPhase.phaseOffset(1, 5, ScrollPhase.SCALE_1080P))
    }

    @Test
    fun verticalFormulaIdenticalInForm() {
        // The v table is the h table: same values for the same residue.
        for (v in 0..7) {
            assertEquals("deltaTex(v=$v)",
                ScrollPhase.deltaTex(v, ScrollPhase.SCALE_1080P),
                ScrollPhase.phaseOffset(0, v, ScrollPhase.SCALE_1080P).second, eps)
            assertEquals("deltaTex(v=$v) 4K",
                ScrollPhase.deltaTex(v, ScrollPhase.SCALE_4K),
                ScrollPhase.phaseOffset(0, v, ScrollPhase.SCALE_4K).second, eps)
        }
    }

    // ---- Host-proof sign constants (the GLSL applies these) ----

    @Test
    fun hostProofSigns() {
        // sx = -1 (sample u at u - deltaTex/480), sy = +1 (sample v
        // at v + deltaTex/320). Unique 1080p winners in the host
        // proof; opposite signs leave E at/above the before value.
        // The signs are pinned here so a silent flip fails loudly.
        assertEquals(-1.0, ScrollPhase.SIGN_X, eps)
        assertEquals(1.0, ScrollPhase.SIGN_Y, eps)
        assertTrue("x and y signs differ in texture space", ScrollPhase.SIGN_X != ScrollPhase.SIGN_Y)
    }
}
