package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — alpha.49: the benchmark chain label must name the
// upscaler stage that actually drew the picture, proven by the
// draw path — never the preset's upscaler field, which the layer
// chain ignores (it always runs ScaleFX 2x per layer), and never
// a value frozen at capture start when the setting changed after
// launch. The alpha.34 V-Rally 4K capture said "upscaler=mmpx"
// while its own draw path said scalefx2x; the label is what
// confused the reading, not the picture.
// Benchmark is a global object, so each test starts from a
// cancelled state with no result and a pending draw path.
// SPDX-License-Identifier: GPL-3.0-or-later

class BenchmarkChainLabelTest {

    @Before
    fun clearStaleState() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        Benchmark.drawPath = "gl:pending"
    }

    /** Drives a finished minimum-size capture (60 frames at the GBA tick). */
    private fun finishCaptureWithChain(chain: String?, drawPath: String): CaptureResult {
        val base = 1_000_000_000L
        val frames = 60
        assertTrue(Benchmark.startCapture(frames = frames, nowNanos = base, chain = chain))
        Benchmark.drawPath = drawPath
        for (i in 0..frames) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        return result!!
    }

    /** Pulls the "chain" value out of an export JSON string. */
    private fun exportedChain(json: String): String {
        val key = "\"chain\": \""
        val start = json.indexOf(key)
        assertTrue("export has no chain field", start >= 0)
        val valueStart = start + key.length
        val end = json.indexOf('"', valueStart)
        assertTrue("export chain value is unterminated", end > valueStart)
        return json.substring(valueStart, end)
    }

    private val mmpxLayerLabel =
        "upscaler=mmpx, colour=50%, de-dither=on, resolution=4k, " +
            "target=2160p, draw=gl:layers>deband>dither>scalefx2x>composite>rcas"
    private val layerDrawPath =
        "gl:layers>deband>dither>scalefx2x>composite>rcas"

    @Test
    fun layerCaptureWithMmpxPresetExportsScalefx2x() {
        val result = finishCaptureWithChain(mmpxLayerLabel, layerDrawPath)
        assertTrue(
            "result chain still names the preset: ${result.chain}",
            result.chain!!.startsWith("upscaler=scalefx2x, "),
        )
        val json = Benchmark.exportJson("fallback-chain")
        assertNotNull(json)
        val chain = exportedChain(json!!)
        assertTrue("exported label still says mmpx: $chain", chain.startsWith("upscaler=scalefx2x, "))
        assertFalse("exported label mentions mmpx anywhere: $chain", chain.contains("mmpx"))
    }

    @Test
    fun layerCaptureKeepsOtherLabelSegments() {
        finishCaptureWithChain(mmpxLayerLabel, layerDrawPath)
        val json = Benchmark.exportJson("fallback-chain")
        assertNotNull(json)
        assertEquals(
            "upscaler=scalefx2x, colour=50%, de-dither=on, resolution=4k, " +
                "target=2160p, draw=gl:layers>deband>dither>scalefx2x>composite>rcas",
            exportedChain(json!!),
        )
    }

    @Test
    fun phase1CaptureWithMmpxPresetExportsMmpx2x() {
        val label =
            "upscaler=mmpx, colour=50%, de-dither=on, resolution=4k, " +
                "target=2160p, draw=gl:dedither>mmpx2x>jinc2>rcas"
        val result = finishCaptureWithChain(label, "gl:dedither>mmpx2x>jinc2>rcas")
        assertTrue(
            "result chain does not say mmpx2x: ${result.chain}",
            result.chain!!.startsWith("upscaler=mmpx2x, "),
        )
        val json = Benchmark.exportJson("fallback-chain")
        assertNotNull(json)
        assertTrue(
            "exported label does not say mmpx2x: ${exportedChain(json!!)}",
            exportedChain(json!!).startsWith("upscaler=mmpx2x, "),
        )
    }

    @Test
    fun phase1CaptureWithScalefxPresetExportsScalefx3xRaa() {
        val label =
            "upscaler=scalefx, colour=50%, de-dither=on, resolution=1080p, " +
                "target=1080p, draw=gl:dedither>scalefx3x+raa>jinc2>rcas"
        finishCaptureWithChain(label, "gl:dedither>scalefx3x+raa>jinc2>rcas")
        val json = Benchmark.exportJson("fallback-chain")
        assertNotNull(json)
        assertTrue(
            "exported label does not say scalefx3x+raa: ${exportedChain(json!!)}",
            exportedChain(json!!).startsWith("upscaler=scalefx3x+raa, "),
        )
    }

    @Test
    fun staleFallbackChainCannotLeakMmpxIntoExport() {
        // The capture started with no chain at all (older caller);
        // the export-time fallback carries the setting as it was
        // after a mid-game change. The draw path at finish is the
        // layer chain, so the export must say scalefx2x anyway.
        finishCaptureWithChain(null, layerDrawPath)
        val json = Benchmark.exportJson(mmpxLayerLabel)
        assertNotNull(json)
        val chain = exportedChain(json!!)
        assertTrue("stale fallback leaked into the export: $chain", chain.startsWith("upscaler=scalefx2x, "))
        assertFalse("stale fallback leaked mmpx into the export: $chain", chain.contains("mmpx"))
    }

    @Test
    fun pendingDrawPathLeavesLabelUnchanged() {
        // No frame ever drew, so the draw path proves nothing and
        // the label is kept as-is rather than guessed at.
        finishCaptureWithChain(mmpxLayerLabel, "gl:pending")
        val json = Benchmark.exportJson("fallback-chain")
        assertNotNull(json)
        assertEquals(mmpxLayerLabel, exportedChain(json!!))
    }

    @Test
    fun upscalerFromDrawPathProvesEachStage() {
        assertEquals(
            "scalefx2x",
            upscalerFromDrawPath("gl:layers>deband>dither>scalefx2x>composite>rcas"),
        )
        assertEquals(
            "scalefx2x",
            upscalerFromDrawPath("gl:layers>scalefx2x>composite2x>jinc2>rcas"),
        )
        assertEquals(
            "scalefx2x",
            upscalerFromDrawPath("gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas"),
        )
        assertEquals("mmpx2x", upscalerFromDrawPath("gl:dedither>mmpx2x>jinc2>rcas"))
        assertEquals(
            "scalefx3x+raa",
            upscalerFromDrawPath("gl:dedither>scalefx3x+raa>jinc2>rcas"),
        )
        assertEquals(
            "scalefx3x+raa",
            upscalerFromDrawPath("gl:scalefx3x+raa[xbrz->scalefx]>jinc2>rcas"),
        )
        assertEquals(null, upscalerFromDrawPath("gl:pending"))
        assertEquals(null, upscalerFromDrawPath("gl:failed"))
    }

    @Test
    fun chainLabelForExportIsIdempotent() {
        val label =
            "upscaler=scalefx2x, colour=50%, de-dither=on, resolution=4k, " +
                "target=2160p, draw=gl:layers>deband>dither>scalefx2x>composite>rcas"
        assertEquals(label, chainLabelForExport(label, layerDrawPath))
        assertEquals(
            label,
            chainLabelForExport(chainLabelForExport(label, layerDrawPath), layerDrawPath),
        )
    }

    @Test
    fun chainLabelForExportRewritesOnlyTheUpscalerSegment() {
        assertEquals(
            "upscaler=scalefx2x, colour=50%, de-dither=on, resolution=4k, " +
                "target=2160p, draw=gl:layers>deband>dither>scalefx2x>composite>rcas",
            chainLabelForExport(mmpxLayerLabel, layerDrawPath),
        )
        assertEquals(
            "upscaler=scalefx3x+raa, colour=50%, de-dither=on, resolution=4k, " +
                "target=2160p, draw=gl:scalefx3x+raa[xbrz->scalefx]>jinc2>rcas",
            chainLabelForExport(
                "upscaler=xbrz, colour=50%, de-dither=on, resolution=4k, " +
                    "target=2160p, draw=gl:scalefx3x+raa[xbrz->scalefx]>jinc2>rcas",
                "gl:scalefx3x+raa[xbrz->scalefx]>jinc2>rcas",
            ),
        )
    }

    @Test
    fun chainLabelForExportLeavesLabelWithoutUpscalerAlone() {
        assertEquals("test-chain", chainLabelForExport("test-chain", layerDrawPath))
        assertEquals(mmpxLayerLabel, chainLabelForExport(mmpxLayerLabel, "gl:pending"))
    }
}
