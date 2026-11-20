package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — temporal-stabilisation toggle tests (Phase 3, item 5.5,
// pure Kotlin).
//
// Alpha.58 — graphics lock-in: temporal stabilisation is LOCKED
// ON. It no longer follows a global default or a per-game
// override — PresetStore.resolve returns the locked constant
// regardless of either. The preset field is still parsed and
// written (old files still parse); it never feeds the picture.
// What still resolves: dedup (preset → global). The Android
// SharedPreferences half (SettingsStore) is not unit-testable on
// the JVM; the pure half is pinned here.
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
    fun perGamePresetCannotDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun perGamePresetCannotOverrideGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = true),
            GlobalDisplayDefaults(temporalStabilisationEnabled = false),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
    }

    @Test
    fun globalCannotDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(temporalStabilisationEnabled = false),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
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
    fun temporalAndLayersResolveLockedOn() {
        // Temporal on + layers off in the preset is now locked ON
        // for both: the renderer always runs the layer chain with
        // temporal reuse.
        val resolved = PresetStore.resolve(
            GamePreset(temporalStabilisationEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun temporalAndDedupResolveIndependently() {
        // Temporal is locked on; dedup still follows the preset.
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
