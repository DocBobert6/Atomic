package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.60 — the tile / layout / glyph wiring, pinned at the
// source in the style of GamepadWiringTest: the pure runner copies
// the real sources next to the compiled tests as .txt. The Compose
// behaviour itself is CI-gated; the device gate is Robert's (tap
// anywhere on a tile, hold for the menu, check the music note).
// SPDX-License-Identifier: GPL-3.0-or-later
class Alpha60TileTest {

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun source(name: String): String = sourceFile(
        "$name.txt",
        "src/main/java/app/atomic/$name",
        "app/src/main/java/app/atomic/$name",
    ).readText()

    @Test
    fun `tile uses one combined clickable for tap and hold`() {
        val src = source("Library.kt")
        assertTrue(src.contains(".combinedClickable(onClick = onPlay, onLongClick = { menuExpanded = true })"))
        // The cover dialog and its tap hook are gone.
        assertTrue(!src.contains("onCoverTap"))
        assertTrue(!src.contains("coverDialogGame"))
    }

    @Test
    fun `long-press menu holds the cover actions and Move controls`() {
        val src = source("Library.kt")
        assertTrue(src.contains("DropdownMenu("))
        assertTrue(src.contains("\"Set custom cover\""))
        assertTrue(src.contains("\"Remove custom cover\""))
        assertTrue(src.contains("\"Retry cover download\""))
        assertTrue(src.contains("\"Move controls\""))
    }

    @Test
    fun `mp2k tile mark is a pixel music note at 16dp next to the name, not a text glyph`() {
        val src = source("Library.kt")
        assertTrue(src.contains("if (game.mp2kDetected)"))
        // Alpha.67: 16sp on the art was still too small — the note
        // is 24sp now, in the tile next to the game name, so it
        // sits after the name in the tile body, never on the art.
        // Alpha.68: it is a drawn pixel note, not the text ♪.
        // Alpha.69: redrawn at 16dp with a slimmer stem — Robert
        // found the 24dp note too large and thick. The hold-menu
        // line below keeps its text ♪ as-is.
        val nameAt = src.indexOf("tileNameFontSizeSp(displayName).sp")
        assertTrue(nameAt >= 0)
        val mark = src.indexOf("if (game.mp2kDetected)")
        assertTrue(mark >= 0)
        assertTrue("note must sit after the name, not on the art", mark > nameAt)
        val block = src.substring(mark, minOf(mark + 300, src.length))
        assertTrue(block.contains("PixelMusicNote("))
        assertTrue(block.contains("size = 16.dp"))
        assertTrue(block.contains("color = AtomicColors.indigo"))
        assertTrue(!block.contains("\"♪\""))
        assertTrue(!block.contains("fontSize = 24.sp"))
        assertTrue(!block.contains("16.sp"))
        // The 8 dp dot is gone: no 8 dp sized element remains.
        assertTrue(!src.contains(".size(8.dp)"))
        // The text note still appears in the hold-menu meaning line.
        assertTrue(src.contains("\"♪ Cleaner music mix available — toggle it in the pause menu.\""))
    }

    @Test
    fun `hold menu explains the music note on marked games only`() {
        val src = source("Library.kt")
        val line = "\"♪ Cleaner music mix available — toggle it in the pause menu.\""
        assertTrue(src.contains(line))
        // The line sits inside the long-press menu, guarded by the mark.
        val menu = src.indexOf("DropdownMenu(")
        assertTrue(menu >= 0)
        val at = src.indexOf(line, menu)
        assertTrue("meaning line not in the hold menu", at > menu)
        val guard = src.lastIndexOf("if (game.mp2kDetected)", at)
        assertTrue("meaning line not guarded by the mark", guard in menu until at)
    }

    @Test
    fun `move controls launches the player with the editor open`() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("val startInEditor: Boolean = false"))
        assertTrue(main.contains("AtomicScreen.Player(entry, startInEditor = true)"))
        assertTrue(main.contains("startInEditor = screen.startInEditor"))
        val game = source("GameScreen.kt")
        assertTrue(game.contains("startInEditor: Boolean = false"))
        assertTrue(game.contains("mutableStateOf(startInEditor)"))
    }

    @Test
    fun `re-import clears the attempt record and the matcher takes the inner stem`() {
        val repo = source("CoverRepository.kt")
        assertTrue(repo.contains("fun clearAttempt(sha: String)"))
        assertTrue(repo.contains("fun requeueNoMatch(): Int"))
        assertTrue(repo.contains("resolveArtFile(game.stem, game.innerStem, game.headerTitle, index)"))
        val lib = source("Library.kt")
        assertTrue(lib.contains("onGameImported?.invoke(sha)"))
        assertTrue(lib.contains("internal fun coverStems(entry: GameEntry)"))
    }

    @Test
    fun `settings licences developer and trace clear the status bar`() {
        val settings = source("Settings.kt")
        // Settings column + Licences + Developer: three uses.
        assertTrue(settings.split(".statusBarsPadding()").size - 1 == 3)
        val trace = source("TraceScreen.kt")
        assertTrue(trace.contains(".statusBarsPadding()"))
    }
}
