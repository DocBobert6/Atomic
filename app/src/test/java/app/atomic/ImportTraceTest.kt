package app.atomic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — pure JVM unit tests for the import trace (ImportTrace)
// and for the trace lines the repository writes while importing.
// No Robolectric, no Android classes, no native code.
// SPDX-License-Identifier: GPL-3.0-or-later
class ImportTraceTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-trace-test").toFile()
        ImportTrace.init(tempDir)
        ImportTrace.clear()
        store = AtomicStore(tempDir)
        repository = LibraryRepository(store)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun formatLineHasTimestampTagAndMessage() {
        assertEquals(
            "[12:34:56.789] PICK: hello",
            ImportTrace.formatLine("12:34:56.789", "PICK", "hello"),
        )
    }

    @Test
    fun addKeepsLinesInOrder() {
        ImportTrace.add("TAP", "first")
        ImportTrace.add("PICK", "second")
        val lines = ImportTrace.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("TAP: first"))
        assertTrue(lines[1].endsWith("PICK: second"))
    }

    @Test
    fun addCapsAtMaxLinesDroppingOldest() {
        repeat(ImportTrace.MAX_LINES + 5) { ImportTrace.add("T", "line $it") }
        val lines = ImportTrace.lines()
        assertEquals(ImportTrace.MAX_LINES, lines.size)
        assertTrue(lines.first().endsWith("line 5"))
        assertTrue(lines.last().endsWith("line ${ImportTrace.MAX_LINES + 4}"))
    }

    @Test
    fun clearEmptiesMemoryAndFile() {
        ImportTrace.add("TAP", "one")
        ImportTrace.clear()
        assertEquals(emptyList<String>(), ImportTrace.lines())
        assertEquals("", ImportTrace.text())
        assertEquals("", File(tempDir, ImportTrace.FILE_NAME).readText())
    }

    @Test
    fun textJoinsLinesWithNewlines() {
        ImportTrace.add("A", "one")
        ImportTrace.add("B", "two")
        val lines = ImportTrace.text().split("\n")
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("A: one"))
        assertTrue(lines[1].endsWith("B: two"))
    }

    @Test
    fun initReloadsPriorLinesFromFile() {
        val file = File(tempDir, ImportTrace.FILE_NAME)
        file.writeText("[10:00:00.000] TAP: old one\n[10:00:01.000] PICK: old two\n")
        ImportTrace.init(tempDir)
        val lines = ImportTrace.lines()
        assertTrue(lines.any { it.endsWith("TAP: old one") })
        assertTrue(lines.any { it.endsWith("PICK: old two") })
        assertTrue(lines.last().contains("trace reloaded"))
    }

    @Test
    fun addPersistsNewLinesToFile() {
        ImportTrace.add("TAP", "persist me")
        val stored = File(tempDir, ImportTrace.FILE_NAME).readText()
        assertTrue(stored.contains("TAP: persist me"))
    }

    /** A fake ROM: a valid header plus filler body. */
    private fun fakeRom(title: String = "GOLDEN SUN"): ByteArray {
        val header = ByteArray(RomHeader.HEADER_SIZE)
        RomHeader.NINTENDO_LOGO.copyInto(header, 0x04)
        title.toByteArray(Charsets.US_ASCII).copyInto(header, RomHeader.TITLE_OFFSET)
        header[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        var sum = 0x19
        for (i in RomHeader.TITLE_OFFSET..0xBC) sum += header[i].toInt() and 0xFF
        header[RomHeader.CHECKSUM_OFFSET] = (-sum and 0xFF).toByte()
        return header + ByteArray(1024)
    }

    private fun zipOf(entryName: String, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(bytes)
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun importStreamTracesValidImportEndToEnd() {
        val rom = fakeRom()
        val result = repository.importStream("golden.gba") {
            ByteArrayInputStream(rom)
        }
        assertTrue(result is ImportResult.Added)
        val text = ImportTrace.text()
        assertTrue(text.contains("importStream start: name='golden.gba'"))
        assertTrue(text.contains("stream: opened OK"))
        assertTrue(text.contains("header: VALID title='GOLDEN SUN'"))
        // The stored copy is named by the ROM's SHA-256 (alpha.31,
        // audit S8/F14), not by the picked file's name.
        assertTrue(text.contains("write: OK -> ${store.sha256(rom)}.gba"))
        assertTrue(text.contains("result: Added 'GOLDEN SUN'"))
    }

    @Test
    fun importStreamTracesBadHeaderRejection() {
        val bad = fakeRom()
        bad[0x04] = 0x00 // corrupt the logo prefix
        val result = repository.importStream("bad.gba") { ByteArrayInputStream(bad) }
        assertTrue(result is ImportResult.Rejected)
        val text = ImportTrace.text()
        assertTrue(text.contains("header: INVALID"))
        assertTrue(text.contains("result: Rejected BAD_HEADER"))
    }

    @Test
    fun importStreamTracesNullStream() {
        val result = repository.importStream("ghost.gba") { null }
        assertTrue(result is ImportResult.Rejected)
        val text = ImportTrace.text()
        assertTrue(text.contains("stream: NULL (could not open)"))
        assertTrue(text.contains("result: Rejected STREAM_UNAVAILABLE"))
    }

    @Test
    fun importStreamTracesZipEntry() {
        val result = repository.importStream("games.zip") {
            ByteArrayInputStream(zipOf("inner.gba", fakeRom()))
        }
        assertTrue(result is ImportResult.Added)
        val text = ImportTrace.text()
        assertTrue(text.contains("zip: using entry 'inner.gba'"))
        assertTrue(text.contains("result: Added 'GOLDEN SUN'"))
    }
}
