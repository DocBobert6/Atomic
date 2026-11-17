package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — regression tests for the alpha.13 benchmark-export fix.
//
// "Export result (JSON)" used to write to the app's private
// filesDir/benchmarks/, which no file manager can see, while the
// button claimed "Saved to benchmarks/...". The export now goes to
// Downloads/benchmarks through MediaStore on Android 10+, with the
// private directory as the fallback; the notice always names the
// true location. These tests pin the pure parts: the filename, the
// JSON shape, the MediaStore values, and the notice text. The
// MediaStore insert itself is Android-only and is not tested here.
// Benchmark is a global object, so each test starts from a
// cancelled state with no result.
// SPDX-License-Identifier: GPL-3.0-or-later

class BenchmarkExportTest {

    @Before
    fun clearStaleState() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
    }

    /** Drives a finished minimum-size capture (60 frames at the GBA tick). */
    private fun finishCapture(frames: Int = 60): CaptureResult {
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = frames, nowNanos = base))
        for (i in 0..frames) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        return result!!
    }

    @Test
    fun exportFileNameMatchesExpectedPattern() {
        assertTrue(
            Benchmark.exportFileName().matches(Regex("atomic-benchmark-\\d{8}-\\d{6}\\.json")),
        )
    }

    @Test
    fun exportJsonIsNullWithoutResult() {
        assertNull(Benchmark.exportJson("test-chain"))
    }

    @Test
    fun exportJsonKeepsEveryField() {
        finishCapture()
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        for (field in listOf(
            "app", "core", "core_pin", "device", "game", "chain", "draw_path",
            "output_target_height_px", "capture_frames", "capture_target_frames",
            "capture_completed", "duration_ms", "avg_fps", "p95_ms", "p99_ms",
            "worst_ms", "one_percent_low_fps", "dropped_frames", "drop_percent",
            "presented_avg_fps", "gate_pass", "gate", "delivered_intervals_ms",
        )) {
            assertTrue("missing field $field", json!!.contains("\"$field\":"))
        }
        assertTrue(json!!.contains("\"chain\": \"test-chain\""))
        assertTrue(json.contains("\"capture_frames\": 60"))
        assertTrue(json.contains("\"app\": \"$APP_VERSION\""))
    }

    @Test
    fun mediaStoreValuesPointAtDownloadsBenchmarks() {
        assertEquals("benchmarks", Benchmark.EXPORT_DOWNLOADS_SUBFOLDER)
        assertEquals("Download/benchmarks", Benchmark.EXPORT_RELATIVE_PATH)
        assertEquals("application/json", Benchmark.EXPORT_MIME_TYPE)
    }

    @Test
    fun noticeTextNamesTheTrueLocation() {
        assertEquals(
            "Saved to Downloads/benchmarks/atomic-benchmark-20261117-170000.json",
            ExportOutcome.Downloads("atomic-benchmark-20261117-170000.json").noticeText(),
        )
        assertEquals(
            "Saved to app storage/benchmarks/atomic-benchmark-20261117-170000.json",
            ExportOutcome.Private("atomic-benchmark-20261117-170000.json").noticeText(),
        )
        assertEquals("Export failed", ExportOutcome.Failed.noticeText())
    }

    @Test
    fun exportResultWritesTheSameJsonToThePrivateFile() {
        finishCapture()
        val tmp = File.createTempFile("atomic-export-test", "")
        tmp.delete()
        tmp.mkdirs()
        try {
            val file = Benchmark.exportResult(tmp, "test-chain")
            assertNotNull(file)
            assertEquals("benchmarks", file!!.parentFile!!.name)
            assertTrue(file.name.matches(Regex("atomic-benchmark-\\d{8}-\\d{6}\\.json")))
            assertEquals(Benchmark.exportJson("test-chain"), file.readText())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun exportResultReturnsNullWithoutResult() {
        val tmp = File.createTempFile("atomic-export-test", "")
        tmp.delete()
        tmp.mkdirs()
        try {
            assertNull(Benchmark.exportResult(tmp, "test-chain"))
        } finally {
            tmp.deleteRecursively()
        }
    }
}
