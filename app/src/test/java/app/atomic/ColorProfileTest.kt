package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — colour profile tests (alpha.61, pure Kotlin).
//
// The finding: colour correction was never enabled at runtime — the
// bridge seeds mgba_color_correction OFF and nothing ever set it —
// so alpha.61 wires it on and adds the Off / 2019 / 2026 profile.
// The LUT math here ports the fork's _initColorCorrection exactly
// (double pow, float matrix), so the spot checks pin the shipped
// C code. The discrimination control (OLD vs OLD) must be exact:
// the same LUT built twice agrees bit for bit.
// SPDX-License-Identifier: GPL-3.0-or-later

class ColorProfileTest {

    @Test
    fun `stored values parse, unknown reads as Off`() {
        assertEquals(ColourProfile.OFF, ColourProfile.fromStored("off"))
        assertEquals(ColourProfile.GBA_2019, ColourProfile.fromStored("2019"))
        assertEquals(ColourProfile.GBA_2026, ColourProfile.fromStored("2026"))
        assertEquals(ColourProfile.OFF, ColourProfile.fromStored(null))
        assertEquals(ColourProfile.OFF, ColourProfile.fromStored(""))
        assertEquals(ColourProfile.OFF, ColourProfile.fromStored("gbA"))
        assertEquals(ColourProfile.OFF, ColourProfile.fromStored("2025"))
    }

    @Test
    fun `option values are OFF or GBA plus the profile key`() {
        assertEquals("OFF", colourCorrectionOptionValue(ColourProfile.OFF))
        assertEquals("GBA", colourCorrectionOptionValue(ColourProfile.GBA_2019))
        assertEquals("GBA", colourCorrectionOptionValue(ColourProfile.GBA_2026))
        assertEquals("2019", colourProfileOptionValue(ColourProfile.OFF))
        assertEquals("2019", colourProfileOptionValue(ColourProfile.GBA_2019))
        assertEquals("2026", colourProfileOptionValue(ColourProfile.GBA_2026))
    }

    @Test
    fun `off is the identity`() {
        // Off = no LUT: uncorrected output is the raw input.
        assertEquals(Triple(31, 0, 0), correctColour(ColourProfile.OFF, 31, 0, 0))
        assertEquals(Triple(16, 16, 16), correctColour(ColourProfile.OFF, 16, 16, 16))
        assertEquals(Triple(31, 31, 31), correctColour(ColourProfile.OFF, 31, 31, 31))
        assertEquals(Triple(0, 0, 0), correctColour(ColourProfile.OFF, 0, 0, 0))
        assertEquals(Triple(5, 17, 29), correctColour(ColourProfile.OFF, 5, 17, 29))
    }

    @Test
    fun `2019 spot checks`() {
        // From the brief (compare.py, float64): pure red, grey mid,
        // white. Black stays black.
        assertEquals(Triple(28, 12, 14), correctColour(ColourProfile.GBA_2019, 31, 0, 0))
        assertEquals(Triple(12, 12, 12), correctColour(ColourProfile.GBA_2019, 16, 16, 16))
        assertEquals(Triple(30, 30, 30), correctColour(ColourProfile.GBA_2019, 31, 31, 31))
        assertEquals(Triple(0, 0, 0), correctColour(ColourProfile.GBA_2019, 0, 0, 0))
    }

    @Test
    fun `2026 spot checks`() {
        // April 2026 re-scan: red's green drops a step, grey mid
        // and white lift (the brighter mids the report measured).
        assertEquals(Triple(28, 11, 14), correctColour(ColourProfile.GBA_2026, 31, 0, 0))
        assertEquals(Triple(15, 15, 15), correctColour(ColourProfile.GBA_2026, 16, 16, 16))
        assertEquals(Triple(29, 29, 29), correctColour(ColourProfile.GBA_2026, 31, 31, 31))
        assertEquals(Triple(0, 0, 0), correctColour(ColourProfile.GBA_2026, 0, 0, 0))
    }

    @Test
    fun `the two profiles differ where the report says they do`() {
        // Pure green's blue lifts (the +49 LSB the report measured)
        // and grey mid lifts; pure red is nearly unchanged.
        assertNotEquals(
            correctColour(ColourProfile.GBA_2019, 0, 31, 0),
            correctColour(ColourProfile.GBA_2026, 0, 31, 0),
        )
        assertNotEquals(
            correctColour(ColourProfile.GBA_2019, 16, 16, 16),
            correctColour(ColourProfile.GBA_2026, 16, 16, 16),
        )
    }

    @Test
    fun `lut control - same profile built twice agrees exactly`() {
        // The OLD-vs-OLD control (ΔE 0.00): the same LUT built
        // twice must agree bit for bit, for both profiles.
        assertTrue(buildColourLut(ColourProfile.GBA_2019).contentEquals(buildColourLut(ColourProfile.GBA_2019)))
        assertTrue(buildColourLut(ColourProfile.GBA_2026).contentEquals(buildColourLut(ColourProfile.GBA_2026)))
    }

    @Test
    fun `lut agrees with the per-colour function`() {
        // The table and the direct computation are the same math;
        // a sample of colours must agree entry for entry.
        val lut2019 = buildColourLut(ColourProfile.GBA_2019)
        val lut2026 = buildColourLut(ColourProfile.GBA_2026)
        val lutOff = buildColourLut(ColourProfile.OFF)
        for (r in 0..31 step 5) {
            for (g in 0..31 step 7) {
                for (b in 0..31 step 11) {
                    val rgb565 = r shl 11 or (g shl 6) or b
                    val (r19, g19, b19) = correctColour(ColourProfile.GBA_2019, r, g, b)
                    assertEquals(r19 shl 11 or (g19 shl 6) or b19, lut2019[rgb565])
                    val (r26, g26, b26) = correctColour(ColourProfile.GBA_2026, r, g, b)
                    assertEquals(r26 shl 11 or (g26 shl 6) or b26, lut2026[rgb565])
                    assertEquals(rgb565, lutOff[rgb565])
                }
            }
        }
    }
}
