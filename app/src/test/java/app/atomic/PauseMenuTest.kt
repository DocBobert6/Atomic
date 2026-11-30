package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.50 — the top bar is gone; the pause menu holds the game
// name, Resume, Save state, Load state, Move controls, and Exit
// to library, and it opens only on the device back gesture.
//
// Alpha.68 — two pages, because the one-page menu overflowed on
// Robert's phone (it cut off at "Colour profile" with "Report
// picture problem" buried below the fold) and he does NOT want it
// to scroll. Page 1 holds the five actions plus More options;
// page 2 holds the colour profile, the cleaner-music switch
// (detected games only) and the report button. Back from page 2
// returns to page 1; back from page 1 resumes, as before.
//
// The menu's contents are pure data (PauseMenu.kt): the model
// tests pin the exact actions, order, and labels. The wiring —
// the top row is not composed during gameplay, the pause menu
// calls the same callbacks the old top bar used, the game name
// heads the menu, and back is still the only opener — is pinned
// at the source, in the style of VibratePermissionTest: the pure
// runner copies GameScreen.kt / PlayerOverlay.kt next to the
// compiled tests as .txt, and Gradle unit tests run with the app/
// module directory as the working directory. The Compose behaviour
// itself is CI-gated; the device gate is Robert's eye.
// SPDX-License-Identifier: GPL-3.0-or-later
class PauseMenuTest {

    // ---- The model (pure) ----

    @Test
    fun `main page actions are exactly resume save load move-controls exit more-options in order`() {
        assertEquals(
            listOf(
                PauseMenuAction.RESUME,
                PauseMenuAction.SAVE_STATE,
                PauseMenuAction.LOAD_STATE,
                PauseMenuAction.MOVE_CONTROLS,
                PauseMenuAction.EXIT_TO_LIBRARY,
                PauseMenuAction.MORE_OPTIONS,
            ),
            pauseMenuPageActions(PauseMenuPage.MAIN),
        )
    }

    @Test
    fun `resume is first on the main page`() {
        assertEquals(PauseMenuAction.RESUME, pauseMenuPageActions(PauseMenuPage.MAIN).first())
    }

    @Test
    fun `no action repeats on either page`() {
        for (page in PauseMenuPage.values()) {
            for (detected in listOf(false, true)) {
                val actions = pauseMenuPageActions(page, detected)
                assertEquals(actions.size, actions.toSet().size)
            }
        }
    }

    @Test
    fun `labels are the exact on-screen words`() {
        assertEquals("Resume", pauseMenuLabel(PauseMenuAction.RESUME))
        assertEquals("Save state", pauseMenuLabel(PauseMenuAction.SAVE_STATE))
        assertEquals("Load state", pauseMenuLabel(PauseMenuAction.LOAD_STATE))
        assertEquals("Move controls", pauseMenuLabel(PauseMenuAction.MOVE_CONTROLS))
        assertEquals("Exit to library", pauseMenuLabel(PauseMenuAction.EXIT_TO_LIBRARY))
        assertEquals("More options", pauseMenuLabel(PauseMenuAction.MORE_OPTIONS))
        assertEquals("Colour profile", pauseMenuLabel(PauseMenuAction.COLOUR_PROFILE))
        assertEquals("Report picture problem", pauseMenuLabel(PauseMenuAction.REPORT_PICTURE))
    }

    @Test
    fun `more page holds colour profile and report without detection`() {
        assertEquals(
            listOf(
                PauseMenuAction.COLOUR_PROFILE,
                PauseMenuAction.REPORT_PICTURE,
            ),
            pauseMenuPageActions(PauseMenuPage.MORE),
        )
    }

    @Test
    fun `more page adds the cleaner-music row when detected, between colour profile and report`() {
        assertEquals(
            listOf(
                PauseMenuAction.COLOUR_PROFILE,
                PauseMenuAction.MP2K_MIX,
                PauseMenuAction.REPORT_PICTURE,
            ),
            pauseMenuPageActions(PauseMenuPage.MORE, true),
        )
        assertFalse(pauseMenuPageActions(PauseMenuPage.MORE).contains(PauseMenuAction.MP2K_MIX))
    }

    @Test
    fun `main page never carries the more-page actions`() {
        val main = pauseMenuPageActions(PauseMenuPage.MAIN, true)
        assertFalse(main.contains(PauseMenuAction.COLOUR_PROFILE))
        assertFalse(main.contains(PauseMenuAction.MP2K_MIX))
        assertFalse(main.contains(PauseMenuAction.REPORT_PICTURE))
    }

    @Test
    fun `cleaner-music row label shows its state`() {
        assertEquals("♪ Cleaner music mix: On", pauseMenuLabel(PauseMenuAction.MP2K_MIX, true))
        assertEquals("♪ Cleaner music mix: Off", pauseMenuLabel(PauseMenuAction.MP2K_MIX, false))
        assertEquals("♪ Cleaner music mix: Off", pauseMenuLabel(PauseMenuAction.MP2K_MIX))
    }

    @Test
    fun `labels are distinct`() {
        val labels = PauseMenuAction.values().map { pauseMenuLabel(it) }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `back from more returns to main and back from main resumes`() {
        assertEquals(PauseMenuPage.MAIN, pauseMenuPageAfterBack(PauseMenuPage.MORE))
        assertEquals(null, pauseMenuPageAfterBack(PauseMenuPage.MAIN))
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

    private fun gameScreen(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    private fun playerOverlay(): String = sourceFile(
        "PlayerOverlay.kt.txt",
        "src/main/java/app/atomic/PlayerOverlay.kt",
        "app/src/main/java/app/atomic/PlayerOverlay.kt",
    ).readText()

    /** The main page's loop: from its `for` to the More page's `for` below it. */
    private fun page1Body(text: String): String {
        val start = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MAIN")
        assertTrue("main page loop not found in GameScreen.kt", start >= 0)
        val end = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MORE", start)
        assertTrue("more page loop not found after the main page loop", end > start)
        return text.substring(start, end)
    }

    /** The More page's loop: from its `for` to the benchmark panel below it. */
    private fun page2Body(text: String): String {
        val start = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MORE")
        assertTrue("more page loop not found in GameScreen.kt", start >= 0)
        val end = text.indexOf("PauseBenchmarkPanel(", start)
        assertTrue("benchmark panel not found after the more page", end > start)
        return text.substring(start, end)
    }

    /** The paused block: from the Paused branch to the layout editor below it. */
    private fun pausedBlock(text: String): String {
        val start = text.indexOf("if (sessionState is SessionState.Paused)")
        assertTrue("paused block not found in GameScreen.kt", start >= 0)
        val end = text.indexOf("if (showEditor)", start)
        assertTrue("layout editor not found after the paused block", end > start)
        return text.substring(start, end)
    }

    @Test
    fun `top row is not composed during gameplay`() {
        assertFalse(
            "GameScreen.kt still calls PlayerTopRow",
            gameScreen().contains("PlayerTopRow("),
        )
    }

    @Test
    fun `top row composable is gone not just uncalled`() {
        assertFalse(
            "PlayerOverlay.kt still defines PlayerTopRow",
            playerOverlay().contains("fun PlayerTopRow"),
        )
    }

    @Test
    fun `resume calls the pause toggle`() {
        assertTrue(
            page1Body(gameScreen()).contains("PauseMenuAction.RESUME -> onPauseToggle"),
        )
    }

    @Test
    fun `save state opens the slot picker since alpha 51`() {
        assertTrue(
            page1Body(gameScreen()).contains(
                "PauseMenuAction.SAVE_STATE -> ({ slotPicker = SlotPickerMode.SAVE })",
            ),
        )
    }

    @Test
    fun `load state opens the slot picker since alpha 51`() {
        assertTrue(
            page1Body(gameScreen()).contains(
                "PauseMenuAction.LOAD_STATE -> ({ slotPicker = SlotPickerMode.LOAD })",
            ),
        )
    }

    @Test
    fun `move controls opens the layout editor`() {
        assertTrue(
            page1Body(gameScreen()).contains("PauseMenuAction.MOVE_CONTROLS"),
        )
        assertTrue(
            page1Body(gameScreen()).contains("showEditor = true"),
        )
    }

    @Test
    fun `exit returns to the library`() {
        assertTrue(
            page1Body(gameScreen()).contains("PauseMenuAction.EXIT_TO_LIBRARY -> onExit"),
        )
    }

    @Test
    fun `more options opens the second page`() {
        assertTrue(
            page1Body(gameScreen()).contains(
                "PauseMenuAction.MORE_OPTIONS -> ({ pauseMenuPage = PauseMenuPage.MORE })",
            ),
        )
    }

    @Test
    fun `main page loop is the page model not the old flat list`() {
        assertTrue(
            gameScreen().contains(
                "for (action in pauseMenuPageActions(PauseMenuPage.MAIN, mp2kHookAddress != null))",
            ),
        )
        assertFalse(
            "the old flat pauseMenuActions list is still rendered",
            gameScreen().contains("pauseMenuActions("),
        )
    }

    @Test
    fun `more page loop passes the mp2k detection`() {
        assertTrue(
            gameScreen().contains(
                "for (action in pauseMenuPageActions(PauseMenuPage.MORE, mp2kHookAddress != null))",
            ),
        )
    }

    @Test
    fun `main page carries nothing but the five actions and more options`() {
        val body = page1Body(gameScreen())
        assertFalse(body.contains("COLOUR_PROFILE"))
        assertFalse(body.contains("MP2K_MIX"))
        assertFalse(body.contains("REPORT_PICTURE"))
        assertFalse(body.contains("PauseBenchmarkPanel("))
    }

    @Test
    fun `colour profile section lives on the more page`() {
        val body = page2Body(gameScreen())
        assertTrue(body.contains("PauseMenuAction.COLOUR_PROFILE"))
        assertTrue(body.contains("pauseMenuLabel(PauseMenuAction.COLOUR_PROFILE)"))
        assertTrue(body.contains("ColourProfile.entries.forEach"))
    }

    @Test
    fun `cleaner-music row toggles the per-game switch on the more page`() {
        val body = page2Body(gameScreen())
        assertTrue(body.contains("PauseMenuAction.MP2K_MIX -> {"))
        assertTrue(body.contains("mp2kHleEnabled = !mp2kHleEnabled"))
        assertTrue(body.contains("session.setMp2kHleEnabled(mp2kHleEnabled)"))
        assertTrue(body.contains("pauseMenuLabel(action, mp2kHleEnabled)"))
    }

    @Test
    fun `report button lives on the more page with the same capture`() {
        val body = page2Body(gameScreen())
        assertTrue(body.contains("PauseMenuAction.REPORT_PICTURE -> {"))
        assertTrue(body.contains("pauseMenuLabel(PauseMenuAction.REPORT_PICTURE)"))
        assertTrue(body.contains("requestPictureReport("))
    }

    @Test
    fun `benchmark panel lives on the more page not the main page`() {
        val text = gameScreen()
        val more = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MORE")
        val panel = text.indexOf("PauseBenchmarkPanel(", more)
        assertTrue("benchmark panel not found after the more page loop", panel > more)
        val picker = text.indexOf("} else {", panel)
        assertTrue("slot picker branch not found after the benchmark panel", picker > panel)
    }

    @Test
    fun `menu rows are compact 40dp buttons with 8dp spacers`() {
        val text = gameScreen()
        val main = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MAIN")
        val more = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MORE")
        val mainLoop = text.substring(main, more)
        assertTrue("main page buttons are not 40dp", mainLoop.contains("Modifier.height(40.dp)"))
        assertTrue("main page spacers are not 8dp", mainLoop.contains("Spacer(Modifier.height(8.dp))"))
        assertFalse("main page still uses 12dp spacers", mainLoop.contains("Spacer(Modifier.height(12.dp))"))
        val moreLoop = page2Body(text)
        assertTrue("more page buttons are not 40dp", moreLoop.contains("Modifier.height(40.dp)"))
    }

    @Test
    fun `pause menu never scrolls`() {
        val block = pausedBlock(gameScreen())
        assertFalse("pause menu scrolls vertically", block.contains("verticalScroll"))
        assertFalse("pause menu uses a scroll state", block.contains("rememberScrollState"))
        assertFalse("pause menu uses a lazy list", block.contains("LazyColumn"))
    }

    @Test
    fun `detached cleaner-music toggle is gone`() {
        assertFalse(
            "GameScreen.kt still has the detached Switch",
            gameScreen().contains("Switch("),
        )
        assertFalse(
            "pause menu still carries the bare label",
            page1Body(gameScreen()).contains("\"Cleaner music mix\""),
        )
    }

    @Test
    fun `game name heads the pause menu`() {
        val text = gameScreen()
        val paused = text.indexOf("if (sessionState is SessionState.Paused)")
        assertTrue("paused block not found in GameScreen.kt", paused >= 0)
        val menu = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MAIN", paused)
        assertTrue("pause menu not found after the paused block", menu > paused)
        // Alpha.64: the header shows the same full name as the
        // tile (rename > cover-art title > stem > header title),
        // not the raw 12-character header title.
        val title = text.indexOf("pauseDisplayName,", paused)
        assertTrue("game name not shown in the pause menu", title in paused until menu)
        assertTrue(
            "pause header is not the resolved name",
            text.contains("val pauseDisplayName = resolveDisplayName("),
        )
    }

    @Test
    fun `back gesture is still the menu opener`() {
        assertTrue(
            "BackHandler no longer toggles pause — the menu would be unreachable",
            gameScreen().contains("BackHandler { onPauseToggle() }"),
        )
    }

    @Test
    fun `back from the more page returns to the main page`() {
        val text = gameScreen()
        assertTrue(
            text.contains("BackHandler(enabled = pauseMenuPage == PauseMenuPage.MORE) { pauseMenuPage = PauseMenuPage.MAIN }"),
        )
        // Composed after the slot-picker handler, so it wins while enabled.
        val picker = text.indexOf("BackHandler(enabled = slotPicker != null)")
        val page = text.indexOf("BackHandler(enabled = pauseMenuPage == PauseMenuPage.MORE)")
        assertTrue("slot-picker BackHandler not found", picker >= 0)
        assertTrue("more-page BackHandler must come after the slot-picker one", page > picker)
    }

    @Test
    fun `reopening the menu always lands on the main page`() {
        val text = gameScreen()
        val toggle = text.indexOf("val onPauseToggle")
        assertTrue("onPauseToggle not found in GameScreen.kt", toggle >= 0)
        val next = text.indexOf("val onGlError", toggle)
        assertTrue("onGlError not found after onPauseToggle", next > toggle)
        val body = text.substring(toggle, next)
        // Both branches reset the page: pause and resume.
        assertEquals(2, body.split("pauseMenuPage = PauseMenuPage.MAIN").size - 1)
    }
}
