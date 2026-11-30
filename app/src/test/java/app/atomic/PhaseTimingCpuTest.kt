package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Alpha.67 (M1) — the CPU-side block timings in the phase
// records: defaults, ring storage with nulls, and the means
// over the frames that ran each block.
// SPDX-License-Identifier: GPL-3.0-or-later
class PhaseTimingCpuTest {

    @Test
    fun `CPU block fields default to null`() {
        val frame = PhaseFrame(
            emuWorkMs = 2.0, sleepRequestedMs = 10.0,
            sleepOvershootMs = 0.5, glDrawMs = 3.0,
        )
        assertNull(frame.cpuUploadMs)
        assertNull(frame.cpuHashMs)
        assertNull(frame.cpuMotionMs)
        assertNull(frame.cpuFillMs)
    }

    @Test
    fun `ring stores and returns CPU block values in order`() {
        val ring = PhaseTimingRing(capacity = 3)
        ring.add(2.0, 10.0, 0.5, 3.0, cpuUploadMs = 1.0, cpuHashMs = 0.2, cpuMotionMs = 0.3, cpuFillMs = 0.1)
        ring.add(2.0, 10.0, 0.5, 3.0)
        ring.add(2.0, 10.0, 0.5, 3.0, cpuUploadMs = 1.5)
        val frames = ring.framesInOrder()
        assertEquals(3, frames.size)
        assertEquals(1.0, frames[0].cpuUploadMs)
        assertEquals(0.2, frames[0].cpuHashMs)
        assertEquals(0.3, frames[0].cpuMotionMs)
        assertEquals(0.1, frames[0].cpuFillMs)
        assertNull(frames[1].cpuUploadMs)
        assertNull(frames[1].cpuHashMs)
        assertNull(frames[1].cpuMotionMs)
        assertNull(frames[1].cpuFillMs)
        assertEquals(1.5, frames[2].cpuUploadMs)
        assertNull(frames[2].cpuHashMs)
    }

    @Test
    fun `summary means cover only the frames that ran each block`() {
        val frames = listOf(
            PhaseFrame(2.0, 10.0, 0.5, 3.0, cpuUploadMs = 1.0, cpuHashMs = 0.2, cpuMotionMs = 0.3, cpuFillMs = 0.1),
            PhaseFrame(2.0, 10.0, 0.5, 3.0, cpuUploadMs = 3.0),
            PhaseFrame(2.0, 10.0, 0.5, 3.0),
        )
        val summary = summarizePhases(frames)
        assertEquals(2.0, summary.cpuUploadMeanMs)
        assertEquals(0.2, summary.cpuHashMeanMs)
        assertEquals(0.3, summary.cpuMotionMeanMs)
        assertEquals(0.1, summary.cpuFillMeanMs)
    }

    @Test
    fun `summary means are null when no frame ran a block`() {
        val frames = listOf(
            PhaseFrame(2.0, 10.0, 0.5, 3.0),
            PhaseFrame(2.0, 10.0, 0.5, 3.0),
        )
        val summary = summarizePhases(frames)
        assertNull(summary.cpuUploadMeanMs)
        assertNull(summary.cpuHashMeanMs)
        assertNull(summary.cpuMotionMeanMs)
        assertNull(summary.cpuFillMeanMs)
    }
}
