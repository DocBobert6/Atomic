package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — per-phase frame timing (alpha.43, measurement only).
//
// Pins the pure half: per-phase mean / p95, the tail-frame
// classification by the report's rule, the ring buffer, and the
// export carrying the three series. The clock reads themselves
// (PlayerSession emu work + sleep, GlRenderer GL draw) cannot run
// host-side — verified by inspection, CI is the gate.
// SPDX-License-Identifier: GPL-3.0-or-later

class PhaseTimingTest {

    @Before
    fun clearStaleState() {
        Benchmark.cancelCapture()
        Benchmark.clearResult()
    }

    @Test fun `phase mean of a known series`() {
        assertEquals(5.0, phaseMean(doubleArrayOf(2.0, 4.0, 6.0, 8.0))!!, 1e-9)
    }

    @Test fun `phase mean of a single value is that value`() {
        assertEquals(3.5, phaseMean(doubleArrayOf(3.5))!!, 1e-9)
    }

    @Test fun `phase mean of an empty series is null`() {
        assertNull(phaseMean(doubleArrayOf()))
    }

    @Test fun `phase p95 uses the nearest-rank rule`() {
        // ceil(0.95 * 4) = 4th of 4 -> 8.0.
        assertEquals(8.0, phasePercentileMs(doubleArrayOf(2.0, 4.0, 6.0, 8.0), 95.0)!!, 1e-9)
        // ceil(0.95 * 20) = 19th of 1..20 -> 19.0.
        val twenty = DoubleArray(20) { (it + 1).toDouble() }
        assertEquals(19.0, phasePercentileMs(twenty, 95.0)!!, 1e-9)
        assertEquals(10.0, phasePercentileMs(twenty, 50.0)!!, 1e-9)
    }

    @Test fun `phase p95 of an empty series is null`() {
        assertNull(phasePercentileMs(doubleArrayOf(), 95.0))
    }

    @Test fun `large sleep overshoot with small work is sleep-bound`() {
        val frame = PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 10.0, sleepOvershootMs = 5.0, glDrawMs = 3.0)
        assertEquals(PhaseBound.SLEEP_BOUND, classifyPhaseFrame(frame))
    }

    @Test fun `overshoot exactly at the threshold is sleep-bound`() {
        val frame = PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 10.0, sleepOvershootMs = 4.0, glDrawMs = null)
        assertEquals(PhaseBound.SLEEP_BOUND, classifyPhaseFrame(frame))
    }

    @Test fun `large work is work-bound`() {
        val frame = PhaseFrame(emuWorkMs = 14.0, sleepRequestedMs = 2.0, sleepOvershootMs = 0.5, glDrawMs = 3.0)
        assertEquals(PhaseBound.WORK_BOUND, classifyPhaseFrame(frame))
    }

    @Test fun `work exactly at the threshold is work-bound`() {
        val frame = PhaseFrame(emuWorkMs = 12.0, sleepRequestedMs = 2.0, sleepOvershootMs = 0.5, glDrawMs = null)
        assertEquals(PhaseBound.WORK_BOUND, classifyPhaseFrame(frame))
    }

    @Test fun `large work wins over large overshoot`() {
        // Both large: the frame did 12 ms of work, so it was
        // work-bound even though its sleep also overshot.
        val frame = PhaseFrame(emuWorkMs = 13.0, sleepRequestedMs = 2.0, sleepOvershootMs = 6.0, glDrawMs = 3.0)
        assertEquals(PhaseBound.WORK_BOUND, classifyPhaseFrame(frame))
    }

    @Test fun `no overshoot and no large work is neither`() {
        val frame = PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 14.0, sleepOvershootMs = 0.5, glDrawMs = 3.0)
        assertEquals(PhaseBound.NEITHER, classifyPhaseFrame(frame))
    }

    @Test fun `overshoot just under the threshold is neither`() {
        val frame = PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 10.0, sleepOvershootMs = 3.999, glDrawMs = null)
        assertEquals(PhaseBound.NEITHER, classifyPhaseFrame(frame))
    }

    @Test fun `summary aggregates means and p95s per phase`() {
        val frames = listOf(
            PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 14.0, sleepOvershootMs = 0.5, glDrawMs = 3.0),
            PhaseFrame(emuWorkMs = 4.0, sleepRequestedMs = 12.0, sleepOvershootMs = 1.5, glDrawMs = 5.0),
            PhaseFrame(emuWorkMs = 5.0, sleepRequestedMs = 10.0, sleepOvershootMs = 2.5, glDrawMs = null),
        )
        val summary = summarizePhases(frames)
        assertEquals(3, summary.frames)
        assertEquals(11.0 / 3.0, summary.emuWorkMeanMs!!, 1e-9)
        assertEquals(5.0, summary.emuWorkP95Ms!!, 1e-9)
        assertEquals(12.0, summary.sleepRequestedMeanMs!!, 1e-9)
        assertEquals(1.5, summary.sleepOvershootMeanMs!!, 1e-9)
        assertEquals(2.5, summary.sleepOvershootP95Ms!!, 1e-9)
        // GL mean/p95 cover only the two frames that had a draw.
        assertEquals(4.0, summary.glDrawMeanMs!!, 1e-9)
        assertEquals(5.0, summary.glDrawP95Ms!!, 1e-9)
        assertEquals(0, summary.tailFrames)
    }

    @Test fun `summary counts tail frames by bound`() {
        val frames = listOf(
            // Total 2 + 14 + 0.5 = 16.5: not a tail frame.
            PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 14.0, sleepOvershootMs = 0.5, glDrawMs = 3.0),
            // Total 2 + 12 + 5 = 19: tail, sleep-bound.
            PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 12.0, sleepOvershootMs = 5.0, glDrawMs = 3.0),
            // Total 14 + 4 + 0.5 = 18.5: tail, work-bound.
            PhaseFrame(emuWorkMs = 14.0, sleepRequestedMs = 4.0, sleepOvershootMs = 0.5, glDrawMs = 3.0),
            // Total 3 + 15 + 0.5 = 18.5: tail, neither.
            PhaseFrame(emuWorkMs = 3.0, sleepRequestedMs = 15.0, sleepOvershootMs = 0.5, glDrawMs = null),
        )
        val summary = summarizePhases(frames)
        assertEquals(3, summary.tailFrames)
        assertEquals(1, summary.tailSleepBoundFrames)
        assertEquals(1, summary.tailWorkBoundFrames)
        assertEquals(1, summary.tailNeitherFrames)
    }

    @Test fun `summary of no frames is empty with null means`() {
        val summary = summarizePhases(emptyList())
        assertEquals(0, summary.frames)
        assertNull(summary.emuWorkMeanMs)
        assertNull(summary.emuWorkP95Ms)
        assertNull(summary.glDrawMeanMs)
        assertNull(summary.glDrawP95Ms)
        assertEquals(0, summary.tailFrames)
    }

    @Test fun `summary with no draws has null GL means`() {
        val frames = listOf(
            PhaseFrame(emuWorkMs = 2.0, sleepRequestedMs = 14.0, sleepOvershootMs = 0.5, glDrawMs = null),
        )
        val summary = summarizePhases(frames)
        assertNull(summary.glDrawMeanMs)
        assertNull(summary.glDrawP95Ms)
        assertNotNull(summary.emuWorkMeanMs)
    }

    @Test fun `ring keeps arrival order and wraps`() {
        val ring = PhaseTimingRing(3)
        ring.add(1.0, 10.0, 0.1, 2.0)
        ring.add(2.0, 10.0, 0.2, 3.0)
        ring.add(3.0, 10.0, 0.3, null)
        ring.add(4.0, 10.0, 0.4, 5.0)
        ring.add(5.0, 10.0, 0.5, 6.0)
        assertEquals(3, ring.size)
        val frames = ring.framesInOrder()
        assertEquals(3, frames.size)
        assertEquals(3.0, frames[0].emuWorkMs, 1e-9)
        assertEquals(4.0, frames[1].emuWorkMs, 1e-9)
        assertEquals(5.0, frames[2].emuWorkMs, 1e-9)
        assertNull(frames[0].glDrawMs)
        assertEquals(6.0, frames[2].glDrawMs!!, 1e-9)
    }

    @Test fun `ring reset empties it`() {
        val ring = PhaseTimingRing(3)
        ring.add(1.0, 10.0, 0.1, 2.0)
        ring.reset()
        assertEquals(0, ring.size)
        assertTrue(ring.framesInOrder().isEmpty())
    }

    @Test fun `capture records phases and the export carries the three series`() {
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        // Drive a minimum-size capture the same way
        // BenchmarkExportTest does (61 deliveries -> 60 intervals),
        // recording one phase per delivery while the capture is open.
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
            Benchmark.recordGlDraw(3_000_000L)
            Benchmark.recordPhase(2_000_000L, 14_000_000L, 500_000L)
        }
        val result = Benchmark.lastResult
        assertNotNull(result)
        assertEquals(60, result!!.frames)
        // The closing delivery ends the capture before its phase
        // arrives, so the phase series holds 60 of the 61 deliveries.
        assertEquals(60, result.phaseFrames.size)
        assertEquals(2.0, result.phaseFrames[0].emuWorkMs, 1e-9)
        assertEquals(14.0, result.phaseFrames[0].sleepRequestedMs, 1e-9)
        assertEquals(0.5, result.phaseFrames[0].sleepOvershootMs, 1e-9)
        assertEquals(3.0, result.phaseFrames[0].glDrawMs!!, 1e-9)
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        for (field in listOf(
            "emu_work_ms", "sleep_requested_ms", "sleep_overshoot_ms", "gl_draw_ms",
            "phase_frames", "phase_emu_work_mean_ms", "phase_emu_work_p95_ms",
            "phase_sleep_requested_mean_ms", "phase_sleep_overshoot_mean_ms",
            "phase_sleep_overshoot_p95_ms", "phase_gl_draw_mean_ms", "phase_gl_draw_p95_ms",
            "phase_tail_frames", "phase_tail_sleep_bound_frames",
            "phase_tail_work_bound_frames", "phase_tail_neither_frames",
        )) {
            assertTrue("missing field $field", json!!.contains("\"$field\":"))
        }
        assertTrue(json!!.contains("\"phase_frames\": 60"))
        assertTrue(json.contains("\"phase_emu_work_mean_ms\": 2.000"))
    }

    @Test fun `export without phases still carries null phase means`() {
        val base = 1_000_000_000L
        assertTrue(Benchmark.startCapture(frames = 60, nowNanos = base))
        for (i in 0..60) {
            Benchmark.recordDelivered(base + i * GBA_FRAME_INTERVAL_NANOS)
        }
        assertNotNull(Benchmark.lastResult)
        val json = Benchmark.exportJson("test-chain")
        assertNotNull(json)
        assertTrue(json!!.contains("\"phase_frames\": 0"))
        assertTrue(json.contains("\"phase_emu_work_mean_ms\": null"))
        assertTrue(json.contains("\"phase_gl_draw_mean_ms\": null"))
    }
}
