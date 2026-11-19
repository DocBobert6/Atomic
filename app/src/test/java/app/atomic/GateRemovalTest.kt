package app.atomic

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// Alpha.54 — the fps gate is gone (Robert 2026-11-19: "Remove
// gate."). This file replaces BenchmarkPresentedGateTest: the
// harness behaviour it pinned (both clocks recorded, labels
// snapshotted at finish, discards reported, gl_failed recorded)
// stays and is still pinned here, but nothing judges a capture
// anymore — no passesGate, no gate fields in the export, no gate
// verdict on the Developer screen. A capture that failed the old
// gate exports the same numbers as before, with no verdict
// attached. Benchmark is a global object, so each test starts
// from a cancelled state with no result and a GL draw path.
// SPDX-License-Identifier: GPL-3.0-or-later

class GateRemovalTest {

    @Before
    fun resetHarness() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        Benchmark.drawPath = "gl:test"
        Benchmark.setCurrentGame(null)
    }

    @After
    fun restoreHarness() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
        Benchmark.drawPath = "gl:pending"
        Benchmark.setCurrentGame(null)
    }

    /** Drives a capture to completion: [frames] intervals at
     *  [deliveredStepNs] on the delivered clock and at
     *  [presentedStepNs] on the presented clock (null = no presented
     *  frames at all). All tests share one base timestamp so the
     *  live clocks can never prime a capture by accident (a stale
     *  live timestamp is always older than the base, so its age is
     *  negative — except in the two prime tests, which set their
     *  own timeline deliberately). */
    private fun driveCapture(
        frames: Int = 60,
        deliveredStepNs: Long = GBA_FRAME_INTERVAL_NANOS,
        presentedStepNs: Long? = GBA_FRAME_INTERVAL_NANOS,
        base: Long = 10_000_000_000L,
        chain: String? = null,
    ): CaptureResult {
        assertTrue(Benchmark.startCapture(frames = frames, nowNanos = base, chain = chain))
        for (i in 0..frames) {
            Benchmark.recordDelivered(base + i * deliveredStepNs)
            if (presentedStepNs != null) {
                Benchmark.recordPresented(base + i * presentedStepNs)
            }
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        return result!!
    }

    /** No gate field may appear in any export, whatever the numbers. */
    private fun assertNoGateVerdict(json: String) {
        for (field in listOf("gate_pass", "gate_delivered_pass", "gate_presented_pass")) {
            assertFalse("gate verdict field $field still exported", json.contains("\"$field\":"))
        }
        assertFalse("gate string still exported", json.contains("\"gate\":"))
    }

    @Test
    fun cleanCaptureRecordsBothClocks() {
        val result = driveCapture()
        // The delivered clock closes the capture, so the last
        // presented frame lands after it: a 60-frame capture
        // records 59 presented intervals.
        assertEquals(59, result.presentedFrames)
        assertEquals(16.741, result.presentedP95Ms!!, 0.001)
        assertEquals(59, result.presentedIntervalsMs.size)
        assertEquals(16.741, result.presentedIntervalsMs[0], 0.001)
    }

    @Test
    fun slowPresentedClockStillRecordsNumbers() {
        // Delivered is clean; presented runs at 30 ms intervals.
        val result = driveCapture(presentedStepNs = 30_000_000L)
        assertEquals(30.0, result.presentedP95Ms!!, 0.001)
        assertEquals(59, result.presentedDropped)
    }

    @Test
    fun noPresentedFramesRecordsEmptyPresented() {
        val result = driveCapture(presentedStepNs = null)
        assertEquals(0, result.presentedFrames)
        assertNull(result.presentedAvgFps)
        assertTrue(result.presentedIntervalsMs.isEmpty())
    }

    @Test
    fun lowPresentedCountRecords30Frames() {
        // Delivered runs 60 intervals; presented only 30.
        val base = 10_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
            if (i <= 30) Benchmark.recordPresented(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals(30, result!!.presentedFrames)
    }

    @Test
    fun glFailedCaptureRecordsGlFailed() {
        val base = 10_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
            Benchmark.recordPresented(base + i * GBA_FRAME_INTERVAL_NANOS)
            if (i == 30) Benchmark.noteGlFailed()
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertTrue(result!!.glFailed)
        assertTrue(Benchmark.exportJson("test-chain")!!.contains("\"gl_failed\": true"))
    }

    @Test
    fun glFailedDrawPathRecordsGlFailed() {
        Benchmark.drawPath = "gl:failed"
        val result = driveCapture()
        assertTrue(result.glFailed)
    }

    @Test
    fun stalePrimeDoesNotInjectGiantFirstInterval() {
        // Arm 500 ms after the last delivered frame: the old 1 s
        // prime window would prime from that stale timestamp and
        // record a ~516 ms first interval. The tightened ~33 ms
        // window must not prime, so the first interval is a real
        // frame interval.
        val last = 20_000_000_000L
        Benchmark.recordDelivered(last)
        val base = last + 500_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals(16.741, result!!.deliveredIntervalsMs[0], 0.5)
        assertTrue("worst ${result.worstMs}", result.worstMs!! < 30.0)
        assertEquals(0, result.dropped)
    }

    @Test
    fun freshPrimeWithinWindowStillWorks() {
        // Arm one frame interval after the last delivered frame:
        // the prime still applies, so exactly 60 timestamps yield
        // 60 intervals and the capture finishes.
        val last = 30_000_000_000L
        Benchmark.recordDelivered(last)
        val base = last + GBA_FRAME_INTERVAL_NANOS
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0 until 60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals(60, result!!.frames)
        assertEquals(16.741, result.deliveredIntervalsMs[0], 0.001)
    }

    @Test
    fun labelSnapshotAtFinish() {
        // Arming before launch records the previous game's title;
        // the result must name the game live at finish, and the
        // chain snapshotted at start — not whatever the caller
        // passes at export time.
        Benchmark.setCurrentGame("Game A")
        val base = 10_000_000_000L
        assertTrue(
            Benchmark.startCapture(frames = 60, nowNanos = base, chain = "chain-at-start"),
        )
        Benchmark.setCurrentGame("Game B")
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
            Benchmark.recordPresented(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals("Game B", result!!.game)
        assertEquals("chain-at-start", result.chain)
        assertEquals("gl:test", result.drawPath)
        val json = Benchmark.exportJson("different-chain")
        assertNotNull(json)
        assertTrue(json!!.contains("\"game\": \"Game B\""))
        assertTrue(json.contains("\"chain\": \"chain-at-start\""))
        assertTrue(json.contains("\"draw_path\": \"gl:test\""))
    }

    @Test
    fun discardClearsResultAndReportsOutcome() {
        // A completed capture is showing; stopping a second capture
        // early discards it, reports DISCARDED, and clears the
        // stale displayed result.
        driveCapture()
        assertNotNull(Benchmark.lastResult)
        val base = 10_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 600, nowNanos = base))
        for (i in 0..30) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        assertEquals(CaptureStopOutcome.DISCARDED, Benchmark.stopCapture())
        assertNull(Benchmark.lastResult)
        assertEquals(CaptureStopOutcome.NOT_RUNNING, Benchmark.stopCapture())
    }

    @Test
    fun stopKeepsPartialCapture() {
        val base = 10_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 600, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
            Benchmark.recordPresented(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        assertEquals(CaptureStopOutcome.FINISHED, Benchmark.stopCapture())
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertFalse(result!!.completed)
    }

    @Test
    fun exportCarriesPresentedIntervalsAndNoGateVerdict() {
        val result = driveCapture()
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        for (field in listOf(
            "presented_p95_ms", "presented_p99_ms", "presented_worst_ms",
            "presented_one_percent_low_fps", "presented_dropped_frames",
            "presented_drop_percent", "presented_frames", "presented_intervals_ms",
            "gl_failed",
        )) {
            assertTrue("missing field $field", json!!.contains("\"$field\":"))
        }
        assertTrue(json!!.contains("\"gl_failed\": false"))
        assertNoGateVerdict(json)
        assertEquals(59, result.presentedIntervalsMs.size)
    }

    @Test
    fun failingOldGateCaptureExportsWithoutVerdict() {
        // Presented at 30 ms intervals: p95 30 ms and ~98% drops —
        // a capture that FAILED the old gate (p95 <= 18.0 ms,
        // drops <= 1%). It still exports the same numbers, with
        // no verdict attached.
        val result = driveCapture(presentedStepNs = 30_000_000L)
        assertEquals(30.0, result.presentedP95Ms!!, 0.001)
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        assertTrue(json!!.contains("\"presented_p95_ms\": 30.000"))
        assertTrue(json.contains("\"presented_drop_percent\":"))
        assertNoGateVerdict(json)
    }

    // ---- The removal (source) ----

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun benchmarkSource(): String = sourceFile(
        "Benchmark.kt.txt",
        "src/main/java/app/atomic/Benchmark.kt",
        "app/src/main/java/app/atomic/Benchmark.kt",
    ).readText()

    private fun settingsSource(): String = sourceFile(
        "Settings.kt.txt",
        "src/main/java/app/atomic/Settings.kt",
        "app/src/main/java/app/atomic/Settings.kt",
    ).readText()

    @Test
    fun benchmarkSourceHasNoGateVerdict() {
        val text = benchmarkSource()
        for (symbol in listOf(
            "passesGate", "deliveredPassesGate", "presentedPassesGate",
            "gateFailReason", "GATE_MIN_AVG_FPS", "GATE_MAX_P95_MS",
            "GATE_MAX_DROP_PERCENT", "gate_pass", "gate_delivered_pass",
            "gate_presented_pass",
        )) {
            assertFalse("gate symbol $symbol still in Benchmark.kt", text.contains(symbol))
        }
        assertFalse("gate string still in Benchmark.kt", text.contains("\"gate\""))
    }

    @Test
    fun settingsSourceHasNoGateVerdict() {
        val text = settingsSource()
        assertFalse("gate verdict still on the Developer screen", text.contains("gateFailReason"))
        assertFalse("gate FAIL line still on the Developer screen", text.contains("Gate: FAIL"))
        assertFalse("gate PASS line still on the Developer screen", text.contains("Gate: PASS"))
    }
}
