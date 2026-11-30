package app.atomic

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// Alpha.51 — multi-slot save states + auto-state (Phase 5,
// features-audit item 1, Robert 2026-11-19: "Go ahead").
//
// Four manual slots (presented as Slots 1–4) via slot pickers in
// the pause menu's Save/Load, with filled/empty shown and
// slot-named messages; plus a dedicated auto state, written on
// clean exit to the library AND on app backgrounding (ON_PAUSE),
// never on a pause toggle, and loadable from the Load picker as
// "Auto — last exit" — never loaded automatically on launch.
//
// The model tests pin the pure slot model (SaveSlots.kt) and the
// slot/auto messages. The store tests pin file separation on a
// temp directory (AtomicStore is pure JVM). The wiring — the
// picker reaches the chosen slot, the auto write happens on
// backgrounding and in teardown and never on a pause toggle —
// is pinned at the source, in the style of PauseMenuTest: the
// pure runner copies GameScreen.kt / PlayerSession.kt / Store.kt
// next to the compiled tests as .txt. The Compose behaviour
// itself is CI-gated; the device gate is Robert's eye.
// SPDX-License-Identifier: GPL-3.0-or-later
class SaveStatesTest {

    // ---- The model (pure) ----

    @Test
    fun `four manual slots`() {
        assertEquals(4, MANUAL_SLOT_COUNT)
    }

    @Test
    fun `slot display numbers are one-based`() {
        assertEquals(1, slotDisplayNumber(0))
        assertEquals(2, slotDisplayNumber(1))
        assertEquals(3, slotDisplayNumber(2))
        assertEquals(4, slotDisplayNumber(3))
    }

    @Test
    fun `slot labels are slot one through four`() {
        assertEquals("Slot 1", slotLabel(0))
        assertEquals("Slot 2", slotLabel(1))
        assertEquals("Slot 3", slotLabel(2))
        assertEquals("Slot 4", slotLabel(3))
    }

    @Test
    fun `slot below range is rejected`() {
        try {
            slotDisplayNumber(-1)
            assertFalse("slot -1 must be rejected", true)
        } catch (e: IllegalArgumentException) {
            assertTrue(true)
        }
    }

    @Test
    fun `slot above range is rejected`() {
        try {
            slotDisplayNumber(4)
            assertFalse("slot 4 must be rejected", true)
        } catch (e: IllegalArgumentException) {
            assertTrue(true)
        }
    }

    @Test
    fun `filled slot detail is the saved time`() {
        assertEquals("19 Nov 10:32", slotDetail(true, "19 Nov 10:32"))
    }

    @Test
    fun `empty slot detail says empty`() {
        assertEquals("Empty", slotDetail(false, null))
    }

    @Test
    fun `a filled slot is loadable and an empty one is not`() {
        assertTrue(isSlotLoadable(true))
        assertFalse(isSlotLoadable(false))
    }

    @Test
    fun `auto label names the last exit with its time`() {
        assertEquals("Auto — last exit · 19 Nov 10:32", autoPickerLabel("19 Nov 10:32"))
        assertEquals("Auto — last exit", autoPickerLabel(null))
    }

    @Test
    fun `auto entry appears exactly when an auto file exists`() {
        assertTrue(showAutoEntry(true))
        assertFalse(showAutoEntry(false))
    }

    // ---- The messages (pure) ----

    @Test
    fun `save message names the slot`() {
        assertEquals("State saved to slot 2", saveStateMessage(1, true))
        assertEquals("State saved to slot 4", saveStateMessage(3, true))
    }

    @Test
    fun `save failure names the slot`() {
        assertEquals("Could not save state to slot 1", saveStateMessage(0, false))
    }

    @Test
    fun `load message names the slot`() {
        assertEquals("State loaded from slot 3", loadStateMessage(2, true, true))
    }

    @Test
    fun `load failure with a file names the slot as corrupt`() {
        assertEquals("Saved state in slot 2 is corrupt", loadStateMessage(1, false, true))
    }

    @Test
    fun `load failure with no file names the slot as empty`() {
        assertEquals("No saved state in slot 2 yet", loadStateMessage(1, false, false))
    }

    @Test
    fun `auto load message names auto`() {
        assertEquals("State loaded from Auto", loadAutoStateMessage(true, true))
        assertEquals("Auto state is corrupt", loadAutoStateMessage(false, true))
        assertEquals("No auto state yet", loadAutoStateMessage(false, false))
    }

    // ---- The store (temp directory) ----

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-savestates-test").toFile()
        store = AtomicStore(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `manual slots are four distinct files`() {
        val names = (0 until MANUAL_SLOT_COUNT).map { store.stateFile("abc", it).name }.toSet()
        assertEquals(MANUAL_SLOT_COUNT, names.size)
        assertTrue(names.contains("abc-slot0.state"))
        assertTrue(names.contains("abc-slot3.state"))
    }

    @Test
    fun `the auto file never collides with a manual slot`() {
        val autoName = store.autoStateFile("abc").name
        assertEquals("abc-auto.state", autoName)
        for (slot in 0 until MANUAL_SLOT_COUNT) {
            assertFalse(autoName == store.stateFile("abc", slot).name)
        }
    }

    @Test
    fun `writing the auto state never touches a manual slot`() {
        store.saveStateFile("abc", 1, byteArrayOf(1, 2, 3))
        store.saveAutoStateFile("abc", byteArrayOf(9, 9))
        assertTrue(store.loadStateFile("abc", 1)!!.contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(store.loadAutoStateFile("abc")!!.contentEquals(byteArrayOf(9, 9)))
    }

    @Test
    fun `writing a manual slot never touches the auto state`() {
        store.saveAutoStateFile("abc", byteArrayOf(9, 9))
        store.saveStateFile("abc", 2, byteArrayOf(4, 5))
        assertTrue(store.loadAutoStateFile("abc")!!.contentEquals(byteArrayOf(9, 9)))
        assertTrue(store.loadStateFile("abc", 2)!!.contentEquals(byteArrayOf(4, 5)))
    }

    @Test
    fun `hasAutoState is false until an auto state is written`() {
        assertFalse(store.hasAutoState("abc"))
        store.saveAutoStateFile("abc", byteArrayOf(7))
        assertTrue(store.hasAutoState("abc"))
    }

    @Test
    fun `auto state round-trips`() {
        store.saveAutoStateFile("abc", byteArrayOf(1, 2, 3, 4))
        assertTrue(store.loadAutoStateFile("abc")!!.contentEquals(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun `slot timestamps come from the file and are null when empty`() {
        assertNull(store.stateLastModifiedMs("abc", 0))
        assertNull(store.autoStateLastModifiedMs("abc"))
        store.saveStateFile("abc", 0, byteArrayOf(1))
        store.saveAutoStateFile("abc", byteArrayOf(1))
        assertTrue((store.stateLastModifiedMs("abc", 0) ?: 0L) > 0L)
        assertTrue((store.autoStateLastModifiedMs("abc") ?: 0L) > 0L)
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

    private fun playerSession(): String = sourceFile(
        "PlayerSession.kt.txt",
        "src/main/java/app/atomic/PlayerSession.kt",
        "app/src/main/java/app/atomic/PlayerSession.kt",
    ).readText()

    private fun storeSource(): String = sourceFile(
        "Store.kt.txt",
        "src/main/java/app/atomic/Store.kt",
        "app/src/main/java/app/atomic/Store.kt",
    ).readText()

    /** The pause menu's body: from its main-page `for` loop to the benchmark panel below it. */
    private fun pauseMenuBody(text: String): String {
        val start = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MAIN")
        assertTrue("pause menu loop not found in GameScreen.kt", start >= 0)
        val end = text.indexOf("PauseBenchmarkPanel(", start)
        assertTrue("benchmark panel not found after the pause menu", end > start)
        return text.substring(start, end)
    }

    @Test
    fun `menu save opens the save picker not a direct save`() {
        val body = pauseMenuBody(gameScreen())
        assertTrue(body.contains("PauseMenuAction.SAVE_STATE -> ({ slotPicker = SlotPickerMode.SAVE })"))
        assertFalse(
            "menu Save still saves straight to slot 0",
            body.contains("PauseMenuAction.SAVE_STATE -> onSaveState"),
        )
    }

    @Test
    fun `menu load opens the load picker not a direct load`() {
        val body = pauseMenuBody(gameScreen())
        assertTrue(body.contains("PauseMenuAction.LOAD_STATE -> ({ slotPicker = SlotPickerMode.LOAD })"))
        assertFalse(
            "menu Load still loads straight from slot 0",
            body.contains("PauseMenuAction.LOAD_STATE -> onLoadState"),
        )
    }

    @Test
    fun `picker save reaches the chosen slot`() {
        assertTrue(gameScreen().contains("onSaveState(slot)"))
    }

    @Test
    fun `picker load reaches the chosen slot`() {
        assertTrue(gameScreen().contains("onLoadState(slot)"))
    }

    @Test
    fun `picker load offers the auto state`() {
        assertTrue(gameScreen().contains("onLoadAutoState()"))
        assertTrue(gameScreen().contains("session.hasAutoState()"))
    }

    @Test
    fun `empty slots are disabled on load`() {
        assertTrue(gameScreen().contains("isSlotLoadable(filled)"))
    }

    @Test
    fun `picker back returns to the menu instead of resuming`() {
        assertTrue(gameScreen().contains("BackHandler(enabled = slotPicker != null)"))
        assertTrue(gameScreen().contains("{ slotPicker = null }"))
    }

    @Test
    fun `backgrounding writes the auto state`() {
        val text = gameScreen()
        val observer = text.indexOf("LifecycleEventObserver")
        assertTrue("lifecycle observer not found in GameScreen.kt", observer >= 0)
        val pause = text.indexOf("session.pause()", observer)
        assertTrue("session.pause() not found in the observer", pause > observer)
        val auto = text.indexOf("session.saveAutoStateAsync", pause)
        assertTrue("no auto-state write after pause in the observer", auto > pause)
    }

    @Test
    fun `pause toggle never writes the auto state`() {
        val text = gameScreen()
        val toggle = text.indexOf("val onPauseToggle")
        assertTrue("onPauseToggle not found in GameScreen.kt", toggle >= 0)
        val next = text.indexOf("val onGlError", toggle)
        assertTrue("onGlError not found after onPauseToggle", next > toggle)
        assertFalse(
            "onPauseToggle writes the auto state — every back press would serialize",
            text.substring(toggle, next).contains("saveAutoState"),
        )
    }

    @Test
    fun `teardown writes the auto state before the unload`() {
        val text = playerSession()
        assertTrue(text.contains("TeardownStep.WRITE_AUTO_STATE -> saveAutoState()"))
        val order = text.indexOf("TeardownStep.WRITE_SAVE,")
        assertTrue("WRITE_SAVE not found in teardownStepOrder", order >= 0)
        val auto = text.indexOf("TeardownStep.WRITE_AUTO_STATE,", order)
        assertTrue("WRITE_AUTO_STATE not ordered after WRITE_SAVE", auto > order)
        val unload = text.indexOf("TeardownStep.UNLOAD_CORE,", auto)
        assertTrue("WRITE_AUTO_STATE not ordered before UNLOAD_CORE", unload > auto)
    }

    @Test
    fun `session exposes the auto state operations`() {
        val text = playerSession()
        assertTrue(text.contains("fun saveAutoState()"))
        assertTrue(text.contains("fun loadAutoState()"))
        assertTrue(text.contains("fun saveAutoStateAsync("))
        assertTrue(text.contains("fun loadAutoStateAsync("))
        assertTrue(text.contains("fun hasAutoState()"))
    }

    @Test
    fun `store exposes the auto file separately from the slots`() {
        val text = storeSource()
        assertTrue(text.contains("fun autoStateFile("))
        assertTrue(text.contains("fun saveAutoStateFile("))
        assertTrue(text.contains("fun loadAutoStateFile("))
        assertTrue(text.contains("fun hasAutoState("))
        assertTrue(text.contains("\"\$sha-auto.state\""))
        assertTrue(text.contains("\"\$sha-slot\$slot.state\""))
    }
}
