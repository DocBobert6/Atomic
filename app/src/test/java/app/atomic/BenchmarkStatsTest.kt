package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — pure JVM unit tests for the benchmark statistics core.
// No Robolectric, no Android classes, no native code.
// SPDX-License-Identifier: GPL-3.0-or-later
class BenchmarkStatsTest {

    @Test
    fun `empty stats summarise to zero count and nulls`() {
        val summary = FrameStats().snapshot()
        assertEquals(0, summary.count)
        assertNull(summary.avgFps)
        assertNull(summary.p95Ms)
        assertNull(summary.worstMs)
        assertNull(summary.onePercentLowFps)
        assertEquals(0, summary.dropped)
        assertNull(summary.dropPercent)
    }

    @Test
    fun `first timestamp stores no interval`() {
        val stats = FrameStats()
        stats.addTimestamp(1_000_000_000L)
        assertEquals(0, stats.size)
        stats.addTimestamp(1_000_000_000L + GBA_FRAME_INTERVAL_NANOS)
        assertEquals(1, stats.size)
    }

    @Test
    fun `steady GBA-rate frames give 59_73 fps with no drops`() {
        val stats = FrameStats()
        repeat(600) { stats.add(GBA_FRAME_INTERVAL_NANOS) }
        val summary = stats.snapshot()
        assertEquals(600, summary.count)
        // 1e9 / 16,741,000 = 59.7336 fps.
        assertEquals(59.734, summary.avgFps!!, 0.001)
        assertEquals(16.741, summary.p95Ms!!, 0.001)
        assertEquals(16.741, summary.worstMs!!, 0.001)
        assertEquals(59.734, summary.onePercentLowFps!!, 0.001)
        assertEquals(0, summary.dropped)
    }

    @Test
    fun `one slow frame is the worst and the 1 percent low`() {
        val intervals = LongArray(100) { 16_000_000L }.also { it[99] = 100_000_000L }
        val summary = FrameStats.summarize(intervals)
        assertEquals(100, summary.count)
        // 99 frames at 16 ms, 1 at 100 ms: p95 is still 16 ms.
        assertEquals(16.0, summary.p95Ms!!, 0.001)
        assertEquals(100.0, summary.worstMs!!, 0.001)
        // Slowest 1% of 100 frames is the single 100 ms frame: 10 fps.
        assertEquals(10.0, summary.onePercentLowFps!!, 0.001)
        assertEquals(1, summary.dropped)
        assertEquals(1.0, summary.dropPercent!!, 0.001)
    }

    @Test
    fun `1 percent low averages the slowest 1 percent`() {
        // 200 frames: 198 at 16 ms, 2 at 50 ms. Slowest 1% is 2 frames.
        val intervals = LongArray(200) { 16_000_000L }.also {
            it[198] = 50_000_000L
            it[199] = 50_000_000L
        }
        val summary = FrameStats.summarize(intervals)
        // 1e9 / 50,000,000 = 20 fps.
        assertEquals(20.0, summary.onePercentLowFps!!, 0.001)
        assertEquals(2, summary.dropped)
    }

    @Test
    fun `drop threshold is 1_5x the nominal frame`() {
        // 25 ms is inside the threshold; 30 ms is a drop.
        val intervals = longArrayOf(25_000_000L, 30_000_000L, 16_741_000L)
        val summary = FrameStats.summarize(intervals)
        assertEquals(1, summary.dropped)
    }

    @Test
    fun `p95 is the nearest-rank percentile`() {
        // 100 intervals, 1..100 ms: p95 is the 95th smallest, 95 ms.
        val intervals = LongArray(100) { (it + 1) * 1_000_000L }
        val summary = FrameStats.summarize(intervals)
        assertEquals(95.0, summary.p95Ms!!, 0.001)
        assertEquals(50.0, summary.p50Ms!!, 0.001)
        assertEquals(99.0, summary.p99Ms!!, 0.001)
        assertEquals(100.0, summary.worstMs!!, 0.001)
    }

    @Test
    fun `single interval summarises to itself`() {
        val summary = FrameStats.summarize(longArrayOf(20_000_000L))
        assertEquals(1, summary.count)
        assertEquals(50.0, summary.avgFps!!, 0.001)
        assertEquals(20.0, summary.p95Ms!!, 0.001)
        assertEquals(50.0, summary.onePercentLowFps!!, 0.001)
        assertEquals(0, summary.dropped)
    }

    @Test
    fun `ring buffer keeps only the newest intervals`() {
        val stats = FrameStats(capacity = 10)
        repeat(25) { stats.add(16_000_000L) }
        stats.add(100_000_000L)
        assertEquals(10, stats.size)
        // The last 10 intervals are nine 16 ms frames and the 100 ms one.
        val summary = stats.snapshot()
        assertEquals(100.0, summary.worstMs!!, 0.001)
        assertEquals(1, summary.dropped)
    }

    @Test
    fun `snapshot window covers only the last N intervals`() {
        val stats = FrameStats()
        repeat(90) { stats.add(16_000_000L) }
        repeat(10) { stats.add(100_000_000L) }
        val all = stats.snapshot()
        assertEquals(100, all.count)
        assertEquals(10, all.dropped)
        // Last 10 intervals are all slow: avg 10 fps, no p95 surprise.
        val last10 = stats.snapshot(lastN = 10)
        assertEquals(10, last10.count)
        assertEquals(10.0, last10.avgFps!!, 0.001)
        assertEquals(100.0, last10.p95Ms!!, 0.001)
        assertEquals(10, last10.dropped)
    }

    @Test
    fun `intervals come back in arrival order`() {
        val stats = FrameStats(capacity = 4)
        stats.add(11_000_000L)
        stats.add(22_000_000L)
        stats.add(33_000_000L)
        stats.add(44_000_000L)
        stats.add(55_000_000L)
        assertTrue(
            longArrayOf(22_000_000L, 33_000_000L, 44_000_000L, 55_000_000L)
                .contentEquals(stats.intervalsInOrder()),
        )
    }
}
