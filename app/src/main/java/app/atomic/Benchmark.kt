package app.atomic

import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — on-device benchmark harness.
//
// Measures frame pacing at the two points every renderer shares:
// the session delivers a finished frame (see
// PlayerSession.emulationLoop), and the player receives it on the
// main thread (see GameScreen). Two clocks are kept, and the gate
// (alpha.25) requires BOTH to pass the same thresholds — the
// delivered clock alone cannot prove a smooth screen:
//
//   * delivered — the emu loop's frame pacing. It answers "can the
//     core + chain keep up with the GBA's 59.73 fps tick". It is
//     renderer-independent, so the number stays valid when the stub
//     renderer is replaced by the real GLES renderer.
//   * presented — the main thread receiving the frame. It answers
//     "did the frames actually reach the player on pace" — it
//     includes the Handler post, recomposition, bitmap copy, and
//     FrameRenderGate wait that the delivered clock never sees. It
//     does NOT include the GL draw itself or vsync: it fires when
//     the posted Runnable executes, so a main-thread stall followed
//     by a catch-up burst records near-zero intervals and biases
//     presented fps upward. The presented leg is therefore the
//     lenient one; the delivered leg stays the strict one, and PASS
//     needs both.
//
// The real GLES renderer has landed (DisplayRenderer hosts the GL
// chain; drawPath() reports e.g. "gl:dedither>scalefx3x+raa>jinc2>rcas",
// or "gl:pending" before the first GL frame and "gl:failed" after a
// chain failure — alpha.38, there is no fallback path). The delivered hook does
// not move — the session's onFrame is the one point both paths
// share. A true present-time clock would feed [recordPresented]
// from the GL draw callback (onDrawFrame); that is a later
// refinement, not this build. Alpha.43 takes the first step
// toward it: onDrawFrame now feeds [Benchmark.recordGlDraw],
// and the emu loop feeds [Benchmark.recordPhase] — the per-frame
// emu work / sleep / GL draw record (see PhaseTiming.kt).
//
// Hot path: [recordDelivered] / [recordPresented] write one Long
// into a ring buffer under a lock. No allocation, no logging, no
// sorting per frame. Sorting and JSON happen only when a capture
// finishes or the UI polls (twice a second).
//
// No permissions, no dependencies, no network, no analytics. The
// export goes to the shared Downloads folder (Downloads/benchmarks)
// on Android 10+, with the app's own files directory as the fallback
// on older Android (see BenchmarkExport.kt).
// SPDX-License-Identifier: GPL-3.0-or-later

/** A finished fixed-duration capture. Nulls mean "no frames yet". */
data class CaptureResult(
    val frames: Int,
    val completed: Boolean,
    val targetFrames: Int,
    val durationMs: Double,
    val avgFps: Double?,
    val p95Ms: Double?,
    val p99Ms: Double?,
    val worstMs: Double?,
    val onePercentLowFps: Double?,
    val dropped: Int,
    val presentedAvgFps: Double?,
    /** Presented p95 / p99 / worst / 1% low (ms / fps). */
    val presentedP95Ms: Double?,
    val presentedP99Ms: Double?,
    val presentedWorstMs: Double?,
    val presentedOnePercentLowFps: Double?,
    val presentedDropped: Int,
    /** How many presented intervals were recorded (should be ≈ frames). */
    val presentedFrames: Int,
    /** Delivered intervals in arrival order, milliseconds. */
    val deliveredIntervalsMs: List<Double>,
    /** Presented intervals in arrival order, milliseconds. */
    val presentedIntervalsMs: List<Double>,
    /** Labels snapshotted when the capture finished (see finishCaptureLocked). */
    val game: String?,
    val chain: String?,
    val drawPath: String,
    val outputTargetHeightPx: Int,
    /** True when the GL chain failed during (or before) this capture. */
    val glFailed: Boolean,
    /** Per-frame phase records (alpha.43), in delivery order — emu
     *  work, sleep requested / overshoot, GL draw. One entry per
     *  delivered frame except the closing one: the final frame's
     *  sleep completes after the capture closes, so on a primed
     *  completed capture this holds frames - 1 entries. Empty for
     *  captures taken before alpha.43 (and for captures whose
     *  frames recorded no phases). */
    val phaseFrames: List<PhaseFrame> = emptyList(),
    /** Alpha.67 (M1): the pass-groups skipped for this capture,
     *  by export key, snapshotted when the capture started — the
     *  ablation that explains this capture's gl_draw. Empty
     *  means no group was skipped (a normal capture). */
    val ablationSkipped: List<String> = emptyList(),
    /** Alpha.67 (M1): whether EXT_disjoint_timer_query was
     *  available on the device when the capture finished; null
     *  when the renderer had not reported it yet. */
    val timerQueryAvailable: Boolean? = null,
) {
    val dropPercent: Double? get() = if (frames > 0) dropped * 100.0 / frames else null
    val presentedDropPercent: Double? get() =
        if (presentedFrames > 0) presentedDropped * 100.0 / presentedFrames else null
}

/** What stopping a capture early did. */
enum class CaptureStopOutcome {
    /** The partial capture held ≥ 60 frames and was kept. */
    FINISHED,
    /** The partial capture held < 60 frames and was discarded. */
    DISCARDED,
    /** No capture was running. */
    NOT_RUNNING,
}

/**
 * Alpha.49: the upscaler stage that actually drew the picture,
 * proven by the draw path. The layer chain always runs ScaleFX 2x
 * per layer regardless of the preset's upscaler field (the layer
 * passes are ScaleFX shaders unconditionally), so a layer draw
 * path proves "scalefx2x" even when the preset said mmpx. The
 * Phase 1 chain proves its own stage ("mmpx2x" or
 * "scalefx3x+raa" — xBRZ falls back to ScaleFX in the pipeline,
 * so its draw path also proves "scalefx3x+raa"). Null when the
 * draw path proves nothing ("gl:pending" before the first frame,
 * "gl:failed" after a chain failure): the caller then keeps the
 * label it already has instead of guessing.
 */
internal fun upscalerFromDrawPath(drawPath: String): String? {
    return when {
        "mmpx2x" in drawPath -> "mmpx2x"
        "scalefx3x+raa" in drawPath -> "scalefx3x+raa"
        "scalefx2x" in drawPath -> "scalefx2x"
        else -> null
    }
}

/**
 * Alpha.49: a benchmark chain label corrected to name the
 * upscaler stage that actually ran. The label's upscaler segment
 * is replaced with the stage proven by [drawPath]; every other
 * segment (colour, de-dither, resolution, target, draw) is kept
 * verbatim. Idempotent: a label already naming the proven stage
 * is returned unchanged. When the draw path proves nothing, or
 * the label has no upscaler segment, the label is returned
 * unchanged.
 */
internal fun chainLabelForExport(chain: String, drawPath: String): String {
    val upscaler = upscalerFromDrawPath(drawPath) ?: return chain
    val key = "upscaler="
    val start = chain.indexOf(key)
    if (start < 0) return chain
    val valueStart = start + key.length
    val end = chain.indexOf(',', valueStart)
    val tail = if (end < 0) "" else chain.substring(end)
    return chain.substring(0, valueStart) + upscaler + tail
}

object Benchmark {
    /** A capture is 600 delivered frames: ~10 s at 59.73 fps. */
    const val CAPTURE_FRAMES = 600

    /** The live readout covers the last ~2 s of frames. */
    const val ROLLING_WINDOW_FRAMES = 120

    /** A manual stop keeps the result only with at least ~1 s of frames. */
    const val MIN_CAPTURE_FRAMES = 60

    /** A capture is primed from the live clock only when the last
     *  frame is this fresh — about two GBA frame intervals. The old
     *  1 s window could inject a stale ~1,016 ms first interval
     *  when arming right after a pause, stop, or game switch; the
     *  residual bound now is ~50 ms (33 ms age plus up to one frame
     *  interval before the next frame lands). */
    const val PRIME_WINDOW_NANOS = 2 * GBA_FRAME_INTERVAL_NANOS

    /** Which draw path produced the frames (DisplayRenderer.drawPath). */
    @Volatile
    var drawPath: String = "gl:pending"

    /**
     * The internal render target height (pixels) the GL chain
     * actually rendered at when the last capture was taken — the
     * resolved height for the Render resolution setting (see
     * resolveTargetHeight), copied from the renderer each frame
     * (see GameScreen). Default is the stage-1 target; before the
     * first GL frame it stays at the default, and the draw path
     * recorded alongside it says which path produced the frames.
     */
    @Volatile
    var outputTargetHeightPx: Int = OutputTarget.HEIGHT_1080P

    /** Title of the game running when the last capture was taken. */
    @Volatile
    var currentGame: String? = null
        private set

    fun setCurrentGame(title: String?) {
        currentGame = title
    }

    private val lock = Any()
    private val delivered = FrameStats()
    private val presented = FrameStats()
    private var captureDelivered: FrameStats? = null
    private var capturePresented: FrameStats? = null
    private var captureTarget = CAPTURE_FRAMES
    private var captureChain: String? = null
    /** Alpha.67 (M1): the pass-groups skipped for the running capture, snapshotted at start. */
    private var captureAblation: List<String>? = null
    /** Per-phase records for the running capture (alpha.43). */
    private var capturePhase: PhaseTimingRing? = null
    /**
     * The most recent GL draw duration, in nanoseconds (-1 = no
     * draw has completed yet). Written by [recordGlDraw] on the GL
     * thread on every draw; read by [recordPhase] on the emu
     * thread. One volatile write per draw, no lock, no allocation.
     */
    @Volatile
    private var latestGlDrawNanos: Long = -1L

    /**
     * Alpha.67 (M1): the most recent draw's CPU-side block
     * durations inside onDrawFrame, in nanoseconds (-1 = the
     * block did not run on that draw). Written by
     * [recordCpuBlocks] on the GL thread on every draw; read by
     * [recordPhase] on the emu thread, alongside the GL draw.
     * One volatile write per block per draw, no lock, no
     * allocation.
     */
    @Volatile
    private var latestCpuUploadNanos: Long = -1L

    @Volatile
    private var latestCpuHashNanos: Long = -1L

    @Volatile
    private var latestCpuMotionNanos: Long = -1L

    @Volatile
    private var latestCpuFillNanos: Long = -1L

    /**
     * Alpha.67 (M1): whether EXT_disjoint_timer_query is
     * available on this device, as reported by the GL renderer
     * in onSurfaceCreated. Null until the first surface
     * creation reports it.
     */
    @Volatile
    var timerQueryAvailable: Boolean? = null

    /** True once the GL chain has failed (see noteGlFailed). Reset
     *  when a capture starts, so a capture's gl_failed reflects
     *  failures during that capture; the draw-path check at finish
     *  also catches a failure from before the capture started. */
    @Volatile
    private var glFailedFlag: Boolean = false

    /** Called by the renderer when the GL chain fails for good. */
    fun noteGlFailed() {
        glFailedFlag = true
    }

    @Volatile
    private var lastResultField: CaptureResult? = null

    val lastResult: CaptureResult? get() = lastResultField

    val isCapturing: Boolean get() = synchronized(lock) { captureDelivered != null }

    val captureProgress: Int get() = synchronized(lock) { captureDelivered?.size ?: 0 }

    val captureTargetFrames: Int get() = synchronized(lock) { captureTarget }

    /** Called from the emu thread each time a frame is delivered. */
    fun recordDelivered(nowNanos: Long) {
        synchronized(lock) {
            delivered.addTimestamp(nowNanos)
            val capture = captureDelivered
            if (capture != null) {
                capture.addTimestamp(nowNanos)
                if (capture.size >= captureTarget) finishCaptureLocked()
            }
        }
    }

    /** Called on the main thread each time a frame reaches the player. */
    fun recordPresented(nowNanos: Long) {
        synchronized(lock) {
            presented.addTimestamp(nowNanos)
            val capture = capturePresented
            if (capture != null) {
                capture.addTimestamp(nowNanos)
            }
        }
    }

    /**
     * Called by the GL thread at the end of every onDrawFrame, with
     * the draw's duration in nanoseconds (alpha.43). Only the
     * latest value is kept — the next phase record attaches it (see
     * the pairing rule in PhaseTiming.kt). A no-op for the gate
     * clocks: this write never touches them.
     */
    fun recordGlDraw(drawNanos: Long) {
        if (drawNanos >= 0) latestGlDrawNanos = drawNanos
    }

    /**
     * Alpha.67 (M1): called by the GL thread at the end of every
     * onDrawFrame, with the draw's CPU-side block durations in
     * nanoseconds — uploads, plane hashing, motion field, fill
     * planning (-1 = the block did not run on that draw). Only
     * the latest values are kept — the next phase record
     * attaches them, exactly like the GL draw. No lock, no
     * allocation, no effect on pacing or the picture.
     */
    fun recordCpuBlocks(
        uploadNanos: Long,
        hashNanos: Long,
        motionNanos: Long,
        fillNanos: Long,
    ) {
        latestCpuUploadNanos = if (uploadNanos >= 0) uploadNanos else -1L
        latestCpuHashNanos = if (hashNanos >= 0) hashNanos else -1L
        latestCpuMotionNanos = if (motionNanos >= 0) motionNanos else -1L
        latestCpuFillNanos = if (fillNanos >= 0) fillNanos else -1L
    }

    /**
     * Called by the emu thread once per delivered frame, after the
     * frame's pacing sleep (alpha.43). Records the frame's three
     * phases into the running capture's ring; a no-op when no
     * capture is running. The GL draw attached is the most recent
     * completed draw (normally this frame's — it runs during the
     * sleep). One ring write, no allocation.
     */
    fun recordPhase(
        emuWorkNanos: Long,
        sleepRequestedNanos: Long,
        sleepOvershootNanos: Long,
    ) {
        synchronized(lock) {
            val capture = capturePhase ?: return
            val drawNanos = latestGlDrawNanos
            val uploadNanos = latestCpuUploadNanos
            val hashNanos = latestCpuHashNanos
            val motionNanos = latestCpuMotionNanos
            val fillNanos = latestCpuFillNanos
            capture.add(
                emuWorkMs = emuWorkNanos / 1_000_000.0,
                sleepRequestedMs = sleepRequestedNanos / 1_000_000.0,
                sleepOvershootMs = sleepOvershootNanos / 1_000_000.0,
                glDrawMs = if (drawNanos < 0) null else drawNanos / 1_000_000.0,
                cpuUploadMs = if (uploadNanos < 0) null else uploadNanos / 1_000_000.0,
                cpuHashMs = if (hashNanos < 0) null else hashNanos / 1_000_000.0,
                cpuMotionMs = if (motionNanos < 0) null else motionNanos / 1_000_000.0,
                cpuFillMs = if (fillNanos < 0) null else fillNanos / 1_000_000.0,
            )
        }
    }

    /** Live rolling summary over the last ~2 s of delivered frames. */
    fun liveSummary(): FrameSummary = synchronized(lock) {
        delivered.snapshot(ROLLING_WINDOW_FRAMES)
    }

    /**
     * Arms a capture. The capture completes by itself after
     * [frames] delivered frames. False if one is already running.
     * Start it from the Developer screen, then play the checkpoint
     * scene; the result waits on the Developer screen afterwards.
     *
     * The capture's first frame normally has no interval (there is
     * no previous timestamp yet), so the capture is primed from the
     * live rolling stats when they recorded a frame within the last
     * ~33 ms — about two frame intervals. Arming before a game
     * starts primes nothing, and the capture finishes one frame
     * late instead, with the same [frames] intervals. Either way
     * it always terminates.
     *
     * The [chain] string is snapshotted at start and written into
     * the result at finish, so a preset change between capture and
     * export cannot mislabel the capture.
     */
    fun startCapture(
        frames: Int = CAPTURE_FRAMES,
        nowNanos: Long = System.nanoTime(),
        chain: String? = null,
    ): Boolean {
        synchronized(lock) {
            if (captureDelivered != null) return false
            captureTarget = frames.coerceAtLeast(MIN_CAPTURE_FRAMES)
            captureDelivered = FrameStats(capacity = captureTarget).also {
                primeFrom(delivered, it, nowNanos)
            }
            capturePresented = FrameStats(capacity = captureTarget).also {
                primeFrom(presented, it, nowNanos)
            }
            capturePhase = PhaseTimingRing(capacity = captureTarget)
            captureChain = chain
            // Alpha.67 (M1): snapshot the skipped groups now, so
            // a toggle flipped mid-capture cannot mislabel the
            // result — the capture's gl_draw belongs to the
            // ablation in force when it started.
            captureAblation = M1Ablation.skippedKeys()
            glFailedFlag = false
            return true
        }
    }

    /** Primes [capture] from [live] when the live clock is fresh. */
    private fun primeFrom(live: FrameStats, capture: FrameStats, nowNanos: Long) {
        val last = live.lastTimestamp
        if (last > 0) {
            val age = nowNanos - last
            if (age in 0..PRIME_WINDOW_NANOS) capture.primeTimestamp(last)
        }
    }

    /**
     * Stops early and keeps the partial result if it holds at least
     * [MIN_CAPTURE_FRAMES] frames (marked incomplete); anything
     * shorter is discarded as noise — and the previously displayed
     * result is cleared with it, so the Developer screen does not
     * keep showing an older capture as if this stop had produced
     * it. The caller shows the discard notice.
     */
    fun stopCapture(): CaptureStopOutcome {
        synchronized(lock) {
            val capture = captureDelivered ?: return CaptureStopOutcome.NOT_RUNNING
            if (capture.size >= MIN_CAPTURE_FRAMES) {
                finishCaptureLocked()
                return CaptureStopOutcome.FINISHED
            }
            captureDelivered = null
            capturePresented = null
            capturePhase = null
            captureAblation = null
            lastResultField = null
            return CaptureStopOutcome.DISCARDED
        }
    }

    /** Abandons a running capture without keeping a result. */
    fun cancelCapture() {
        synchronized(lock) {
            captureDelivered = null
            capturePresented = null
            capturePhase = null
            captureAblation = null
        }
    }

    fun clearResult() {
        lastResultField = null
    }

    private fun finishCaptureLocked() {
        val capture = captureDelivered ?: return
        val capturePresentedStats = capturePresented
        val intervals = capture.intervalsInOrder()
        val summary = FrameStats.summarize(intervals)
        val presentedIntervals = capturePresentedStats?.intervalsInOrder() ?: LongArray(0)
        val presentedSummary = FrameStats.summarize(presentedIntervals)
        var durationNanos = 0L
        for (interval in intervals) durationNanos += interval
        // Labels are snapshotted at finish, not at start or export:
        // the game title is re-read here (arming before launch
        // records the previous game's title), and the draw path is
        // the value live at finish. The chain label is the one
        // snapshotted at capture start, corrected here against the
        // finish draw path (alpha.49: the start label names the
        // preset's upscaler, which the layer chain ignores — the
        // draw path proves what actually ran), so a preset change
        // between capture and export cannot mislabel the capture.
        // gl_failed is true when the GL chain failed during this
        // capture — or when the draw path at finish is gl:failed,
        // which also catches a failure from before the capture
        // started.
        val pathAtFinish = drawPath
        lastResultField = CaptureResult(
            frames = summary.count,
            completed = summary.count >= captureTarget,
            targetFrames = captureTarget,
            durationMs = durationNanos / 1_000_000.0,
            avgFps = summary.avgFps,
            p95Ms = summary.p95Ms,
            p99Ms = summary.p99Ms,
            worstMs = summary.worstMs,
            onePercentLowFps = summary.onePercentLowFps,
            dropped = summary.dropped,
            presentedAvgFps = presentedSummary.avgFps,
            presentedP95Ms = presentedSummary.p95Ms,
            presentedP99Ms = presentedSummary.p99Ms,
            presentedWorstMs = presentedSummary.worstMs,
            presentedOnePercentLowFps = presentedSummary.onePercentLowFps,
            presentedDropped = presentedSummary.dropped,
            presentedFrames = presentedSummary.count,
            deliveredIntervalsMs = intervals.map { it / 1_000_000.0 },
            presentedIntervalsMs = presentedIntervals.map { it / 1_000_000.0 },
            game = currentGame,
            chain = captureChain?.let { chainLabelForExport(it, pathAtFinish) },
            drawPath = pathAtFinish,
            outputTargetHeightPx = outputTargetHeightPx,
            glFailed = glFailedFlag || pathAtFinish == "gl:failed",
            // Alpha.43: the phase records snapshotted here hold every
            // delivered frame except the closing one — its sleep
            // completes after this call (see PhaseTiming.kt).
            phaseFrames = capturePhase?.framesInOrder() ?: emptyList(),
            // Alpha.67 (M1): the ablation snapshotted at capture
            // start, and the timer-query availability live at
            // finish (null when the renderer never reported it).
            ablationSkipped = captureAblation ?: emptyList(),
            timerQueryAvailable = timerQueryAvailable,
        )
        captureDelivered = null
        capturePresented = null
        capturePhase = null
        captureChain = null
        captureAblation = null
    }

    /** Downloads subfolder for benchmark exports. */
    const val EXPORT_DOWNLOADS_SUBFOLDER = "benchmarks"

    /** MediaStore RELATIVE_PATH for benchmark exports. */
    const val EXPORT_RELATIVE_PATH = "Download/benchmarks"

    /** MIME type for benchmark export JSON. */
    const val EXPORT_MIME_TYPE = "application/json"

    /** The export filename: atomic-benchmark-<yyyyMMdd-HHmmss>.json. */
    fun exportFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "atomic-benchmark-$stamp.json"
    }

    /**
     * The last capture as JSON, or null if there is no result.
     * The shape is fixed — see [buildExportJson].
     */
    fun exportJson(chain: String): String? {
        val result = lastResultField ?: return null
        return buildExportJson(result, chain)
    }

    /**
     * Writes the last capture as JSON under filesDir/benchmarks/.
     * Returns the file, or null if there is no result or the write
     * failed. The file is small (~10 KB for 600 frames) and is meant
     * to be shared as-is. This is the fallback for Android versions
     * without a shared Downloads store; on Android 10+ the export
     * goes to Downloads/benchmarks instead (see BenchmarkExport.kt).
     * The write is atomic (audit S8/F9). When [fileName] is given
     * the file carries exactly that name — the export entry point
     * generates the name once and passes it to both the Downloads
     * path and this fallback, so the two never disagree (the old
     * code generated a fresh timestamped name here, so the fallback
     * file could carry a different timestamp than the attempted
     * Downloads name).
     */
    fun exportResult(
        filesDir: File,
        chain: String,
        fileName: String = exportFileName(),
    ): File? {
        val json = exportJson(chain) ?: return null
        val dir = File(filesDir, EXPORT_DOWNLOADS_SUBFOLDER).apply { mkdirs() }
        val file = File(dir, fileName)
        return if (writeFileAtomically(file, json.toByteArray(Charsets.UTF_8))) {
            file
        } else {
            null
        }
    }

    private fun buildExportJson(result: CaptureResult, chain: String): String {
        val out = StringBuilder()
        out.append("{\n")
        fun field(name: String, value: String, last: Boolean = false) {
            out.append("  \"").append(name).append("\": ").append(value)
            if (!last) out.append(",")
            out.append("\n")
        }
        fun str(value: String?): String =
            if (value == null) "null"
            else "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        fun strList(values: List<String>): String =
            "[" + values.joinToString(",") { str(it) } + "]"
        fun num(value: Double?): String =
            if (value == null) "null" else "%.3f".format(Locale.US, value)
        field("app", str(APP_VERSION))
        field("core", str(CORE_VERSION))
        field("core_pin", str(CORE_PIN))
        field("device", str("${Build.MANUFACTURER} ${Build.MODEL}"))
        // Labels are the ones snapshotted when the capture finished;
        // the passed chain is only a fallback for results captured
        // without one (older callers, tests). Either way the
        // upscaler segment is the stage proven by the result's draw
        // path (alpha.49), never the preset value alone.
        field("game", str(result.game))
        field("chain", str(chainLabelForExport(result.chain ?: chain, result.drawPath)))
        field("draw_path", str(result.drawPath))
        field("output_target_height_px", result.outputTargetHeightPx.toString())
        field("capture_frames", result.frames.toString())
        field("capture_target_frames", result.targetFrames.toString())
        field("capture_completed", result.completed.toString())
        field("duration_ms", num(result.durationMs))
        field("avg_fps", num(result.avgFps))
        field("p95_ms", num(result.p95Ms))
        field("p99_ms", num(result.p99Ms))
        field("worst_ms", num(result.worstMs))
        field("one_percent_low_fps", num(result.onePercentLowFps))
        field("dropped_frames", result.dropped.toString())
        field("drop_percent", num(result.dropPercent))
        field("presented_avg_fps", num(result.presentedAvgFps))
        field("presented_p95_ms", num(result.presentedP95Ms))
        field("presented_p99_ms", num(result.presentedP99Ms))
        field("presented_worst_ms", num(result.presentedWorstMs))
        field("presented_one_percent_low_fps", num(result.presentedOnePercentLowFps))
        field("presented_dropped_frames", result.presentedDropped.toString())
        field("presented_drop_percent", num(result.presentedDropPercent))
        field("presented_frames", result.presentedFrames.toString())
        field("gl_failed", result.glFailed.toString())
        // Alpha.43: per-phase timing. The scalar summary is computed
        // from the phase records at export time; the four series
        // below carry the raw per-frame values in delivery order.
        // phase_frames is one fewer than capture_frames on a primed
        // completed capture (the closing frame's sleep completes
        // after the capture closes) — see CaptureResult.phaseFrames.
        val phaseSummary = summarizePhases(result.phaseFrames)
        field("phase_frames", phaseSummary.frames.toString())
        field("phase_emu_work_mean_ms", num(phaseSummary.emuWorkMeanMs))
        field("phase_emu_work_p95_ms", num(phaseSummary.emuWorkP95Ms))
        field("phase_sleep_requested_mean_ms", num(phaseSummary.sleepRequestedMeanMs))
        field("phase_sleep_overshoot_mean_ms", num(phaseSummary.sleepOvershootMeanMs))
        field("phase_sleep_overshoot_p95_ms", num(phaseSummary.sleepOvershootP95Ms))
        field("phase_gl_draw_mean_ms", num(phaseSummary.glDrawMeanMs))
        field("phase_gl_draw_p95_ms", num(phaseSummary.glDrawP95Ms))
        field("phase_tail_frames", phaseSummary.tailFrames.toString())
        field("phase_tail_sleep_bound_frames", phaseSummary.tailSleepBoundFrames.toString())
        field("phase_tail_work_bound_frames", phaseSummary.tailWorkBoundFrames.toString())
        field("phase_tail_neither_frames", phaseSummary.tailNeitherFrames.toString())
        // Alpha.67 (M1): the ablation in force for this capture
        // and the timer-query availability — the context that
        // makes a gl_draw delta readable as a group cost — plus
        // the CPU-side block means, over the frames that ran
        // each block (null when no frame ran it).
        field("ablation_skipped", strList(result.ablationSkipped))
        field(
            "ext_disjoint_timer_query",
            result.timerQueryAvailable?.toString() ?: "null",
        )
        field("cpu_upload_mean_ms", num(phaseSummary.cpuUploadMeanMs))
        field("cpu_hash_mean_ms", num(phaseSummary.cpuHashMeanMs))
        field("cpu_motion_mean_ms", num(phaseSummary.cpuMotionMeanMs))
        field("cpu_fill_mean_ms", num(phaseSummary.cpuFillMeanMs))
        out.append("  \"delivered_intervals_ms\": [")
        out.append(result.deliveredIntervalsMs.joinToString(",") { "%.3f".format(Locale.US, it) })
        out.append("],\n")
        out.append("  \"presented_intervals_ms\": [")
        out.append(result.presentedIntervalsMs.joinToString(",") { "%.3f".format(Locale.US, it) })
        out.append("],\n")
        out.append("  \"emu_work_ms\": [")
        out.append(result.phaseFrames.joinToString(",") { "%.3f".format(Locale.US, it.emuWorkMs) })
        out.append("],\n")
        out.append("  \"sleep_requested_ms\": [")
        out.append(result.phaseFrames.joinToString(",") { "%.3f".format(Locale.US, it.sleepRequestedMs) })
        out.append("],\n")
        out.append("  \"sleep_overshoot_ms\": [")
        out.append(result.phaseFrames.joinToString(",") { "%.3f".format(Locale.US, it.sleepOvershootMs) })
        out.append("],\n")
        out.append("  \"gl_draw_ms\": [")
        out.append(result.phaseFrames.joinToString(",") {
            it.glDrawMs?.let { draw -> "%.3f".format(Locale.US, draw) } ?: "null"
        })
        out.append("],\n")
        // Alpha.67 (M1): the per-frame CPU-side block series, in
        // delivery order; null where the block did not run.
        out.append("  \"cpu_upload_ms\": [")
        out.append(result.phaseFrames.joinToString(",") {
            it.cpuUploadMs?.let { value -> "%.3f".format(Locale.US, value) } ?: "null"
        })
        out.append("],\n")
        out.append("  \"cpu_hash_ms\": [")
        out.append(result.phaseFrames.joinToString(",") {
            it.cpuHashMs?.let { value -> "%.3f".format(Locale.US, value) } ?: "null"
        })
        out.append("],\n")
        out.append("  \"cpu_motion_ms\": [")
        out.append(result.phaseFrames.joinToString(",") {
            it.cpuMotionMs?.let { value -> "%.3f".format(Locale.US, value) } ?: "null"
        })
        out.append("],\n")
        out.append("  \"cpu_fill_ms\": [")
        out.append(result.phaseFrames.joinToString(",") {
            it.cpuFillMs?.let { value -> "%.3f".format(Locale.US, value) } ?: "null"
        })
        out.append("]\n")
        out.append("}\n")
        return out.toString()
    }
}

/**
 * Where a benchmark export actually landed. The notice shown after
 * an export always names the true location — see [ExportOutcome.noticeText].
 */
sealed interface ExportOutcome {
    /** In the shared Downloads folder, under Download/benchmarks. */
    data class Downloads(val name: String) : ExportOutcome

    /** In the app's private filesDir/benchmarks/ (older Android, or Downloads failed). */
    data class Private(val name: String) : ExportOutcome

    /** No result to export, or every write failed. */
    object Failed : ExportOutcome
}

/** The notice shown after an export — always the true location, never a guess. */
fun ExportOutcome.noticeText(): String = when (this) {
    is ExportOutcome.Downloads -> "Saved to Downloads/benchmarks/$name"
    is ExportOutcome.Private -> "Saved to app storage/benchmarks/$name"
    ExportOutcome.Failed -> "Export failed"
}
