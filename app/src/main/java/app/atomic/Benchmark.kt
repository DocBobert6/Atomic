package app.atomic

import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — on-device benchmark harness.
//
// Measures frame delivery at the one point every renderer shares:
// the session hands a finished frame to the player (see
// PlayerSession.emulationLoop), and the player posts it to the main
// thread (see GameScreen). Two clocks are kept:
//
//   * delivered — the emu loop's frame pacing. This is the gate
//     clock: it answers "can the core + chain keep up with the
//     GBA's 59.73 fps tick". It is renderer-independent, so the
//     number stays valid when the stub renderer is replaced by the
//     real GLES renderer.
//   * presented — the main thread receiving the frame. Shown for
//     diagnosis only: Compose may coalesce frames, so presented fps
//     can read lower than delivered even when the emu is on pace.
//
// The real GLES renderer has landed (DisplayRenderer hosts the GL
// chain; drawPath() reports e.g. "gl:dedither>scalefx3x+raa>jinc2>rcas",
// or "plain-bitmap" on the fallback path). The delivered hook does
// not move — the session's onFrame is the one point both paths
// share. A future refinement is to also feed [recordPresented] from
// the GL draw callback (onDrawFrame) for a true present-time clock;
// the gate does not depend on it.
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
    /** Delivered intervals in arrival order, milliseconds. */
    val deliveredIntervalsMs: List<Double>,
) {
    val dropPercent: Double? get() = if (frames > 0) dropped * 100.0 / frames else null
}

object Benchmark {
    /** A capture is 600 delivered frames: ~10 s at 59.73 fps. */
    const val CAPTURE_FRAMES = 600

    /** The live readout covers the last ~2 s of frames. */
    const val ROLLING_WINDOW_FRAMES = 120

    /** A manual stop keeps the result only with at least ~1 s of frames. */
    const val MIN_CAPTURE_FRAMES = 60

    /** The Phase 1 gate: avg fps, p95 frame time, max dropped share. */
    const val GATE_MIN_AVG_FPS = 59.5
    const val GATE_MAX_P95_MS = 18.0
    const val GATE_MAX_DROP_PERCENT = 1.0

    /** Which draw path produced the frames (DisplayRenderer.drawPath). */
    @Volatile
    var drawPath: String = "plain-bitmap"

    /**
     * The internal render target height (pixels) the GL chain
     * actually rendered at when the last capture was taken — the
     * resolved height for the Render resolution setting (see
     * resolveTargetHeight), copied from the renderer each frame
     * (see GameScreen). Default is the stage-1 target; on the
     * plain-bitmap fallback path it stays at the last GL value (or
     * the default before any GL frame), and the draw path recorded
     * alongside it says which path produced the frames.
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
    private var captureGame: String? = null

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
     * second — arming mid-game then takes exactly [frames] frames.
     * Arming before a game starts primes nothing, and the capture
     * finishes one frame late instead, with the same [frames]
     * intervals. Either way it always terminates.
     */
    fun startCapture(
        frames: Int = CAPTURE_FRAMES,
        nowNanos: Long = System.nanoTime(),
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
            captureGame = currentGame
            return true
        }
    }

    /** Primes [capture] from [live] when the live clock is fresh. */
    private fun primeFrom(live: FrameStats, capture: FrameStats, nowNanos: Long) {
        val last = live.lastTimestamp
        if (last > 0) {
            val age = nowNanos - last
            if (age in 0..1_000_000_000L) capture.primeTimestamp(last)
        }
    }

    /**
     * Stops early and keeps the partial result if it holds at least
     * [MIN_CAPTURE_FRAMES] frames (marked incomplete); anything
     * shorter is discarded as noise. False if nothing was running.
     */
    fun stopCapture(): Boolean {
        synchronized(lock) {
            val capture = captureDelivered ?: return false
            if (capture.size >= MIN_CAPTURE_FRAMES) {
                finishCaptureLocked()
            } else {
                captureDelivered = null
                capturePresented = null
            }
            return true
        }
    }

    /** Abandons a running capture without keeping a result. */
    fun cancelCapture() {
        synchronized(lock) {
            captureDelivered = null
            capturePresented = null
        }
    }

    fun clearResult() {
        lastResultField = null
    }

    /** The Phase 1 gate, on a finished capture. See AB-PROTOCOL.md. */
    fun passesGate(result: CaptureResult): Boolean {
        if (!result.completed) return false
        val avg = result.avgFps ?: return false
        val p95 = result.p95Ms ?: return false
        val dropPercent = result.dropPercent ?: return false
        return avg >= GATE_MIN_AVG_FPS &&
            p95 <= GATE_MAX_P95_MS &&
            dropPercent <= GATE_MAX_DROP_PERCENT
    }

    private fun finishCaptureLocked() {
        val capture = captureDelivered ?: return
        val capturePresentedStats = capturePresented
        val intervals = capture.intervalsInOrder()
        val summary = FrameStats.summarize(intervals)
        val presentedSummary = capturePresentedStats?.snapshot() ?: FrameSummary(
            0, null, null, null, null, null, null, 0,
        )
        var durationNanos = 0L
        for (interval in intervals) durationNanos += interval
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
            deliveredIntervalsMs = intervals.map { it / 1_000_000.0 },
        )
        captureDelivered = null
        capturePresented = null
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
     */
    fun exportResult(filesDir: File, chain: String): File? {
        val json = exportJson(chain) ?: return null
        val dir = File(filesDir, EXPORT_DOWNLOADS_SUBFOLDER).apply { mkdirs() }
        val file = File(dir, exportFileName())
        return runCatching {
            file.writeText(json)
            file
        }.getOrNull()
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
        fun num(value: Double?): String =
            if (value == null) "null" else "%.3f".format(Locale.US, value)
        field("app", str(APP_VERSION))
        field("core", str(CORE_VERSION))
        field("core_pin", str(CORE_PIN))
        field("device", str("${Build.MANUFACTURER} ${Build.MODEL}"))
        field("game", str(captureGame ?: currentGame))
        field("chain", str(chain))
        field("draw_path", str(drawPath))
        field("output_target_height_px", outputTargetHeightPx.toString())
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
        field("gate_pass", passesGate(result).toString())
        field("gate", str("avg>=59.5fps, p95<=18.0ms, drops<=1%"))
        out.append("  \"delivered_intervals_ms\": [")
        out.append(result.deliveredIntervalsMs.joinToString(",") { "%.3f".format(Locale.US, it) })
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
