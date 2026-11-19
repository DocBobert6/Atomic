package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.52 — wire the mGBA low-pass audio filter (Robert
// 2026-11-19: "yes to lowpass", ON at mGBA's 60% default, with a
// toggle to switch it off).
//
// The model tests pin the pure mapping (LowPassFilter.kt): the
// option values nativeSetOption wants, the 5..95 range coercion,
// and the defaults. The wiring — the stored setting reaches the
// core once per game launch, after init and before the first
// frame, and the Settings screen shows the toggle + slider — is
// pinned at the source, in the style of SaveStatesTest: the pure
// runner copies Settings.kt / PlayerSession.kt next to the
// compiled tests as .txt. The Compose behaviour itself is
// CI-gated; the device gate is Robert's ear, filter on vs off on
// a harsh track he knows well.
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
    fun `default range maps to sixty`() {
        assertEquals("60", lowPassRangeOptionValue(DEFAULT_LOW_PASS_RANGE))
    }

    @Test
    fun `range bottom maps to five`() {
        assertEquals("5", lowPassRangeOptionValue(LOW_PASS_RANGE_MIN))
    }

    @Test
    fun `range top maps to ninety five`() {
        assertEquals("95", lowPassRangeOptionValue(LOW_PASS_RANGE_MAX))
    }

    @Test
    fun `range below the window clamps to five`() {
        assertEquals("5", lowPassRangeOptionValue(0))
        assertEquals("5", lowPassRangeOptionValue(-20))
    }

    @Test
    fun `range above the window clamps to ninety five`() {
        assertEquals("95", lowPassRangeOptionValue(100))
        assertEquals("95", lowPassRangeOptionValue(150))
    }

    @Test
    fun `defaults are on at sixty`() {
        assertTrue(DEFAULT_LOW_PASS_ENABLED)
        assertEquals(60, DEFAULT_LOW_PASS_RANGE)
    }

    @Test
    fun `range window is five to ninety five`() {
        assertEquals(5, LOW_PASS_RANGE_MIN)
        assertEquals(95, LOW_PASS_RANGE_MAX)
    }

    @Test
    fun `option keys are the mgba keys`() {
        assertEquals("mgba_audio_low_pass_filter", LOW_PASS_FILTER_OPTION_KEY)
        assertEquals("mgba_audio_low_pass_range", LOW_PASS_RANGE_OPTION_KEY)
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
    }

    @Test
    fun `store exposes the range defaulting to sixty inside five to ninety five`() {
        val text = settingsSource()
        assertTrue(text.contains("const val KEY_LOW_PASS_RANGE = \"low_pass_range\""))
        assertTrue(text.contains("var lowPassRange: Int"))
        assertTrue(text.contains("prefs.getInt(KEY_LOW_PASS_RANGE, DEFAULT_LOW_PASS_RANGE)"))
        assertTrue(text.contains("coerceIn(LOW_PASS_RANGE_MIN, LOW_PASS_RANGE_MAX)"))
    }

    @Test
    fun `settings screen shows the filter toggle and strength slider`() {
        val text = settingsSource()
        assertTrue(text.contains("label = \"Low-pass filter\""))
        assertTrue(text.contains("label = \"Filter strength\""))
        assertTrue(text.contains("valueRange = LOW_PASS_RANGE_MIN.toFloat()..LOW_PASS_RANGE_MAX.toFloat()"))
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
    fun `session passes the stored setting to the core option`() {
        val text = playerSession()
        assertTrue(text.contains("LOW_PASS_FILTER_OPTION_KEY"))
        assertTrue(text.contains("lowPassFilterOptionValue(settings.lowPassEnabled)"))
        assertTrue(text.contains("LOW_PASS_RANGE_OPTION_KEY"))
        assertTrue(text.contains("lowPassRangeOptionValue(settings.lowPassRange)"))
        assertFalse(
            "filter write bypasses the option mapping",
            text.contains("nativeSetOption(\"mgba_audio_low_pass_filter\""),
        )
    }
}
