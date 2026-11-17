package app.atomic

import kotlin.math.ceil

// Atomic — frame-time statistics core.
//
// Pure Kotlin: no Android classes, no allocations in the hot path,
// so it is unit-testable on the JVM (see BenchmarkStatsTest).
// The harness (Benchmark) owns the timestamps; this class owns the
// ring buffer and the math.
//
// "Dropped" means a frame that arrived more than 1.5x late against
// the GBA's nominal 59.73 fps tick (16.741 ms): the game visibly
// stuttered for that frame.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The GBA's native frame interval: 59.73 fps. */
const val GBA_FRAME_INTERVAL_NANOS = 16_741_000L

/** A frame interval longer than this counts as dropped (1.5x nominal). */
const val DROPPED_FRAME_THRESHOLD_NANOS = 25_111_500L

/** Summary of a window of frame intervals. Nulls mean "no frames yet". */
data class FrameSummary(
    val count: Int,
    val avgFps: Double?,
    val p50Ms: Double?,
    val p95Ms: Double?,
    val p99Ms: Double?,
    val worstMs: Double?,
    val onePercentLowFps: Double?,
    val dropped: Int,
) {
    val dropPercent: Double? get() = if (count > 0) dropped * 100.0 / count else null
}

/**
 * Fixed-size ring buffer of frame intervals, in nanoseconds.
 *
 * Hot path ([addTimestamp] / [add]) writes one Long into the array
 * and moves an index: no allocation, no logging, no sorting.
 * Sorting happens only in [snapshot], which the UI calls at most
 * a couple of times a second — never per frame.
 */
class FrameStats(private val capacity: Int = 1200) {
    private val intervals = LongArray(capacity)
    private var count = 0
    private var writeIndex = 0
    private var lastTimestampNanos: Long = 0L

    val size: Int get() = count

    /** The last timestamp recorded, or 0 if none. Used to prime a
     *  fresh capture so its first frame yields a real interval. */
    val lastTimestamp: Long get() = lastTimestampNanos

    /**
     * Sets the previous-timestamp baseline without recording an
     * interval, so the next [addTimestamp] measures from [timestamp].
     * Only call on a fresh (empty) stats object.
     */
    fun primeTimestamp(timestamp: Long) {
        if (count == 0) lastTimestampNanos = timestamp
    }

    /**
     * Records a frame timestamp; the interval since the previous
     * timestamp is stored. The first timestamp stores nothing (there
     * is no interval yet), and a non-positive interval is ignored.
     */
    fun addTimestamp(nowNanos: Long) {
        if (lastTimestampNanos != 0L) {
            val interval = nowNanos - lastTimestampNanos
            if (interval > 0) add(interval)
        }
        lastTimestampNanos = nowNanos
    }

    fun add(intervalNanos: Long) {
        if (intervalNanos <= 0) return
        intervals[writeIndex] = intervalNanos
        writeIndex = (writeIndex + 1) % capacity
        if (count < capacity) count++
    }

    fun reset() {
        count = 0
        writeIndex = 0
        lastTimestampNanos = 0L
    }

    /** Intervals in arrival order, oldest first. Snapshot-time copy only. */
    fun intervalsInOrder(): LongArray {
        val out = LongArray(count)
        for (i in 0 until count) {
            out[i] = intervals[(writeIndex - count + i).mod(capacity)]
        }
        return out
    }

    /** Summary over the last [lastN] intervals (0 = all stored). */
    fun snapshot(lastN: Int = 0): FrameSummary {
        val n = if (lastN <= 0) count else minOf(lastN, count)
        if (n == 0) return FrameSummary(0, null, null, null, null, null, null, 0)
        val window = LongArray(n)
        for (i in 0 until n) {
            window[i] = intervals[(writeIndex - n + i).mod(capacity)]
        }
        return summarize(window)
    }

    companion object {
        /** Pure summary over an explicit interval array, in nanoseconds. */
        fun summarize(intervals: LongArray): FrameSummary {
            if (intervals.isEmpty()) {
                return FrameSummary(0, null, null, null, null, null, null, 0)
            }
            val sorted = intervals.sortedArray()
            val mean = intervals.sumOf { it.toDouble() } / intervals.size
            val avgFps = 1_000_000_000.0 / mean
            // Slowest 1% (at least one frame), averaged: the 1% low fps.
            val slowCount = maxOf(1, ceil(intervals.size * 0.01).toInt())
            var slowSum = 0.0
            for (i in 0 until slowCount) {
                slowSum += sorted[sorted.size - 1 - i].toDouble()
            }
            val onePercentLowFps = 1_000_000_000.0 / (slowSum / slowCount)
            var dropped = 0
            for (interval in intervals) {
                if (interval > DROPPED_FRAME_THRESHOLD_NANOS) dropped++
            }
            return FrameSummary(
                count = intervals.size,
                avgFps = avgFps,
                p50Ms = percentileMs(sorted, 50.0),
                p95Ms = percentileMs(sorted, 95.0),
                p99Ms = percentileMs(sorted, 99.0),
                worstMs = sorted.last().toDouble() / 1_000_000.0,
                onePercentLowFps = onePercentLowFps,
                dropped = dropped,
            )
        }

        /** Nearest-rank percentile of a sorted array, in milliseconds. */
        private fun percentileMs(sorted: LongArray, percent: Double): Double {
            val rank = ceil(percent / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1].toDouble() / 1_000_000.0
        }
    }
}
