package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — tile-dedup toggle tests (Phase 2.2, pure Kotlin).
//
// The toggle follows the layersEnabled pattern exactly: a global
// default (ON since alpha.61) in GlobalDisplayDefaults, a per-game override in
// GamePreset, resolved by PresetStore.resolve, persisted in the
// preset JSON. The Android SharedPreferences half (SettingsStore)
// is not unit-testable on the JVM; the pure half is pinned here.
// SPDX-License-Identifier: GPL-3.0-or-later

class DedupToggleTest {

    @Test
    fun globalDefaultIsOn() {
        // Alpha.61: the fill-cap fix proved dedup safe, and the
        // flip was approved after the alpha.59 device gate passed
        // with dedup on. A per-game preset can still turn it off.
        val defaults = GlobalDisplayDefaults()
        assertTrue(defaults.tileDedupEnabled)
        val resolved = PresetStore.resolve(GamePreset(), defaults)
        assertTrue(resolved.tileDedupEnabled)
    }

    @Test
    fun perGamePresetCanEnable() {
        val resolved = PresetStore.resolve(
            GamePreset(tileDedupEnabled = true),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.tileDedupEnabled)
    }

    @Test
    fun perGamePresetCanDisableOverGlobal() {
        val resolved = PresetStore.resolve(
            GamePreset(tileDedupEnabled = false),
            GlobalDisplayDefaults(tileDedupEnabled = true),
        )
        assertFalse(resolved.tileDedupEnabled)
    }

    @Test
    fun globalCanEnableWhenPresetIsSilent() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(tileDedupEnabled = true),
        )
        assertTrue(resolved.tileDedupEnabled)
    }

    @Test
    fun jsonRoundTrip() {
        val preset = GamePreset(tileDedupEnabled = true)
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"tileDedupEnabled\":true"))
        assertEquals(true, PresetStore.fromJson(json).tileDedupEnabled)

        val off = GamePreset(tileDedupEnabled = false)
        val jsonOff = PresetStore.toJson(off)
        assertTrue(jsonOff.contains("\"tileDedupEnabled\":false"))
        assertEquals(false, PresetStore.fromJson(jsonOff).tileDedupEnabled)

        // A preset that never mentions dedup stays null (inherits).
        val silent = GamePreset(upscaler = PresetStore.UPSCALER_MMPX)
        assertEquals(null, PresetStore.fromJson(PresetStore.toJson(silent)).tileDedupEnabled)
    }

    @Test
    fun dedupAndLayersResolveIndependently() {
        // Dedup on + layers off in the preset: dedup still follows
        // the preset, while layers is LOCKED ON (alpha.58) — the
        // session always fetches tiles now that layers cannot be
        // turned off.
        val resolved = PresetStore.resolve(
            GamePreset(tileDedupEnabled = true, layersEnabled = false),
            GlobalDisplayDefaults(),
        )
        assertTrue(resolved.tileDedupEnabled)
        assertTrue(resolved.layersEnabled)
    }
}
