package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — temporal-stabilisation toggle tests (Phase 3, item 5.5,
// pure Kotlin).
//
// The toggle follows the layersEnabled pattern exactly: a global
// default (ON — decided 2026-11-18, the host proof passed with
// zero misfires and ON changes no pixel, only GPU work) in
// GlobalDisplayDefaults, a per-game override in GamePreset,
// resolved by PresetStore.resolve, persisted in the preset JSON.
// The Android SharedPreferences half (SettingsStore) is not
// unit-testable on the JVM; the pure half is pinned here.
// SPDX-License-Identifier: GPL-3.0-or-later

class TemporalStabilisationToggleTest {

    @Test
    fun globalDefaultIsOn() {
        val defaults = GlobalDisplayDefaults()
        assertTrue(defaults.temporalStabilisationEnabled)
        val resolved = PresetStore.resolve(GamePreset(), defaults)
        assertTrue(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun perGamePresetCanDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertFalse(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun perGamePresetCanEnableOverGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = true),
            GlobalDisplayDefaults(temporalStabilisationEnabled = false),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun globalCanDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(temporalStabilisationEnabled = false),
        )
        assertFalse(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun jsonRoundTrip() {
        val preset = GamePreset(temporalStabilisationEnabled = true)
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"temporalStabilisationEnabled\":true"))
        assertEquals(true, PresetStore.fromJson(json).temporalStabilisationEnabled)

        val off = GamePreset(temporalStabilisationEnabled = false)
        val jsonOff = PresetStore.toJson(off)
        assertTrue(jsonOff.contains("\"temporalStabilisationEnabled\":false"))
        assertEquals(false, PresetStore.fromJson(jsonOff).temporalStabilisationEnabled)

        // A preset that never mentions temporal stabilisation
        // stays null (inherits).
        val silent = GamePreset(upscaler = PresetStore.UPSCALER_MMPX)
        assertEquals(
            null,
            PresetStore.fromJson(PresetStore.toJson(silent)).temporalStabilisationEnabled,
        )
    }

    @Test
    fun temporalAndLayersResolveIndependently() {
        // Temporal on + layers off is a legal (inert) combination:
        // the renderer never runs the layer chain when layers are
        // off, so no reuse can happen.
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
        assertFalse(resolved.layersEnabled)
    }

    @Test
    fun temporalAndDedupResolveIndependently() {
        // The two toggles are orthogonal: temporal reuse is a gate
        // over the whole layer chain, dedup is one producer inside
        // it. Either may be on while the other is off.
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = true, tileDedupEnabled = false),
            GlobalDisplayDefaults(tileDedupEnabled = true),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
        assertFalse(resolved.tileDedupEnabled)
    }
}
