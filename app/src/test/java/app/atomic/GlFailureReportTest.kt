package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.65 — graphics failure report: the recorder (format /
// parse / cap / corrupt-file rule / fallback flag), the export
// naming + notice, the error-screen button rule, and the wiring
// pins (the Compose / GL behaviour itself is CI-gated; the device
// gate is Robert's eye on the three games vs alpha.62). The
// "Fallback engaged" field stays in the format so reports written
// by older builds still parse — since alpha.71 nothing writes
// "yes" (there is no fallback).
// SPDX-License-Identifier: GPL-3.0-or-later
class GlFailureReportTest {

    private fun tempDir(): File {
        val dir = File(
            System.getProperty("java.io.tmpdir"),
            "gl-failure-report-test-${System.nanoTime()}",
        )
        dir.mkdirs()
        return dir
    }

    private fun sampleData(fallbackEngaged: Boolean = true): GlFailureData {
        return GlFailureData(
            time = "2026-11-21 12:00:00 UTC",
            exceptionType = "java.lang.IllegalStateException",
            exceptionText = "java.lang.IllegalStateException: compile failed for " +
                "oam-affine-upscale-2x.frag: 0:157: '' : syntax error, " +
                "unexpected IDENTIFIER\n\tat app.atomic.GlRenderer.compileShader(GlRenderer.kt:2811)",
            program = "common.vert + oam-affine-upscale-2x.frag",
            where = "layer chain (OAM branch, fallback engaged)",
            appVersion = "0.1.0-alpha.65",
            device = "Google Pixel 10a (Android 16)",
            gpuRenderer = "Mali-G715",
            game = "Mario Kart: Super Circuit",
            fallbackEngaged = fallbackEngaged,
        )
    }

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun glRenderer(): String = sourceFile(
        "GlRenderer.kt.txt",
        "src/main/java/app/atomic/GlRenderer.kt",
        "app/src/main/java/app/atomic/GlRenderer.kt",
    ).readText()

    private fun gameScreen(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    private fun settings(): String = sourceFile(
        "Settings.kt.txt",
        "src/main/java/app/atomic/Settings.kt",
        "app/src/main/java/app/atomic/Settings.kt",
    ).readText()

    private fun glFailureExport(): String = sourceFile(
        "GlFailureExport.kt.txt",
        "src/main/java/app/atomic/GlFailureExport.kt",
        "app/src/main/java/app/atomic/GlFailureExport.kt",
    ).readText()

    @Test fun `format carries the header fields and the compiler log verbatim`() {
        val text = GlFailureReport.formatReport(sampleData())
        assertTrue(text.startsWith("Atomic graphics failure report\nTime: 2026-11-21 12:00:00 UTC\n"))
        assertTrue(text.contains("App: 0.1.0-alpha.65\n"))
        assertTrue(text.contains("Device: Google Pixel 10a (Android 16)\n"))
        assertTrue(text.contains("GPU: Mali-G715\n"))
        assertTrue(text.contains("Game: Mario Kart: Super Circuit\n"))
        assertTrue(text.contains("Where: layer chain (OAM branch, fallback engaged)\n"))
        assertTrue(text.contains("Program: common.vert + oam-affine-upscale-2x.frag\n"))
        assertTrue(text.contains("Fallback engaged: yes\n"))
        // The shader compiler log verbatim — the evidence the
        // export exists to carry.
        assertTrue(text.contains("compile failed for oam-affine-upscale-2x.frag: 0:157: '' : syntax error, unexpected IDENTIFIER"))
        assertTrue(text.contains("java.lang.IllegalStateException"))
    }

    @Test fun `format and parse round-trip every field`() {
        val data = sampleData()
        val parsed = GlFailureReport.parseReport(GlFailureReport.formatReport(data))
        assertNotNull(parsed)
        assertEquals(data, parsed)
    }

    @Test fun `format and parse round-trip unknown gpu and game as null`() {
        val data = sampleData(fallbackEngaged = false).copy(gpuRenderer = null, game = null)
        val text = GlFailureReport.formatReport(data)
        assertTrue(text.contains("GPU: unknown\n"))
        assertTrue(text.contains("Game: unknown\n"))
        assertTrue(text.contains("Fallback engaged: no\n"))
        val parsed = GlFailureReport.parseReport(text)
        assertNotNull(parsed)
        assertNull(parsed!!.gpuRenderer)
        assertNull(parsed.game)
        assertFalse(parsed.fallbackEngaged)
        assertEquals(data, parsed)
    }

    @Test fun `format truncates a huge report at the cap`() {
        val data = sampleData().copy(exceptionText = "java.lang.IllegalStateException: " + "x".repeat(100_000))
        val text = GlFailureReport.formatReport(data)
        assertEquals(GlFailureReport.MAX_REPORT_CHARS, text.length)
        assertTrue(text.startsWith("Atomic graphics failure report\n"))
    }

    @Test fun `parse rejects a foreign header`() {
        val text = GlFailureReport.formatReport(sampleData())
            .replace("Atomic graphics failure report", "Atomic crash report")
        assertNull(GlFailureReport.parseReport(text))
    }

    @Test fun `parse rejects a missing Time line`() {
        val text = GlFailureReport.formatReport(sampleData())
            .replace("Time: 2026-11-21 12:00:00 UTC\n", "")
        assertNull(GlFailureReport.parseReport(text))
    }

    @Test fun `parse rejects a missing Fallback line`() {
        val text = GlFailureReport.formatReport(sampleData())
            .replace("Fallback engaged: yes\n", "")
        assertNull(GlFailureReport.parseReport(text))
    }

    @Test fun `parse rejects a bad fallback value`() {
        val text = GlFailureReport.formatReport(sampleData())
            .replace("Fallback engaged: yes", "Fallback engaged: maybe")
        assertNull(GlFailureReport.parseReport(text))
    }

    @Test fun `parse rejects an empty exception body`() {
        val text = GlFailureReport.formatReport(sampleData())
            .substringBefore("\n\n") + "\n\n"
        assertNull(GlFailureReport.parseReport(text))
    }

    @Test fun `parse rejects garbage`() {
        assertNull(GlFailureReport.parseReport("hello\nworld\n"))
        assertNull(GlFailureReport.parseReport(""))
    }

    @Test fun `recordFailure then load round-trips type message program where and fallback`() {
        val dir = tempDir()
        GlFailureReport.gpuRenderer = "Mali-G715"
        GlFailureReport.setCurrentGame("Mario Kart: Super Circuit")
        try {
            val boom = IllegalStateException(
                "compile failed for oam-affine-upscale-2x.frag: 0:157: '' : syntax error, unexpected IDENTIFIER",
            )
            assertTrue(
                GlFailureReport.recordFailure(
                    dir, boom,
                    program = "common.vert + oam-affine-upscale-2x.frag",
                    where = "layer chain (OAM branch, fallback engaged)",
                    fallbackEngaged = true,
                    appVersion = "0.1.0-alpha.65",
                    device = "Google Pixel 10a (Android 16)",
                    timeText = "2026-11-21 12:00:00 UTC",
                ),
            )
            val loaded = GlFailureReport.load(dir)
            assertNotNull(loaded)
            assertEquals("2026-11-21 12:00:00 UTC", loaded!!.time)
            assertEquals("java.lang.IllegalStateException", loaded.exceptionType)
            assertTrue(loaded.exceptionText.contains("compile failed for oam-affine-upscale-2x.frag: 0:157: '' : syntax error, unexpected IDENTIFIER"))
            assertEquals("common.vert + oam-affine-upscale-2x.frag", loaded.program)
            assertEquals("layer chain (OAM branch, fallback engaged)", loaded.where)
            assertEquals("0.1.0-alpha.65", loaded.appVersion)
            assertEquals("Google Pixel 10a (Android 16)", loaded.device)
            assertEquals("Mali-G715", loaded.gpuRenderer)
            assertEquals("Mario Kart: Super Circuit", loaded.game)
            assertTrue(loaded.fallbackEngaged)
        } finally {
            GlFailureReport.gpuRenderer = null
            GlFailureReport.setCurrentGame(null)
        }
    }

    @Test fun `recordFailure takes the exception type from the class`() {
        val dir = tempDir()
        GlFailureReport.recordFailure(
            dir, RuntimeException("boom"),
            program = "unknown",
            where = "layer chain",
            fallbackEngaged = false,
            appVersion = "0.1.0-alpha.65",
            device = "test device",
            timeText = "2026-11-21 12:00:00 UTC",
        )
        assertEquals("java.lang.RuntimeException", GlFailureReport.load(dir)!!.exceptionType)
    }

    @Test fun `record with fallback false records no`() {
        val dir = tempDir()
        GlFailureReport.recordFailure(
            dir, RuntimeException("boom"),
            program = "unknown",
            where = "frame",
            fallbackEngaged = false,
            appVersion = "0.1.0-alpha.65",
            device = "test device",
            timeText = "2026-11-21 12:00:00 UTC",
        )
        val loaded = GlFailureReport.load(dir)
        assertNotNull(loaded)
        assertFalse(loaded!!.fallbackEngaged)
        assertTrue(GlFailureReport.formatReport(loaded).contains("Fallback engaged: no\n"))
    }

    @Test fun `record then clear then load is null`() {
        val dir = tempDir()
        assertTrue(GlFailureReport.record(dir, sampleData()))
        assertNotNull(GlFailureReport.load(dir))
        assertTrue(GlFailureReport.clear(dir))
        assertNull(GlFailureReport.load(dir))
    }

    @Test fun `load returns null when no file exists`() {
        assertNull(GlFailureReport.load(tempDir()))
    }

    @Test fun `load returns null for an oversized file`() {
        val dir = tempDir()
        File(dir, GlFailureReport.FILE_NAME).writeText("x".repeat(GlFailureReport.MAX_READ_BYTES + 1))
        assertNull(GlFailureReport.load(dir))
    }

    @Test fun `load returns null for malformed UTF-8`() {
        val dir = tempDir()
        File(dir, GlFailureReport.FILE_NAME).writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00))
        assertNull(GlFailureReport.load(dir))
    }

    @Test fun `load returns null for a torn write without the header`() {
        val dir = tempDir()
        File(dir, GlFailureReport.FILE_NAME).writeText("hello\nworld\n")
        assertNull(GlFailureReport.load(dir))
    }

    @Test fun `export filename carries the stamp and the txt suffix`() {
        assertEquals(
            "atomic-gl-failure-20261121-120000.txt",
            GlFailureReport.exportFileName("20261121-120000"),
        )
    }

    @Test fun `export filename without a stamp matches the timestamp shape`() {
        val name = GlFailureReport.exportFileName()
        assertTrue(name.matches(Regex("atomic-gl-failure-\\d{8}-\\d{6}\\.txt")))
    }

    @Test fun `export notice names Downloads gl-failure for a Downloads outcome`() {
        assertEquals(
            "Saved to Downloads/gl-failure/atomic-gl-failure-20261121-120000.txt",
            GlFailureReport.glFailureExportNoticeText(
                ExportOutcome.Downloads("atomic-gl-failure-20261121-120000.txt"),
            ),
        )
    }

    @Test fun `export notice names app storage gl-failure for a Private outcome`() {
        assertEquals(
            "Saved to app storage/gl-failure/atomic-gl-failure-20261121-120000.txt",
            GlFailureReport.glFailureExportNoticeText(
                ExportOutcome.Private("atomic-gl-failure-20261121-120000.txt"),
            ),
        )
    }

    @Test fun `export notice says Export failed for a Failed outcome`() {
        assertEquals(
            "Export failed",
            GlFailureReport.glFailureExportNoticeText(ExportOutcome.Failed),
        )
    }

    @Test fun `alpha 71 — a shader failure records with no fallback engaged`() {
        // The TEMPORARY OAM fallback is gone: a shader failure is
        // recorded on the error path with fallbackEngaged false —
        // the report never claims a fallback engaged.
        val dir = tempDir()
        val e = IllegalStateException(
            "link failed for common.vert|oam-affine-upscale-2x.frag: boom",
        )
        assertTrue(
            GlFailureReport.recordFailure(
                dir, e,
                program = "common.vert + oam-affine-upscale-2x.frag",
                where = "layer chain",
                fallbackEngaged = false,
                appVersion = "0.1.0-alpha.71",
                device = "Google Pixel 10a (Android 16)",
            ),
        )
        val loaded = GlFailureReport.load(dir)
        assertNotNull(loaded)
        assertFalse(loaded!!.fallbackEngaged)
        assertEquals("common.vert + oam-affine-upscale-2x.frag", loaded.program)
    }

    @Test fun `error-screen export button shows only when a failure report is recorded`() {
        val dir = tempDir()
        // No report recorded: the button is hidden, never a dead
        // button (a view-creation failure shows the error screen
        // with no GL failure on file).
        assertNull(GlFailureReport.load(dir))
        // A failure recorded: the button shows.
        assertTrue(GlFailureReport.record(dir, sampleData()))
        assertNotNull(GlFailureReport.load(dir))
        // Cleared again: the button hides.
        assertTrue(GlFailureReport.clear(dir))
        assertNull(GlFailureReport.load(dir))
    }

    @Test fun `wiring - the OAM branch surfaces a failure on failGl`() {
        val src = glRenderer()
        // Alpha.71: the TEMPORARY fallback is gone. The pass is
        // called directly — no runCatching, no decision, no latch
        // — so a throw propagates to failGl like any other chain
        // failure, and the failure is recorded there with no
        // fallback engaged.
        assertFalse(src.contains("decideOamFallback"))
        assertFalse(src.contains("oamFallbackEngaged"))
        assertFalse(src.contains("TEMPORARY"))
        assertTrue(src.contains("drawOamAffinePass(i, intermediate.texture, target)"))
        assertTrue(src.contains("actualProducer = PRODUCER_OAM_AFFINE"))
        // The single record site (failGl) records with no
        // fallback engaged.
        assertTrue(src.contains("fallbackEngaged = false"))
    }

    @Test fun `wiring - failGl records every chain failure`() {
        val src = glRenderer()
        assertTrue(src.contains("private fun failGl(e: Throwable, where: String)"))
        assertTrue(src.contains("where = where"))
        // Exactly one record site: failGl. The OAM catch-site
        // record is gone with the fallback — a second write
        // would have clobbered the record, since the file holds
        // the latest failure only.
        assertEquals(1, src.split("GlFailureReport.recordFailure(").size - 1)
    }

    @Test fun `wiring - the GPU string is captured on the GL thread`() {
        val src = glRenderer()
        assertTrue(src.contains("GLES30.glGetString(GLES30.GL_RENDERER)"))
        assertTrue(src.contains("GlFailureReport.gpuRenderer ="))
    }

    @Test fun `wiring - the error screen exports the recorded failure`() {
        val src = gameScreen()
        assertTrue(src.contains("GlFailureReport.setCurrentGame(entry.title)"))
        assertTrue(src.contains("GlFailureReport.load(context.filesDir)"))
        assertTrue(src.contains("showExportButton = glFailureReport != null"))
        assertTrue(src.contains("\"Export failure report\""))
        assertTrue(src.contains("exportGlFailureReport("))
        // Qualified: the notice function is a member of
        // GlFailureReport, and a bare call does not resolve from
        // another file (the alpha.65 fix CI caught exactly this).
        assertTrue(src.contains("GlFailureReport.glFailureExportNoticeText("))
    }

    @Test fun `wiring - Settings carries the dedicated graphics failure section`() {
        val src = settings()
        assertTrue(src.contains("SectionTitle(\"Graphics failure report\")"))
        assertTrue(src.contains("GlFailureReport.load(context.filesDir)"))
        assertTrue(src.contains("GlFailureReport.clear(context.filesDir)"))
        assertTrue(src.contains("exportGlFailureReport("))
        assertTrue(src.contains("NOT the same as the crash report"))
        // Qualified, as in the error-screen wiring test: a bare
        // call does not resolve from another file (the alpha.65
        // fix CI caught exactly this).
        assertTrue(src.contains("GlFailureReport.glFailureExportNoticeText("))
        // Separate from the crash-report section, not inside it.
        assertTrue(src.indexOf("SectionTitle(\"Graphics failure report\")") >
            src.indexOf("SectionTitle(\"Crash report\")"))
        assertTrue(src.indexOf("SectionTitle(\"Graphics failure report\")") <
            src.indexOf("SectionTitle(\"Developer\")"))
    }

    @Test fun `wiring - the shared export writes to Downloads gl-failure`() {
        val src = glFailureExport()
        assertTrue(src.contains("fun exportGlFailureReport(context: Context, text: String): ExportOutcome"))
        assertTrue(src.contains("MediaStore.Downloads.EXTERNAL_CONTENT_URI"))
        assertTrue(src.contains("GlFailureReport.EXPORT_RELATIVE_PATH"))
        assertTrue(src.contains("GlFailureReport.EXPORT_MIME_TYPE"))
        assertTrue(src.contains("ExportOutcome.Downloads(name)"))
        assertTrue(src.contains("ExportOutcome.Private(file.name)"))
    }
}
