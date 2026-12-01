package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.57 — gamepad + default-layout wiring, pinned at the
// source in the style of BackGapTest / SaveStatesTest: the pure
// runner copies the real sources next to the compiled tests as
// .txt. The Compose behaviour itself is CI-gated; the device gate
// is Robert's (pair a pad, play; edit the default layout, open
// another game). Alpha.60: the picker is gone — the default layout
// is its own file, edited directly from Settings.
// SPDX-License-Identifier: GPL-3.0-or-later
class GamepadWiringTest {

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
    fun `main activity dispatches gamepad events to GamepadInput first`() {
        val src = source("MainActivity.kt")
        assertTrue(src.contains("override fun dispatchKeyEvent(event: KeyEvent): Boolean"))
        assertTrue(src.contains("if (GamepadInput.handleKeyEvent(event)) return true"))
        assertTrue(src.contains("override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean"))
        assertTrue(src.contains("if (GamepadInput.handleMotionEvent(event)) return true"))
        assertTrue(src.contains("repository = repository"))
    }

    @Test
    fun `player merges touch and pad masks and manages the pad lifecycle`() {
        val src = source("GameScreen.kt")
        assertTrue(src.contains("session.setInput(held.mask or GamepadInput.state.mask)"))
        // Alpha.72 (A): the pad callback is a block now — it pushes
        // the merged mask and notes the input for the static-frame
        // skip (see the input-notes test below).
        assertTrue(src.contains("GamepadInput.onMaskChanged = {"))
        assertTrue(src.contains("GamepadInput.enabled = true"))
        assertTrue(src.contains("GamepadInput.enabled = false"))
        assertTrue(src.contains("GamepadInput.onMaskChanged = null"))
        assertTrue(src.contains("GamepadInput.state.clear()"))
    }

    @Test
    fun `input events note the renderer for the static-frame skip`() {
        val src = source("GameScreen.kt")
        // Alpha.72 (A): touch buttons, stick movement and pad
        // presses each call renderer.noteInput(), so a frame can
        // never go stale on an input the fingerprint has not seen
        // yet. Exactly three call sites: onInputChanged,
        // onStickStateChanged, GamepadInput.onMaskChanged.
        assertEquals(3, src.split("renderer.noteInput()").size - 1)
    }

    @Test
    fun `player resolves layouts from the factory default key`() {
        val src = source("GameScreen.kt")
        assertTrue(src.contains("loadForGame(entry.sha, defaultLayoutKey)"))
        assertTrue(src.contains("loadEffectiveDefault(defaultLayoutKey)"))
        assertTrue(src.contains("val defaultLayoutKey = ControlSettings.DEFAULT_LAYOUT_FACTORY"))
    }

    @Test
    fun `store resolves the factory key through the default file`() {
        val src = source("ControlLayoutStore.kt")
        assertTrue(src.contains("fun loadEffectiveDefault(defaultKey: String): ControlLayout"))
        assertTrue(src.contains("fun loadForGame(base: String, defaultKey: String): ControlLayout"))
        assertTrue(src.contains("if (defaultKey == ControlSettings.DEFAULT_LAYOUT_FACTORY) loadDefault()"))
    }

    @Test
    fun `settings edits the default layout file, with no picker`() {
        val src = source("Settings.kt")
        assertTrue(src.contains("\"Default layout\""))
        assertTrue(src.contains("\"Edit default layout\""))
        assertTrue(src.contains("\"Factory default\""))
        assertTrue(src.contains("layoutStore.saveDefault(newLayout)"))
        assertTrue(src.contains("layoutStore.clearOverride(layoutStore.defaultBase())"))
        assertTrue(src.contains("layoutStore.hasDefault()"))
        assertTrue(!src.contains("KEY_DEFAULT_LAYOUT"))
        assertTrue(!src.contains("DEFAULT_DEFAULT_LAYOUT"))
        assertTrue(!src.contains("defaultLayoutOptions"))
        assertTrue(!src.contains("settings.defaultLayout"))
    }
}
