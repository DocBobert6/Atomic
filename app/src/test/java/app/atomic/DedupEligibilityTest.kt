package app.atomic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — dedup-eligibility tests (Phase 2.2, pure Kotlin).
//
// The eligibility rules (§4 + the oracle's bitmap-frame-2 lesson)
// are exercised against synthetic 160x144 metadata: mode, mosaic
// and per-layer enable bits, constant and mid-frame-changing.
// SPDX-License-Identifier: GPL-3.0-or-later

class DedupEligibilityTest {

    /** Builds 160 scanlines of metadata. [mode] is the DISPCNT
     *  mode (0-5) per scanline, [mosaic] the BG mosaic size per
     *  scanline, [enabled] the BG enable bits per scanline. */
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
    fun mode0AllEnabled() {
        assertArrayEquals(
            booleanArrayOf(true, true, true, true),
            DedupEligibility.eligibleLayers(meta()),
        )
    }

    @Test
    fun mode0OneLayerDisabled() {
        val m = meta(enabled = { booleanArrayOf(true, false, true, true) })
        assertArrayEquals(
            booleanArrayOf(true, false, true, true),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun mode0AllDisabled() {
        val m = meta(enabled = { booleanArrayOf(false, false, false, false) })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun mode1TextLayersOnly() {
        val m = meta(mode = { 1 })
        assertArrayEquals(
            booleanArrayOf(true, true, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun mode1WithBg1Disabled() {
        val m = meta(mode = { 1 }, enabled = { booleanArrayOf(true, false, true, true) })
        assertArrayEquals(
            booleanArrayOf(true, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun affineAndBitmapModesNeverEligible() {
        for (mode in 2..5) {
            val m = meta(mode = { mode })
            assertArrayEquals(
                "mode $mode",
                booleanArrayOf(false, false, false, false),
                DedupEligibility.eligibleLayers(m),
            )
        }
    }

    @Test
    fun mosaicFallsBackAllLayers() {
        // Any nonzero BG mosaic size in any scanline -> all false
        // (conservative; the metadata carries no per-BG mosaic-enable).
        val m = meta(mosaic = { y -> if (y == 100) 1 else 0 })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun mosaicOnEveryScanlineFallsBack() {
        val m = meta(mosaic = { 3 })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun midFrameModeSwitchFallsBack() {
        // The bitmap ROM's frame 2: modes [0, 3] across scanlines.
        // Deduping from scanline-0 metadata would stamp one atlas
        // entry over a layer whose buffer holds bitmap content.
        val m = meta(mode = { y -> if (y < 100) 0 else 3 })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun midFrameModeSwitchBetweenTextModesFallsBack() {
        // Even a switch between two text modes (0 -> 1) is a
        // fallback: the layer buffers change meaning mid-frame.
        val m = meta(mode = { y -> if (y < 80) 0 else 1 })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun layerDisabledMidFrameFallsBack() {
        // An enable bit that changes mid-frame makes the whole
        // frame ineligible (the buffer's meaning changes).
        val m = meta(enabled = { y ->
            if (y < 80) booleanArrayOf(true, true, true, true)
            else booleanArrayOf(true, true, false, true)
        })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun mosaicEnabledMidFrameFallsBack() {
        val m = meta(mosaic = { y -> if (y >= 120) 2 else 0 })
        assertArrayEquals(
            booleanArrayOf(false, false, false, false),
            DedupEligibility.eligibleLayers(m),
        )
    }

    @Test
    fun metadataTooSmallThrows() {
        var threw = false
        try {
            DedupEligibility.eligibleLayers(ByteArray(100))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
