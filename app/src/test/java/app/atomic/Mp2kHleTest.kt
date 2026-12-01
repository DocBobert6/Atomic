package app.atomic

import java.io.ByteArrayInputStream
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

// Alpha.55 — MP2K HLE, per-game switch (Robert 2026-11-19 12:11:
// "Yes" — detection at import, a small mark on the tile, a
// switch per game that's off until the user flips it, the gain
// trim in, works with the low-pass).
//
// The model tests pin the pure detector (Mp2kHle.kt): the real
// 48-byte SoundMainRAM prologue — taken from Guranbo at 0x96770,
// CRC32 verified 0x27EA7FCF — matches, a non-MP2K ROM doesn't,
// and the hook adjustment follows NanoBoyAdvance exactly
// (Thumb odd -> clear bit +4, ARM even -> align 4 +8). The
// import tests pin the wiring at runtime: import detects once,
// stores the hook in the preset, the list reads it back for the
// tile, and a re-import keeps the user's switch choice. The
// source tests pin the rest at the source, in the style of
// LowPassFilterTest: the pure runner copies the real sources
// next to the compiled tests as .txt. The Compose behaviour
// itself is CI-gated; the device gate is Robert's ear, switch
// on vs off on a game with the tile mark.
// SPDX-License-Identifier: GPL-3.0-or-later
class Mp2kHleTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-mp2k-test").toFile()
        store = AtomicStore(tempDir)
        repository = LibraryRepository(store)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    /**
     * The real 48-byte SoundMainRAM prologue, from Guranbo
     * (Guranbo__Japan__12_mnei.gba) at 0x96770 — the only
     * commercial MP2K game in the workspace. Its CRC32 is
     * 0x27EA7FCF (verified on the host against the ROM); the
     * test never needs the 8 MiB ROM itself.
     */
    private val MP2K_PATTERN_HEX =
        "1a4800681a4a03689a4200d0704701330360f0b541464a4653465c461fb486b0017b002905d0144a1278a02a00d2e432"

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /** A ROM-sized byte array with the real pattern at [at] (an
     *  even offset, like every real match) and the SoundMainRAM
     *  pointer [pointer] at at + 0x74. */
    private fun mp2kRom(pointer: Long, size: Int = 512, at: Int = 0x100): ByteArray {
        val rom = ByteArray(size)
        hexToBytes(MP2K_PATTERN_HEX).copyInto(rom, at)
        rom[at + 0x74] = (pointer and 0xFF).toByte()
        rom[at + 0x75] = ((pointer shr 8) and 0xFF).toByte()
        rom[at + 0x76] = ((pointer shr 16) and 0xFF).toByte()
        rom[at + 0x77] = ((pointer shr 24) and 0xFF).toByte()
        return rom
    }

    /** A valid GBA header with a chosen title — same shape as
     *  LibraryImportTest's helper: the real logo, the fixed
     *  byte, and the checksum by the standard formula
     *  (-(0x19 + sum of 0xA0..0xBC)) mod 256, independently of
     *  RomHeader.headerChecksum. */
    private fun validHeader(title: String = "GURANBO"): ByteArray {
        val h = ByteArray(RomHeader.HEADER_SIZE)
        h[0] = 0x2E
        h[1] = 0x00
        h[2] = 0x00
        h[3] = 0xEA.toByte()
        RomHeader.NINTENDO_LOGO.copyInto(h, 0x04)
        title.toByteArray(Charsets.US_ASCII).copyInto(h, RomHeader.TITLE_OFFSET)
        "AIBJ".toByteArray(Charsets.US_ASCII).copyInto(h, 0xAC)
        "01".toByteArray(Charsets.US_ASCII).copyInto(h, 0xB0)
        h[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        var sum = 0x19
        for (i in RomHeader.TITLE_OFFSET..0xBC) sum += h[i].toInt() and 0xFF
        h[RomHeader.CHECKSUM_OFFSET] = (-sum and 0xFF).toByte()
        return h
    }

    /** A fake ROM: a valid header plus a filler body carrying the
     *  real MP2K pattern (or not, when [withPattern] is false).
     *  The filler is strictly increasing mod 256, so it can never
     *  contain the prologue's first four bytes by accident — the
     *  only match is the planted one. */
    private fun fakeRom(withPattern: Boolean, pointer: Long = 0x03003E39L): ByteArray {
        val header = validHeader()
        val body = ByteArray(1024) { (it and 0xFF).toByte() }
        val rom = header + body
        if (withPattern) {
            hexToBytes(MP2K_PATTERN_HEX).copyInto(rom, 0x100)
            rom[0x100 + 0x74] = (pointer and 0xFF).toByte()
            rom[0x100 + 0x75] = ((pointer shr 8) and 0xFF).toByte()
            rom[0x100 + 0x76] = ((pointer shr 16) and 0xFF).toByte()
            rom[0x100 + 0x77] = ((pointer shr 24) and 0xFF).toByte()
        }
        return rom
    }

    private fun importRom(bytes: ByteArray, name: String = "game.gba"): ImportResult =
        repository.importStream(name) { ByteArrayInputStream(bytes) }

    // ---- The detector (pure) ----

    @Test
    fun `detects the real MP2K pattern and returns the Thumb hook`() {
        // Guranbo's pointer is 0x03003E39 (Thumb): clear the bit,
        // +4 -> the hook 0x03003E3C the host check observed live.
        assertEquals(0x03003E3CL, detectMp2kHookAddress(mp2kRom(0x03003E39L)))
    }

    @Test
    fun `ARM pointer aligns to four and adds eight`() {
        assertEquals(0x03004008L, mp2kHookAddressFromPointer(0x03004000L))
        assertEquals(0x03004008L, mp2kHookAddressFromPointer(0x03004002L))
    }

    @Test
    fun `Thumb pointer clears the bit and adds four`() {
        assertEquals(0x03003E3CL, mp2kHookAddressFromPointer(0x03003E39L))
        assertEquals(0x08000004L, mp2kHookAddressFromPointer(0x08000001L))
    }

    @Test
    fun `a ROM without the pattern does not match`() {
        assertNull(detectMp2kHookAddress(ByteArray(512)))
        assertNull(detectMp2kHookAddress(ByteArray(512) { (it and 0xFF).toByte() }))
        assertNull(detectMp2kHookAddress(mp2kRom(0x03003E39L, size = 512, at = 0x100).copyOf().also {
            // Wipe the pattern but keep the pointer: no match.
            it.fill(0, 0x100, 0x100 + 48)
        }))
    }

    @Test
    fun `one changed byte in the pattern breaks the match`() {
        val firstByte = mp2kRom(0x03003E39L).also { it[0x100] = (it[0x100] + 1).toByte() }
        assertNull(detectMp2kHookAddress(firstByte))
        val lastByte = mp2kRom(0x03003E39L).also { it[0x100 + 47] = (it[0x100 + 47] + 1).toByte() }
        assertNull(detectMp2kHookAddress(lastByte))
    }

    @Test
    fun `a pattern at an odd offset does not match`() {
        // NBA scans in 2-byte steps from 0, and so does this
        // detector: a real SoundMainRAM is 2-byte aligned code.
        assertNull(detectMp2kHookAddress(mp2kRom(0x03003E39L, size = 512, at = 0x101)))
    }

    @Test
    fun `a ROM too small for the pointer read never matches`() {
        // The pattern fits in 64 bytes, but its pointer at
        // +0x74 runs past the end: truncated, not detected.
        val rom = ByteArray(64)
        hexToBytes(MP2K_PATTERN_HEX).copyInto(rom, 0)
        assertNull(detectMp2kHookAddress(rom))
        assertNull(detectMp2kHookAddress(ByteArray(47)))
    }

    @Test
    fun `switch is visible only on a match`() {
        assertTrue(mp2kSwitchVisible(0x03003E3CL))
        assertFalse(mp2kSwitchVisible(null))
    }

    @Test
    fun `default is off`() {
        assertFalse(mp2kHleEnabled(null))
        assertFalse(mp2kHleEnabled(false))
        assertTrue(mp2kHleEnabled(true))
    }

    @Test
    fun `no hook means the disabled value`() {
        assertEquals(0xFFFFFFFFL, mp2kHookAddressOrDisabled(null))
        assertEquals(0x03003E3CL, mp2kHookAddressOrDisabled(0x03003E3CL))
    }

    // ---- The preset (runtime round-trip) ----

    @Test
    fun `preset round-trips the MP2K fields`() {
        val preset = GamePreset(mp2kHookAddress = 0x03003E3CL, mp2kHleEnabled = true)
        val read = PresetStore.fromJson(PresetStore.toJson(preset))
        assertEquals(0x03003E3CL, read.mp2kHookAddress)
        assertEquals(true, read.mp2kHleEnabled)
        val off = PresetStore.fromJson(PresetStore.toJson(GamePreset(mp2kHookAddress = 0x03003E3CL)))
        assertEquals(0x03003E3CL, off.mp2kHookAddress)
        assertNull(off.mp2kHleEnabled)
    }

    @Test
    fun `absent MP2K keys read as null, default off`() {
        val read = PresetStore.fromJson("{}")
        assertNull(read.mp2kHookAddress)
        assertNull(read.mp2kHleEnabled)
        assertFalse(mp2kHleEnabled(read.mp2kHleEnabled))
        assertFalse(mp2kSwitchVisible(read.mp2kHookAddress))
        val old = PresetStore.fromJson("{\"upscaler\":\"mmpx\"}")
        assertNull(old.mp2kHookAddress)
        assertNull(old.mp2kHleEnabled)
    }

    // ---- The import (runtime) ----

    @Test
    fun `importing an MP2K ROM marks it detected and stores the hook`() {
        val result = importRom(fakeRom(withPattern = true))
        assertTrue(result is ImportResult.Added)
        val entry = (result as ImportResult.Added).entry
        assertTrue(entry.mp2kDetected)
        val preset = store.loadPreset(entry.sha)
        assertEquals(0x03003E3CL, preset.mp2kHookAddress)
        assertNull(preset.mp2kHleEnabled)
    }

    @Test
    fun `importing a non-MP2K ROM marks it not detected`() {
        val result = importRom(fakeRom(withPattern = false))
        assertTrue(result is ImportResult.Added)
        val entry = (result as ImportResult.Added).entry
        assertFalse(entry.mp2kDetected)
        assertNull(store.loadPreset(entry.sha).mp2kHookAddress)
    }

    @Test
    fun `the library list reads the mark from the preset`() {
        val result = importRom(fakeRom(withPattern = true))
        val entry = (result as ImportResult.Added).entry
        val listed = repository.listGames()
        assertEquals(1, listed.size)
        assertEquals(entry.sha, listed[0].sha)
        assertTrue(listed[0].mp2kDetected)
    }

    @Test
    fun `re-import keeps the user's switch choice`() {
        val first = importRom(fakeRom(withPattern = true))
        val entry = (first as ImportResult.Added).entry
        store.savePreset(entry.sha, store.loadPreset(entry.sha).copy(mp2kHleEnabled = true))
        val second = importRom(fakeRom(withPattern = true))
        assertTrue(second is ImportResult.Added)
        val preset = store.loadPreset(entry.sha)
        assertEquals(0x03003E3CL, preset.mp2kHookAddress)
        assertEquals(true, preset.mp2kHleEnabled)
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

    private fun storeSource(): String = sourceFile(
        "Store.kt.txt",
        "src/main/java/app/atomic/Store.kt",
        "app/src/main/java/app/atomic/Store.kt",
    ).readText()

    private fun librarySource(): String = sourceFile(
        "Library.kt.txt",
        "src/main/java/app/atomic/Library.kt",
        "app/src/main/java/app/atomic/Library.kt",
    ).readText()

    private fun bridgeSource(): String = sourceFile(
        "Bridge.kt.txt",
        "src/main/java/app/atomic/Bridge.kt",
        "app/src/main/java/app/atomic/Bridge.kt",
    ).readText()

    private fun bridgeCppSource(): String = sourceFile(
        "bridge.cpp.txt",
        "bridge/jni/bridge.cpp",
        "src/bridge/jni/bridge.cpp",
    ).readText()

    private fun playerSession(): String = sourceFile(
        "PlayerSession.kt.txt",
        "src/main/java/app/atomic/PlayerSession.kt",
        "app/src/main/java/app/atomic/PlayerSession.kt",
    ).readText()

    private fun gameScreen(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    private fun pauseMenuSource(): String = sourceFile(
        "PauseMenu.kt",
        "src/main/java/app/atomic/PauseMenu.kt",
        "app/src/main/java/app/atomic/PauseMenu.kt",
    ).readText()

    private fun settingsSource(): String = sourceFile(
        "Settings.kt.txt",
        "src/main/java/app/atomic/Settings.kt",
        "app/src/main/java/app/atomic/Settings.kt",
    ).readText()

    private fun workflowSource(): String = sourceFile(
        "android.yml.txt",
        ".github/workflows/android.yml",
        "src/.github/workflows/android.yml",
    ).readText()

    @Test
    fun `preset carries the MP2K fields in JSON both ways`() {
        val text = storeSource()
        assertTrue(text.contains("val mp2kHookAddress: Long? = null"))
        assertTrue(text.contains("val mp2kHleEnabled: Boolean? = null"))
        assertTrue(text.contains("preset.mp2kHookAddress?.let { parts +="))
        assertTrue(text.contains("preset.mp2kHleEnabled?.let { parts +="))
        assertTrue(text.contains("numberValue(json, \"mp2kHookAddress\")"))
        assertTrue(text.contains("booleanValue(json, \"mp2kHleEnabled\")"))
    }

    @Test
    fun `import detects once and stores the hook in the preset`() {
        val text = librarySource()
        assertTrue(text.contains("detectMp2kHookAddress(bytes)"))
        // Alpha.56: the same preset save also preserves the
        // filename stem — the detection save is unchanged, only
        // extended with sourceName. Alpha.60: it also preserves
        // the inner .gba name, for the cover matcher's second stem.
        assertTrue(text.contains("preset.copy(mp2kHookAddress = mp2kHookAddress, sourceName = fileName, innerName = innerName)"))
        assertTrue(text.contains("mp2kDetected = mp2kHookAddress != null"))
        assertTrue(text.contains("val mp2kDetected: Boolean = false"))
    }

    @Test
    fun `tile mark appears only on detected games`() {
        val text = librarySource()
        assertTrue(text.contains("if (game.mp2kDetected)"))
        val mark = text.indexOf("if (game.mp2kDetected)")
        // Alpha.60: the mark is a tiny music note now, not the
        // 8 dp dot — same detected-only condition. Alpha.67:
        // the note is 24sp next to the game name, not on the art.
        // Alpha.68: it is a drawn pixel note, not the text ♪.
        // Alpha.69: redrawn at 16dp with a slimmer stem.
        val block = text.substring(mark, minOf(mark + 300, text.length))
        assertTrue("no pixel note inside the detected-only mark", block.contains("PixelMusicNote("))
        assertTrue(block.contains("size = 16.dp"))
        assertTrue("no text glyph in the tile mark", !block.contains("\"♪\""))
        assertTrue("the 8 dp dot is gone", text.indexOf(".size(8.dp)", mark) == -1)
        // Alpha.56: entryForFile reads the preset once into a
        // local (it also reads sourceName now) — the mark still
        // reads the detection from the preset, never a re-scan.
        assertTrue(text.contains("val preset = store.loadPreset(sha)"))
        assertTrue(text.contains("mp2kDetected = preset.mp2kHookAddress != null"))
    }

    @Test
    fun `bridge declares the three MP2K natives`() {
        val text = bridgeSource()
        assertTrue(text.contains("external fun nativeMp2kAvailable(): Boolean"))
        assertTrue(text.contains("external fun nativeSetMp2kHook(address: Long)"))
        assertTrue(text.contains("external fun nativeSetMp2kEnabled(enabled: Boolean)"))
    }

    @Test
    fun `bridge cpp defines the three JNI functions on the fork API`() {
        val text = bridgeCppSource()
        assertTrue(text.contains("Java_app_atomic_Bridge_nativeMp2kAvailable"))
        assertTrue(text.contains("Java_app_atomic_Bridge_nativeSetMp2kHook"))
        assertTrue(text.contains("Java_app_atomic_Bridge_nativeSetMp2kEnabled"))
        assertTrue(text.contains("atomic_mp2k_available()"))
        assertTrue(text.contains("atomic_mp2k_set_hook("))
        assertTrue(text.contains("atomic_mp2k_set_enabled("))
    }

    @Test
    fun `session applies hook then switch after load and before the first frame`() {
        val text = playerSession()
        val call = text.indexOf("applyMp2kHle()")
        assertTrue("no applyMp2kHle call in PlayerSession.kt", call >= 0)
        val load = text.indexOf("Bridge.nativeLoadGame(gameFile.absolutePath)")
        assertTrue("nativeLoadGame call not found", load >= 0)
        val audio = text.indexOf("startAudio(avInfo, gen)", call)
        assertTrue("startAudio call not found after the MP2K call", audio > call)
        assertTrue("MP2K is applied before the game is loaded, not after", call > load)
        val hook = text.indexOf("Bridge.nativeSetMp2kHook(mp2kHookAddressOrDisabled(preset.mp2kHookAddress))", call)
        assertTrue("hook is not installed from the stored preset", hook > call)
        val enabled = text.indexOf("Bridge.nativeSetMp2kEnabled(mp2kHleEnabled(preset.mp2kHleEnabled))", hook)
        assertTrue("switch is not applied after the hook", enabled > hook)
    }

    @Test
    fun `pause-menu switch saves the choice and applies it live`() {
        val text = playerSession()
        assertTrue(text.contains("fun setMp2kHleEnabled(enabled: Boolean)"))
        assertTrue(text.contains("preset.copy(mp2kHleEnabled = enabled)"))
        assertTrue(text.contains("Bridge.nativeSetMp2kEnabled(enabled)"))
    }

    @Test
    fun `pause menu shows the switch only for detected games`() {
        val text = gameScreen()
        // Alpha.63: the switch is a proper pause-menu row now — the
        // detected-only gate is the action list the loop iterates.
        // Alpha.68: the switch lives on the More page, and the gate
        // is that page's list.
        val gate = text.indexOf("for (action in pauseMenuPageActions(PauseMenuPage.MORE, mp2kHookAddress != null))")
        assertTrue("no detected-only gate in GameScreen.kt", gate >= 0)
        assertTrue(text.contains("PauseMenuAction.MP2K_MIX -> {"))
        assertTrue(text.contains("session.setMp2kHleEnabled(mp2kHleEnabled)"))
        val menu = pauseMenuSource()
        assertTrue(menu.contains("\"♪ Cleaner music mix: On\""))
        assertTrue(menu.contains("\"♪ Cleaner music mix: Off\""))
        assertFalse(
            "a global MP2K toggle — the switch is per game only",
            text.contains("mp2kHleEnabled = it") && text.contains("settings.mp2k"),
        )
    }

    @Test
    fun `core pin is the OAM fork tip in both places`() {
        // Alpha.63 tip (branch atomic/alpha63-oam, 2026-11-21):
        // the OAM export — atomic_oam_* (raw OAM snapshot,
        // winning-sprite-index plane, per-scanline generations)
        // for the affine-sprite 2x pass. The old pins must be
        // gone from both places either way.
        val pin = "6ce6b0bc9c9c33fc024cbdbfbcbb9db139c028e8"
        val settings = settingsSource()
        assertTrue(settings.contains("const val CORE_PIN = \"$pin\""))
        assertFalse(settings.contains("ba72ce1f5497fc9ecb605514208ffff136fffeda"))
        assertFalse(settings.contains("f705b5d69e88116326124ead0fa6bd2ecbd2aa41"))
        assertFalse(settings.contains("20924c492c03ca03b72c6765fe53fa1cb8189972"))
        val workflow = workflowSource()
        assertTrue(workflow.contains("CORE_PIN: $pin"))
        assertFalse(workflow.contains("ba72ce1f5497fc9ecb605514208ffff136fffeda"))
        assertFalse(workflow.contains("f705b5d69e88116326124ead0fa6bd2ecbd2aa41"))
        assertFalse(workflow.contains("20924c492c03ca03b72c6765fe53fa1cb8189972"))
    }
}
