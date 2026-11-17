package app.atomic

import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

// Atomic — import trace: a visible, persistent, screenshottable log
// of every step of the ROM import flows (Add game / Add folder).
//
// Why this exists: alpha.1 and alpha.2 both failed the same way on
// Robert's Pixel 10a — picker opens, file picked, nothing happens,
// no message. The alpha.2 fixes closed every silent path the code
// could see, and still nothing. So the build itself now narrates:
// every step from the button tap to the library refresh is a line
// here, on screen (Settings → Developer → Import trace), with a
// timestamp. Robert screenshots it after a failed import and the
// last line is where the import died.
//
// The store is plain Kotlin + java.io (no Compose, no Android UI
// classes) so it stays unit-testable on the JVM. Lines persist to
// filesDir/import-trace.txt so the trace survives the activity —
// and the process — being recreated while the picker is open.
// SPDX-License-Identifier: GPL-3.0-or-later

object ImportTrace {
    const val MAX_LINES = 400
    const val FILE_NAME = "import-trace.txt"

    private val lock = Any()
    private val deque = ArrayDeque<String>()
    private var logFile: File? = null

    /** Timestamped line format, pure and unit-tested. */
    fun formatLine(timestamp: String, tag: String, message: String): String =
        "[$timestamp] $tag: $message"

    private fun timestamp(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())

    /** Point the trace at the app's files dir; reloads prior lines. */
    fun init(filesDir: File) {
        synchronized(lock) {
            logFile = File(filesDir, FILE_NAME)
            deque.clear()
            runCatching {
                logFile?.takeIf { it.exists() }?.readLines()?.takeLast(MAX_LINES)
                    ?.forEach { deque.addLast(it) }
            }
            if (deque.isEmpty()) {
                addLocked("BOOT", "trace started (no prior lines)")
            } else {
                addLocked("BOOT", "trace reloaded: ${deque.size} prior line(s)")
            }
        }
    }

    /** Append one timestamped line (in-memory + file). Never throws. */
    fun add(tag: String, message: String) {
        synchronized(lock) {
            addLocked(tag, message)
        }
    }

    private fun addLocked(tag: String, message: String) {
        val line = formatLine(timestamp(), tag, message)
        deque.addLast(line)
        while (deque.size > MAX_LINES) deque.removeFirst()
        runCatching { logFile?.appendText(line + "\n") }
    }

    /** Current lines, oldest first. */
    fun lines(): List<String> = synchronized(lock) { deque.toList() }

    /** Whole trace as one text (for Copy). */
    fun text(): String = lines().joinToString("\n")

    /** Empty the trace, in memory and on disk. */
    fun clear() {
        synchronized(lock) {
            deque.clear()
            runCatching { logFile?.writeText("") }
        }
    }
}
