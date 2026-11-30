package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.67 — the picture-report, glyph, and M1 wiring, pinned
// at the source in the style of Alpha60TileTest: the pure
// runner copies the real sources next to the compiled tests as
// .txt. The Compose / PixelCopy / GL behaviour itself is
// CI-gated; the device gate is Robert's eye (a file from the
// pause menu and from Settings, the 24sp note, the M1 toggles).
// SPDX-License-Identifier: GPL-3.0-or-later
class PictureReportWiringTest {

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
    fun `pause menu offers Report picture problem`() {
        val game = source("GameScreen.kt")
        // Alpha.68: the button's text comes from the pause-menu
        // model now — the literal lives in PauseMenu.kt and is
        // pinned by PauseMenuTest's label test.
        assertTrue(game.contains("PauseMenuAction.REPORT_PICTURE"))
        assertTrue(game.contains("pauseMenuLabel(PauseMenuAction.REPORT_PICTURE)"))
        assertTrue(game.contains("requestPictureReport("))
        assertTrue(game.contains("PictureReportMetadata("))
        assertTrue(game.contains("renderer.glSurface()"))
        assertTrue(game.contains("renderer.glViewSize()"))
        // The 1x frame is copied at tap time, on the main
        // thread, so the session cannot overwrite it mid-capture.
        assertTrue(game.contains("Bitmap.createBitmap(it)"))
        assertTrue(game.contains("pictureCapturing"))
    }

    @Test
    fun `capture reads the surface as presented`() {
        val capture = source("PictureCapture.kt")
        assertTrue(capture.contains("PixelCopy.request(surface, bitmap,"))
        assertTrue(capture.contains("PixelCopy.SUCCESS"))
        assertTrue(capture.contains("PictureReport.record("))
        assertTrue(capture.contains("exportPictureReport("))
        assertTrue(capture.contains("M1Ablation.skippedKeys()"))
        assertTrue(capture.contains("GlFailureReport.gpuRenderer"))
    }

    @Test
    fun `export mirrors the failure export shape`() {
        val export = source("PictureExport.kt")
        assertTrue(export.contains("PictureReport.EXPORT_RELATIVE_PATH"))
        assertTrue(export.contains("PictureReport.EXPORT_SUBFOLDER"))
        assertTrue(export.contains("ExportOutcome.Downloads(textName)"))
        assertTrue(export.contains("ExportOutcome.Private(textName)"))
        assertTrue(export.contains("ExportOutcome.Failed"))
        assertTrue(export.contains("writeFileAtomically"))
    }

    @Test
    fun `settings re-exports the last picture report next to the failure report`() {
        val settings = source("Settings.kt")
        val failure = settings.indexOf("SectionTitle(\"Graphics failure report\")")
        val picture = settings.indexOf("SectionTitle(\"Picture problem report\")")
        val developer = settings.indexOf("SectionTitle(\"Developer\")")
        assertTrue("failure section missing", failure >= 0)
        assertTrue("picture section missing", picture >= 0)
        assertTrue("picture section must sit after the failure section", picture > failure)
        assertTrue("picture section must sit before Developer", picture < developer)
        assertTrue(settings.contains("PictureReport.load(context.filesDir)"))
        assertTrue(settings.contains("PictureReport.loadBundle(context.filesDir)"))
        assertTrue(settings.contains("PictureReport.clear(context.filesDir)"))
        assertTrue(settings.contains("\"Export picture report\""))
        assertTrue(settings.contains("\"Picture problem report cleared\""))
    }

    @Test
    fun `developer screen holds the M1 toggles and the timer-query line`() {
        val settings = source("Settings.kt")
        assertTrue(settings.contains("\"Pass cost (M1)\""))
        assertTrue(settings.contains("M1Group.entries"))
        assertTrue(settings.contains("M1Ablation.setSkipped(group, on)"))
        assertTrue(settings.contains("Benchmark.timerQueryAvailable"))
        assertTrue(settings.contains("EXT_disjoint_timer_query available"))
    }

    @Test
    fun `renderer gates every M1 group`() {
        val gl = source("GlRenderer.kt")
        for (group in listOf(
            "LAYER_SCALEX", "COMPOSITE", "XBR_PASS0", "XBR_PASS1",
            "BSPLINE_X", "BSPLINE_Y", "JINC2_BILATERAL", "DEBLUR",
            "RCAS", "DITHER", "DEBAND",
        )) {
            assertTrue(
                "no skip read for $group",
                gl.contains("M1Ablation.isSkipped(M1Group.$group)"),
            )
        }
        assertTrue(gl.contains("if (!skipComposite)"))
        assertTrue(gl.contains("if (!skipRcas)"))
        assertTrue(gl.contains("if (skipLayerScalefx)"))
    }

    @Test
    fun `renderer times the CPU blocks and checks the timer query`() {
        val gl = source("GlRenderer.kt")
        assertTrue(gl.contains("Benchmark.recordCpuBlocks("))
        assertTrue(gl.contains("cpuUploadNanos"))
        assertTrue(gl.contains("cpuHashNanos"))
        assertTrue(gl.contains("cpuMotionNanos"))
        assertTrue(gl.contains("cpuFillNanos"))
        assertTrue(gl.contains("glGetStringi(GLES30.GL_EXTENSIONS, i)"))
        assertTrue(gl.contains("timerQueryExtensionAvailable(names)"))
    }

    @Test
    fun `display renderer exposes the surface for capture`() {
        val display = source("DisplayRenderer.kt")
        assertTrue(display.contains("fun glSurface()"))
        assertTrue(display.contains("glView?.holder?.surface"))
        assertTrue(display.contains("fun glViewSize()"))
    }
}
