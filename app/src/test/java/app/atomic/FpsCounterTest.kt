package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.54 — live fps counter option (Robert 2026-11-19: "We do
// want to add the option for a fps counter to be on in the
// onscreen overlay."). The model tests pin the pure decision
// (FpsCounter.kt): the counter shows only when the toggle is on
// and no benchmark capture is running, and the text is the live
// delivered fps to one decimal. The wiring — the stored setting
// reaches the player, the Settings screen shows the toggle in
// the Display section, and the player shows the counter where
// the benchmark live line sits — is pinned at the source, in
// the style of LowPassFilterTest: the pure runner copies
// Settings.kt / GameScreen.kt next to the compiled tests as
// .txt. The Compose behaviour itself is CI-gated; the device
// gate is Robert's eye, counter on and off in a game.
// SPDX-License-Identifier: GPL-3.0-or-later

class FpsCounterTest {

    // ---- The model (pure) ----

    @Test
    fun counterShowsWhenEnabledAndNotCapturing() {
        assertTrue(shouldShowFpsCounter(enabled = true, capturing = false))
        assertEquals("59.7 fps", fpsCounterText(enabled = true, capturing = false, avgFps = 59.7))
    }

    @Test
    fun counterHiddenWhenToggleOff() {
        assertFalse(shouldShowFpsCounter(enabled = false, capturing = false))
        assertNull(fpsCounterText(enabled = false, capturing = false, avgFps = 59.7))
    }

    @Test
    fun counterHiddenDuringCapture() {
        assertFalse(shouldShowFpsCounter(enabled = true, capturing = true))
        assertNull(fpsCounterText(enabled = true, capturing = true, avgFps = 59.7))
    }

    @Test
    fun counterHiddenWithNoSummary() {
        assertNull(fpsCounterText(enabled = true, capturing = false, avgFps = null))
    }

    @Test
    fun defaultIsOff() {
        assertFalse(FPS_COUNTER_DEFAULT_ENABLED)
    }

    @Test
    fun textFormatsOneDecimal() {
        assertEquals("59.7 fps", fpsCounterText(enabled = true, capturing = false, avgFps = 59.73))
        assertEquals("60.0 fps", fpsCounterText(enabled = true, capturing = false, avgFps = 60.0))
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

    private fun gameScreenSource(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    @Test
    fun storeExposesTheCounterToggleDefaultingOff() {
        val text = settingsSource()
        assertTrue(text.contains("const val KEY_FPS_COUNTER = \"fps_counter\""))
        assertTrue(text.contains("var fpsCounterEnabled: Boolean"))
        assertTrue(text.contains("prefs.getBoolean(KEY_FPS_COUNTER, FPS_COUNTER_DEFAULT_ENABLED)"))
    }

    @Test
    fun settingsScreenShowsTheCounterToggleInDisplay() {
        val text = settingsSource()
        assertTrue(text.contains("label = \"FPS counter\""))
        val label = text.indexOf("label = \"FPS counter\"")
        val display = text.indexOf("SectionTitle(\"Display\")")
        val audio = text.indexOf("SectionTitle(\"Audio\")")
        assertTrue("toggle is not in the Display section", label > display && label < audio)
    }

    @Test
    fun playerShowsTheCounterWhereTheLiveLineSits() {
        val text = gameScreenSource()
        assertTrue(text.contains("FpsCounterLine("))
        assertTrue(text.contains("fpsCounterText("))
        assertTrue(
            "counter does not hide during a capture",
            text.contains("capturing = Benchmark.isCapturing"),
        )
    }
}
