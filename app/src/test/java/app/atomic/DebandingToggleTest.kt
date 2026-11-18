package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — debanding toggle tests (Phase 3, gated, pure Kotlin).
//
// The toggle follows the dither-inversion pattern exactly: a global
// default (ON — decided 2026-11-18, the host proof passed every
// row: skies fire, cel/brick/text/cylinder do not, the chain fix is
// measured, and the verdicts are warp-identical under gamma 0.9/1.1)
// in GlobalDisplayDefaults, a per-game override in GamePreset,
// resolved by PresetStore.resolve, persisted in the preset JSON.
// The Android SharedPreferences half (SettingsStore) is not
// unit-testable on the JVM; the pure half is pinned here.
// SPDX-License-Identifier: GPL-3.0-or-later

class DebandingToggleTest {

    @Test
    fun globalDefaultIsOn() {
        val defaults = GlobalDisplayDefaults()
        assertTrue(defaults.debandingEnabled)
        val resolved = PresetStore.resolve(GamePreset(), defaults)
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun perGamePresetCanDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertFalse(resolved.debandingEnabled)
    }

    @Test
    fun perGamePresetCanEnableOverGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = true),
            GlobalDisplayDefaults(debandingEnabled = false),
        )
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun globalCanDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(debandingEnabled = false),
        )
        assertFalse(resolved.debandingEnabled)
    }

    @Test
    fun jsonRoundTrip() {
        val preset = GamePreset(debandingEnabled = true)
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"debandingEnabled\":true"))
        assertEquals(true, PresetStore.fromJson(json).debandingEnabled)

        val off = GamePreset(debandingEnabled = false)
        val jsonOff = PresetStore.toJson(off)
        assertTrue(jsonOff.contains("\"debandingEnabled\":false"))
        assertEquals(false, PresetStore.fromJson(jsonOff).debandingEnabled)

        // A preset that never mentions debanding stays null
        // (inherits).
        val silent = GamePreset(upscaler = PresetStore.UPSCALER_MMPX)
        assertEquals(
            null,
            PresetStore.fromJson(PresetStore.toJson(silent)).debandingEnabled,
        )
    }

    @Test
    fun debandingAndLayersResolveIndependently() {
        // Debanding on + layers off is a legal (inert) combination:
        // the renderer never runs the layer chain when layers are
        // off, so no debanding can happen.
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.debandingEnabled)
        assertFalse(resolved.layersEnabled)
    }

    @Test
    fun debandingAndDitherResolveIndependently() {
        // Debanding off + dither on (and vice versa) are legal: the
        // two passes are disjoint by construction and compose
        // sequentially when both are on.
        val ditherOnly = PresetStore.resolve(
            GamePreset(debandingEnabled = false, ditherInversionEnabled = true),
            GlobalDisplayDefaults(),
        )
        assertFalse(ditherOnly.debandingEnabled)
        assertTrue(ditherOnly.ditherInversionEnabled)

        val debandOnly = PresetStore.resolve(
            GamePreset(debandingEnabled = true, ditherInversionEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(debandOnly.debandingEnabled)
        assertFalse(debandOnly.ditherInversionEnabled)
    }
}
