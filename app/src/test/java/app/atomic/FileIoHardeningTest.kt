package app.atomic

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — pure JVM unit tests for the alpha.31 file-I/O hardening
// (audit S8): atomic writes, the 64 MB import cap, SHA-named ROM
// copies, the listGames per-file guard, and the folder-summary
// precedence fix. No Robolectric, no Android classes, no native
// code. The MediaStore insert/open runCatching (BenchmarkExport.kt)
// cannot run on the JVM — it is verified by inspection
// (verify-alpha31/INSPECTION.md).
// SPDX-License-Identifier: GPL-3.0-or-later
class FileIoHardeningTest {

    private lateinit var tempDir: File
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("atomic-fileio-test").toFile()
        store = AtomicStore(tempDir)
        repository = LibraryRepository(store)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    /** A fake 0xC0-byte header: valid GBA logo, fixed byte, a
     *  title, and a correct header checksum. */
    private fun fakeHeader(title: String): ByteArray {
        val header = ByteArray(RomHeader.HEADER_SIZE)
        RomHeader.NINTENDO_LOGO.copyInto(header, 0x04)
        title.toByteArray(Charsets.US_ASCII)
            .copyInto(header, RomHeader.TITLE_OFFSET)
        header[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        header[RomHeader.CHECKSUM_OFFSET] = RomHeader.headerChecksum(header)
        return header
    }

    /** A fake ROM: a valid header plus a filler body. */
    private fun fakeRom(title: String = "GOLDEN SUN", bodyByte: Int = 0): ByteArray {
        val header = fakeHeader(title)
        val body = ByteArray(1024) { bodyByte.toByte() }
        return header + body
    }

    // -- Atomic writes --------------------------------------------------

    @Test
    fun `writeFileAtomically writes and replaces, leaving no temp file`() {
        val target = File(tempDir, "f.bin")
        assertTrue(writeFileAtomically(target, byteArrayOf(1, 2, 3)))
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(target.readBytes()))
        assertFalse(File(tempDir, "f.bin.tmp").exists())
        assertTrue(writeFileAtomically(target, byteArrayOf(4, 5)))
        assertTrue(byteArrayOf(4, 5).contentEquals(target.readBytes()))
        assertFalse(File(tempDir, "f.bin.tmp").exists())
    }

    @Test
    fun `writeFileAtomically returns false instead of throwing when the target cannot be created`() {
        val blocker = File(tempDir, "blocker")
        blocker.writeText("x")
        val target = File(blocker, "f.bin")
        assertFalse(writeFileAtomically(target, byteArrayOf(1, 2, 3)))
        assertFalse(target.exists())
    }

    @Test
    fun `writeFileAtomically returns false and leaves the old entry intact when the rename fails`() {
        // The target is a non-empty directory, so the rename of the
        // temp file onto it fails: the call reports false, the old
        // entry survives, and no temp file is left behind.
        val dir = File(tempDir, "f.bin")
        dir.mkdirs()
        File(dir, "keep.txt").writeText("keep")
        assertFalse(writeFileAtomically(dir, byteArrayOf(1, 2, 3)))
        assertTrue(File(dir, "keep.txt").exists())
        assertEquals("keep", File(dir, "keep.txt").readText())
        assertFalse(File(tempDir, "f.bin.tmp").exists())
    }

    @Test
    fun `writeTextAtomically round-trips`() {
        val target = File(tempDir, "f.txt")
        assertTrue(writeTextAtomically(target, "hello\nworld"))
        assertEquals("hello\nworld", target.readText())
        assertFalse(File(tempDir, "f.txt.tmp").exists())
    }

    @Test
    fun `saveStateFile replaces atomically and leaves no temp file`() {
        val data1 = byteArrayOf(1, 2, 3, 4)
        val data2 = byteArrayOf(9, 9, 9)
        assertTrue(store.saveStateFile("abc123", 0, data1))
        assertTrue(data1.contentEquals(store.loadStateFile("abc123", 0)))
        assertTrue(store.saveStateFile("abc123", 0, data2))
        assertTrue(data2.contentEquals(store.loadStateFile("abc123", 0)))
        assertTrue(store.statesDir.listFiles()?.none { it.name.endsWith(".tmp") } ?: true)
    }

    @Test
    fun `savePreset returns true and round-trips`() {
        val preset = GamePreset(upscaler = PresetStore.UPSCALER_XBRZ)
        assertTrue(store.savePreset("abc123", preset))
        assertEquals(preset, store.loadPreset("abc123"))
    }

    @Test
    fun `sha256 of bytes matches sha256 of the same bytes in a file`() {
        val bytes = fakeRom()
        val file = File(tempDir, "rom.gba")
        file.writeBytes(bytes)
        assertEquals(store.sha256(file), store.sha256(bytes))
    }

    // -- Capped reads -----------------------------------------------------

    @Test
    fun `readCapped returns the bytes up to the cap`() {
        val bytes = ByteArray(16) { it.toByte() }
        val got = readCapped(ByteArrayInputStream(bytes), 16)
        assertNotNull(got)
        assertTrue(bytes.contentEquals(got!!))
    }

    @Test
    fun `readCapped returns null past the cap`() {
        val bytes = ByteArray(17) { it.toByte() }
        assertNull(readCapped(ByteArrayInputStream(bytes), 16))
    }

    @Test
    fun `readCapped returns an empty array for an empty stream`() {
        val got = readCapped(ByteArrayInputStream(ByteArray(0)), 16)
        assertNotNull(got)
        assertEquals(0, got!!.size)
    }

    @Test
    fun `importStream rejects an over-cap stream as TOO_LARGE`() {
        // A stream holding exactly one byte more than the 64 MB cap.
        // The stream itself allocates nothing (it counts down); the
        // cap must refuse it instead of loading it whole into
        // memory. With no cap the same bytes would read through and
        // be rejected as BAD_HEADER instead — that is what the
        // old-code check pins.
        var remaining = LibraryRepository.MAX_ROM_BYTES + 1L
        val oversize = object : InputStream() {
            override fun read(): Int {
                if (remaining <= 0) return -1
                remaining--
                return 0x41
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val n = minOf(len.toLong(), remaining).toInt()
                b.fill(0x41.toByte(), off, off + n)
                remaining -= n
                return n
            }
        }
        val result = repository.importStream("big.gba") { oversize }
        assertEquals(
            ImportResult.Rejected(ImportFailure.TOO_LARGE),
            result,
        )
        assertTrue(repository.listGames().isEmpty())
    }

    // -- SHA-named ROM copies ----------------------------------------------

    @Test
    fun `same-title ROMs land under distinct names`() {
        val romA = fakeRom("GOLDEN SUN", bodyByte = 0)
        val romB = fakeRom("GOLDEN SUN", bodyByte = 1)
        val resultA = repository.importStream("a.gba") { ByteArrayInputStream(romA) }
        val resultB = repository.importStream("b.gba") { ByteArrayInputStream(romB) }
        val addedA = resultA as ImportResult.Added
        val addedB = resultB as ImportResult.Added
        assertEquals("GOLDEN SUN", addedA.entry.title)
        assertEquals("GOLDEN SUN", addedB.entry.title)
        assertTrue(addedA.entry.fileName != addedB.entry.fileName)
        assertEquals("${store.sha256(romA)}.gba", addedA.entry.fileName)
        assertEquals("${store.sha256(romB)}.gba", addedB.entry.fileName)
        assertTrue(File(store.gamesDir, addedA.entry.fileName).exists())
        assertTrue(File(store.gamesDir, addedB.entry.fileName).exists())
        assertEquals(2, repository.listGames().size)
    }

    @Test
    fun `re-import of the same ROM still replaces instead of duplicating`() {
        val rom = fakeRom()
        repository.importStream("Golden Sun.gba") { ByteArrayInputStream(rom) }
        repository.importStream("Golden Sun (copy).gba") { ByteArrayInputStream(rom) }
        assertEquals(1, repository.listGames().size)
    }

    // -- listGames guard ----------------------------------------------------

    @Test
    fun `entryForFile returns null instead of throwing when the hash throws`() {
        val rom = fakeRom()
        val file = File(store.gamesDir, "game.gba")
        store.ensureDirs()
        file.writeBytes(rom)
        assertNull(
            repository.entryForFile(file, emptyMap()) { throw IOException("boom") },
        )
        // With a working hash the same file yields an entry.
        val entry = repository.entryForFile(file, emptyMap(), store::sha256)
        assertNotNull(entry)
        assertEquals("GOLDEN SUN", entry!!.title)
    }

    @Test
    fun `listGames skips a truncated gba file without throwing`() {
        store.ensureDirs()
        File(store.gamesDir, "short.gba").writeBytes(ByteArray(10))
        val rom = fakeRom()
        repository.importStream("good.gba") { ByteArrayInputStream(rom) }
        val games = repository.listGames()
        assertEquals(1, games.size)
        assertEquals("GOLDEN SUN", games[0].title)
    }

    // -- Folder summary precedence -------------------------------------------

    @Test
    fun `folder summary reports added games over an unreadable tree`() {
        assertEquals(
            FolderSummary.ADDED_SOME,
            FolderImportResult(added = 5, examined = 6, unreadable = true).summary(),
        )
        assertEquals(
            FolderSummary.ADDED_SOME,
            FolderImportResult(added = 6, examined = 6, unreadable = true).summary(),
        )
        assertEquals(
            FolderSummary.UNREADABLE,
            FolderImportResult(added = 0, examined = 3, unreadable = true).summary(),
        )
    }

    // -- Export plumbing -------------------------------------------------------

    @Test
    fun `exportResult with an explicit name uses exactly that name`() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        assertNotNull(Benchmark.lastResult)
        val tmp = Files.createTempDirectory("atomic-export-test").toFile()
        try {
            val file = Benchmark.exportResult(tmp, "test-chain", "atomic-benchmark-fixed.json")
            assertNotNull(file)
            assertEquals("atomic-benchmark-fixed.json", file!!.name)
            assertEquals("benchmarks", file.parentFile!!.name)
            assertEquals(Benchmark.exportJson("test-chain"), file.readText())
            assertTrue(
                file.parentFile!!.listFiles()?.none { it.name.endsWith(".tmp") } ?: true,
            )
        } finally {
            tmp.deleteRecursively()
            Benchmark.cancelCapture()
            Benchmark.clearResult()
        }
    }
}
