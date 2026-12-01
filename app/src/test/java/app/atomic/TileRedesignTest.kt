package app.atomic

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// Alpha.64 — the tile redesign: the full name (rename > cover-art
// title > filename stem > header title, two lines, smaller font
// for long names), Rename in the hold menu (keyed by SHA, survives
// re-import, empty clears), and the blurred wash behind the art
// (generated once, cached, never per frame; no-art tiles keep the
// charcoal fallback). The Compose behaviour itself is CI-gated;
// the device gate is Robert's (full names on his library, rename
// a game, blurred wash behind the covers, scrolling stays smooth).
// SPDX-License-Identifier: GPL-3.0-or-later
class TileRedesignTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-tile64-test").toFile()
        store = AtomicStore(tempDir)
        repository = LibraryRepository(store)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // -- name resolution -------------------------------------------------

    @Test
    fun `custom name wins over everything`() {
        assertEquals(
            "My Sapphire",
            resolveDisplayName("My Sapphire", "Pokémon Sapphire Version", "Pokemon Sapphire", null, "POKEMON SAPP"),
        )
    }

    @Test
    fun `blank custom name falls through to the index title`() {
        assertEquals(
            "Pokémon Sapphire Version",
            resolveDisplayName("   ", "Pokémon Sapphire Version", "Pokemon Sapphire", null, "POKEMON SAPP"),
        )
    }

    @Test
    fun `index title wins over the stem`() {
        assertEquals(
            "Pokémon Sapphire Version",
            resolveDisplayName("", "Pokémon Sapphire Version", "Pokemon Sapphire", null, "POKEMON SAPP"),
        )
    }

    @Test
    fun `blank index title falls through to the stem`() {
        assertEquals(
            "Top Gear Rally",
            resolveDisplayName("", "  ", "Top Gear Rally", null, "TGRALLY"),
        )
    }

    @Test
    fun `outer stem wins over the inner stem`() {
        assertEquals(
            "Madden NFL 07",
            resolveDisplayName("", null, "Madden NFL 07", "Madden NFL 07 (USA)", "MADDEN 07"),
        )
    }

    @Test
    fun `blank outer stem falls through to the inner stem`() {
        assertEquals(
            "Nicktoons Unite!",
            resolveDisplayName("", null, "  ", "Nicktoons Unite!", "NICKTOONSUNI"),
        )
    }

    @Test
    fun `inner stem wins over the header title`() {
        assertEquals(
            "Nicktoons Unite!",
            resolveDisplayName("", null, "", "Nicktoons Unite!", "NICKTOONSUNI"),
        )
    }

    @Test
    fun `header title is the last resort`() {
        assertEquals(
            "WARIOLANDE",
            resolveDisplayName("", null, "", null, "WARIOLANDE"),
        )
    }

    @Test
    fun `custom name is trimmed`() {
        assertEquals(
            "My Game",
            resolveDisplayName("  My Game  ", null, "stem", null, "HEADER"),
        )
    }

    // -- index title -----------------------------------------------------

    @Test
    fun `index title strips the png suffix`() {
        assertEquals("Pokémon Sapphire Version", indexTitleForFile("Pokémon Sapphire Version.png"))
    }

    @Test
    fun `index title is null without a match`() {
        assertNull(indexTitleForFile(null))
        assertNull(indexTitleForFile(""))
        assertNull(indexTitleForFile("   "))
    }

    // -- font size -------------------------------------------------------

    @Test
    fun `short names stay 15sp and long names drop to 13sp`() {
        assertEquals(15, tileNameFontSizeSp("Pokémon Sapphire Version"))
        assertEquals(15, tileNameFontSizeSp("a".repeat(28)))
        assertEquals(13, tileNameFontSizeSp("a".repeat(29)))
        assertEquals(13, tileNameFontSizeSp("The Lord of the Rings: The Return of the King"))
    }

    // -- preset round-trip ------------------------------------------------

    @Test
    fun `custom name round-trips through preset json`() {
        val preset = GamePreset(customName = "My Sapphire")
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"customName\":\"My Sapphire\""))
        assertEquals("My Sapphire", PresetStore.fromJson(json).customName)
    }

    @Test
    fun `empty custom name is omitted from preset json`() {
        val json = PresetStore.toJson(GamePreset())
        assertFalse(json.contains("customName"))
        assertEquals("", PresetStore.fromJson(json).customName)
    }

    @Test
    fun `old preset json without customName still parses`() {
        assertEquals("", PresetStore.fromJson("{\"sourceName\":\"Golden Sun (USA).gba\"}").customName)
    }

    // -- rename ------------------------------------------------------------

    /** A valid GBA header with a chosen title (LibraryImportTest's
     *  fixture, checksum by the standard formula, not the code's
     *  own — so the test checks the code against the spec). */
    private fun validHeader(title: String = "GOLDEN SUN"): ByteArray {
        val h = ByteArray(RomHeader.HEADER_SIZE)
        h[0] = 0x2E
        h[1] = 0x00
        h[2] = 0x00
        h[3] = 0xEA.toByte()
        RomHeader.NINTENDO_LOGO.copyInto(h, 0x04)
        title.toByteArray(Charsets.US_ASCII).copyInto(h, RomHeader.TITLE_OFFSET)
        "AGSE".toByteArray(Charsets.US_ASCII).copyInto(h, 0xAC)
        "01".toByteArray(Charsets.US_ASCII).copyInto(h, 0xB0)
        h[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        var sum = 0x19
        for (i in RomHeader.TITLE_OFFSET..0xBC) sum += h[i].toInt() and 0xFF
        h[RomHeader.CHECKSUM_OFFSET] = (-sum and 0xFF).toByte()
        return h
    }

    private fun fakeRom(title: String = "GOLDEN SUN"): ByteArray {
        val header = validHeader(title)
        val body = ByteArray(1024) { (it and 0xFF).toByte() }
        return header + body
    }

    private fun importRom(bytes: ByteArray, name: String = "Golden Sun (USA).gba"): GameEntry {
        val result = repository.importStream(name) { ByteArrayInputStream(bytes) }
        assertTrue(result is ImportResult.Added)
        return (result as ImportResult.Added).entry
    }

    @Test
    fun `rename stores the name and listGames reads it back`() {
        val entry = importRom(fakeRom())
        assertTrue(repository.rename(entry, "My Golden Sun"))
        val listed = repository.listGames().single()
        assertEquals("My Golden Sun", listed.customName)
        assertEquals(
            "My Golden Sun",
            resolveDisplayName(listed.customName, "Golden Sun", "Golden Sun", null, listed.title),
        )
    }

    @Test
    fun `rename trims and an empty save clears it`() {
        val entry = importRom(fakeRom())
        assertTrue(repository.rename(entry, "  My Golden Sun  "))
        assertEquals("My Golden Sun", repository.listGames().single().customName)
        assertTrue(repository.rename(entry, "   "))
        assertEquals("", repository.listGames().single().customName)
    }

    @Test
    fun `rename survives a re-import of the same rom`() {
        val rom = fakeRom()
        val entry = importRom(rom)
        assertTrue(repository.rename(entry, "My Golden Sun"))
        val reimported = importRom(rom)
        assertEquals("My Golden Sun", reimported.customName)
        assertEquals("My Golden Sun", repository.listGames().single().customName)
    }

    // -- index titles ------------------------------------------------------

    private fun coverRepo() = CoverRepository(
        root = tempDir,
        bundledIndex = listOf("Golden Sun.png", "Pokemon Sapphire Version.png"),
        bundledIndexDate = "2026-11-19",
        httpGet = { _, _ -> HttpFetchResult(null, null, "no network in test") },
        indexBudgetMs = 5_000,
        artBudgetMs = 5_000,
        decode = { bytes -> isPngOrJpeg(bytes) },
        reencodePng512 = { bytes -> if (isPngOrJpeg(bytes)) bytes else null },
    )

    @Test
    fun `index titles come from the same matcher as the art`() = runBlocking {
        val repo = coverRepo()
        repo.setGames(
            listOf(
                CoverGame(sha = "g1", stem = "Golden Sun", headerTitle = "GOLDEN SUN"),
                CoverGame(sha = "g2", stem = "Pokemon Sapphire", headerTitle = "POKEMON SAPP"),
                CoverGame(sha = "g3", stem = "Some Homebrew", headerTitle = "HOMEBREW"),
            ),
        )
        assertEquals("Golden Sun", repo.indexTitles.value["g1"])
        assertEquals("Pokemon Sapphire Version", repo.indexTitles.value["g2"])
        assertNull(repo.indexTitles.value["g3"])
        repo.close()
    }

    @Test
    fun `index titles drop a game that leaves the list`() = runBlocking {
        val repo = coverRepo()
        repo.setGames(listOf(CoverGame(sha = "g1", stem = "Golden Sun", headerTitle = "GOLDEN SUN")))
        assertEquals("Golden Sun", repo.indexTitles.value["g1"])
        repo.setGames(emptyList())
        assertTrue(repo.indexTitles.value.isEmpty())
        repo.close()
    }

    // -- blur file ---------------------------------------------------------

    @Test
    fun `blur file lives under cover-blurs keyed by sha`() {
        val expected = File(File(tempDir, "cover-blurs"), "abc.png")
        assertEquals(expected, store.blurFile("abc"))
        assertEquals(expected, coverBlurFile(tempDir, "abc"))
    }

    // -- wiring pins -------------------------------------------------------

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
    fun `tile name resolves through the full order on two lines`() {
        val src = source("Library.kt")
        assertTrue(src.contains("resolveDisplayName(game.customName, indexTitle, stem, innerStem, game.title)"))
        val at = src.indexOf("resolveDisplayName(game.customName, indexTitle, stem, innerStem, game.title)")
        assertTrue(at >= 0)
        // The name Text below the art: two lines, the size rule.
        val nameText = src.indexOf("tileNameFontSizeSp(displayName).sp", at)
        assertTrue("name Text does not use the size rule", nameText > at)
        val block = src.substring(nameText, minOf(nameText + 200, src.length))
        assertTrue(block.contains("maxLines = 2"))
    }

    @Test
    fun `hold menu has Rename and the dialog exists`() {
        val src = source("Library.kt")
        assertTrue(src.contains("\"Rename\""))
        assertTrue(src.contains("RenameGameDialog("))
        assertTrue(src.contains("OutlinedTextField("))
        // The dialog is wired from the tray: the screen passes the
        // rename callback down.
        assertTrue(src.contains("onRename = { entry ->"))
        // The rename persists through the repository, not the UI.
        assertTrue(src.contains("repository.rename(entry, name)"))
    }

    @Test
    fun `blurred wash is generated once and drawn cropped behind the art`() {
        val src = source("Library.kt")
        assertTrue(src.contains("generateBlurredCover(cover, blurFile)"))
        assertTrue(src.contains("contentScale = ContentScale.Crop"))
        // The wash is drawn before the sharp art (Fit) in the same Box.
        val wash = src.indexOf("contentScale = ContentScale.Crop")
        val sharp = src.indexOf("contentScale = ContentScale.Fit", wash)
        assertTrue("wash not drawn before the sharp art", wash in 0 until sharp)
        // Freshness: a wash older than its cover regenerates.
        assertTrue(src.contains("cover.lastModified() <= blurFile.lastModified()"))
    }

    @Test
    fun `blur generation is a downscale plus darken, written atomically`() {
        val src = source("CoverBitmaps.kt")
        assertTrue(src.contains("fun generateBlurredCover("))
        assertTrue(src.contains("Bitmap.createScaledBitmap(src, 24, 16, true)"))
        assertTrue(src.contains("Bitmap.createScaledBitmap(tiny, 216, 144, true)"))
        assertTrue(src.contains("drawColor(0x73000000)"))
        assertTrue(src.contains("writeFileAtomically(blurFile, out.toByteArray())"))
    }

    @Test
    fun `cover changes delete the wash so it regenerates`() {
        val src = source("CoverRepository.kt")
        assertTrue(src.contains("val indexTitles: StateFlow<Map<String, String>>"))
        assertTrue(src.contains("refreshMatchedTitles()"))
        // setCustomCover, removeCustomCover, and the LRU eviction
        // each drop the wash for the sha they touch.
        assertEquals(3, src.split("coverBlurFile(root, sha).delete()").size - 1)
    }

    @Test
    fun `pause header shows the same full name as the tile`() {
        val src = source("GameScreen.kt")
        assertTrue(src.contains("val pauseDisplayName = resolveDisplayName("))
        val at = src.indexOf("val pauseDisplayName = resolveDisplayName(")
        assertTrue(at >= 0)
        // The Paused header Text uses it, not entry.title.
        val header = src.indexOf("pauseDisplayName,", at)
        assertTrue("pause header does not use the resolved name", header > at)
        // MainActivity passes the repository the header reads from.
        val main = source("MainActivity.kt")
        assertTrue(main.contains("coverRepository = coverRepository,"))
    }

    @Test
    fun `glyph is a pixel note at 16dp in the tile next to the name in alpha 69`() {
        // Alpha.67 rework (Robert 2026-11-30): the note is 24sp
        // in the tile next to the game name — NOT 16sp on the art.
        // Alpha.68: it is a drawn pixel note, not the text ♪.
        // Alpha.69: redrawn at 16dp with a slimmer stem — Robert
        // found the 24dp note too large and thick.
        val src = source("Library.kt")
        val nameAt = src.indexOf("tileNameFontSizeSp(displayName).sp")
        assertTrue(nameAt >= 0)
        val mark = src.indexOf("if (game.mp2kDetected)")
        assertTrue(mark >= 0)
        assertTrue(mark > nameAt)
        val block = src.substring(mark, minOf(mark + 300, src.length))
        assertTrue(block.contains("PixelMusicNote("))
        assertTrue(block.contains("size = 16.dp"))
        assertTrue(!block.contains("\"♪\""))
        assertTrue(!block.contains("fontSize = 24.sp"))
        assertTrue(!block.contains("16.sp"))
    }
}
