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
    fun `menu actions are exactly resume save load move-controls exit in order`() {
        assertEquals(
            listOf(
                PauseMenuAction.RESUME,
                PauseMenuAction.SAVE_STATE,
                PauseMenuAction.LOAD_STATE,
                PauseMenuAction.MOVE_CONTROLS,
                PauseMenuAction.EXIT_TO_LIBRARY,
            ),
            pauseMenuActions(),
        )
    }

    @Test
    fun `resume is first`() {
        assertEquals(PauseMenuAction.RESUME, pauseMenuActions().first())
    }

    @Test
    fun `no action repeats`() {
        val actions = pauseMenuActions()
        assertEquals(actions.size, actions.toSet().size)
    }

    @Test
    fun `labels are the exact on-screen words`() {
        assertEquals("Resume", pauseMenuLabel(PauseMenuAction.RESUME))
        assertEquals("Save state", pauseMenuLabel(PauseMenuAction.SAVE_STATE))
        assertEquals("Load state", pauseMenuLabel(PauseMenuAction.LOAD_STATE))
        assertEquals("Move controls", pauseMenuLabel(PauseMenuAction.MOVE_CONTROLS))
        assertEquals("Exit to library", pauseMenuLabel(PauseMenuAction.EXIT_TO_LIBRARY))
    }

    @Test
    fun `cleaner-music row appears only for a detected mp2k game, between load and move-controls`() {
        assertEquals(
            listOf(
                PauseMenuAction.RESUME,
                PauseMenuAction.SAVE_STATE,
                PauseMenuAction.LOAD_STATE,
                PauseMenuAction.MP2K_MIX,
                PauseMenuAction.MOVE_CONTROLS,
                PauseMenuAction.EXIT_TO_LIBRARY,
            ),
            pauseMenuActions(true),
        )
        assertFalse(pauseMenuActions().contains(PauseMenuAction.MP2K_MIX))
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

    /** The pause menu's body: from its `for` loop to the benchmark panel below it. */
    private fun pauseMenuBody(text: String): String {
        val start = text.indexOf("for (action in pauseMenuActions(")
        assertTrue("pause menu loop not found in GameScreen.kt", start >= 0)
        val end = text.indexOf("PauseBenchmarkPanel(", start)
        assertTrue("benchmark panel not found after the pause menu", end > start)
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
            pauseMenuBody(gameScreen()).contains("PauseMenuAction.RESUME -> onPauseToggle"),
        )
    }

    @Test
    fun `save state opens the slot picker since alpha 51`() {
        assertTrue(
            pauseMenuBody(gameScreen()).contains(
                "PauseMenuAction.SAVE_STATE -> ({ slotPicker = SlotPickerMode.SAVE })",
            ),
        )
    }

    @Test
    fun `load state opens the slot picker since alpha 51`() {
        assertTrue(
            pauseMenuBody(gameScreen()).contains(
                "PauseMenuAction.LOAD_STATE -> ({ slotPicker = SlotPickerMode.LOAD })",
            ),
        )
    }

    @Test
    fun `move controls opens the layout editor`() {
        assertTrue(
            pauseMenuBody(gameScreen()).contains("PauseMenuAction.MOVE_CONTROLS"),
        )
        assertTrue(
            pauseMenuBody(gameScreen()).contains("showEditor = true"),
        )
    }

    @Test
    fun `exit returns to the library`() {
        assertTrue(
            pauseMenuBody(gameScreen()).contains("PauseMenuAction.EXIT_TO_LIBRARY -> onExit"),
        )
    }

    @Test
    fun `pause menu passes the mp2k detection to the action list`() {
        assertTrue(
            pauseMenuBody(gameScreen()).contains(
                "for (action in pauseMenuActions(mp2kHookAddress != null))",
            ),
        )
    }

    @Test
    fun `cleaner-music row toggles the per-game switch`() {
        val body = pauseMenuBody(gameScreen())
        assertTrue(body.contains("PauseMenuAction.MP2K_MIX -> ({"))
        assertTrue(body.contains("mp2kHleEnabled = !mp2kHleEnabled"))
        assertTrue(body.contains("session.setMp2kHleEnabled(mp2kHleEnabled)"))
        assertTrue(body.contains("pauseMenuLabel(action, mp2kHleEnabled)"))
    }

    @Test
    fun `detached cleaner-music toggle is gone`() {
        assertFalse(
            "GameScreen.kt still has the detached Switch",
            gameScreen().contains("Switch("),
        )
        assertFalse(
            "pause menu still carries the bare label",
            pauseMenuBody(gameScreen()).contains("\"Cleaner music mix\""),
        )
    }

    @Test
    fun `game name heads the pause menu`() {
        val text = gameScreen()
        val paused = text.indexOf("if (sessionState is SessionState.Paused)")
        assertTrue("paused block not found in GameScreen.kt", paused >= 0)
        val menu = text.indexOf("for (action in pauseMenuActions(", paused)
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
}
