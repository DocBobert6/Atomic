package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — dither-inversion toggle tests (Phase 3, item 5.2, pure Kotlin).
//
// Alpha.58 — graphics lock-in: dither inversion is LOCKED ON. It
// no longer follows a global default or a per-game override —
// PresetStore.resolve returns the locked constant regardless of
// either. The preset field is still parsed and written (old files
// still parse); it never feeds the picture. What still resolves:
// dedup (preset → global). The Android SharedPreferences half
// (SettingsStore) is not unit-testable on the JVM; the pure half
// is pinned here.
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
    fun perGamePresetCannotDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.ditherInversionEnabled)
    }

    @Test
    fun perGamePresetCannotOverrideGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true),
            GlobalDisplayDefaults(ditherInversionEnabled = false),
        )
        assertTrue(resolved.ditherInversionEnabled)
    }

    @Test
    fun globalCannotDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(ditherInversionEnabled = false),
        )
        assertTrue(resolved.ditherInversionEnabled)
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
    fun ditherAndLayersResolveLockedOn() {
        // Dither on + layers off in the preset is now locked ON
        // for both: the renderer always runs the layer chain with
        // dither inversion.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun ditherAndDedupResolveIndependently() {
        // Dither inversion is locked on; dedup still follows the
        // preset. The two toggles are orthogonal: dedup is one
        // producer inside the layer chain, dither inversion is a
        // pass before MMPX. Either may be on while the other is off.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, tileDedupEnabled = false),
            GlobalDisplayDefaults(tileDedupEnabled = true),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertFalse(resolved.tileDedupEnabled)
    }

    @Test
    fun ditherAndTemporalBothResolveLockedOn() {
        // Dither inversion changes pixels deliberately; temporal
        // reuse is pixel-identical. Both are now locked ON, so a
        // preset turning temporal off still resolves both on.
        val resolved = PresetStore.resolve(
            GamePreset(ditherInversionEnabled = true, temporalStabilisationEnabled = false),
            GlobalDisplayDefaults(temporalStabilisationEnabled = true),
        )
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
    }
}
