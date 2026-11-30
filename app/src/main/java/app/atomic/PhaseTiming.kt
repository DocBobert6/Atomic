package app.atomic

import kotlin.math.ceil

// Atomic — per-phase frame timing (alpha.43, measurement only).
//
// The fps gate (removed in alpha.54) failed on the tail (avg
// 59.04–59.17 vs 59.5; p95 22.5–23.9 ms vs 18.0), and the
// perf-rework report (~/workspace/atomic/audit-perf-rework/
// REPORT.md §1) shows neither gate clock measures the GL draw,
// vsync, or the panel —
// the tail lives upstream, inside the emu loop, but whether it is
// sleep/scheduling-bound or work-bound is UNPROVEN. This file is
// the harness that decides it: one record per delivered frame
// with three phases — emu work (nativeRunFrame + fetches), the
// pacing sleep (requested vs actually slept), and the GL draw
// (from onDrawFrame) — plus the pure aggregation and the
// tail-frame classification by the report's rule.
//
// Pure Kotlin: no Android classes, no allocations in the hot path,
// so it is unit-testable on the JVM (see PhaseTimingTest). The
// clock reads themselves live in PlayerSession (emu work, sleep)
// and GlRenderer (GL draw) and cannot run host-side — verify by
// inspection and let CI be the gate.
//
// Pairing rule (honest, not exact): the GL draw for a frame runs
// while the emu thread sleeps after requesting the render, so the
// draw attached to a frame's record is the most recently
// completed draw when the frame's sleep ends — normally this
// frame's draw. If the GL thread is behind, it is the previous
// frame's draw, and the same value can appear on two consecutive
// records. The export carries the raw series, so the pairing can
// be checked from the file.
//
// Overhead: four System.nanoTime() reads per delivered frame
// (work start/end, sleep start/end) + one volatile write per GL
// draw + one ring-buffer write per frame while a capture runs.
// The ring writes into preallocated arrays — no allocation in the
// hot path. PhaseFrame objects are created only when a capture
// finishes (snapshot time). Nothing about pacing, rendering, or
// the picture changes: the numbers must read the same as
// alpha.42 within run-to-run noise.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One delivered frame's three phases, in milliseconds. */
data class PhaseFrame(
    /** nativeRunFrame + the layer/tile/affine fetches. */
    val emuWorkMs: Double,
    /** The pacing sleep the loop asked for (0 when no sleep). */
    val sleepRequestedMs: Double,
    /** How much longer the sleep actually took (0 when no sleep). */
    val sleepOvershootMs: Double,
    /** The most recently completed GL draw, or null when no draw
     *  had completed yet (the first frames of a capture). */
    val glDrawMs: Double?,
    /** Alpha.67 (M1): the CPU-side blocks inside onDrawFrame
     *  for the most recently completed draw, or null when the
     *  block did not run on that draw (uploads always run; the
     *  hash runs on the layer path only; the motion field runs
     *  when a layer frame arrived; fill planning runs when a
     *  tile frame arrived and dedup stamping was not skipped). */
    val cpuUploadMs: Double? = null,
    val cpuHashMs: Double? = null,
    val cpuMotionMs: Double? = null,
    val cpuFillMs: Double? = null,
)

/** What a tail frame was bound on, by the report's rule. */
enum class PhaseBound {
    /** Large sleep overshoot with small work: scheduling. */
    SLEEP_BOUND,
    /** Large work: work-bound (takes precedence when both are large). */
    WORK_BOUND,
    /** Neither: no sleep overshoot and no large work. */
    NEITHER,
}

/**
 * Sleep overshoot at or above this is "large" — the stability
 * audit put Thread.sleep wake-latency jitter at ±4 ms, so an
 * overshoot of 4 ms is a full jitter-width late wake.
 */
const val PHASE_SLEEP_OVERSHOOT_THRESHOLD_MS = 4.0

/**
 * Emu work at or above this is "large" — 12 ms of work leaves
 * under 5 ms of slack in the 16.741 ms frame budget, so the frame
 * had almost no room for its sleep to be late.
 */
const val PHASE_WORK_THRESHOLD_MS = 12.0

/** A frame whose phases sum past the gate p95 (18.0 ms) is a tail frame. */
const val PHASE_TAIL_TOTAL_THRESHOLD_MS = 18.0

/**
 * Classifies one frame by the report's rule: large sleep
 * overshoot with small work is scheduling; large work is
 * work-bound; anything else is neither. Work takes precedence
 * when both are large — a frame that did 12 ms of work was
 * work-bound even if its sleep also overshot.
 */
fun classifyPhaseFrame(frame: PhaseFrame): PhaseBound {
    if (frame.emuWorkMs >= PHASE_WORK_THRESHOLD_MS) return PhaseBound.WORK_BOUND
    if (frame.sleepOvershootMs >= PHASE_SLEEP_OVERSHOOT_THRESHOLD_MS) {
        return PhaseBound.SLEEP_BOUND
    }
    return PhaseBound.NEITHER
}

/** Mean of a series, or null when it is empty. */
fun phaseMean(values: DoubleArray): Double? {
    if (values.isEmpty()) return null
    var sum = 0.0
    for (value in values) sum += value
    return sum / values.size
}

/** Nearest-rank percentile of a series (same rule as FrameStats), or null when empty. */
fun phasePercentileMs(values: DoubleArray, percent: Double): Double? {
    if (values.isEmpty()) return null
    val sorted = values.sortedArray()
    val rank = ceil(percent / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** Per-phase aggregation over a capture's phase records. Nulls mean "no frames" (or no draws, for the GL pair). */
data class PhaseSummary(
    val frames: Int,
    val emuWorkMeanMs: Double?,
    val emuWorkP95Ms: Double?,
    val sleepRequestedMeanMs: Double?,
    val sleepOvershootMeanMs: Double?,
    val sleepOvershootP95Ms: Double?,
    val glDrawMeanMs: Double?,
    val glDrawP95Ms: Double?,
    /** Alpha.67 (M1): mean CPU-side block times, over the
     *  frames that ran each block; null when no frame ran it. */
    val cpuUploadMeanMs: Double? = null,
    val cpuHashMeanMs: Double? = null,
    val cpuMotionMeanMs: Double? = null,
    val cpuFillMeanMs: Double? = null,
    /** Frames whose phases sum past the gate p95 (18.0 ms). */
    val tailFrames: Int,
    val tailSleepBoundFrames: Int,
    val tailWorkBoundFrames: Int,
    val tailNeitherFrames: Int,
)

/** Aggregates a capture's phase records. GL means/p95 cover only the frames that had a draw. */
fun summarizePhases(frames: List<PhaseFrame>): PhaseSummary {
    val emuWork = DoubleArray(frames.size) { frames[it].emuWorkMs }
    val sleepRequested = DoubleArray(frames.size) { frames[it].sleepRequestedMs }
    val sleepOvershoot = DoubleArray(frames.size) { frames[it].sleepOvershootMs }
    val glDraws = frames.mapNotNull { it.glDrawMs }.toDoubleArray()
    // Alpha.67 (M1): CPU-block means cover only the frames
    // that ran each block — a block that never ran has no
    // mean, not a zero one.
    val cpuUpload = frames.mapNotNull { it.cpuUploadMs }.toDoubleArray()
    val cpuHash = frames.mapNotNull { it.cpuHashMs }.toDoubleArray()
    val cpuMotion = frames.mapNotNull { it.cpuMotionMs }.toDoubleArray()
    val cpuFill = frames.mapNotNull { it.cpuFillMs }.toDoubleArray()
    var tail = 0
    var tailSleep = 0
    var tailWork = 0
    var tailNeither = 0
    for (frame in frames) {
        val total = frame.emuWorkMs + frame.sleepRequestedMs + frame.sleepOvershootMs
        if (total > PHASE_TAIL_TOTAL_THRESHOLD_MS) {
            tail++
            when (classifyPhaseFrame(frame)) {
                PhaseBound.SLEEP_BOUND -> tailSleep++
                PhaseBound.WORK_BOUND -> tailWork++
                PhaseBound.NEITHER -> tailNeither++
            }
        }
    }
    return PhaseSummary(
        frames = frames.size,
        emuWorkMeanMs = phaseMean(emuWork),
        emuWorkP95Ms = phasePercentileMs(emuWork, 95.0),
        sleepRequestedMeanMs = phaseMean(sleepRequested),
        sleepOvershootMeanMs = phaseMean(sleepOvershoot),
        sleepOvershootP95Ms = phasePercentileMs(sleepOvershoot, 95.0),
        glDrawMeanMs = phaseMean(glDraws),
        glDrawP95Ms = phasePercentileMs(glDraws, 95.0),
        cpuUploadMeanMs = phaseMean(cpuUpload),
        cpuHashMeanMs = phaseMean(cpuHash),
        cpuMotionMeanMs = phaseMean(cpuMotion),
        cpuFillMeanMs = phaseMean(cpuFill),
        tailFrames = tail,
        tailSleepBoundFrames = tailSleep,
        tailWorkBoundFrames = tailWork,
        tailNeitherFrames = tailNeither,
    )
}

/**
 * Fixed-size ring buffer of per-frame phase records, in
 * milliseconds. Hot path ([add]) writes four Doubles into
 * preallocated arrays and moves an index: no allocation, no
 * logging, no sorting. [framesInOrder] allocates, and runs only
 * when a capture finishes. Mirrors FrameStats.
 */
class PhaseTimingRing(private val capacity: Int) {
    private val emuWork = DoubleArray(capacity)
    private val sleepRequested = DoubleArray(capacity)
    private val sleepOvershoot = DoubleArray(capacity)
    /** NaN marks "no draw had completed yet" for that frame. */
    private val glDraw = DoubleArray(capacity) { Double.NaN }
    /** Alpha.67 (M1): NaN marks "the block did not run" for that frame. */
    private val cpuUpload = DoubleArray(capacity) { Double.NaN }
    private val cpuHash = DoubleArray(capacity) { Double.NaN }
    private val cpuMotion = DoubleArray(capacity) { Double.NaN }
    private val cpuFill = DoubleArray(capacity) { Double.NaN }
    private var count = 0
    private var writeIndex = 0

    val size: Int get() = count

    fun add(
        emuWorkMs: Double,
        sleepRequestedMs: Double,
        sleepOvershootMs: Double,
        glDrawMs: Double?,
        cpuUploadMs: Double? = null,
        cpuHashMs: Double? = null,
        cpuMotionMs: Double? = null,
        cpuFillMs: Double? = null,
    ) {
        if (capacity <= 0) return
        emuWork[writeIndex] = emuWorkMs
        sleepRequested[writeIndex] = sleepRequestedMs
        sleepOvershoot[writeIndex] = sleepOvershootMs
        glDraw[writeIndex] = glDrawMs ?: Double.NaN
        cpuUpload[writeIndex] = cpuUploadMs ?: Double.NaN
        cpuHash[writeIndex] = cpuHashMs ?: Double.NaN
        cpuMotion[writeIndex] = cpuMotionMs ?: Double.NaN
        cpuFill[writeIndex] = cpuFillMs ?: Double.NaN
        writeIndex = (writeIndex + 1) % capacity
        if (count < capacity) count++
    }

    fun reset() {
        count = 0
        writeIndex = 0
    }

    /** Records in arrival order, oldest first. Snapshot-time copy only. */
    fun framesInOrder(): List<PhaseFrame> {
        val out = ArrayList<PhaseFrame>(count)
        for (i in 0 until count) {
            val index = (writeIndex - count + i).mod(capacity)
            val draw = glDraw[index]
            val upload = cpuUpload[index]
            val hash = cpuHash[index]
            val motion = cpuMotion[index]
            val fill = cpuFill[index]
            out.add(
                PhaseFrame(
                    emuWorkMs = emuWork[index],
                    sleepRequestedMs = sleepRequested[index],
                    sleepOvershootMs = sleepOvershoot[index],
                    glDrawMs = if (draw.isNaN()) null else draw,
                    cpuUploadMs = if (upload.isNaN()) null else upload,
                    cpuHashMs = if (hash.isNaN()) null else hash,
                    cpuMotionMs = if (motion.isNaN()) null else motion,
                    cpuFillMs = if (fill.isNaN()) null else fill,
                ),
            )
        }
        return out
    }
}
