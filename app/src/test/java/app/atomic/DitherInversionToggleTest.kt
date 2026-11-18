package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — dither-inversion toggle tests (Phase 3, item 5.2, pure Kotlin).
//
// The toggle follows the temporal-stabilisation pattern exactly: a
// global default (ON — decided 2026-11-18, the host proof passed
// every row: gradients invert, chessboard/brick/text do not, and no
// real-dump layer inverts over 5%) in GlobalDisplayDefaults, a
// per-game override in GamePreset, resolved by PresetStore.resolve,
// persisted in the preset JSON. The Android SharedPreferences half
// (SettingsStore) is not unit-testable on the JVM; the pure half is
// pinned here.
// SPDX-License-Identifier: GPL-3.0-or-later

class DitherInversionToggleTest {

    @Test
    fun globalDefaultIsOn() {
        val defaults = GlobalDisplayDefaults()
        assertTrue(defaults.ditherInversionEnabled)
        val resolved = PresetStore.resolve(GamePreset(), defaults)
        assertTrue(resolved.ditherInversionEnabled)
    }

    @Test
    fun perGamePresetCanDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertFalse(resolved.ditherInversionEnabled)
    }

    @Test
    fun perGamePresetCanEnableOverGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true),
            GlobalDisplayDefaults(ditherInversionEnabled = false),
        )
        assertTrue(resolved.ditherInversionEnabled)
    }

    @Test
    fun globalCanDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(ditherInversionEnabled = false),
        )
        assertFalse(resolved.ditherInversionEnabled)
    }

    @Test
    fun jsonRoundTrip() {
        val preset = GamePreset(ditherInversionEnabled = true)
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"ditherInversionEnabled\":true"))
        assertEquals(true, PresetStore.fromJson(json).ditherInversionEnabled)

        val off = GamePreset(ditherInversionEnabled = false)
        val jsonOff = PresetStore.toJson(off)
        assertTrue(jsonOff.contains("\"ditherInversionEnabled\":false"))
        assertEquals(false, PresetStore.fromJson(jsonOff).ditherInversionEnabled)

        // A preset that never mentions dither inversion stays null
        // (inherits).
        val silent = GamePreset(upscaler = PresetStore.UPSCALER_MMPX)
        assertEquals(
            null,
            PresetStore.fromJson(PresetStore.toJson(silent)).ditherInversionEnabled,
        )
    }

    @Test
    fun ditherAndLayersResolveIndependently() {
        // Dither on + layers off is a legal (inert) combination:
        // the renderer never runs the layer chain when layers are
        // off, so no inversion can happen.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertFalse(resolved.layersEnabled)
    }

    @Test
    fun ditherAndDedupResolveIndependently() {
        // The two toggles are orthogonal: dedup is one producer
        // inside the layer chain, dither inversion is a pass before
        // MMPX. Either may be on while the other is off.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, tileDedupEnabled = false),
            GlobalDisplayDefaults(tileDedupEnabled = true),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertFalse(resolved.tileDedupEnabled)
    }

    @Test
    fun ditherAndTemporalResolveIndependently() {
        // Dither inversion changes pixels deliberately; temporal
        // reuse is pixel-identical. They compose through the
        // producer mechanism (MMPX_DITHER vs MMPX), not through
        // each other's toggles.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, temporalStabilisationEnabled = false),
            GlobalDisplayDefaults(temporalStabilisationEnabled = true),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertFalse(resolved.temporalStabilisationEnabled)
    }
}
