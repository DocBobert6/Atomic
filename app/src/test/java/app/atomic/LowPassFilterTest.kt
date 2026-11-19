package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.52 — wire the mGBA low-pass audio filter (Robert
// 2026-11-19: "yes to lowpass", ON at mGBA's 60% default, with a
// toggle to switch it off). Correction 2026-11-19 11:49: the
// filter is a plain on/off switch at the fixed 60% strength —
// "Whatever sound thing we make will be just a switch for on
// and off." No range slider, no range plumbing, no Sound section.
//
// The model tests pin the pure mapping (LowPassFilter.kt): the
// option value nativeSetOption wants and the default. The wiring
// — the stored setting reaches the core once per game launch,
// after init and before the first frame, and the Settings screen
// shows the toggle only — is pinned at the source, in the style
// of SaveStatesTest: the pure runner copies Settings.kt /
// PlayerSession.kt next to the compiled tests as .txt. The
// Compose behaviour itself is CI-gated; the device gate is
// Robert's ear, filter on vs off on a harsh track he knows well.
// SPDX-License-Identifier: GPL-3.0-or-later
class LowPassFilterTest {

    // ---- The model (pure) ----

    @Test
    fun `enabled maps to the core enabled value`() {
        assertEquals("enabled", lowPassFilterOptionValue(true))
    }

    @Test
    fun `disabled maps to the core disabled value`() {
        assertEquals("disabled", lowPassFilterOptionValue(false))
    }

    @Test
    fun `default is on`() {
        assertTrue(DEFAULT_LOW_PASS_ENABLED)
    }

    @Test
    fun `option key is the mgba key`() {
        assertEquals("mgba_audio_low_pass_filter", LOW_PASS_FILTER_OPTION_KEY)
    }

    // ---- The wiring (source) ----

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun settingsSource(): String = sourceFile(
        "Settings.kt.txt",
        "src/main/java/app/atomic/Settings.kt",
        "app/src/main/java/app/atomic/Settings.kt",
    ).readText()

    private fun playerSession(): String = sourceFile(
        "PlayerSession.kt.txt",
        "src/main/java/app/atomic/PlayerSession.kt",
        "app/src/main/java/app/atomic/PlayerSession.kt",
    ).readText()

    @Test
    fun `store exposes the filter toggle defaulting on`() {
        val text = settingsSource()
        assertTrue(text.contains("const val KEY_LOW_PASS_ENABLED = \"low_pass_filter\""))
        assertTrue(text.contains("var lowPassEnabled: Boolean"))
        assertTrue(text.contains("prefs.getBoolean(KEY_LOW_PASS_ENABLED, DEFAULT_LOW_PASS_ENABLED)"))
        assertFalse(
            "a range setting is plumbed — the filter is a plain switch",
            text.contains("KEY_LOW_PASS_RANGE") || text.contains("lowPassRange"),
        )
    }

    @Test
    fun `settings screen shows the filter toggle and no strength slider`() {
        val text = settingsSource()
        assertTrue(text.contains("label = \"Low-pass filter\""))
        assertFalse(
            "a range slider is shown — the filter is a plain switch",
            text.contains("Filter strength") || text.contains("lowPassRange"),
        )
    }

    @Test
    fun `session applies the filter after init and before the first frame`() {
        val text = playerSession()
        val call = text.indexOf("applyLowPassFilter()")
        assertTrue("no applyLowPassFilter call in PlayerSession.kt", call >= 0)
        val load = text.indexOf("Bridge.nativeLoadGame(gameFile.absolutePath)")
        assertTrue("nativeLoadGame call not found", load >= 0)
        val audio = text.indexOf("startAudio(avInfo, gen)", call)
        assertTrue("startAudio call not found after the filter call", audio > call)
        assertTrue(
            "filter is applied before the game is loaded, not after",
            call > load,
        )
    }

    @Test
    fun `session passes the stored setting to the core option and nothing else`() {
        val text = playerSession()
        assertTrue(text.contains("LOW_PASS_FILTER_OPTION_KEY"))
        assertTrue(text.contains("lowPassFilterOptionValue(settings.lowPassEnabled)"))
        assertFalse(
            "filter write bypasses the option mapping",
            text.contains("nativeSetOption(\"mgba_audio_low_pass_filter\""),
        )
        assertFalse(
            "a range option is wired — the filter runs at the fixed seeded 60%",
            text.contains("mgba_audio_low_pass_range") || text.contains("LOW_PASS_RANGE"),
        )
    }
}
