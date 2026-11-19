package app.atomic

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.53 — back always goes to the previous screen (Robert
// 2026-11-19: "Back should never close the app except double
// back on homescreen. Should always to previous."). The gap:
// the Settings, Licences, Developer and Trace branches of the
// navigation `when` in MainActivity.kt had no BackHandler, so a
// system back press fell through to the activity default and
// finished the app — even though each screen already receives
// onBack = { pop() } for its visible back affordance. The fix
// adds BackHandler { pop() } to each of the four branches.
//
// The wiring is pinned at the source, in the style of
// SaveStatesTest / LowPassFilterTest: the pure runner copies
// MainActivity.kt next to the compiled tests as .txt. The
// Compose behaviour itself is CI-gated; the device gate is
// Robert's: back through Settings → Licences → library, never
// out of the app, and the library double-back still exits.
// SPDX-License-Identifier: GPL-3.0-or-later
class BackGapTest {

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun mainActivitySource(): String = sourceFile(
        "MainActivity.kt.txt",
        "src/main/java/app/atomic/MainActivity.kt",
        "app/src/main/java/app/atomic/MainActivity.kt",
    ).readText()

    /**
     * Slices the navigation `when` block into one span per
     * screen branch. The markers are searched only after the
     * `when (val screen = stack.last())` line — the same
     * "AtomicScreen.X ->" text also appears in encodeNavScreen
     * above it, which is not the wiring under test.
     */
    private fun navBranches(): Map<String, String> {
        val text = mainActivitySource()
        val whenAt = text.indexOf("when (val screen = stack.last())")
        assertTrue("navigation when block not found", whenAt >= 0)
        val markers = listOf(
            "Library" to "AtomicScreen.Library ->",
            "Player" to "is AtomicScreen.Player ->",
            "Settings" to "AtomicScreen.Settings ->",
            "Licences" to "AtomicScreen.Licences ->",
            "Developer" to "AtomicScreen.Developer ->",
            "Trace" to "AtomicScreen.Trace ->",
        )
        val starts = markers.map { (name, marker) ->
            val at = text.indexOf(marker, whenAt)
            assertTrue("branch marker not found: $marker", at >= 0)
            name to at
        }
        val out = mutableMapOf<String, String>()
        for (i in starts.indices) {
            val (name, at) = starts[i]
            val end = if (i + 1 < starts.size) starts[i + 1].second else text.length
            out[name] = text.substring(at, end)
        }
        return out
    }

    @Test
    fun `settings branch pops on system back`() {
        assertTrue(navBranches()["Settings"]!!.contains("BackHandler { pop() }"))
    }

    @Test
    fun `licences branch pops on system back`() {
        assertTrue(navBranches()["Licences"]!!.contains("BackHandler { pop() }"))
    }

    @Test
    fun `developer branch pops on system back`() {
        assertTrue(navBranches()["Developer"]!!.contains("BackHandler { pop() }"))
    }

    @Test
    fun `trace branch pops on system back`() {
        assertTrue(navBranches()["Trace"]!!.contains("BackHandler { pop() }"))
    }

    @Test
    fun `visible back agrees with system back on all four screens`() {
        val branches = navBranches()
        for (name in listOf("Settings", "Licences", "Developer", "Trace")) {
            assertTrue(
                "$name: visible back must call the same pop() as the system handler",
                branches[name]!!.contains("onBack = { pop() }"),
            )
        }
    }

    @Test
    fun `only the library branch can exit the app`() {
        val branches = navBranches()
        assertTrue(branches["Library"]!!.contains("onExitApp()"))
        for (name in listOf("Player", "Settings", "Licences", "Developer", "Trace")) {
            assertFalse(
                "$name: a system back press must never exit the app",
                branches[name]!!.contains("onExitApp()"),
            )
        }
    }

    @Test
    fun `library keeps its double-back exit`() {
        val library = navBranches()["Library"]!!
        assertTrue(library.contains("BackHandler"))
        assertTrue(library.contains("DoubleBackExit"))
        assertTrue(library.contains("DOUBLE_BACK_EXIT_PROMPT"))
        assertTrue(library.contains("onExitApp()"))
    }

    @Test
    fun `player branch has no BackHandler in MainActivity`() {
        assertFalse(
            "the pause toggle lives in GameScreen, not in the navigation block",
            navBranches()["Player"]!!.contains("BackHandler"),
        )
    }
}
