package app.atomic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Alpha.67 (M1) — the ablation snapshot and the CPU-block
// series in the benchmark capture and its export: a capture
// carries the groups skipped when it started, the timer-query
// availability live at finish, and the per-frame CPU block
// values that the export JSON reports.
// SPDX-License-Identifier: GPL-3.0-or-later
class BenchmarkM1Test {

    @Before
    fun clearState() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        M1Ablation.clearAll()
        Benchmark.timerQueryAvailable = null
    }

    @After
    fun resetState() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        M1Ablation.clearAll()
        Benchmark.timerQueryAvailable = null
    }

    /** Drives a finished minimum-size capture (60 frames at the GBA tick), recording one phase per frame. */
    private fun finishCapture(frames: Int = 60): CaptureResult {
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = frames, nowNanos = base))
        for (i in 0..frames) {
            Benchmark.recordCpuBlocks(1_000_000L, 200_000L, 300_000L, 100_000L)
            Benchmark.recordPhase(2_000_000L, 10_000_000L, 500_000L)
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        return result!!
    }

    @Test
    fun `capture carries the groups skipped when it started`() {
        M1Ablation.setSkipped(M1Group.LAYER_SCALEX, true)
        M1Ablation.setSkipped(M1Group.RCAS, true)
        val result = finishCapture()
        assertEquals(listOf("layer-scalefx", "rcas"), result.ablationSkipped)
    }

    @Test
    fun `a toggle flipped mid-capture does not relabel the result`() {
        M1Ablation.setSkipped(M1Group.COMPOSITE, true)
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        M1Ablation.setSkipped(M1Group.COMPOSITE, false)
        M1Ablation.setSkipped(M1Group.DEBAND, true)
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals(listOf("composite"), result!!.ablationSkipped)
    }

    @Test
    fun `capture with nothing skipped carries an empty ablation`() {
        val result = finishCapture()
        assertTrue(result.ablationSkipped.isEmpty())
    }

    @Test
    fun `capture carries the timer-query availability live at finish`() {
        Benchmark.timerQueryAvailable = true
        val result = finishCapture()
        assertEquals(true, result.timerQueryAvailable)
    }

    @Test
    fun `timer-query availability is null when never reported`() {
        val result = finishCapture()
        assertNull(result.timerQueryAvailable)
    }

    @Test
    fun `phase records carry the CPU block values`() {
        val result = finishCapture()
        assertTrue(result.phaseFrames.isNotEmpty())
        for (frame in result.phaseFrames) {
            assertEquals(1.0, frame.cpuUploadMs)
            assertEquals(0.2, frame.cpuHashMs)
            assertEquals(0.3, frame.cpuMotionMs)
            assertEquals(0.1, frame.cpuFillMs)
        }
    }

    @Test
    fun `export JSON carries the ablation and the CPU series`() {
        M1Ablation.setSkipped(M1Group.XBR_PASS1, true)
        Benchmark.timerQueryAvailable = false
        finishCapture()
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        assertTrue(json!!.contains("\"ablation_skipped\": [\"xbr-lv2-pass1\"]"))
        assertTrue(json.contains("\"ext_disjoint_timer_query\": false"))
        assertTrue(json.contains("\"cpu_upload_mean_ms\": 1.000"))
        assertTrue(json.contains("\"cpu_hash_mean_ms\": 0.200"))
        assertTrue(json.contains("\"cpu_motion_mean_ms\": 0.300"))
        assertTrue(json.contains("\"cpu_fill_mean_ms\": 0.100"))
        assertTrue(json.contains("\"cpu_upload_ms\": [1.000"))
        assertTrue(json.contains("\"cpu_hash_ms\": [0.200"))
        assertTrue(json.contains("\"cpu_motion_ms\": [0.300"))
        assertTrue(json.contains("\"cpu_fill_ms\": [0.100"))
    }

    @Test
    fun `export JSON carries an empty ablation and a null timer query by default`() {
        finishCapture()
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        assertTrue(json!!.contains("\"ablation_skipped\": []"))
        assertTrue(json.contains("\"ext_disjoint_timer_query\": null"))
    }
}
