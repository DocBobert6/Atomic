package app.atomic

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — picture problem report: when the picture is wrong but
// nothing threw, the failure export records nothing — exactly
// what happened on alpha.65. This closes the gap (PROPER-FIX-
// PLAN.md Part B): the pause menu captures the frame exactly as
// shown, plus the 1x frame before the upscale chain, and the
// bundle is recorded here and exported to Downloads, so Pip can
// tell whether the fault is in the upscale or in the emulation.
//
// The store mirrors GlFailureReport.kt: plain Kotlin + java.io
// (no Compose, no Android UI classes) so it stays unit-testable
// on the JVM. One bundle, latest only, overwritten on each
// capture, in the app-private filesDir — local only, no send,
// no network, no new permission. The text is one direct
// writeText (same choice as the failure report: the write must
// never throw), the PNGs are written first and the text last,
// and the text's PNG flags say what actually landed, so a
// stored report never claims a PNG its files do not hold.
//
// What is recorded: the PNG of the current frame as seen; the
// 1x pre-upscale frame as a second PNG when one was available;
// the game title + SHA; the chain label (upscaler, colour
// profile, de-dither, resolution); the app version; device +
// GPU; timestamp; the settings that matter (colour profile,
// dedup, resolution); and any M1 ablation groups skipped at
// capture time — a skipped group makes the picture wrong by
// design, so the report must say so or the evidence misleads.
//
// HONEST LIMITS:
//   - The frame PNG is the surface as presented when the
//     capture ran. A capture before the first frame, or with
//     no surface, records nothing — the button says so.
//   - The 1x frame is the session's composited frame. When
//     no frame had been delivered yet it is absent, and the
//     report says so instead of faking one.
// SPDX-License-Identifier: GPL-3.0-or-later

/** A picture problem that passed validation: its time + fields + PNG flags. */
data class PictureReportData(
    val time: String,
    val gameTitle: String,
    val gameSha: String,
    val chainLabel: String,
    val colourProfile: String,
    val dedup: String,
    val resolution: String,
    val skippedGroups: List<String>,
    val appVersion: String,
    val device: String,
    val gpuRenderer: String?,
    val hasFramePng: Boolean,
    val hasOneXPng: Boolean,
)

/** The recorded bundle: the report text plus its PNG bytes. */
class PictureReportBundle(
    val text: String,
    val framePng: ByteArray,
    val oneXPng: ByteArray?,
)

object PictureReport {
    const val FILE_NAME = "picture-report.txt"
    const val FRAME_FILE_NAME = "picture-report-frame.png"
    const val ONEX_FILE_NAME = "picture-report-1x.png"

    /** First line of every report we write; the reader demands it. */
    const val HEADER_LINE = "Atomic picture problem report"

    /**
     * Largest text file [load] will even consider ours. A report
     * we write is under 2 KiB; the guard is generous slack.
     * Anything bigger was not written by us and is treated as
     * no report.
     */
    const val MAX_READ_BYTES = 8192

    /**
     * Largest PNG [loadBundle] will even consider ours. A
     * 1620x1080 frame PNG is a few megabytes; anything bigger
     * was not written by us and is treated as no bundle.
     */
    const val MAX_PNG_BYTES = 16 * 1024 * 1024

    /** Downloads subfolder for picture-problem exports. */
    const val EXPORT_SUBFOLDER = "picture-report"

    /** MediaStore RELATIVE_PATH for picture-problem exports. */
    const val EXPORT_RELATIVE_PATH = "Download/picture-report"

    /** MIME type for the picture-report text. */
    const val EXPORT_MIME_TYPE = "text/plain"

    /** MIME type for the picture-report PNGs. */
    const val FRAME_MIME_TYPE = "image/png"

    fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())

    /** The export filename: atomic-picture-<yyyyMMdd-HHmmss>.txt. */
    fun exportFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return exportFileName(stamp)
    }

    /** The export filename for a given timestamp stamp (pure, so the naming is host-testable). */
    fun exportFileName(stamp: String): String = "atomic-picture-$stamp.txt"

    /** The frame PNG export filename for a given stamp. */
    fun exportFrameFileName(stamp: String): String = "atomic-picture-$stamp.png"

    /** The 1x PNG export filename for a given stamp. */
    fun exportOneXFileName(stamp: String): String = "atomic-picture-$stamp-1x.png"

    /**
     * The notice shown after a picture-report export — always
     * the true location, never a guess. Mirrors
     * GlFailureReport.glFailureExportNoticeText, with the PNG
     * count appended: the bundle is the text plus its PNGs, and
     * the notice must not pretend the text travelled alone.
     */
    fun pictureExportNoticeText(outcome: ExportOutcome, pngCount: Int): String {
        val suffix = when (pngCount) {
            0 -> ""
            1 -> " + 1 PNG"
            else -> " + $pngCount PNGs"
        }
        return when (outcome) {
            is ExportOutcome.Downloads -> "Saved to Downloads/picture-report/${outcome.name}$suffix"
            is ExportOutcome.Private -> "Saved to app storage/picture-report/${outcome.name}$suffix"
            ExportOutcome.Failed -> "Export failed"
        }
    }

    /**
     * Formats one report: header line, then the labelled
     * fields (time, app, device, GPU, game, SHA, chain,
     * colour profile, dedup, resolution, M1 skipped, PNG
     * flags), then a blank line and the capture note. Pure,
     * so formatting is host-testable.
     */
    fun formatReport(data: PictureReportData): String {
        val skipped = if (data.skippedGroups.isEmpty()) "none" else data.skippedGroups.joinToString(", ")
        return "$HEADER_LINE\n" +
            "Time: ${data.time}\n" +
            "App: ${data.appVersion}\n" +
            "Device: ${data.device}\n" +
            "GPU: ${data.gpuRenderer ?: "unknown"}\n" +
            "Game: ${data.gameTitle}\n" +
            "SHA: ${data.gameSha}\n" +
            "Chain: ${data.chainLabel}\n" +
            "Colour profile: ${data.colourProfile}\n" +
            "Dedup: ${data.dedup}\n" +
            "Resolution: ${data.resolution}\n" +
            "M1 skipped: $skipped\n" +
            "Frame PNG: ${if (data.hasFramePng) "yes" else "no"}\n" +
            "1x PNG: ${if (data.hasOneXPng) "yes" else "no"}\n" +
            "\n" +
            "Frame captured from the pause menu — the picture exactly as shown on screen. " +
            "The 1x frame is the composited frame before the upscale chain."
    }

    /**
     * Validates report text and parses it back: the first line
     * must be our header, the second a "Time: ..." line, and
     * the header block must carry every labelled field (App,
     * Device, GPU, Game, SHA, Chain, Colour profile, Dedup,
     * Resolution, M1 skipped, Frame PNG, 1x PNG) — then a blank
     * line and the capture note. Anything else — a foreign
     * file, a torn write, garbage — is not a report. Pure, so
     * the corrupt-file rule is host-testable.
     */
    fun parseReport(text: String): PictureReportData? {
        val blankAt = text.indexOf("\n\n")
        if (blankAt < 0) return null
        val header = text.substring(0, blankAt)
        val note = text.substring(blankAt + 2)
        if (note.isBlank()) return null
        val lines = header.lines()
        if (lines.size < 14) return null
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
        val gameTitle = field("Game: ") ?: return null
        val gameSha = field("SHA: ") ?: return null
        val chainLabel = field("Chain: ") ?: return null
        val colourProfile = field("Colour profile: ") ?: return null
        val dedup = field("Dedup: ") ?: return null
        val resolution = field("Resolution: ") ?: return null
        val skipped = field("M1 skipped: ") ?: return null
        val framePng = field("Frame PNG: ") ?: return null
        val oneXPng = field("1x PNG: ") ?: return null
        if (dedup != "on" && dedup != "off") return null
        if (framePng != "yes" && framePng != "no") return null
        if (oneXPng != "yes" && oneXPng != "no") return null
        return PictureReportData(
            time = time,
            gameTitle = gameTitle,
            gameSha = gameSha,
            chainLabel = chainLabel,
            colourProfile = colourProfile,
            dedup = dedup,
            resolution = resolution,
            skippedGroups = if (skipped == "none") emptyList() else skipped.split(", "),
            appVersion = appVersion,
            device = device,
            gpuRenderer = gpu.takeUnless { it == "unknown" },
            hasFramePng = framePng == "yes",
            hasOneXPng = oneXPng == "yes",
        )
    }

    /**
     * Records one capture: the frame PNG first, the 1x PNG
     * when one was captured (deleting any stale 1x file when
     * none was), then the text last — with the PNG flags
     * saying what actually landed, so the stored report never
     * claims a PNG its files do not hold. Returns true when
     * the text and the frame PNG landed. Never throws.
     */
    fun record(
        filesDir: File,
        data: PictureReportData,
        framePng: ByteArray,
        oneXPng: ByteArray?,
    ): Boolean {
        return runCatching {
            if (!writeBytes(File(filesDir, FRAME_FILE_NAME), framePng)) return false
            val oneXLanded = if (oneXPng != null) {
                writeBytes(File(filesDir, ONEX_FILE_NAME), oneXPng)
            } else {
                runCatching { File(filesDir, ONEX_FILE_NAME).delete() }
                false
            }
            val stored = data.copy(hasFramePng = true, hasOneXPng = oneXLanded)
            writeBytes(File(filesDir, FILE_NAME), formatReport(stored).toByteArray(Charsets.UTF_8))
        }.getOrDefault(false)
    }

    /**
     * Loads the stored report, or null when there is none: no
     * file, an unreadable file, an oversized file, malformed
     * UTF-8, text that fails [parseReport], or a report that
     * claims a frame PNG its file does not hold. Never throws
     * — reading the file must never crash the Settings screen.
     */
    fun load(filesDir: File): PictureReportData? {
        return runCatching {
            val file = File(filesDir, FILE_NAME)
            if (!file.isFile) return null
            if (file.length() > MAX_READ_BYTES) return null
            val bytes = file.readBytes()
            val text = decodeStrict(bytes) ?: return null
            val data = parseReport(text) ?: return null
            if (data.hasFramePng) {
                val frame = File(filesDir, FRAME_FILE_NAME)
                if (!frame.isFile || frame.length() > MAX_PNG_BYTES) return null
            }
            data
        }.getOrNull()
    }

    /**
     * Loads the stored bundle — the report plus its PNG bytes
     * — or null when there is no valid stored report (same
     * rule as [load], plus the frame PNG must read). The 1x
     * bytes are present exactly when the report says they are
     * and the file reads; a missing 1x file degrades the
     * bundle to frame-only instead of failing it. Never
     * throws.
     */
    fun loadBundle(filesDir: File): PictureReportBundle? {
        return runCatching {
            val data = load(filesDir) ?: return null
            val frameFile = File(filesDir, FRAME_FILE_NAME)
            if (!frameFile.isFile || frameFile.length() > MAX_PNG_BYTES) return null
            val framePng = frameFile.readBytes()
            val oneXPng = if (data.hasOneXPng) {
                val oneXFile = File(filesDir, ONEX_FILE_NAME)
                if (!oneXFile.isFile || oneXFile.length() > MAX_PNG_BYTES) null
                else runCatching { oneXFile.readBytes() }.getOrNull()
            } else {
                null
            }
            PictureReportBundle(formatReport(data), framePng, oneXPng)
        }.getOrNull()
    }

    /** Deletes the stored bundle (text + both PNGs). Never throws. */
    fun clear(filesDir: File): Boolean {
        return runCatching {
            runCatching { File(filesDir, FRAME_FILE_NAME).delete() }
            runCatching { File(filesDir, ONEX_FILE_NAME).delete() }
            File(filesDir, FILE_NAME).delete()
        }.getOrDefault(false)
    }

    private fun writeBytes(file: File, bytes: ByteArray): Boolean = runCatching {
        file.writeBytes(bytes)
        true
    }.getOrDefault(false)

    private fun decodeStrict(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
}
