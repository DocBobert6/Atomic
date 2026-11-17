package app.atomic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — pure JVM unit tests: ROM header validation (against a
// synthetic header built from the independent standard checksum
// formula), zip extraction, and the importStream paths. No
// Robolectric, no Android classes, no native code.
// SPDX-License-Identifier: GPL-3.0-or-later
class LibraryImportTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-import-test").toFile()
        store = AtomicStore(tempDir)
        repository = LibraryRepository(store)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    /** A synthetic valid GBA header. The checksum is computed by the
     *  STANDARD formula (-(0x19 + sum of 0xA0..0xBC)) mod 256,
     *  independently of RomHeader.headerChecksum, so the test checks
     *  the code against the spec — not against itself. */
    private fun validHeader(title: String = "GOLDEN SUN"): ByteArray {
        val h = ByteArray(RomHeader.HEADER_SIZE)
        h[0] = 0x2E
        h[1] = 0x00
        h[2] = 0x00
        h[3] = 0xEA.toByte()
        RomHeader.NINTENDO_LOGO_PREFIX.copyInto(h, 0x04)
        title.toByteArray(Charsets.US_ASCII).copyInto(h, RomHeader.TITLE_OFFSET)
        "AGSE".toByteArray(Charsets.US_ASCII).copyInto(h, 0xAC)
        "01".toByteArray(Charsets.US_ASCII).copyInto(h, 0xB0)
        h[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        var sum = 0x19
        for (i in RomHeader.TITLE_OFFSET..0xBC) sum += h[i].toInt() and 0xFF
        h[RomHeader.CHECKSUM_OFFSET] = (-sum and 0xFF).toByte()
        return h
    }

    /** A fake ROM: a valid header plus filler body. */
    private fun fakeRom(title: String = "GOLDEN SUN"): ByteArray {
        val header = validHeader(title)
        val body = ByteArray(1024) { (it and 0xFF).toByte() }
        return header + body
    }

    private fun zipWith(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // -- Header validation ----------------------------------------------

    @Test
    fun `synthetic valid header validates and parses its title`() {
        val header = validHeader()
        assertTrue(RomHeader.isValid(header))
        assertEquals("GOLDEN SUN", RomHeader.parseTitle(header))
    }

    @Test
    fun `headerChecksum matches the independent standard formula`() {
        val header = validHeader()
        var sum = 0x19
        for (i in RomHeader.TITLE_OFFSET..0xBC) sum += header[i].toInt() and 0xFF
        assertEquals((-sum and 0xFF).toByte(), RomHeader.headerChecksum(header))
    }

    @Test
    fun `corrupt logo byte is rejected`() {
        val header = validHeader().also { it[0x04] = (it[0x04].toInt() xor 0x01).toByte() }
        assertTrue(!RomHeader.isValid(header))
        assertNull(RomHeader.parseTitle(header))
    }

    @Test
    fun `wrong fixed byte is rejected`() {
        val header = validHeader().also { it[RomHeader.FIXED_BYTE_OFFSET] = 0x00 }
        assertTrue(!RomHeader.isValid(header))
    }

    @Test
    fun `wrong checksum is rejected`() {
        val header = validHeader().also {
            it[RomHeader.CHECKSUM_OFFSET] = (it[RomHeader.CHECKSUM_OFFSET].toInt() xor 0x01).toByte()
        }
        assertTrue(!RomHeader.isValid(header))
    }

    @Test
    fun `short and zeroed headers are rejected`() {
        assertTrue(!RomHeader.isValid(validHeader().copyOf(100)))
        assertTrue(!RomHeader.isValid(ByteArray(RomHeader.HEADER_SIZE)))
    }

    // -- Single-file import ----------------------------------------------

    @Test
    fun `valid gba imports and lists with its title`() {
        val rom = fakeRom()
        val result = repository.importStream("Golden Sun.gba") { ByteArrayInputStream(rom) }
        val added = result as ImportResult.Added
        assertEquals("GOLDEN SUN", added.entry.title)
        assertEquals("Golden Sun.gba", added.entry.fileName)
        assertTrue(File(store.gamesDir, "Golden Sun.gba").exists())
        val games = repository.listGames()
        assertEquals(1, games.size)
        assertEquals("GOLDEN SUN", games[0].title)
    }

    @Test
    fun `non-gba bytes are rejected as bad header`() {
        val result = repository.importStream("notes.gba") {
            ByteArrayInputStream(ByteArray(4096) { 0x41 })
        }
        assertEquals(
            ImportResult.Rejected(ImportFailure.BAD_HEADER),
            result,
        )
        assertTrue(repository.listGames().isEmpty())
    }

    @Test
    fun `tiny file is rejected as too small`() {
        val result = repository.importStream("tiny.gba") {
            ByteArrayInputStream(ByteArray(64))
        }
        assertEquals(
            ImportResult.Rejected(ImportFailure.TOO_SMALL),
            result,
        )
    }

    @Test
    fun `null stream is rejected as stream unavailable`() {
        val result = repository.importStream("game.gba") { null }
        assertEquals(
            ImportResult.Rejected(ImportFailure.STREAM_UNAVAILABLE),
            result,
        )
    }

    @Test
    fun `uppercase GBa extension imports`() {
        val result = repository.importStream("GAME.GBA") {
            ByteArrayInputStream(fakeRom())
        }
        assertTrue(result is ImportResult.Added)
    }

    @Test
    fun `re-import replaces the copy instead of duplicating`() {
        val rom = fakeRom()
        repository.importStream("Golden Sun.gba") { ByteArrayInputStream(rom) }
        repository.importStream("Golden Sun.gba") { ByteArrayInputStream(rom) }
        assertEquals(1, repository.listGames().size)
    }

    // -- Zip import ---------------------------------------------------------

    @Test
    fun `zip holding a gba imports the inner rom`() {
        val zip = zipWith("Golden Sun.gba" to fakeRom())
        val result = repository.importStream("golden-sun.zip") {
            ByteArrayInputStream(zip)
        }
        val added = result as ImportResult.Added
        assertEquals("GOLDEN SUN", added.entry.title)
        // The stored copy takes the ROM title's name, not the zip's.
        assertEquals("GOLDEN SUN.gba", added.entry.fileName)
        assertEquals(1, repository.listGames().size)
    }

    @Test
    fun `zip with a non-gba entry first still finds the gba`() {
        val zip = zipWith(
            "readme.txt" to "hello".toByteArray(Charsets.US_ASCII),
            "subdir/" to ByteArray(0),
            "game.gba" to fakeRom("POKEMON FIRE"),
        )
        val result = repository.importStream("bundle.zip") {
            ByteArrayInputStream(zip)
        }
        assertTrue(result is ImportResult.Added)
        assertEquals("POKEMON FIRE", (result as ImportResult.Added).entry.title)
    }

    @Test
    fun `zip with no gba is rejected as empty zip`() {
        val zip = zipWith("readme.txt" to "hello".toByteArray(Charsets.US_ASCII))
        val result = repository.importStream("bundle.zip") {
            ByteArrayInputStream(zip)
        }
        assertEquals(
            ImportResult.Rejected(ImportFailure.EMPTY_ZIP),
            result,
        )
        assertTrue(repository.listGames().isEmpty())
    }

    // -- Folder result summary ---------------------------------------------

    @Test
    fun `folder summary covers every outcome`() {
        assertEquals(
            FolderSummary.ADDED_ALL,
            FolderImportResult(added = 3, examined = 3).summary(),
        )
        assertEquals(
            FolderSummary.ADDED_SOME,
            FolderImportResult(added = 2, examined = 3).summary(),
        )
        assertEquals(
            FolderSummary.NONE_FOUND,
            FolderImportResult(added = 0, examined = 0).summary(),
        )
        assertEquals(
            FolderSummary.NONE_ADDED,
            FolderImportResult(added = 0, examined = 2).summary(),
        )
        assertEquals(
            FolderSummary.UNREADABLE,
            FolderImportResult(added = 0, examined = 0, unreadable = true).summary(),
        )
    }
}
