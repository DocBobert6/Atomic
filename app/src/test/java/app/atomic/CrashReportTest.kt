package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crash report (alpha.37): the report writer/reader and the "no
 * report" state, pinned against the real code (copied verbatim by
 * the pure-test runner — see run-pure-tests.py). The handler
 * installation in MainActivity.onCreate and the Settings screen
 * wiring are verified by inspection (see INSPECTION.md); CI is
 * the gate for them — a host test cannot kill the process, and
 * the same applies to the real crash path.
 */
class CrashReportTest {

    private fun tempDir(): File {
        val dir = File(
            System.getProperty("java.io.tmpdir"),
            "crash-report-test-${System.nanoTime()}",
        )
        dir.mkdirs()
        return dir
    }

    @Test fun `format carries the header time type message and trace`() {
        val boom = RuntimeException("boom")
        val text = CrashReport.formatReport("2026-11-19 02:37:46 UTC", boom)
        assertTrue(text.startsWith("Atomic crash report\nTime: 2026-11-19 02:37:46 UTC\n\n"))
        assertTrue(text.contains("java.lang.RuntimeException"))
        assertTrue(text.contains("boom"))
        assertTrue(text.contains("\tat "))
    }

    @Test fun `format truncates a huge report at the cap`() {
        val huge = RuntimeException("x".repeat(100_000))
        val text = CrashReport.formatReport("2026-11-19 02:37:46 UTC", huge)
        assertEquals(CrashReport.MAX_REPORT_CHARS, text.length)
        assertTrue(text.startsWith("Atomic crash report\n"))
    }

    @Test fun `format leaves a short report whole`() {
        val boom = RuntimeException("boom")
        val text = CrashReport.formatReport("2026-11-19 02:37:46 UTC", boom)
        assertTrue(text.length < CrashReport.MAX_REPORT_CHARS)
        assertTrue(text.contains("boom"))
    }

    @Test fun `write then load round-trips the time and text`() {
        val dir = tempDir()
        try {
            assertTrue(CrashReport.write(dir, RuntimeException("boom"), "2026-11-19 02:37:46 UTC"))
            val loaded = CrashReport.load(dir)
            assertNotNull(loaded)
            assertEquals("2026-11-19 02:37:46 UTC", loaded!!.time)
            assertEquals(CrashReport.formatReport("2026-11-19 02:37:46 UTC", RuntimeException("boom")).lines().take(2), loaded.text.lines().take(2))
            assertTrue(loaded.text.contains("java.lang.RuntimeException"))
            assertTrue(loaded.text.contains("boom"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `load on an empty directory is no report`() {
        val dir = tempDir()
        try {
            assertNull(CrashReport.load(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `a later crash overwrites the earlier report`() {
        val dir = tempDir()
        try {
            CrashReport.write(dir, RuntimeException("first"), "2026-11-19 02:37:46 UTC")
            CrashReport.write(dir, IllegalStateException("second"), "2026-11-19 03:00:00 UTC")
            val loaded = CrashReport.load(dir)
            assertNotNull(loaded)
            assertEquals("2026-11-19 03:00:00 UTC", loaded!!.time)
            assertTrue(loaded.text.contains("second"))
            assertFalse(loaded.text.contains("first"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `a foreign file is no report`() {
        val dir = tempDir()
        try {
            File(dir, CrashReport.FILE_NAME).writeText("hello\nworld\n")
            assertNull(CrashReport.load(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `malformed utf-8 is no report`() {
        val dir = tempDir()
        try {
            File(dir, CrashReport.FILE_NAME).writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00))
            assertNull(CrashReport.load(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `an oversized file is no report`() {
        val dir = tempDir()
        try {
            val text = "Atomic crash report\nTime: 2026-11-19 02:37:46 UTC\n\n" +
                "y".repeat(CrashReport.MAX_READ_BYTES)
            File(dir, CrashReport.FILE_NAME).writeText(text)
            assertNull(CrashReport.load(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `parse rejects a missing header`() {
        assertNull(CrashReport.parseReport("Something else\nTime: 2026-11-19 02:37:46 UTC\n"))
    }

    @Test fun `parse rejects a missing time line`() {
        assertNull(CrashReport.parseReport("Atomic crash report\n"))
        assertNull(CrashReport.parseReport("Atomic crash report\nNo time here\n"))
        assertNull(CrashReport.parseReport("Atomic crash report\nTime: \n"))
    }

    @Test fun `parse accepts a well-formed report and extracts the time`() {
        val text = CrashReport.formatReport("2026-11-19 02:37:46 UTC", RuntimeException("boom"))
        val parsed = CrashReport.parseReport(text)
        assertNotNull(parsed)
        assertEquals("2026-11-19 02:37:46 UTC", parsed!!.time)
        assertEquals(text, parsed.text)
    }

    @Test fun `clear removes the file and is safe when absent`() {
        val dir = tempDir()
        try {
            assertFalse(CrashReport.clear(dir))
            CrashReport.write(dir, RuntimeException("boom"), "2026-11-19 02:37:46 UTC")
            assertNotNull(CrashReport.load(dir))
            assertTrue(CrashReport.clear(dir))
            assertNull(CrashReport.load(dir))
            assertFalse(File(dir, CrashReport.FILE_NAME).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `write to a missing directory fails instead of throwing`() {
        val dir = File(tempDir(), "does-not-exist")
        try {
            assertFalse(CrashReport.write(dir, RuntimeException("boom")))
        } finally {
            dir.parentFile?.deleteRecursively()
        }
    }

    @Test fun `install writes the report and chains to the previous handler`() {
        val dir = tempDir()
        val previousCalls = mutableListOf<Pair<Thread, Throwable>>()
        val previous = Thread.UncaughtExceptionHandler { t, e -> previousCalls += t to e }
        val original = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(previous)
            CrashReport.install(dir)
            val installed = Thread.getDefaultUncaughtExceptionHandler()
            assertTrue(installed !== previous)
            val boom = RuntimeException("boom")
            installed?.uncaughtException(Thread.currentThread(), boom)
            val loaded = CrashReport.load(dir)
            assertNotNull(loaded)
            assertTrue(loaded!!.text.contains("java.lang.RuntimeException"))
            assertTrue(loaded.text.contains("boom"))
            assertEquals(1, previousCalls.size)
            assertTrue(previousCalls[0].second === boom)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
            dir.deleteRecursively()
        }
    }

    @Test fun `install with no previous handler still writes the report`() {
        val dir = tempDir()
        val original = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(null)
            CrashReport.install(dir)
            val installed = Thread.getDefaultUncaughtExceptionHandler()
            assertNotNull(installed)
            installed?.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
            val loaded = CrashReport.load(dir)
            assertNotNull(loaded)
            assertTrue(loaded!!.text.contains("boom"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
            dir.deleteRecursively()
        }
    }
}
