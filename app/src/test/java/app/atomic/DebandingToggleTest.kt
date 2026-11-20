package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — debanding toggle tests (Phase 3, gated, pure Kotlin).
//
// Alpha.58 — graphics lock-in: debanding is LOCKED ON. It no
// longer follows a global default or a per-game override —
// PresetStore.resolve returns the locked constant regardless of
// either. The preset field is still parsed and written (old files
// still parse); it never feeds the picture. The Android
// SharedPreferences half (SettingsStore) is not unit-testable on
// the JVM; the pure half is pinned here.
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
    fun perGamePresetCannotDisable() {
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun perGamePresetCannotOverrideGlobalOff() {
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = true),
            GlobalDisplayDefaults(debandingEnabled = false),
        )
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun globalCannotDisableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(debandingEnabled = false),
        )
        assertTrue(resolved.debandingEnabled)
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
    fun debandingAndLayersResolveLockedOn() {
        // Debanding on + layers off in the preset is now locked ON
        // for both: the renderer always runs the layer chain with
        // debanding.
        val resolved = PresetStore.resolve(
            GamePreset(debandingEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.debandingEnabled)
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun debandingAndDitherBothResolveLockedOn() {
        // Debanding off + dither on (and vice versa) used to be
        // independent combinations; both passes are now locked ON,
        // so either preset still resolves both on.
        val ditherOnly = PresetStore.resolve(
            GamePreset(debandingEnabled = false, ditherInversionEnabled = true),
            GlobalDisplayDefaults(),
        )
        assertTrue(ditherOnly.debandingEnabled)
        assertTrue(ditherOnly.ditherInversionEnabled)

        val debandOnly = PresetStore.resolve(
            GamePreset(debandingEnabled = true, ditherInversionEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(debandOnly.debandingEnabled)
        assertTrue(debandOnly.ditherInversionEnabled)
    }
}
