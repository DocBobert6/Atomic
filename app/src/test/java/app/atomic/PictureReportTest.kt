package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.67 — picture problem report: the recorder (format /
// parse / corrupt-file rule / PNG flags), the export naming +
// notice, and the record / load / bundle / clear round-trip.
// The Compose / PixelCopy behaviour itself is CI-gated; the
// device gate is Robert's eye on a file produced from the pause
// menu and from Settings.
// SPDX-License-Identifier: GPL-3.0-or-later
class PictureReportTest {

    private fun tempDir(): File {
        val dir = File(
            System.getProperty("java.io.tmpdir"),
            "picture-report-test-${System.nanoTime()}",
        )
        dir.mkdirs()
        return dir
    }

    private fun sampleData(
        skippedGroups: List<String> = emptyList(),
        gpuRenderer: String? = "Mali-G715",
        hasFramePng: Boolean = true,
        hasOneXPng: Boolean = true,
    ): PictureReportData {
        return PictureReportData(
            time = "2026-11-30 15:00:00 UTC",
            gameTitle = "Mario Kart: Super Circuit",
            gameSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            chainLabel = "upscaler=scalefx2x, colour=100%, de-dither=off, " +
                "resolution=auto, target=1080p, draw=gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            colourProfile = "Vivid",
            dedup = "on",
            resolution = "auto",
            skippedGroups = skippedGroups,
            appVersion = "0.1.0-alpha.67",
            device = "Google Pixel 10a (Android 16)",
            gpuRenderer = gpuRenderer,
            hasFramePng = hasFramePng,
            hasOneXPng = hasOneXPng,
        )
    }

    private val framePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
    private val oneXPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 4, 5, 6)

    @Test
    fun `format carries every labelled field`() {
        val text = PictureReport.formatReport(sampleData())
        assertTrue(text.startsWith("Atomic picture problem report\n"))
        assertTrue(text.contains("Time: 2026-11-30 15:00:00 UTC"))
        assertTrue(text.contains("App: 0.1.0-alpha.67"))
        assertTrue(text.contains("Device: Google Pixel 10a (Android 16)"))
        assertTrue(text.contains("GPU: Mali-G715"))
        assertTrue(text.contains("Game: Mario Kart: Super Circuit"))
        assertTrue(text.contains("SHA: 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        assertTrue(text.contains("Chain: upscaler=scalefx2x"))
        assertTrue(text.contains("Colour profile: Vivid"))
        assertTrue(text.contains("Dedup: on"))
        assertTrue(text.contains("Resolution: auto"))
        assertTrue(text.contains("M1 skipped: none"))
        assertTrue(text.contains("Frame PNG: yes"))
        assertTrue(text.contains("1x PNG: yes"))
        assertTrue(text.contains("Frame captured from the pause menu"))
    }

    @Test
    fun `format lists skipped groups and unknown GPU honestly`() {
        val text = PictureReport.formatReport(
            sampleData(
                skippedGroups = listOf("layer-scalefx", "rcas"),
                gpuRenderer = null,
            ),
        )
        assertTrue(text.contains("M1 skipped: layer-scalefx, rcas"))
        assertTrue(text.contains("GPU: unknown"))
    }

    @Test
    fun `parse round-trips the formatted report`() {
        val data = sampleData(skippedGroups = listOf("composite"))
        assertEquals(data, PictureReport.parseReport(PictureReport.formatReport(data)))
    }

    @Test
    fun `parse round-trips a report with no skipped groups and no GPU`() {
        val data = sampleData(gpuRenderer = null)
        assertEquals(data, PictureReport.parseReport(PictureReport.formatReport(data)))
    }

    @Test
    fun `parse rejects a foreign header`() {
        val text = PictureReport.formatReport(sampleData())
            .replace("Atomic picture problem report", "Atomic graphics failure report")
        assertNull(PictureReport.parseReport(text))
    }

    @Test
    fun `parse rejects a missing field`() {
        val lines = PictureReport.formatReport(sampleData()).lines()
            .filter { !it.startsWith("Chain: ") }
        assertNull(PictureReport.parseReport(lines.joinToString("\n")))
    }

    @Test
    fun `parse rejects a bad dedup value`() {
        val text = PictureReport.formatReport(sampleData()).replace("Dedup: on", "Dedup: maybe")
        assertNull(PictureReport.parseReport(text))
    }

    @Test
    fun `parse rejects a bad PNG flag`() {
        val text = PictureReport.formatReport(sampleData()).replace("1x PNG: yes", "1x PNG: sometimes")
        assertNull(PictureReport.parseReport(text))
    }

    @Test
    fun `parse rejects an empty body`() {
        val text = PictureReport.formatReport(sampleData())
        val blankAt = text.indexOf("\n\n")
        assertNull(PictureReport.parseReport(text.substring(0, blankAt + 2)))
    }

    @Test
    fun `parse rejects garbage`() {
        assertNull(PictureReport.parseReport("not a report at all"))
        assertNull(PictureReport.parseReport(""))
    }

    @Test
    fun `export filenames share one stamp`() {
        val stamp = "20261130-153000"
        assertEquals("atomic-picture-20261130-153000.txt", PictureReport.exportFileName(stamp))
        assertEquals("atomic-picture-20261130-153000.png", PictureReport.exportFrameFileName(stamp))
        assertEquals("atomic-picture-20261130-153000-1x.png", PictureReport.exportOneXFileName(stamp))
    }

    @Test
    fun `timestamped export filename matches the pattern`() {
        assertTrue(
            PictureReport.exportFileName().matches(Regex("atomic-picture-\\d{8}-\\d{6}\\.txt")),
        )
    }

    @Test
    fun `timestamp matches the report format`() {
        assertTrue(
            PictureReport.timestamp().matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} .*")),
        )
    }

    @Test
    fun `notice names the true location and the PNG count`() {
        assertEquals(
            "Saved to Downloads/picture-report/atomic-picture-20261130-153000.txt + 2 PNGs",
            PictureReport.pictureExportNoticeText(
                ExportOutcome.Downloads("atomic-picture-20261130-153000.txt"), 2,
            ),
        )
        assertEquals(
            "Saved to Downloads/picture-report/atomic-picture-20261130-153000.txt + 1 PNG",
            PictureReport.pictureExportNoticeText(
                ExportOutcome.Downloads("atomic-picture-20261130-153000.txt"), 1,
            ),
        )
        assertEquals(
            "Saved to app storage/picture-report/atomic-picture-20261130-153000.txt + 2 PNGs",
            PictureReport.pictureExportNoticeText(
                ExportOutcome.Private("atomic-picture-20261130-153000.txt"), 2,
            ),
        )
        assertEquals(
            "Export failed",
            PictureReport.pictureExportNoticeText(ExportOutcome.Failed, 2),
        )
    }

    @Test
    fun `record load and bundle round-trip with both PNGs`() {
        val dir = tempDir()
        val data = sampleData()
        assertTrue(PictureReport.record(dir, data, framePng, oneXPng))
        val loaded = PictureReport.load(dir)
        assertEquals(data, loaded)
        val bundle = PictureReport.loadBundle(dir)
        assertNotNull(bundle)
        assertEquals(PictureReport.formatReport(data), bundle!!.text)
        assertTrue(framePng.contentEquals(bundle.framePng))
        assertNotNull(bundle.oneXPng)
        assertTrue(oneXPng.contentEquals(bundle.oneXPng!!))
    }

    @Test
    fun `record without a 1x frame stores a frame-only bundle`() {
        val dir = tempDir()
        assertTrue(PictureReport.record(dir, sampleData(hasOneXPng = false), framePng, null))
        val loaded = PictureReport.load(dir)
        assertNotNull(loaded)
        assertFalse(loaded!!.hasOneXPng)
        val bundle = PictureReport.loadBundle(dir)
        assertNotNull(bundle)
        assertNull(bundle!!.oneXPng)
    }

    @Test
    fun `record overwrites a stale 1x file when the new capture has none`() {
        val dir = tempDir()
        assertTrue(PictureReport.record(dir, sampleData(), framePng, oneXPng))
        assertTrue(File(dir, PictureReport.ONEX_FILE_NAME).isFile)
        assertTrue(PictureReport.record(dir, sampleData(hasOneXPng = false), framePng, null))
        assertFalse(File(dir, PictureReport.ONEX_FILE_NAME).isFile)
        assertNull(PictureReport.loadBundle(dir)!!.oneXPng)
    }

    @Test
    fun `load is null with no report and after clear`() {
        val dir = tempDir()
        assertNull(PictureReport.load(dir))
        assertNull(PictureReport.loadBundle(dir))
        assertTrue(PictureReport.record(dir, sampleData(), framePng, oneXPng))
        assertNotNull(PictureReport.load(dir))
        assertTrue(PictureReport.clear(dir))
        assertNull(PictureReport.load(dir))
        assertFalse(File(dir, PictureReport.FRAME_FILE_NAME).isFile)
        assertFalse(File(dir, PictureReport.ONEX_FILE_NAME).isFile)
    }

    @Test
    fun `load rejects a report whose frame PNG is missing`() {
        val dir = tempDir()
        assertTrue(PictureReport.record(dir, sampleData(), framePng, oneXPng))
        assertTrue(File(dir, PictureReport.FRAME_FILE_NAME).delete())
        assertNull(PictureReport.load(dir))
        assertNull(PictureReport.loadBundle(dir))
    }

    @Test
    fun `load rejects an oversized text file`() {
        val dir = tempDir()
        val big = ByteArray(PictureReport.MAX_READ_BYTES + 1) { 'x'.code.toByte() }
        File(dir, PictureReport.FILE_NAME).writeBytes(big)
        assertNull(PictureReport.load(dir))
    }

    @Test
    fun `record never throws when the directory is a file`() {
        val file = File(System.getProperty("java.io.tmpdir"), "picture-report-not-a-dir-${System.nanoTime()}")
        file.writeText("not a directory")
        assertFalse(PictureReport.record(file, sampleData(), framePng, oneXPng))
        assertNull(PictureReport.load(file))
        assertFalse(PictureReport.clear(file))
    }
}
