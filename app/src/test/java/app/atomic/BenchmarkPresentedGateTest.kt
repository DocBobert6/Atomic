package app.atomic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — regression tests for the alpha.25 presented-clock gate
// (audit P1) and harness batch (audit P6/P7).
//
// The gate used to measure emu-loop cadence only: a capture could
// PASS while the frames never reached the player on pace, the export
// carried no presented intervals, a stale prime could inject a
// ~1,016 ms first interval, exports could name the wrong game/chain,
// short captures were discarded silently, and a capture on the
// fallback picture could PASS. These tests pin the new behaviour:
// PASS needs BOTH clocks, labels are snapshotted at finish, a
// discard is reported and clears the stale result, and gl_failed
// blocks a pass. Benchmark is a global object, so each test starts
// from a cancelled state with no result and a GL draw path.
// SPDX-License-Identifier: GPL-3.0-or-later

class BenchmarkPresentedGateTest {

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
        Benchmark.drawPath = "plain-bitmap"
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

    @Test
    fun presentedGatePassesWhenBothClocksClean() {
        val result = driveCapture()
        assertTrue(Benchmark.passesGate(result))
        assertTrue(Benchmark.deliveredPassesGate(result))
        assertTrue(Benchmark.presentedPassesGate(result))
        assertNull(Benchmark.gateFailReason(result))
        // The delivered clock closes the capture, so the last
        // presented frame lands after it: a 60-frame capture
        // records 59 presented intervals.
        assertEquals(59, result.presentedFrames)
        assertEquals(16.741, result.presentedP95Ms!!, 0.001)
        assertEquals(59, result.presentedIntervalsMs.size)
        assertEquals(16.741, result.presentedIntervalsMs[0], 0.001)
    }

    @Test
    fun presentedGateFailsWhenPresentedClockTooSlow() {
        // Delivered is clean; presented runs at 30 ms intervals.
        val result = driveCapture(presentedStepNs = 30_000_000L)
        assertTrue(Benchmark.deliveredPassesGate(result))
        assertFalse(Benchmark.presentedPassesGate(result))
        assertFalse(Benchmark.passesGate(result))
        assertEquals("Presented frames below the gate", Benchmark.gateFailReason(result))
        assertEquals(30.0, result.presentedP95Ms!!, 0.001)
        assertEquals(59, result.presentedDropped)
    }

    @Test
    fun presentedGateFailsWhenNoPresentedFrames() {
        val result = driveCapture(presentedStepNs = null)
        assertTrue(Benchmark.deliveredPassesGate(result))
        assertFalse(Benchmark.presentedPassesGate(result))
        assertFalse(Benchmark.passesGate(result))
        assertEquals(0, result.presentedFrames)
        assertNull(result.presentedAvgFps)
        assertTrue(result.presentedIntervalsMs.isEmpty())
    }

    @Test
    fun presentedGateFailsWhenPresentedCountTooLow() {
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
        assertFalse(Benchmark.presentedPassesGate(result))
        assertFalse(Benchmark.passesGate(result))
    }

    @Test
    fun glFailedCaptureCannotPass() {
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
        assertFalse(Benchmark.passesGate(result))
        assertEquals("GL failed — fallback picture", Benchmark.gateFailReason(result))
        assertTrue(Benchmark.exportJson("test-chain")!!.contains("\"gl_failed\": true"))
    }

    @Test
    fun plainBitmapDrawPathCannotPass() {
        Benchmark.drawPath = "plain-bitmap"
        val result = driveCapture()
        assertTrue(result.glFailed)
        assertFalse(Benchmark.passesGate(result))
        assertEquals("GL failed — fallback picture", Benchmark.gateFailReason(result))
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
        assertFalse(Benchmark.passesGate(result))
        assertEquals("Capture incomplete", Benchmark.gateFailReason(result))
    }

    @Test
    fun exportCarriesPresentedIntervalsAndLegs() {
        val result = driveCapture()
        assertTrue(Benchmark.passesGate(result))
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        for (field in listOf(
            "presented_p95_ms", "presented_p99_ms", "presented_worst_ms",
            "presented_one_percent_low_fps", "presented_dropped_frames",
            "presented_drop_percent", "presented_frames", "presented_intervals_ms",
            "gl_failed", "gate_delivered_pass", "gate_presented_pass",
        )) {
            assertTrue("missing field $field", json!!.contains("\"$field\":"))
        }
        assertTrue(json!!.contains("\"gl_failed\": false"))
        assertTrue(json.contains("\"gate_delivered_pass\": true"))
        assertTrue(json.contains("\"gate_presented_pass\": true"))
        assertTrue(
            json.contains(
                "\"gate\": \"delivered AND presented: avg>=59.5fps, p95<=18.0ms, drops<=1%\"",
            ),
        )
        assertEquals(59, result.presentedIntervalsMs.size)
    }
}
