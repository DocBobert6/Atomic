package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.58 — graphics + sound lock-in (Robert 2026-11-19 12:15:
// "before release, all the graphics toggles will be on by
// default and the toggles removed. The only choice is Auto, 1080,
// or 4k. This is because the remastered look is the app."; 12:17:
// "Sound options will be like this later as well. Low pass will
// be on and no toggle to turn off with only the strength slider").
//
// Pins the full locked set in one place: every locked field reads
// its locked value from a fresh store AND from a store with stored
// non-default values (resolve-level: the pure half — the
// SharedPreferences half is SettingsDefaultsTest, Robolectric,
// CI); the kept rows (resolution, dedup, FPS counter, cover art,
// volume, controls) still resolve normally; and the Settings
// screen shows only the kept rows (source pins, in the style of
// LowPassFilterTest — the pure runner copies Settings.kt next to
// the compiled tests as Settings.kt.txt).
// SPDX-License-Identifier: GPL-3.0-or-later
class LockInTest {

    // ---- The locked set (pure) ----

    @Test
    fun `locked constants are the alpha57 shipped defaults`() {
        assertEquals(PresetStore.UPSCALER_SCALFX, LockedDisplay.UPSCALER)
        assertEquals(0.5f, LockedDisplay.COLOR_CORRECTION, 0.001f)
        assertTrue(LockedDisplay.DE_DITHER)
        assertTrue(LockedDisplay.LAYERS_ENABLED)
        assertTrue(LockedDisplay.TEMPORAL_STABILISATION_ENABLED)
        assertTrue(LockedDisplay.DITHER_INVERSION_ENABLED)
        assertTrue(LockedDisplay.DEBANDING_ENABLED)
    }

    @Test
    fun `fresh defaults resolve to the locked picture`() {
        val resolved = PresetStore.resolve(GamePreset(), GlobalDisplayDefaults())
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertEquals(0.5f, resolved.colorCorrection, 0.001f)
        assertTrue(resolved.deDither)
        assertTrue(resolved.layersEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun `stored non-default globals still resolve to the locked picture`() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(
                upscaler = PresetStore.UPSCALER_XBRZ,
                colorCorrection = 0f,
                deDither = false,
                layersEnabled = false,
                temporalStabilisationEnabled = false,
                ditherInversionEnabled = false,
                debandingEnabled = false,
            ),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertEquals(0.5f, resolved.colorCorrection, 0.001f)
        assertTrue(resolved.deDither)
        assertTrue(resolved.layersEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun `preset with every display field non-default resolves to the locked values`() {
        val resolved = PresetStore.resolve(
            GamePreset(
                upscaler = PresetStore.UPSCALER_MMPX,
                colorCorrection = 1f,
                deDither = false,
                layersEnabled = false,
                temporalStabilisationEnabled = false,
                ditherInversionEnabled = false,
                debandingEnabled = false,
                tileDedupEnabled = true,
            ),
            GlobalDisplayDefaults(),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertEquals(0.5f, resolved.colorCorrection, 0.001f)
        assertTrue(resolved.deDither)
        assertTrue(resolved.layersEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.debandingEnabled)
        // Dedup is NOT locked: the preset wins.
        assertTrue(resolved.tileDedupEnabled)
    }

    @Test
    fun `kept rows still resolve normally`() {
        // Dedup: preset → global, both directions.
        assertTrue(
            PresetStore.resolve(
                GamePreset(tileDedupEnabled = true),
                GlobalDisplayDefaults(tileDedupEnabled = false),
            ).tileDedupEnabled,
        )
        assertFalse(
            PresetStore.resolve(
                GamePreset(tileDedupEnabled = false),
                GlobalDisplayDefaults(tileDedupEnabled = true),
            ).tileDedupEnabled,
        )
        // Render resolution: global-only, invalid falls back to auto.
        assertEquals(
            PresetStore.RESOLUTION_4K,
            PresetStore.resolve(GamePreset(), GlobalDisplayDefaults(renderResolution = PresetStore.RESOLUTION_4K))
                .renderResolution,
        )
        assertEquals(
            PresetStore.RESOLUTION_AUTO,
            PresetStore.resolve(GamePreset(), GlobalDisplayDefaults(renderResolution = "bogus"))
                .renderResolution,
        )
    }

    @Test
    fun `renderer initial preset is the locked picture`() {
        // DisplayRenderer's initial preset is resolve(default,
        // GlobalDisplayDefaults()) — the trap the brief names: the
        // data-class default for layers said OFF until alpha.58.
        val resolved = PresetStore.resolve(PresetStore.defaultPreset(), GlobalDisplayDefaults())
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
        assertTrue(resolved.layersEnabled)
        assertTrue(resolved.temporalStabilisationEnabled)
        assertTrue(resolved.ditherInversionEnabled)
        assertTrue(resolved.debandingEnabled)
    }

    @Test
    fun `chain label reads scalefx colour 50 de-dither on from the resolved preset`() {
        val resolved = PresetStore.resolve(
            GamePreset(upscaler = PresetStore.UPSCALER_MMPX, deDither = false),
            GlobalDisplayDefaults(),
        )
        val label = "upscaler=${resolved.upscaler}, " +
            "colour=${(resolved.colorCorrection * 100).toInt()}%, " +
            "de-dither=${if (resolved.deDither) "on" else "off"}"
        assertEquals("upscaler=scalefx, colour=50%, de-dither=on", label)
    }

    // ---- The Settings screen (source) ----

    private fun settingsSource(): String {
        val candidates = listOf(
            "Settings.kt.txt",
            "Settings.kt",
            "src/main/java/app/atomic/Settings.kt",
            "app/src/main/java/app/atomic/Settings.kt",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file.readText()
        }
        assumeTrue("Settings.kt not found under any known path", false)
        error("unreachable")
    }

    /**
     * True when [label] is the label of a ToggleRow or SliderRow
     * call in the source. The Developer screen's InfoRows reuse
     * some of the same label strings ("Colour correction",
     * "De-dither"), so a bare substring search cannot tell a
     * removed Settings row from a kept DevScreen line — the call
     * shape is what is pinned: a `label = "..."` line whose
     * previous line opens a ToggleRow or SliderRow call.
     */
    private fun hasToggleOrSliderRow(text: String, label: String): Boolean {
        val lines = text.lines()
        val wanted = "label = \"$label\","
        for (i in lines.indices) {
            if (lines[i].trim() == wanted) {
                val prev = lines.getOrNull(i - 1)?.trim() ?: ""
                if (prev == "ToggleRow(" || prev == "SliderRow(") return true
            }
        }
        return false
    }

    @Test
    fun `removed graphics rows are gone from the settings screen`() {
        val text = settingsSource()
        for (label in listOf(
            "Colour correction",
            "De-dither",
            "Per-layer framebuffers",
            "Temporal stabilisation",
            "Dither inversion",
            "Debanding",
        )) {
            assertFalse(
                "removed row still present: $label",
                hasToggleOrSliderRow(text, label),
            )
        }
        assertFalse(
            "the upscaler selector is gone",
            text.contains("ChainSelector("),
        )
        assertFalse(
            "ChainSelector has no definition left",
            text.contains("fun ChainSelector"),
        )
    }

    @Test
    fun `kept rows are still on the settings screen`() {
        val text = settingsSource()
        assertTrue(text.contains("ResolutionSelector("))
        assertTrue(hasToggleOrSliderRow(text, "Tile dedup"))
        assertTrue(hasToggleOrSliderRow(text, "FPS counter"))
        assertTrue(hasToggleOrSliderRow(text, "Fetch cover art"))
        assertTrue(hasToggleOrSliderRow(text, "Download over mobile data"))
        assertTrue(hasToggleOrSliderRow(text, "Volume"))
        assertTrue(hasToggleOrSliderRow(text, "Low-pass strength"))
    }

    @Test
    fun `low-pass filter toggle is gone and the strength slider is present`() {
        val text = settingsSource()
        assertFalse(
            "the Low-pass filter toggle row is gone",
            hasToggleOrSliderRow(text, "Low-pass filter"),
        )
        assertTrue(hasToggleOrSliderRow(text, "Low-pass strength"))
    }

    @Test
    fun `locked getters return the locked constants`() {
        val text = settingsSource()
        for (getter in listOf(
            "get() = LockedDisplay.UPSCALER",
            "get() = (LockedDisplay.COLOR_CORRECTION * 100).toInt()",
            "get() = LockedDisplay.DE_DITHER",
            "get() = LockedDisplay.LAYERS_ENABLED",
            "get() = LockedDisplay.TEMPORAL_STABILISATION_ENABLED",
            "get() = LockedDisplay.DITHER_INVERSION_ENABLED",
            "get() = LockedDisplay.DEBANDING_ENABLED",
        )) {
            assertTrue("no locked getter: $getter", text.contains(getter))
        }
    }

    @Test
    fun `no code path can set a locked value`() {
        val text = settingsSource()
        for (assignment in listOf(
            "settings.upscaler =",
            "settings.colorCorrectionPercent =",
            "settings.deDither =",
            "settings.layersEnabled =",
            "settings.temporalStabilisationEnabled =",
            "settings.ditherInversionEnabled =",
            "settings.debandingEnabled =",
            "settings.lowPassEnabled =",
        )) {
            assertFalse("a locked value can still be set: $assignment", text.contains(assignment))
        }
    }
}
