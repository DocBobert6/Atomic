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

// Atomic — pure JVM unit tests: ROM header validation, zip
// extraction, and the importStream paths. No Robolectric, no
// Android classes, no native code.
//
// The header fixtures use the REAL GBA logo (see Library.kt).
// KIRBY_HEADER below is Kirby & The Amazing Mirror's actual
// 192-byte header, exactly as the alpha.4 header-bytes trace
// printed it from Robert's device — never a header built from
// the code's own constants. That mistake (alpha.1-alpha.4) is
// what let the wrong DMG logo pass its own test while rejecting
// every real ROM.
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

    /** A valid GBA header with a chosen title. The logo comes from
     *  RomHeader.NINTENDO_LOGO — the real GBA logo, proven by the
     *  alpha.4 device trace and by mGBA's own LOGO_CRC32. The
     *  checksum is computed by the STANDARD formula
     *  (-(0x19 + sum of 0xA0..0xBC)) mod 256, independently of
     *  RomHeader.headerChecksum, so the test checks the code
     *  against the spec — not against itself. */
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

    /** Kirby & The Amazing Mirror (USA) — its REAL 192-byte header,
     *  exactly as the alpha.4 header-bytes trace printed it from
     *  Robert's device (entry 2E 00 00 EA, the real GBA logo,
     *  title "AGB KIRBY AM", game code B8KE, maker 01, fixed 0x96,
     *  checksum 0xCD). Alpha.1-alpha.4 rejected this header as
     *  BAD_HEADER because they checked the DMG logo instead. */
    private val KIRBY_HEADER = byteArrayOf(
        0x2E, 0x00, 0x00, 0xEA.toByte(), 0x24, 0xFF.toByte(), 0xAE.toByte(), 0x51,
        0x69, 0x9A.toByte(), 0xA2.toByte(), 0x21, 0x3D, 0x84.toByte(), 0x82.toByte(), 0x0A,
        0x84.toByte(), 0xE4.toByte(), 0x09, 0xAD.toByte(), 0x11, 0x24, 0x8B.toByte(), 0x98.toByte(),
        0xC0.toByte(), 0x81.toByte(), 0x7F, 0x21, 0xA3.toByte(), 0x52, 0xBE.toByte(), 0x19,
        0x93.toByte(), 0x09, 0xCE.toByte(), 0x20, 0x10, 0x46, 0x4A, 0x4A,
        0xF8.toByte(), 0x27, 0x31, 0xEC.toByte(), 0x58, 0xC7.toByte(), 0xE8.toByte(), 0x33,
        0x82.toByte(), 0xE3.toByte(), 0xCE.toByte(), 0xBF.toByte(), 0x85.toByte(), 0xF4.toByte(), 0xDF.toByte(), 0x94.toByte(),
        0xCE.toByte(), 0x4B, 0x09, 0xC1.toByte(), 0x94.toByte(), 0x56, 0x8A.toByte(), 0xC0.toByte(),
        0x13, 0x72, 0xA7.toByte(), 0xFC.toByte(), 0x9F.toByte(), 0x84.toByte(), 0x4D, 0x73,
        0xA3.toByte(), 0xCA.toByte(), 0x9A.toByte(), 0x61, 0x58, 0x97.toByte(), 0xA3.toByte(), 0x27,
        0xFC.toByte(), 0x03, 0x98.toByte(), 0x76, 0x23, 0x1D, 0xC7.toByte(), 0x61,
        0x03, 0x04, 0xAE.toByte(), 0x56, 0xBF.toByte(), 0x38, 0x84.toByte(), 0x00,
        0x40, 0xA7.toByte(), 0x0E, 0xFD.toByte(), 0xFF.toByte(), 0x52, 0xFE.toByte(), 0x03,
        0x6F, 0x95.toByte(), 0x30, 0xF1.toByte(), 0x97.toByte(), 0xFB.toByte(), 0xC0.toByte(), 0x85.toByte(),
        0x60, 0xD6.toByte(), 0x80.toByte(), 0x25, 0xA9.toByte(), 0x63, 0xBE.toByte(), 0x03,
        0x01, 0x4E, 0x38, 0xE2.toByte(), 0xF9.toByte(), 0xA2.toByte(), 0x34, 0xFF.toByte(),
        0xBB.toByte(), 0x3E, 0x03, 0x44, 0x78, 0x00, 0x90.toByte(), 0xCB.toByte(),
        0x88.toByte(), 0x11, 0x3A, 0x94.toByte(), 0x65, 0xC0.toByte(), 0x7C, 0x63,
        0x87.toByte(), 0xF0.toByte(), 0x3C, 0xAF.toByte(), 0xD6.toByte(), 0x25, 0xE4.toByte(), 0x8B.toByte(),
        0x38, 0x0A, 0xAC.toByte(), 0x72, 0x21, 0xD4.toByte(), 0xF8.toByte(), 0x07,
        0x41, 0x47, 0x42, 0x20, 0x4B, 0x49, 0x52, 0x42,
        0x59, 0x20, 0x41, 0x4D, 0x42, 0x38, 0x4B, 0x45,
        0x30, 0x31, 0x96.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0xCD.toByte(), 0x00, 0x00,
    )

    /** The OLD (wrong) logo: the original Game Boy (DMG) logo's
     *  48-byte prefix, which alpha.1-alpha.4 checked. A header
     *  carrying it at 0x04 must now FAIL. */
    private val DMG_LOGO_PREFIX = byteArrayOf(
        0xCE.toByte(), 0xED.toByte(), 0x66, 0x66, 0xCC.toByte(), 0x0D, 0x00, 0x0B,
        0x03, 0x73, 0x00, 0x83.toByte(), 0x00, 0x0C, 0x00, 0x0D,
        0x00, 0x08, 0x11, 0x1F, 0x88.toByte(), 0x89.toByte(), 0x00, 0x0E,
        0xDC.toByte(), 0xCC.toByte(), 0x6E, 0xE6.toByte(), 0xDD.toByte(), 0xDD.toByte(), 0xD9.toByte(), 0x99.toByte(),
        0xBB.toByte(), 0xBB.toByte(), 0x67, 0x63, 0x6E, 0x0E, 0xEC.toByte(), 0xCC.toByte(),
        0xDD.toByte(), 0xDC.toByte(), 0x99.toByte(), 0x9F.toByte(), 0xBB.toByte(), 0xB9.toByte(), 0x33, 0x3E,
    )

    // -- Header validation ----------------------------------------------

    @Test
    fun `synthetic valid header validates and parses its title`() {
        val header = validHeader()
        assertTrue(RomHeader.isValid(header))
        assertEquals("GOLDEN SUN", RomHeader.parseTitle(header))
    }

    @Test
    fun `real Kirby header from the device trace validates and parses its title`() {
        val header = KIRBY_HEADER.copyOf()
        assertTrue(RomHeader.isValid(header))
        assertEquals("AGB KIRBY AM", RomHeader.parseTitle(header))
        // The fixture is the trace's bytes, not the code's own
        // constants: the stored checksum is the trace's 0xCD, and
        // the computed checksum must equal it.
        assertEquals(0xCD.toByte(), header[RomHeader.CHECKSUM_OFFSET])
        assertEquals(header[RomHeader.CHECKSUM_OFFSET], RomHeader.headerChecksum(header))
        assertTrue(header.copyOfRange(0x04, 0xA0).contentEquals(RomHeader.NINTENDO_LOGO))
    }

    @Test
    fun `header with the old DMG logo is rejected`() {
        val header = KIRBY_HEADER.copyOf()
        DMG_LOGO_PREFIX.copyInto(header, 0x04)
        assertTrue(!RomHeader.isValid(header))
        assertNull(RomHeader.parseTitle(header))
    }

    @Test
    fun `real Kirby rom imports with its title`() {
        val rom = KIRBY_HEADER + ByteArray(1024)
        val result = repository.importStream("Kirby & The Amazing Mirror (USA).gba") {
            ByteArrayInputStream(rom)
        }
        val added = result as ImportResult.Added
        assertEquals("AGB KIRBY AM", added.entry.title)
        assertEquals(1, repository.listGames().size)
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

    // -- BAD_HEADER diagnosis ------------------------------------------

    @Test
    fun `diagnose on a valid header reports every check OK`() {
        val d = RomHeader.diagnose(validHeader())
        assertTrue(d.logoOk)
        assertNull(d.logoMismatchIndex)
        assertTrue(d.fixedByteOk)
        assertTrue(d.checksumOk)
    }

    @Test
    fun `diagnose names the first logo mismatch with expected and actual bytes`() {
        val header = validHeader()
        header[0x04 + 5] = (header[0x04 + 5].toInt() xor 0xFF).toByte()
        val d = RomHeader.diagnose(header)
        assertEquals(5, d.logoMismatchIndex)
        assertEquals(RomHeader.NINTENDO_LOGO[5], d.logoExpected)
        assertEquals(header[0x04 + 5], d.logoActual)
        assertTrue(d.fixedByteOk)
        assertTrue(d.checksumOk)
    }

    @Test
    fun `diagnose reports the actual fixed byte when it is wrong`() {
        val header = validHeader().also { it[RomHeader.FIXED_BYTE_OFFSET] = 0x00 }
        val d = RomHeader.diagnose(header)
        assertTrue(d.logoOk)
        assertTrue(!d.fixedByteOk)
        assertEquals(0x00.toByte(), d.fixedByteActual)
    }

    @Test
    fun `diagnose reports stored vs computed checksum when it is wrong`() {
        val header = validHeader()
        val stored = header[RomHeader.CHECKSUM_OFFSET]
        header[RomHeader.CHECKSUM_OFFSET] = (stored.toInt() xor 0x01).toByte()
        val d = RomHeader.diagnose(header)
        assertTrue(d.logoOk)
        assertTrue(d.fixedByteOk)
        assertTrue(!d.checksumOk)
        assertEquals(header[RomHeader.CHECKSUM_OFFSET], d.checksumStored)
        // The checksum covers 0xA0..0xBC, not the stored byte itself,
        // so corrupting the stored byte leaves the computed value
        // unchanged — it must still equal the original stored value.
        assertEquals(stored, d.checksumComputed)
    }

    @Test
    fun `hexDumpLines dumps 192 bytes as 12 lines of 16`() {
        val lines = RomHeader.hexDumpLines(validHeader())
        assertEquals(12, lines.size)
        assertTrue(lines[0].startsWith("hex 0000: "))
        assertTrue(lines[11].startsWith("hex 00b0: "))
        // First two bytes are the entry-point branch (2E 00).
        assertTrue(lines[0].contains("2e 00"))
        // Every line carries exactly 16 hex pairs.
        for (line in lines) {
            assertEquals(16, line.substringAfter(": ").split(" ").size)
        }
    }

    @Test
    fun `titleAscii shows the title and dots for non-printables`() {
        assertEquals("GOLDEN SUN..", RomHeader.titleAscii(validHeader()))
        val garbage = validHeader()
        for (i in RomHeader.TITLE_OFFSET until RomHeader.TITLE_OFFSET + RomHeader.TITLE_LENGTH) {
            garbage[i] = 0xFF.toByte()
        }
        assertEquals("............", RomHeader.titleAscii(garbage))
    }

    @Test
    fun `diagnoseLines block names the failure and dumps the header`() {
        val header = validHeader().also { it[0x04 + 2] = 0x00 }
        val lines = RomHeader.diagnoseLines(header)
        // 4 detail lines + 12 hex lines.
        assertEquals(16, lines.size)
        assertTrue(lines[0].contains("logo MISMATCH at logo[2]"))
        assertTrue(lines[0].contains("expected 0xAE"))
        assertTrue(lines[0].contains("actual 0x00"))
        assertTrue(lines[1].contains("fixed byte"))
        assertTrue(lines[1].contains("OK"))
        assertTrue(lines[2].contains("checksum"))
        assertTrue(lines[2].contains("OK"))
        assertTrue(lines[3].contains("GOLDEN SUN"))
        assertTrue(lines[4].startsWith("hex 0000: "))
        assertTrue(lines[15].startsWith("hex 00b0: "))
    }

    @Test
    fun `diagnoseLines on a valid header reports all checks OK`() {
        val lines = RomHeader.diagnoseLines(validHeader())
        assertEquals(16, lines.size)
        assertTrue(lines[0].contains("logo OK"))
        assertTrue(lines[1].contains("OK"))
        assertTrue(lines[2].contains("OK"))
    }

    @Test
    fun `importStream on a bad header writes the diagnosis to the trace`() {
        ImportTrace.clear()
        val header = validHeader().also { it[0x04 + 7] = 0x00 }
        val rom = header + ByteArray(1024)
        val result = repository.importStream("bad.gba") { ByteArrayInputStream(rom) }
        assertEquals(ImportResult.Rejected(ImportFailure.BAD_HEADER), result)
        val text = ImportTrace.text()
        assertTrue(text.contains("logo MISMATCH at logo[7]"))
        assertTrue(text.contains("hex 0000: "))
        assertTrue(text.contains("GOLDEN SUN"))
    }

    // -- Single-file import ----------------------------------------------

    @Test
    fun `valid gba imports and lists with its title`() {
        val rom = fakeRom()
        val result = repository.importStream("Golden Sun.gba") { ByteArrayInputStream(rom) }
        val added = result as ImportResult.Added
        assertEquals("GOLDEN SUN", added.entry.title)
        // The stored copy is named by the ROM's SHA-256 (alpha.31,
        // audit S8/F14), not by the picked file's name.
        assertEquals("${store.sha256(rom)}.gba", added.entry.fileName)
        assertTrue(File(store.gamesDir, added.entry.fileName).exists())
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
        val rom = fakeRom()
        val zip = zipWith("Golden Sun.gba" to rom)
        val result = repository.importStream("golden-sun.zip") {
            ByteArrayInputStream(zip)
        }
        val added = result as ImportResult.Added
        assertEquals("GOLDEN SUN", added.entry.title)
        // The stored copy takes the ROM's SHA name, not the zip's
        // name and not the ROM title's name (alpha.31, audit S8/F14).
        assertEquals("${store.sha256(rom)}.gba", added.entry.fileName)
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
        // Games added outrank a partially unreadable tree (alpha.31,
        // audit S8/F13): five added plus one unreadable subdirectory
        // is ADDED_SOME, not UNREADABLE.
        assertEquals(
            FolderSummary.ADDED_SOME,
            FolderImportResult(added = 5, examined = 6, unreadable = true).summary(),
        )
        assertEquals(
            FolderSummary.ADDED_SOME,
            FolderImportResult(added = 6, examined = 6, unreadable = true).summary(),
        )
    }
}
