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
// Alpha.58 — sound lock-in (Robert 2026-11-19 12:17: "Low pass
// will be on and no toggle to turn off with only the strength
// slider"). The toggle is GONE: the filter is always on, and the
// strength is a slider (5–95 in 5% steps, the core's own declared
// values, default 60 — the seeded value, so the sound is
// identical to alpha.57 with the filter on). The old "no range"
// pins below are rewritten to pin the new shape: the range IS
// wired, the slider IS shown, the toggle is GONE.
//
// The model tests pin the pure mapping (LowPassFilter.kt): the
// option values nativeSetOption wants and the defaults. The wiring
// — the stored strength reaches the core once per game launch,
// after init and before the first frame, and the Settings screen
// shows the strength slider only — is pinned at the source, in
// the style of SaveStatesTest: the pure runner copies Settings.kt /
// PlayerSession.kt next to the compiled tests as .txt. The
// Compose behaviour itself is CI-gated; the device gate is
// Robert's ear, the filter at 60% vs alpha.57 with the filter on,
// then the slider moving the softening.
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

    @Test
    fun `range option key is the mgba key`() {
        assertEquals("mgba_audio_low_pass_range", LOW_PASS_RANGE_OPTION_KEY)
    }

    @Test
    fun `default range is the core seeded value 60`() {
        assertEquals(60, DEFAULT_LOW_PASS_RANGE)
    }

    @Test
    fun `range mapping passes the core declared values through`() {
        assertEquals("5", lowPassRangeOptionValue(5))
        assertEquals("60", lowPassRangeOptionValue(60))
        assertEquals("95", lowPassRangeOptionValue(95))
        assertEquals("30", lowPassRangeOptionValue(30))
    }

    @Test
    fun `range mapping coerces out-of-range values into the core range`() {
        assertEquals("5", lowPassRangeOptionValue(0))
        assertEquals("5", lowPassRangeOptionValue(-20))
        assertEquals("95", lowPassRangeOptionValue(100))
        assertEquals("95", lowPassRangeOptionValue(1000))
    }

    @Test
    fun `range mapping snaps off-step values to the core 5 percent steps`() {
        assertEquals("60", lowPassRangeOptionValue(62))
        assertEquals("65", lowPassRangeOptionValue(63))
        assertEquals("5", lowPassRangeOptionValue(7))
        assertEquals("95", lowPassRangeOptionValue(93))
    }

    @Test
    fun `coerce range returns the snapped int`() {
        assertEquals(60, coerceLowPassRange(60))
        assertEquals(60, coerceLowPassRange(62))
        assertEquals(5, coerceLowPassRange(0))
        assertEquals(95, coerceLowPassRange(100))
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
    fun `store exposes the range setting defaulting to 60`() {
        val text = settingsSource()
        assertTrue(text.contains("const val KEY_LOW_PASS_RANGE = \"low_pass_range\""))
        assertTrue(text.contains("var lowPassRangePercent: Int"))
        assertTrue(text.contains("prefs.getInt(KEY_LOW_PASS_RANGE, DEFAULT_LOW_PASS_RANGE)"))
        assertFalse(
            "the low-pass toggle is gone — no lowPassEnabled property",
            text.contains("var lowPassEnabled: Boolean"),
        )
    }

    @Test
    fun `settings screen shows the strength slider and no filter toggle`() {
        val text = settingsSource()
        assertTrue(text.contains("label = \"Low-pass strength\""))
        assertTrue(text.contains("settings.lowPassRangePercent = stepped"))
        assertFalse(
            "the Low-pass filter toggle row is gone",
            text.contains("label = \"Low-pass filter\""),
        )
        assertFalse(
            "no toggle row reads a lowPassEnabled state",
            text.contains("lowPassEnabled"),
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
    fun `session writes the filter enabled then the stored range`() {
        val text = playerSession()
        assertTrue(text.contains("LOW_PASS_FILTER_OPTION_KEY"))
        assertTrue(text.contains("lowPassFilterOptionValue(true)"))
        assertTrue(text.contains("LOW_PASS_RANGE_OPTION_KEY"))
        assertTrue(text.contains("lowPassRangeOptionValue(settings.lowPassRangePercent)"))
        val filterWrite = text.indexOf("LOW_PASS_FILTER_OPTION_KEY")
        val rangeWrite = text.indexOf("LOW_PASS_RANGE_OPTION_KEY")
        assertTrue("filter must be written before the range", filterWrite < rangeWrite)
        assertFalse(
            "filter write bypasses the option mapping",
            text.contains("nativeSetOption(\"mgba_audio_low_pass_filter\""),
        )
        assertFalse(
            "range write bypasses the option mapping",
            text.contains("nativeSetOption(\"mgba_audio_low_pass_range\""),
        )
        assertFalse(
            "the session must not read the removed toggle",
            text.contains("settings.lowPassEnabled"),
        )
    }
}
