package app.atomic

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — crash report: when the app dies on an uncaught
// exception, the next launch can show what happened in Settings.
//
// Why this exists: Robert asked (2026-11-18) that when a game
// crashes, reopening the app and going into Settings shows the
// crash report. The 2026-11-18 crash analysis found no crash
// persistence at all — no UncaughtExceptionHandler anywhere — so
// this is the first one.
//
// The store is plain Kotlin + java.io (no Compose, no Android UI
// classes) so it stays unit-testable on the JVM. One file, latest
// crash only, overwritten on each crash, in the app-private
// filesDir — local only, no send, no network, no new permission.
//
// WRITE CHOICE — direct write, NOT the alpha.31 atomic
// temp-file + rename (writeFileAtomically in Store.kt). The
// handler runs while the process is dying: a temp file plus a
// rename is two filesystem operations, and a kill between them
// leaves NO report at all. A single direct writeText puts the
// header, the time, and the exception type first, so even a
// partial write is still a useful report — and the file is tiny
// (capped at 32 KiB, one write call). A torn write can only
// happen if the process dies mid-write, and the reader treats a
// file without the intact header as no report, so a torn file
// never shows garbage as a report.
//
// HONEST LIMITS (also stated on the Settings page itself):
//   - Uncaught JVM exceptions only. A native crash (the mGBA
//     core) does not go through this handler and leaves no report.
//   - A task-removal kill (swiping the app away in Recents, or a
//     force-stop) leaves NO in-app trace — the 2026-11-18 event
//     was exactly this, and no report can retroactively explain
//     it. So the page says "No crash recorded", never "no crash
//     happened".
// SPDX-License-Identifier: GPL-3.0-or-later

/** A crash report that passed validation: its time + full text. */
data class CrashReportData(val time: String, val text: String)

object CrashReport {
    const val FILE_NAME = "crash-report.txt"

    /** First line of every report we write; the reader demands it. */
    const val HEADER_LINE = "Atomic crash report"

    /**
     * Truncation cap on the written report (alpha.37). A stack
     * trace can be long; the report is a small file for a human
     * to read on a phone, not a full dump. Chosen, not measured:
     * 32 KiB holds a deep trace with room to spare.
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

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())

    /**
     * Formats one report: header line, time line, then the
     * exception type + message + full stack trace (including any
     * "Caused by" chain), truncated to [MAX_REPORT_CHARS]. Pure,
     * so formatting and the cap are host-testable.
     */
    fun formatReport(timeText: String, throwable: Throwable): String {
        val body = "$HEADER_LINE\nTime: $timeText\n\n" +
            throwable.stackTraceToString()
        return if (body.length <= MAX_REPORT_CHARS) body else body.take(MAX_REPORT_CHARS)
    }

    /**
     * Validates report text: the first line must be our header
     * and the second line a "Time: ..." line. Anything else —
     * a foreign file, a torn write, garbage — is not a report.
     * Pure, so the corrupt-file rule is host-testable.
     */
    fun parseReport(text: String): CrashReportData? {
        val lines = text.lineSequence().take(2).toList()
        if (lines.size < 2) return null
        if (lines[0] != HEADER_LINE) return null
        if (!lines[1].startsWith("Time: ")) return null
        val time = lines[1].removePrefix("Time: ")
        if (time.isBlank()) return null
        return CrashReportData(time = time, text = text)
    }

    /**
     * Writes the report for [throwable] to filesDir, direct
     * (see the file header for why, not atomic). Returns true
     * when the file landed. Never throws — a dying process must
     * never die twice on the report write.
     */
    fun write(filesDir: File, throwable: Throwable, timeText: String = timestamp()): Boolean {
        return runCatching {
            File(filesDir, FILE_NAME).writeText(formatReport(timeText, throwable))
            true
        }.getOrDefault(false)
    }

    /**
     * Loads the stored report, or null when there is none: no
     * file, an unreadable file, an oversized file, malformed
     * UTF-8, or text that fails [parseReport] (corrupt / foreign
     * / torn). Never throws — reading the file must never crash
     * the Settings screen.
     */
    fun load(filesDir: File): CrashReportData? {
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

    /**
     * Installs the uncaught-exception handler: on an uncaught
     * exception it synchronously writes the report, then chains
     * to the previously installed default handler, so the system
     * still handles the crash normally — the handler never
     * swallows the crash or keeps the process alive. The write
     * itself never throws. Installing twice (the activity is
     * recreated in-process, e.g. on a font-scale change) just
     * wraps the previous handler, so a crash writes the same
     * report twice — harmless, same content.
     */
    fun install(filesDir: File) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(filesDir, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun decodeStrict(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
}
