package app.atomic

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — graphics failure report: when the GL layer chain
// fails, the exact evidence is recorded so it can be exported.
//
// Why this exists: Robert asked (2026-11-21 11:30) that the
// moment the graphics layer fails, the app must give him a way
// to export the failure evidence easily — a button on the error
// screen itself, and a dedicated entry in Settings — so Pip can
// find the exact cause. The OAM fallback that used to hide
// shader failures was removed in alpha.71 (Robert's standing
// rule: no fallbacks in the final product) — a shader failure
// now surfaces on the error path instead of degrading. The
// in-app crash report (CrashReport.kt) correctly shows nothing
// for this: a GL-thread failure is a *caught* exception, not an
// uncaught one, so it never reaches the crash handler.
//
// The store mirrors CrashReport.kt: plain Kotlin + java.io (no
// Compose, no Android UI classes) so it stays unit-testable on
// the JVM. One file, latest failure only, overwritten on each
// failure, in the app-private filesDir — local only, no send,
// no network, no new permission. The write is a single direct
// writeText (same choice as CrashReport: the GL thread must
// never die twice on the report write), capped at 32 KiB, and
// never throws.
//
// What is recorded: the exception type + full message (the
// shader compiler log verbatim, when that is what failed) +
// stack trace, which program/shader failed, where in the chain
// it threw ("frame" / "layer chain" / "chain"), timestamp, app
// version, device, GPU renderer string, the game running, and
// whether a fallback engaged (always no since alpha.71 — there
// is no fallback; the field stays so reports written by older
// builds still parse). Recorded on failGl (every uncaught
// chain failure).
//
// HONEST LIMITS (also stated on the Settings page itself):
//   - Caught GL-thread failures only. A failure that never
//     throws (a silent GL error) leaves no report — checkGl
//     only logs those.
//   - The GPU renderer string is captured on the GL thread in
//     onSurfaceCreated; a failure before the first surface
//     creation reports it as unknown.
// SPDX-License-Identifier: GPL-3.0-or-later

/** A graphics failure that passed validation: its time + full text + parsed fields. */
data class GlFailureData(
    val time: String,
    val exceptionType: String,
    val exceptionText: String,
    val program: String,
    val where: String,
    val appVersion: String,
    val device: String,
    val gpuRenderer: String?,
    val game: String?,
    val fallbackEngaged: Boolean,
)

object GlFailureReport {
    const val FILE_NAME = "gl-failure-report.txt"

    /** First line of every report we write; the reader demands it. */
    const val HEADER_LINE = "Atomic graphics failure report"

    /**
     * Truncation cap on the written report (same 32 KiB as
     * CrashReport). A stack trace can be long; the report is a
     * small file for a human to read on a phone, not a full dump.
     */
    const val MAX_REPORT_CHARS = 32_768

    /**
     * Largest file [load] will even consider ours. A report we
     * wrote is at most [MAX_REPORT_CHARS] chars, which in UTF-8
     * is at most 4 bytes per char — so the guard is the cap
     * times 4, plus slack. Anything bigger was not written by
     * us and is treated as no report.
     */
    const val MAX_READ_BYTES = MAX_REPORT_CHARS * 4 + 1024

    /** Downloads subfolder for graphics-failure exports. */
    const val EXPORT_SUBFOLDER = "gl-failure"

    /** MediaStore RELATIVE_PATH for graphics-failure exports. */
    const val EXPORT_RELATIVE_PATH = "Download/gl-failure"

    /** MIME type for graphics-failure export text. */
    const val EXPORT_MIME_TYPE = "text/plain"

    /**
     * The GPU renderer string (e.g. "Mali-G715"), captured on
     * the GL thread in onSurfaceCreated — glGetString is only
     * valid there, so the recorder holds it for the record call.
     * Null until the first surface creation (a failure before
     * then reports it as unknown).
     */
    @Volatile
    var gpuRenderer: String? = null

    /**
     * The game running when the failure happened (its library
     * title), set where Benchmark.setCurrentGame is called.
     * Null when no game is running. Read-only from outside —
     * set it with [setCurrentGame].
     */
    val currentGame: String?
        get() = currentGameBacking

    @Volatile
    private var currentGameBacking: String? = null

    /** Sets [currentGame]; mirrors Benchmark.setCurrentGame. */
    fun setCurrentGame(title: String?) {
        currentGameBacking = title
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())

    /** The export filename: atomic-gl-failure-<yyyyMMdd-HHmmss>.txt. */
    fun exportFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return exportFileName(stamp)
    }

    /** The export filename for a given timestamp stamp (pure, so the naming is host-testable). */
    fun exportFileName(stamp: String): String = "atomic-gl-failure-$stamp.txt"

    /**
     * The notice shown after a graphics-failure export — always
     * the true location, never a guess. Mirrors
     * ExportOutcome.noticeText, which is benchmark-specific
     * (Downloads/benchmarks); this one names the gl-failure
     * folder instead.
     */
    fun glFailureExportNoticeText(outcome: ExportOutcome): String = when (outcome) {
        is ExportOutcome.Downloads -> "Saved to Downloads/gl-failure/${outcome.name}"
        is ExportOutcome.Private -> "Saved to app storage/gl-failure/${outcome.name}"
        ExportOutcome.Failed -> "Export failed"
    }

    /**
     * Formats one report: header line, then the labelled
     * fields (time, app, device, GPU, game, where, program,
     * fallback), then a blank line and the exception type +
     * full message + stack trace verbatim, truncated to
     * [MAX_REPORT_CHARS]. Pure, so formatting and the cap are
     * host-testable.
     */
    fun formatReport(data: GlFailureData): String {
        val body = "$HEADER_LINE\n" +
            "Time: ${data.time}\n" +
            "App: ${data.appVersion}\n" +
            "Device: ${data.device}\n" +
            "GPU: ${data.gpuRenderer ?: "unknown"}\n" +
            "Game: ${data.game ?: "unknown"}\n" +
            "Where: ${data.where}\n" +
            "Program: ${data.program}\n" +
            "Fallback engaged: ${if (data.fallbackEngaged) "yes" else "no"}\n" +
            "\n" +
            data.exceptionText
        return if (body.length <= MAX_REPORT_CHARS) body else body.take(MAX_REPORT_CHARS)
    }

    /**
     * Validates report text and parses it back: the first line
     * must be our header, the second a "Time: ..." line, and
     * the header block must carry every labelled field (App,
     * Device, GPU, Game, Where, Program, Fallback engaged) —
     * then a blank line and the exception text. Anything else —
     * a foreign file, a torn write, garbage — is not a report.
     * Pure, so the corrupt-file rule is host-testable.
     */
    fun parseReport(text: String): GlFailureData? {
        val blankAt = text.indexOf("\n\n")
        if (blankAt < 0) return null
        val header = text.substring(0, blankAt)
        val exceptionText = text.substring(blankAt + 2)
        if (exceptionText.isBlank()) return null
        val lines = header.lines()
        if (lines.size < 9) return null
        if (lines[0] != HEADER_LINE) return null
        fun field(prefix: String): String? {
            val line = lines.firstOrNull { it.startsWith(prefix) } ?: return null
            val value = line.removePrefix(prefix)
            return if (value.isBlank()) null else value
        }
        val time = field("Time: ") ?: return null
        val appVersion = field("App: ") ?: return null
        val device = field("Device: ") ?: return null
        val gpu = field("GPU: ") ?: return null
        val game = field("Game: ") ?: return null
        val where = field("Where: ") ?: return null
        val program = field("Program: ") ?: return null
        val fallback = field("Fallback engaged: ") ?: return null
        if (fallback != "yes" && fallback != "no") return null
        val exceptionType = exceptionText.lineSequence().first()
            .substringBefore(":").trim().ifBlank { return null }
        return GlFailureData(
            time = time,
            exceptionType = exceptionType,
            exceptionText = exceptionText,
            program = program,
            where = where,
            appVersion = appVersion,
            device = device,
            gpuRenderer = gpu.takeUnless { it == "unknown" },
            game = game.takeUnless { it == "unknown" },
            fallbackEngaged = fallback == "yes",
        )
    }

    /**
     * Records one failure: builds the report from [throwable]
     * (type + full message + stack trace) plus the caller's
     * program/where/fallback/app/device, taking the GPU
     * renderer string and the running game from the volatile
     * state set on the GL thread / at game start. Writes it to
     * filesDir. Returns true when the file landed. Never
     * throws — a failing chain must never die twice on the
     * report write.
     */
    fun recordFailure(
        filesDir: File,
        throwable: Throwable,
        program: String,
        where: String,
        fallbackEngaged: Boolean,
        appVersion: String,
        device: String,
        timeText: String = timestamp(),
    ): Boolean {
        return record(
            filesDir,
            GlFailureData(
                time = timeText,
                exceptionType = throwable.javaClass.name,
                exceptionText = throwable.stackTraceToString(),
                program = program,
                where = where,
                appVersion = appVersion,
                device = device,
                gpuRenderer = gpuRenderer,
                game = currentGame,
                fallbackEngaged = fallbackEngaged,
            ),
        )
    }

    /**
     * Writes [data] to filesDir, direct (same choice as
     * CrashReport: one write call, header first). Returns true
     * when the file landed. Never throws.
     */
    fun record(filesDir: File, data: GlFailureData): Boolean {
        return runCatching {
            File(filesDir, FILE_NAME).writeText(formatReport(data))
            true
        }.getOrDefault(false)
    }

    /**
     * Loads the stored report, or null when there is none: no
     * file, an unreadable file, an oversized file, malformed
     * UTF-8, or text that fails [parseReport] (corrupt /
     * foreign / torn). Never throws — reading the file must
     * never crash the error screen or the Settings screen.
     */
    fun load(filesDir: File): GlFailureData? {
        return runCatching {
            val file = File(filesDir, FILE_NAME)
            if (!file.isFile) return null
            if (file.length() > MAX_READ_BYTES) return null
            val bytes = file.readBytes()
            val text = decodeStrict(bytes) ?: return null
            parseReport(text)
        }.getOrNull()
    }

    /** Deletes the stored report. Never throws. */
    fun clear(filesDir: File): Boolean {
        return runCatching {
            File(filesDir, FILE_NAME).delete()
        }.getOrDefault(false)
    }

    private fun decodeStrict(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
}
