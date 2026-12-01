package app.atomic

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

// Atomic — game library: cartridge tray + ROM import.
//
// Imported files are COPIES into filesDir/games/ (never pointers to
// the user's originals). A game is identified by the SHA-256 of its
// ROM bytes; re-importing the same ROM replaces the copy, it never
// duplicates it. The system is always GBA: a file is accepted only
// if its header validates (see RomHeader).
//
// Import launchers live in MainActivity (registered in onCreate with
// the Activity Result API), NOT in this composable: a composable-owned
// launcher can lose its pending result if the activity is recreated
// while the picker is open, and alpha.1 failed exactly that way —
// picker opened, file picked, nothing happened, no message. Every
// import outcome reports a specific reason; nothing fails silently.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * GBA ROM header checks (offsets are from the start of the file).
 *
 * The logo area (0x04-0x9F, 156 bytes) holds the Nintendo logo
 * bitmap, identical in every GBA ROM; the BIOS compares it against
 * its own copy. Atomic validates the FULL 156-byte logo, together
 * with the fixed byte at 0xB2 (0x96) and the header checksum at
 * 0xBD, which covers 0xA0-0xBC. Together those three checks reject
 * non-GBA files.
 *
 * History: alpha.1-alpha.4 validated only a 48-byte "prefix"
 * (CE ED 66 66 ... 33 3E) — that is the ORIGINAL GAME BOY (DMG)
 * logo, a completely different bitmap, so EVERY real GBA ROM was
 * rejected as BAD_HEADER. The alpha.4 header-bytes trace proved it:
 * all 13 of Robert's ROMs carry the same 156 bytes at 0x04-0x9F,
 * the real GBA logo (CRC32 0xD0BEB55E, the value mGBA itself checks
 * in core.c), with title, fixed byte and checksum all correct.
 * LibraryImportTest now regresses against Kirby's real 192-byte
 * header exactly as the trace printed it — never again against a
 * header built from the code's own constants.
 */
object RomHeader {
    const val HEADER_SIZE = 0xC0
    const val TITLE_OFFSET = 0xA0
    const val TITLE_LENGTH = 12
    const val FIXED_BYTE_OFFSET = 0xB2
    const val FIXED_BYTE_VALUE: Byte = 0x96.toByte()
    const val CHECKSUM_OFFSET = 0xBD

    /** The full 156-byte GBA Nintendo logo (offsets 0x04-0x9F).
     *  Identical in every GBA ROM, retail and homebrew alike. This
     *  is NOT the 48-byte original Game Boy (DMG) logo — that bitmap
     *  starts CE ED 66 66 and is a different thing entirely. */
    val NINTENDO_LOGO = byteArrayOf(
        0x24, 0xFF.toByte(), 0xAE.toByte(), 0x51, 0x69, 0x9A.toByte(), 0xA2.toByte(), 0x21,
        0x3D, 0x84.toByte(), 0x82.toByte(), 0x0A, 0x84.toByte(), 0xE4.toByte(), 0x09, 0xAD.toByte(),
        0x11, 0x24, 0x8B.toByte(), 0x98.toByte(), 0xC0.toByte(), 0x81.toByte(), 0x7F, 0x21,
        0xA3.toByte(), 0x52, 0xBE.toByte(), 0x19, 0x93.toByte(), 0x09, 0xCE.toByte(), 0x20,
        0x10, 0x46, 0x4A, 0x4A, 0xF8.toByte(), 0x27, 0x31, 0xEC.toByte(),
        0x58, 0xC7.toByte(), 0xE8.toByte(), 0x33, 0x82.toByte(), 0xE3.toByte(), 0xCE.toByte(), 0xBF.toByte(),
        0x85.toByte(), 0xF4.toByte(), 0xDF.toByte(), 0x94.toByte(), 0xCE.toByte(), 0x4B, 0x09, 0xC1.toByte(),
        0x94.toByte(), 0x56, 0x8A.toByte(), 0xC0.toByte(), 0x13, 0x72, 0xA7.toByte(), 0xFC.toByte(),
        0x9F.toByte(), 0x84.toByte(), 0x4D, 0x73, 0xA3.toByte(), 0xCA.toByte(), 0x9A.toByte(), 0x61,
        0x58, 0x97.toByte(), 0xA3.toByte(), 0x27, 0xFC.toByte(), 0x03, 0x98.toByte(), 0x76,
        0x23, 0x1D, 0xC7.toByte(), 0x61, 0x03, 0x04, 0xAE.toByte(), 0x56,
        0xBF.toByte(), 0x38, 0x84.toByte(), 0x00, 0x40, 0xA7.toByte(), 0x0E, 0xFD.toByte(),
        0xFF.toByte(), 0x52, 0xFE.toByte(), 0x03, 0x6F, 0x95.toByte(), 0x30, 0xF1.toByte(),
        0x97.toByte(), 0xFB.toByte(), 0xC0.toByte(), 0x85.toByte(), 0x60, 0xD6.toByte(), 0x80.toByte(), 0x25,
        0xA9.toByte(), 0x63, 0xBE.toByte(), 0x03, 0x01, 0x4E, 0x38, 0xE2.toByte(),
        0xF9.toByte(), 0xA2.toByte(), 0x34, 0xFF.toByte(), 0xBB.toByte(), 0x3E, 0x03, 0x44,
        0x78, 0x00, 0x90.toByte(), 0xCB.toByte(), 0x88.toByte(), 0x11, 0x3A, 0x94.toByte(),
        0x65, 0xC0.toByte(), 0x7C, 0x63, 0x87.toByte(), 0xF0.toByte(), 0x3C, 0xAF.toByte(),
        0xD6.toByte(), 0x25, 0xE4.toByte(), 0x8B.toByte(), 0x38, 0x0A, 0xAC.toByte(), 0x72,
        0x21, 0xD4.toByte(), 0xF8.toByte(), 0x07,
    )

    /** Header checksum: -(0x19 + sum of bytes 0xA0..0xBC), mod 256. */
    fun headerChecksum(header: ByteArray): Byte {
        var sum = 0
        for (i in TITLE_OFFSET..0xBC) {
            sum -= header[i].toInt() and 0xFF
        }
        sum -= 0x19
        return (sum and 0xFF).toByte()
    }

    fun isValid(header: ByteArray): Boolean {
        if (header.size < HEADER_SIZE) return false
        for (i in NINTENDO_LOGO.indices) {
            if (header[0x04 + i] != NINTENDO_LOGO[i]) return false
        }
        if (header[FIXED_BYTE_OFFSET] != FIXED_BYTE_VALUE) return false
        if (header[CHECKSUM_OFFSET] != headerChecksum(header)) return false
        return true
    }

    /** Game title from the header (bytes 0xA0-0xAB, uppercase ASCII,
     *  NUL-padded), or null if the header does not validate. */
    fun parseTitle(header: ByteArray): String? {
        if (!isValid(header)) return null
        val raw = header.copyOfRange(TITLE_OFFSET, TITLE_OFFSET + TITLE_LENGTH)
        val text = String(raw, Charsets.US_ASCII)
            .trim { it == '\u0000' || it == ' ' }
        return text.ifEmpty { null }
    }

    /** Which header check failed, and the bytes involved — so a
     *  BAD_HEADER rejection can be diagnosed from the trace instead
     *  of guessed at. `diagnose` needs a full 192-byte header;
     *  importStream guarantees that (TOO_SMALL is rejected first). */
    data class HeaderDiagnosis(
        val logoMismatchIndex: Int?,
        val logoExpected: Byte?,
        val logoActual: Byte?,
        val fixedByteActual: Byte,
        val checksumStored: Byte,
        val checksumComputed: Byte,
    ) {
        val logoOk: Boolean get() = logoMismatchIndex == null
        val fixedByteOk: Boolean get() = fixedByteActual == FIXED_BYTE_VALUE
        val checksumOk: Boolean get() = checksumStored == checksumComputed
    }

    /** Per-check verdicts for a full header. The first logo mismatch
     *  only — one wrong byte is enough to name the check. */
    fun diagnose(header: ByteArray): HeaderDiagnosis {
        var mismatch: Int? = null
        for (i in NINTENDO_LOGO.indices) {
            if (header[0x04 + i] != NINTENDO_LOGO[i]) {
                mismatch = i
                break
            }
        }
        return HeaderDiagnosis(
            logoMismatchIndex = mismatch,
            logoExpected = mismatch?.let { NINTENDO_LOGO[it] },
            logoActual = mismatch?.let { header[0x04 + it] },
            fixedByteActual = header[FIXED_BYTE_OFFSET],
            checksumStored = header[CHECKSUM_OFFSET],
            checksumComputed = headerChecksum(header),
        )
    }

    /** Title bytes 0xA0-0xAB rendered as ASCII, non-printables as
     *  '.', so a screenshot shows whether the title reads (the bytes
     *  ARE the header) or is garbage (the bytes are shifted, or are
     *  not a ROM header at all). */
    fun titleAscii(header: ByteArray): String {
        val raw = header.copyOfRange(TITLE_OFFSET, TITLE_OFFSET + TITLE_LENGTH)
        return raw.map { b ->
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) c.toChar() else '.'
        }.joinToString("")
    }

    /** The header as hex, 16 bytes per line: "hex 0000: ce ed ...".
     *  One line per trace line, so the whole 192-byte header fits in
     *  the trace. */
    fun hexDumpLines(header: ByteArray): List<String> {
        val lines = ArrayList<String>()
        var offset = 0
        while (offset < header.size) {
            val count = minOf(16, header.size - offset)
            val hex = (0 until count).joinToString(" ") { i ->
                "%02x".format(header[offset + i].toInt() and 0xFF)
            }
            lines.add("hex %04x: %s".format(offset, hex))
            offset += count
        }
        return lines
    }

    /** Full BAD_HEADER diagnostic block for the trace: which check
     *  failed (with the bytes), the title as ASCII, then the 192-byte
     *  hex dump. One list entry per trace line. */
    fun diagnoseLines(header: ByteArray): List<String> {
        val d = diagnose(header)
        val lines = ArrayList<String>()
        if (d.logoOk) {
            lines.add("header: logo OK (156-byte GBA logo matches)")
        } else {
            val index = d.logoMismatchIndex!!
            lines.add(
                "header: logo MISMATCH at logo[$index] (file 0x" +
                    "%02X".format(0x04 + index) + "): expected 0x" +
                    "%02X".format(d.logoExpected!!.toInt() and 0xFF) +
                    " actual 0x" +
                    "%02X".format(d.logoActual!!.toInt() and 0xFF),
            )
        }
        val fixedVerdict = if (d.fixedByteOk) "OK" else "FAIL"
        lines.add(
            "header: fixed byte at 0xB2: 0x" +
                "%02X".format(d.fixedByteActual.toInt() and 0xFF) +
                " (expected 0x96) $fixedVerdict",
        )
        val checksumVerdict = if (d.checksumOk) "OK" else "FAIL"
        lines.add(
            "header: checksum stored 0x" +
                "%02X".format(d.checksumStored.toInt() and 0xFF) +
                " computed 0x" +
                "%02X".format(d.checksumComputed.toInt() and 0xFF) +
                " $checksumVerdict",
        )
        lines.add("header: title 0xA0-0xAB as ASCII: '${titleAscii(header)}'")
        lines.addAll(hexDumpLines(header))
        return lines
    }
}

data class GameEntry(
    val sha: String,
    val title: String,
    val fileName: String,
    val lastPlayedMillis: Long = 0L,
    /**
     * Alpha.55 — the MP2K engine was detected in this ROM at
     * import (the preset carries the hook address). True draws
     * the small tile mark and enables the pause-menu switch;
     * false draws nothing. Read from the preset at list time —
     * the ROM is never re-scanned.
     */
    val mp2kDetected: Boolean = false,
    /**
     * Alpha.56 — the original filename at import, preserved in
     * the preset so the cover matcher can try the full filename
     * stem first. "" = the game predates this build; it keeps
     * header-only matching until re-imported.
     */
    val sourceName: String = "",
    /**
     * Alpha.60 — the .gba entry's name inside the zip at import,
     * preserved in the preset so the cover matcher can try it as
     * a second stem when the zip itself is named after the set.
     * "" = not a zip, or the game predates this build.
     */
    val innerName: String = "",
    /**
     * Alpha.64 — the user's own name for the game, from the tile
     * hold menu's Rename. "" = no rename. Read from the preset
     * at list time, like sourceName — the ROM is never re-scanned.
     */
    val customName: String = "",
) {
    // No body: the fields above are the whole entry. The braces
    // exist so the pure-test runner's brace-matching extractor can
    // find the end of this declaration (alpha.29 lesson: a brace-less
    // declaration swallows the following one).
}

/**
 * Alpha.60 — the cover matcher's stems for a game: the outer
 * filename stem first, the name inside the zip second (null when
 * there is none, or it is the same stem — no double work). Pure,
 * so the stem rule pins in plain JVM tests.
 */
internal fun coverStems(entry: GameEntry): Pair<String, String?> {
    val stem = entry.sourceName.substringBeforeLast('.', entry.sourceName)
    val inner = entry.innerName.substringBeforeLast('.', entry.innerName)
        .takeIf { it.isNotEmpty() && it != stem }
    return stem to inner
}

/**
 * Alpha.64 — the name a tile (and the pause-menu header) shows
 * for a game, in priority order: (1) the user's rename, (2) the
 * cover-art index title the matcher already found for this game,
 * (3) the filename stem — the outer name, then the name inside
 * the zip — (4) the 12-character header title. A blank value at
 * any step falls through to the next; the header title is never
 * blank (listGames falls back to the filename when the header
 * has none). Pure, so the order pins in plain JVM tests.
 */
internal fun resolveDisplayName(
    customName: String,
    indexTitle: String?,
    stem: String,
    innerStem: String?,
    headerTitle: String,
): String {
    val custom = customName.trim()
    if (custom.isNotEmpty()) return custom
    val index = indexTitle?.trim().orEmpty()
    if (index.isNotEmpty()) return index
    val outer = stem.trim()
    if (outer.isNotEmpty()) return outer
    val inner = innerStem?.trim().orEmpty()
    if (inner.isNotEmpty()) return inner
    return headerTitle
}

/**
 * Alpha.64 — the index title for a matched box-art file: the
 * filename without its ".png" ("Pokémon Sapphire Version.png" →
 * "Pokémon Sapphire Version"). Null when there is no match, or
 * the name is blank — the tile then falls through to the stem.
 */
internal fun indexTitleForFile(fileName: String?): String? =
    fileName?.removeSuffix(".png")?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Alpha.64 — the tile name's font size in sp: 15sp up to 28
 * characters, 13sp past that, so a long full name still fits its
 * two lines instead of shrinking to nothing or clipping early.
 * The ellipsis stays as the last resort for names longer still.
 */
internal fun tileNameFontSizeSp(displayName: String): Int =
    if (displayName.length > 28) 13 else 15

/** Why an import was rejected — every failure path reports one of
 *  these, so a failed import can always say why. */
enum class ImportFailure {
    STREAM_UNAVAILABLE,
    TOO_SMALL,
    BAD_HEADER,
    EMPTY_ZIP,
    TOO_LARGE,
    WRITE_ERROR;

    /** User-facing string for this reason. */
    fun messageRes(): Int = when (this) {
        STREAM_UNAVAILABLE -> R.string.import_stream_unavailable
        TOO_SMALL -> R.string.import_too_small
        BAD_HEADER -> R.string.import_bad_header
        EMPTY_ZIP -> R.string.import_empty_zip
        TOO_LARGE -> R.string.import_too_large
        WRITE_ERROR -> R.string.import_write_error
    }
}

/** Result of an import attempt, for the UI to report plainly. */
sealed interface ImportResult {
    data class Added(val entry: GameEntry) : ImportResult
    data class Rejected(val reason: ImportFailure) : ImportResult
}

/** Plain summary of a folder import, for the UI message — pure and
 *  unit-tested. */
enum class FolderSummary {
    ADDED_ALL,
    ADDED_SOME,
    NONE_FOUND,
    NONE_ADDED,
    UNREADABLE,
}

/** Result of a folder import: how many candidate files were examined
 *  and how many games were added. `unreadable` means the tree could
 *  not be listed at all (permission revoked, provider error). */
data class FolderImportResult(
    val added: Int,
    val examined: Int,
    val unreadable: Boolean = false,
) {
    /**
     * Games added take precedence over a partially unreadable tree:
     * five games added plus one unreadable subdirectory is
     * ADDED_SOME, not UNREADABLE (audit S8/F13 — the old order
     * checked `unreadable` first and reported "Could not read that
     * folder" even though the games were added). UNREADABLE is only
     * reported when nothing was added at all.
     */
    fun summary(): FolderSummary = when {
        added > 0 && added == examined && !unreadable -> FolderSummary.ADDED_ALL
        added > 0 -> FolderSummary.ADDED_SOME
        unreadable -> FolderSummary.UNREADABLE
        examined == 0 -> FolderSummary.NONE_FOUND
        else -> FolderSummary.NONE_ADDED
    }
}

/**
 * Reads at most [cap] bytes; returns null when the stream holds
 * more than [cap] bytes. The over-cap chunk is never buffered, so
 * a lying stream cannot grow memory without bound (audit S8/F12:
 * the old code called readBytes() with no cap at all). A GBA ROM is
 * at most 32 MB; the import cap is 64 MB.
 */
internal fun readCapped(input: InputStream, cap: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        if (total + read > cap) return null
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}

/**
 * Owns the games directory. Reads the first 0xC0 bytes of a candidate
 * file, validates the header, and copies valid ROMs into games/.
 * A .zip is opened and its first .gba entry is used.
 */
class LibraryRepository(
    private val store: AtomicStore,
    // Alpha.60 — called with the game's SHA after a successful
    // (re-)import, so the host can clear that game's cover-attempt
    // record. Null when the repository never imports (GameScreen).
    private val onGameImported: ((String) -> Unit)? = null,
) {
    companion object {
        /**
         * Largest importable ROM, in bytes. A real GBA ROM is at
         * most 32 MB; the cap is 64 MB so a corrupt or lying stream
         * is refused instead of being loaded whole into memory
         * (audit S8/F12).
         */
        const val MAX_ROM_BYTES = 64 * 1024 * 1024
    }

    private val lastPlayedFile: File get() = File(store.gamesDir, ".last-played")

    fun listGames(): List<GameEntry> {
        store.ensureDirs()
        val played = readLastPlayed()
        return store.gamesDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("gba", ignoreCase = true) }
            ?.mapNotNull { file -> entryForFile(file, played, store::sha256) }
            ?.sortedBy { it.title.lowercase(Locale.ROOT) }
            ?: emptyList()
    }

    /**
     * One file's library entry, or null when the file cannot be
     * read or hashed. A failure in one file never takes down the
     * whole list (audit S8/F10: `sha256(file)` used to throw out of
     * `listGames()` and could crash the library screen); the skip
     * is traced so a damaged entry is visible, not silent.
     * `hash` is a parameter so the guard is host-testable with a
     * throwing hash.
     */
    internal fun entryForFile(
        file: File,
        played: Map<String, Long>,
        hash: (File) -> String,
    ): GameEntry? {
        return runCatching {
            val header = readHeader(file) ?: return null
            val title = RomHeader.parseTitle(header) ?: file.nameWithoutExtension
            val sha = hash(file)
            val preset = store.loadPreset(sha)
            GameEntry(
                sha = sha,
                title = title,
                fileName = file.name,
                lastPlayedMillis = played[file.name] ?: 0L,
                // Alpha.55: the tile mark reads the detection the
                // import stored in the preset — a small JSON read
                // per game, never a ROM re-scan.
                mp2kDetected = preset.mp2kHookAddress != null,
                // Alpha.56: the cover matcher reads the preserved
                // filename stem from the same preset.
                sourceName = preset.sourceName,
                // Alpha.60: the matcher also tries the name inside
                // the zip, when the zip itself is named after the set.
                innerName = preset.innerName,
                // Alpha.64: the tile shows the user's rename when
                // there is one (see resolveDisplayName).
                customName = preset.customName,
            )
        }.onFailure { e ->
            ImportTrace.add(
                "LIB",
                "listGames: skipping '${file.name}': " +
                    "${e::class.simpleName}: ${e.message}",
            )
        }.getOrNull()
    }

    /** Imports one file from an input stream. Returns the entry, or a
     *  Rejected with the specific reason. A re-import replaces the
     *  stored copy. Never throws. Every step is a trace line. */
    fun importStream(fileName: String, openStream: () -> InputStream?): ImportResult {
        ImportTrace.add(
            "IMPORT",
            "importStream start: name='$fileName' " +
                "zip=${fileName.endsWith(".zip", ignoreCase = true)}",
        )
        store.ensureDirs()
        val romBytes = readRomBytes(fileName, openStream)
        val bytes = when (romBytes) {
            is RomBytes.Ok -> romBytes.bytes
            RomBytes.StreamUnavailable -> {
                ImportTrace.add("IMPORT", "result: Rejected STREAM_UNAVAILABLE")
                return ImportResult.Rejected(ImportFailure.STREAM_UNAVAILABLE)
            }
            RomBytes.EmptyZip -> {
                ImportTrace.add("IMPORT", "result: Rejected EMPTY_ZIP (zip has no .gba entry)")
                return ImportResult.Rejected(ImportFailure.EMPTY_ZIP)
            }
            RomBytes.TooLarge -> {
                ImportTrace.add(
                    "IMPORT",
                    "result: Rejected TOO_LARGE (over ${MAX_ROM_BYTES} bytes)",
                )
                return ImportResult.Rejected(ImportFailure.TOO_LARGE)
            }
        }
        ImportTrace.add("IMPORT", "bytes read: ${bytes.size}")
        // Alpha.60 — the .gba entry's name inside the zip ("" for a
        // plain .gba): a second stem for the cover matcher.
        val innerName = (romBytes as? RomBytes.Ok)?.innerName.orEmpty()
        if (bytes.size < RomHeader.HEADER_SIZE) {
            ImportTrace.add(
                "IMPORT",
                "result: Rejected TOO_SMALL (${bytes.size} < ${RomHeader.HEADER_SIZE})",
            )
            return ImportResult.Rejected(ImportFailure.TOO_SMALL)
        }
        val header = bytes.copyOf(RomHeader.HEADER_SIZE)
        val title = RomHeader.parseTitle(header)
        ImportTrace.add(
            "IMPORT",
            "header: ${if (title != null) "VALID title='$title'" else "INVALID"}",
        )
        if (title == null) {
            RomHeader.diagnoseLines(header).forEach { ImportTrace.add("IMPORT", it) }
            ImportTrace.add("IMPORT", "result: Rejected BAD_HEADER")
            return ImportResult.Rejected(ImportFailure.BAD_HEADER)
        }
        // The stored copy is named by the ROM's SHA-256 (audit
        // S8/F14): two different ROMs sharing a header title no
        // longer overwrite each other, and a re-import of the same
        // ROM lands on the same name and replaces the copy. States
        // and saves are already keyed by SHA, so the file name and
        // the save identity finally agree.
        val sha = store.sha256(bytes)
        val target = File(store.gamesDir, "$sha.gba")
        // Atomic write (audit S8/F9): a crash mid-write leaves the
        // previous copy intact, never a truncated .gba that lists
        // and then fails at nativeLoadGame.
        val written = try {
            writeFileAtomically(target, bytes)
        } catch (e: Exception) {
            ImportTrace.add("IMPORT", "write: FAILED ${e::class.simpleName}: ${e.message}")
            false
        }
        if (!written) {
            ImportTrace.add("IMPORT", "result: Rejected WRITE_ERROR")
            return ImportResult.Rejected(ImportFailure.WRITE_ERROR)
        }
        ImportTrace.add("IMPORT", "write: OK -> ${target.name} (${bytes.size} bytes)")
        // Alpha.55 — MP2K detection, once, at import: scan the
        // imported bytes for the engine and store the hook address
        // in the game's preset (the switch state lives there too).
        // The existing preset is loaded first, so a re-import
        // keeps the user's switch choice and only refreshes the
        // detection. A preset write failure never fails the
        // import — the game is in, the mark just waits for the
        // next import.
        val mp2kHookAddress = detectMp2kHookAddress(bytes)
        val preset = store.loadPreset(sha)
        val presetSaved = store.savePreset(
            sha,
            // Alpha.56: the original filename is preserved in the
            // preset alongside the detection — a re-import keeps
            // the user's other preset choices and only refreshes
            // the detection + stem. A preset write failure never
            // fails the import (same rule as alpha.55).
            // Alpha.60: the name inside the zip is preserved too,
            // as a second stem for the cover matcher.
            preset.copy(mp2kHookAddress = mp2kHookAddress, sourceName = fileName, innerName = innerName),
        )
        val mp2kNote = if (mp2kHookAddress != null) {
            "detected, hook=0x${mp2kHookAddress.toString(16)}"
        } else {
            "not detected"
        } + if (!presetSaved) " (preset save failed)" else ""
        ImportTrace.add("IMPORT", "mp2k: $mp2kNote")
        ImportTrace.add("IMPORT", "result: Added '$title'")
        // Alpha.60 — a re-import clears this game's cover-attempt
        // record (via the host's hook), so the matcher runs again
        // with the new stem instead of republishing the old
        // NoMatch verdict. The hook is optional: GameScreen builds
        // a repository that never imports, so it passes none.
        onGameImported?.invoke(sha)
        return ImportResult.Added(
            GameEntry(
                sha = sha,
                title = title,
                fileName = target.name,
                lastPlayedMillis = 0L,
                mp2kDetected = mp2kHookAddress != null,
                sourceName = fileName,
                innerName = innerName,
                // Alpha.64: a re-import keeps the user's rename —
                // the preset was loaded first and only refreshed
                // above, so its customName carries over.
                customName = preset.customName,
            ),
        )
    }

    /** Imports every .gba/.zip under a document tree. Returns how many
     *  candidate files were examined and how many games were added;
     *  non-GBA files are skipped, and a tree that cannot be listed
     *  reports unreadable instead of a silent zero. Never throws. */
    fun importFolder(context: Context, treeUri: Uri): FolderImportResult {
        ImportTrace.add("FOLDER", "importFolder start: uri=$treeUri")
        val root = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (e: Exception) {
            ImportTrace.add(
                "FOLDER",
                "tree root: fromTreeUri threw ${e::class.simpleName}: ${e.message}",
            )
            null
        } ?: run {
            ImportTrace.add("FOLDER", "tree root: NULL (unreadable)")
            return FolderImportResult(added = 0, examined = 0, unreadable = true)
        }
        ImportTrace.add("FOLDER", "tree root: '${root.name ?: "?"}' OK")
        var added = 0
        var examined = 0
        var unreadable = false
        fun recurse(dir: DocumentFile) {
            val children = try {
                dir.listFiles()
            } catch (e: Exception) {
                ImportTrace.add(
                    "FOLDER",
                    "listFiles threw in '${dir.name}': ${e::class.simpleName}: ${e.message}",
                )
                unreadable = true
                return
            }
            ImportTrace.add("FOLDER", "dir '${dir.name ?: "?"}': ${children.size} children")
            for (child in children) {
                try {
                    if (child.isDirectory) {
                        recurse(child)
                    } else if (child.isFile) {
                        val name = child.name ?: continue
                        if (!name.endsWith(".gba", ignoreCase = true) &&
                            !name.endsWith(".zip", ignoreCase = true)
                        ) continue
                        examined++
                        val result = importStream(name) {
                            runCatching {
                                context.contentResolver.openInputStream(child.uri)
                            }.getOrNull()
                        }
                        ImportTrace.add(
                            "FOLDER",
                            "file '$name' -> " +
                                if (result is ImportResult.Added) "Added '${result.entry.title}'"
                                else "Rejected ${(result as ImportResult.Rejected).reason}",
                        )
                        if (result is ImportResult.Added) added++
                    }
                } catch (e: Exception) {
                    ImportTrace.add(
                        "FOLDER",
                        "file '${child.name}' threw ${e::class.simpleName}: ${e.message}",
                    )
                    unreadable = true
                }
            }
        }
        try {
            recurse(root)
        } catch (e: Exception) {
            ImportTrace.add("FOLDER", "recurse threw ${e::class.simpleName}: ${e.message}")
            unreadable = true
        }
        val result = FolderImportResult(added, examined, unreadable)
        ImportTrace.add(
            "FOLDER",
            "importFolder done: added=${result.added} examined=${result.examined} " +
                "unreadable=${result.unreadable}",
        )
        return result
    }

    /** Removes a game: its copy, its saves, its states, its preset — and its covers. */
    fun remove(entry: GameEntry) {
        File(store.gamesDir, entry.fileName).delete()
        store.saveRamFile(entry.sha).delete()
        store.rtcFile(entry.sha).delete()
        store.presetFile(entry.sha).delete()
        // Alpha.56 (decision 3): removing a game deletes its
        // custom cover too — and its fetched cover with it, so
        // nothing orphaned is left for a later re-import to inherit.
        store.coverFile(entry.sha).delete()
        store.customCoverFile(entry.sha).delete()
        // Alpha.64: the blurred wash goes too — it was made from
        // this game's cover, and a later re-import must generate
        // a fresh one from the new art, never inherit the old wash.
        store.blurFile(entry.sha).delete()
        for (slot in 0..3) store.stateFile(entry.sha, slot).delete()
        val played = readLastPlayed().toMutableMap()
        played.remove(entry.fileName)
        writeLastPlayed(played)
    }

    /**
     * Alpha.64 — rename a game: the name is stored in the game's
     * preset, keyed by SHA, so it survives a re-import (import
     * keeps the preset) and a restart. The name is trimmed; an
     * empty save clears the rename and the tile falls back to the
     * index title / stem / header title. True when the preset
     * write succeeded — the screen re-lists on success, so a
     * failed write simply leaves the old name showing.
     */
    fun rename(entry: GameEntry, name: String): Boolean {
        val preset = store.loadPreset(entry.sha)
        return store.savePreset(entry.sha, preset.copy(customName = name.trim()))
    }

    fun markPlayed(entry: GameEntry) {
        val played = readLastPlayed().toMutableMap()
        played[entry.fileName] = System.currentTimeMillis()
        writeLastPlayed(played)
    }

    /** The store, for the cover tile's file paths (alpha.56). */
    fun storeForCovers(): AtomicStore = store

    fun gameFile(entry: GameEntry): File = File(store.gamesDir, entry.fileName)

    /**
     * Library lookup by SHA (alpha.33, audit F18): the navigation
     * stack is restored from saved string keys, and a Player entry
     * is rebuilt by finding its game in the library. Null when the
     * game is gone (removed while the app was dead) — the caller
     * falls back to the Library.
     */
    fun findBySha(sha: String): GameEntry? = listGames().find { it.sha == sha }

    private fun readHeader(file: File): ByteArray? = try {
        file.inputStream().use { input ->
            val header = ByteArray(RomHeader.HEADER_SIZE)
            var filled = 0
            while (filled < header.size) {
                val read = input.read(header, filled, header.size - filled)
                if (read == -1) break
                filled += read
            }
            if (filled < header.size) null else header
        }
    } catch (e: Exception) {
        null
    }

    private sealed interface RomBytes {
        data class Ok(val bytes: ByteArray, val innerName: String? = null) : RomBytes
        data object StreamUnavailable : RomBytes
        data object EmptyZip : RomBytes
        data object TooLarge : RomBytes
    }

    private fun readRomBytes(fileName: String, openStream: () -> InputStream?): RomBytes {
        val stream = try {
            openStream()
        } catch (e: Exception) {
            ImportTrace.add(
                "IMPORT",
                "stream: openInputStream threw ${e::class.simpleName}: ${e.message}",
            )
            null
        } ?: run {
            ImportTrace.add("IMPORT", "stream: NULL (could not open)")
            return RomBytes.StreamUnavailable
        }
        ImportTrace.add("IMPORT", "stream: opened OK")
        return try {
            stream.use { input ->
                if (fileName.endsWith(".zip", ignoreCase = true)) {
                    ZipInputStream(input).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory &&
                                entry.name.endsWith(".gba", ignoreCase = true)
                            ) {
                                val bytes = readCapped(zip, MAX_ROM_BYTES)
                                    ?: return RomBytes.TooLarge
                                ImportTrace.add(
                                    "IMPORT",
                                    "zip: using entry '${entry.name}' (${bytes.size} bytes)",
                                )
                                return RomBytes.Ok(bytes, entry.name)
                            }
                            entry = zip.nextEntry
                        }
                        RomBytes.EmptyZip
                    }
                } else {
                    readCapped(input, MAX_ROM_BYTES)?.let { RomBytes.Ok(it) }
                        ?: RomBytes.TooLarge
                }
            }
        } catch (e: Exception) {
            ImportTrace.add("IMPORT", "stream: read threw ${e::class.simpleName}: ${e.message}")
            RomBytes.StreamUnavailable
        }
    }

    private fun readLastPlayed(): Map<String, Long> {
        val file = lastPlayedFile
        if (!file.exists()) return emptyMap()
        return runCatching {
            file.readLines().mapNotNull { line ->
                val parts = line.split("=", limit = 2)
                if (parts.size == 2) parts[0] to (parts[1].toLongOrNull() ?: 0L) else null
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun writeLastPlayed(played: Map<String, Long>) {
        // Atomic write: a crash mid-write leaves the previous map
        // intact instead of a truncated .last-played (audit S8/F9).
        writeTextAtomically(
            lastPlayedFile,
            played.entries.joinToString("\n") { "${it.key}=${it.value}" },
        )
    }
}

// ---------------------------------------------------------------------------
// Library UI — horizontal cartridge tray, landscape-first.
// ---------------------------------------------------------------------------

/**
 * The import launchers live in MainActivity; this screen only asks
 * for a pick (onAddGame / onAddFolder) and shows the result message
 * MainActivity reports. The message sits directly under the header so
 * it is always laid out — alpha.1 put it after the empty-state Box,
 * which is fillMaxSize and swallowed it, so a failed import looked
 * like nothing had happened at all.
 */
@Composable
fun LibraryScreen(
    repository: LibraryRepository,
    onPlay: (GameEntry) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLicences: () -> Unit,
    onAddGame: () -> Unit,
    onAddFolder: () -> Unit,
    importMessage: String?,
    refreshTick: Int,
    modifier: Modifier = Modifier,
    // Alpha.56 — cover art. The repository is app-scoped (created
    // once in MainActivity); the library only observes it and tells
    // it which games exist and what the gate is.
    coverRepository: CoverRepository,
    coverArtEnabled: Boolean = true,
    allowMobileData: Boolean = false,
    onPickCustomCover: (GameEntry) -> Unit = {},
    // Alpha.60 — the long-press menu's "Move controls": launch
    // the game with the layout editor open (MainActivity pushes
    // Player with startInEditor).
    onMoveControls: (GameEntry) -> Unit = {},
) {
    var games by remember { mutableStateOf<List<GameEntry>>(emptyList()) }
    var pendingRemove by remember { mutableStateOf<GameEntry?>(null) }
    // Alpha.64 — the rename dialog's target, plus the text being
    // edited (pre-filled with the name the tile shows now).
    var renameTarget by remember { mutableStateOf<GameEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val covers by coverRepository.covers.collectAsState()
    val coverIndex by coverRepository.index.collectAsState()
    val coverGate by coverRepository.gate.collectAsState()
    val customCovers by coverRepository.customCovers.collectAsState()
    // Alpha.64 — the cover-art title per game, for the tile name
    // (priority 2 in resolveDisplayName, after the user's rename).
    val indexTitles by coverRepository.indexTitles.collectAsState()
    var gateOnMobileData by remember { mutableStateOf(false) }

    fun refresh() {
        games = repository.listGames()
        ImportTrace.add("LIB", "refresh: ${games.size} game(s) in library")
    }

    // Alpha.56 — the gate, read from the platform and published to
    // the repository. The fetch toggle closes it for fetching.
    suspend fun publishGate() {
        val reading = readCoverArtGate(context.applicationContext, allowMobileData)
        gateOnMobileData = reading.onMobileData
        coverRepository.setGate(reading.gate)
    }

    LaunchedEffect(refreshTick) { refresh() }

    // Alpha.56 — the game list drives the pipeline: only new games
    // (Missing, or retryable Failed) ever start a fetch.
    LaunchedEffect(games) {
        coverRepository.setGames(
            games.map { entry ->
                val (stem, innerStem) = coverStems(entry)
                CoverGame(
                    sha = entry.sha,
                    stem = stem,
                    innerStem = innerStem,
                    headerTitle = entry.title,
                )
            },
        )
    }
    LaunchedEffect(Unit) { publishGate() }
    LaunchedEffect(coverArtEnabled) { coverRepository.setFetchEnabled(coverArtEnabled) }
    // Alpha.56 — the watcher fires only on a gate transition
    // (debounced 3 s), so a network flap does not re-run the fetch.
    DisposableEffect(allowMobileData) {
        val watcher = CoverConnectivityWatcher(
            context.applicationContext,
            gateState = {
                readCoverArtGate(context.applicationContext, allowMobileData).gate
            },
            onChanged = { scope.launch { publishGate() } },
        )
        watcher.start()
        onDispose { watcher.stop() }
    }

    // Alpha.56 — the status line: a pure function of covers +
    // index + gate + games. Auto-hides after 4 s unless fetching,
    // a failure, or a Missing game.
    val coverGames = games.map { entry ->
        val (stem, innerStem) = coverStems(entry)
        CoverGame(
            sha = entry.sha,
            stem = stem,
            innerStem = innerStem,
            headerTitle = entry.title,
        )
    }
    val statusText = coverArtStatusLine(covers, coverIndex, coverGate, gateOnMobileData, coverGames)
    val statusSticky = statusLineSticky(
        fetching = coverIndex is CoverIndexState.Loading ||
            covers.values.any { it is CoverState.Loading },
        hasFailure = covers.values.any { it is CoverState.Failed } ||
            coverIndex is CoverIndexState.Failed,
        hasMissing = covers.values.any { it is CoverState.Missing },
    )
    var statusVisible by remember { mutableStateOf(true) }
    LaunchedEffect(statusText, statusSticky) {
        if (statusSticky) {
            statusVisible = true
        } else {
            delay(4000)
            statusVisible = false
        }
    }
    val hasFailure = covers.values.any { it is CoverState.Failed } ||
        coverIndex is CoverIndexState.Failed

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        LibraryHeader(
            onAddGame = onAddGame,
            onAddFolder = onAddFolder,
            onOpenSettings = onOpenSettings,
            onOpenLicences = onOpenLicences,
        )
        importMessage?.let { text ->
            Spacer(Modifier.height(12.dp))
            Text(text, color = AtomicColors.onBackground, fontSize = 14.sp)
        }
        if (games.isNotEmpty() && statusVisible) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    statusText,
                    color = AtomicColors.muted,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                if (hasFailure) {
                    TextButton(onClick = { scope.launch { coverRepository.retryFailed() } }) {
                        Text("Retry", color = AtomicColors.onBackground, fontSize = 13.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (games.isEmpty()) {
            LibraryEmptyState()
        } else {
            CartridgeTray(
                games = games,
                covers = covers,
                customCovers = customCovers,
                // Alpha.64 — the index titles ride the tray so each
                // tile can resolve its full name (see
                // resolveDisplayName).
                indexTitles = indexTitles,
                store = repository.storeForCovers(),
                onPlay = { entry ->
                    repository.markPlayed(entry)
                    onPlay(entry)
                },
                onRemove = { entry -> pendingRemove = entry },
                onSetCustomCover = { entry -> onPickCustomCover(entry) },
                onRemoveCustomCover = { entry -> coverRepository.removeCustomCover(entry.sha) },
                onMoveControls = { entry -> onMoveControls(entry) },
                onRetryCover = { entry -> scope.launch { coverRepository.retryGame(entry.sha) } },
                onCoverShown = { sha -> coverRepository.markShown(sha) },
                // Alpha.64 — Rename opens the dialog pre-filled
                // with the name the tile shows now.
                onRename = { entry ->
                    val (stem, innerStem) = coverStems(entry)
                    renameText = resolveDisplayName(
                        entry.customName,
                        indexTitles[entry.sha],
                        stem,
                        innerStem,
                        entry.title,
                    )
                    renameTarget = entry
                },
            )
        }
    }

    pendingRemove?.let { entry ->
        RemoveGameDialog(
            entry = entry,
            onConfirm = {
                repository.remove(entry)
                pendingRemove = null
                refresh()
            },
            onDismiss = { pendingRemove = null },
        )
    }

    // Alpha.64 — the rename dialog. Saving stores the name in the
    // preset (empty clears it) and re-lists, so the tile and the
    // pause-menu header show the new name at once.
    renameTarget?.let { entry ->
        RenameGameDialog(
            initialName = renameText,
            onConfirm = { name ->
                if (repository.rename(entry, name)) refresh()
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }
}

@Composable
private fun LibraryHeader(
    onAddGame: () -> Unit,
    onAddFolder: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLicences: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                "Atomic",
                color = AtomicColors.onBackground,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Game Boy Advance",
                color = AtomicColors.muted,
                fontSize = 14.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onOpenLicences) {
            Text("Licences", color = AtomicColors.onBackground)
        }
        TextButton(onClick = onOpenSettings) {
            Text("Settings", color = AtomicColors.onBackground)
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onAddFolder,
            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
        ) {
            Text("Add folder", color = AtomicColors.onBackground)
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onAddGame,
            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
        ) {
            Text("Add game", color = Color.White)
        }
    }
}

@Composable
private fun LibraryEmptyState() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "No games yet — add a game to start.",
                color = AtomicColors.onBackground,
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Import a .gba file you own. Atomic copies it into its own games folder; your original is never touched.",
                color = AtomicColors.muted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CartridgeTray(
    games: List<GameEntry>,
    covers: Map<String, CoverState>,
    customCovers: Set<String>,
    indexTitles: Map<String, String>,
    store: AtomicStore,
    onPlay: (GameEntry) -> Unit,
    onRemove: (GameEntry) -> Unit,
    onSetCustomCover: (GameEntry) -> Unit,
    onRemoveCustomCover: (GameEntry) -> Unit,
    onMoveControls: (GameEntry) -> Unit,
    onRetryCover: (GameEntry) -> Unit,
    onCoverShown: (String) -> Unit,
    onRename: (GameEntry) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(games, key = { it.sha }) { game ->
            CartridgeCard(
                game = game,
                coverState = covers[game.sha] ?: CoverState.Missing,
                hasCustomCover = customCovers.contains(game.sha),
                customCoverFile = store.customCoverFile(game.sha),
                // Alpha.64 — the tile's full name and its blurred
                // wash, both resolved here from the store.
                indexTitle = indexTitles[game.sha],
                blurFile = store.blurFile(game.sha),
                onPlay = { onPlay(game) },
                onRemove = { onRemove(game) },
                onSetCustomCover = { onSetCustomCover(game) },
                onRemoveCustomCover = { onRemoveCustomCover(game) },
                onMoveControls = { onMoveControls(game) },
                onRetryCover = { onRetryCover(game) },
                onCoverShown = onCoverShown,
                onRename = { onRename(game) },
            )
        }
    }
}

/**
 * One cartridge: a 3:2 art area with a generated label, title facing
 * the user. Alpha.56: when a cover is Ready (or a custom cover is
 * set), the art area shows the real box art with ContentScale.Fit
 * on the charcoal background — letterboxed, never cropped, never a
 * taller box. The generated label stays as the placeholder while
 * Loading / Missing / NoMatch / Failed. Alpha.60: a tap anywhere
 * on the tile launches the game; a long-press pops the menu (set /
 * remove custom cover, retry a failed download, move controls).
 * The MP2K mark is a tiny music note, top-right of the art area.
 * Alpha.64: the name under the art is the full name — the user's
 * rename, the cover-art title, the filename stem, then the header
 * title — on two lines; the art area's background is a blurred,
 * darkened copy of the same art (generated once at import, cached
 * on disk), so the tile is wider than the art no longer reads as
 * blank. No-art tiles keep the charcoal fallback.
 */
@Composable
private fun CartridgeCard(
    game: GameEntry,
    coverState: CoverState,
    hasCustomCover: Boolean,
    customCoverFile: File,
    // Alpha.64 — the cover-art title for this game (null when the
    // matcher found nothing) and the cached wash file.
    indexTitle: String?,
    blurFile: File,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    onSetCustomCover: () -> Unit,
    onRemoveCustomCover: () -> Unit,
    onMoveControls: () -> Unit,
    onRetryCover: () -> Unit,
    onCoverShown: (String) -> Unit,
    onRename: () -> Unit,
) {
    // A custom cover wins over fetched art; both are decoded on
    // demand from disk (the disk file is the authority — no
    // bitmap is retained for the session beyond the 8-entry tile
    // cache). The remember key is the path string: a new File
    // instance every recomposition would re-decode every time.
    val fetchedFile = (coverState as? CoverState.Ready)?.file
    val coverPath = if (hasCustomCover) customCoverFile.absolutePath else fetchedFile?.absolutePath
    val coverBitmap = coverPath?.let { path ->
        remember(path) { CoverBitmapCache.bitmapFor(File(path)) }?.asImageBitmap()
    }
    // Alpha.64 — the tile's full name (see resolveDisplayName).
    // The stems come from the entry; the index title from the
    // cover matcher; the rename from the preset.
    val (stem, innerStem) = coverStems(game)
    val displayName = resolveDisplayName(game.customName, indexTitle, stem, innerStem, game.title)
    // Alpha.64 — the blurred wash behind the art: generated once
    // from the cover and cached on disk, never per frame. A wash
    // is fresh only when it is newer than the cover it was made
    // from — a replaced cover (custom cover set, re-download)
    // regenerates it instead of showing the old wash. The
    // generation runs on IO; the cached file just decodes.
    val blurPath = blurFile.absolutePath
    var blurBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(coverPath, blurPath) {
        val cover = coverPath?.let { File(it) } ?: return@LaunchedEffect
        if (blurFile.isFile && cover.lastModified() <= blurFile.lastModified()) {
            blurBitmap = CoverBitmapCache.bitmapFor(blurFile)?.asImageBitmap()
            return@LaunchedEffect
        }
        val generated = withContext(Dispatchers.IO) { generateBlurredCover(cover, blurFile) }
        if (generated) {
            blurBitmap = CoverBitmapCache.bitmapFor(blurFile)?.asImageBitmap()
        }
    }
    // The tile showed a fetched cover: touch the file so the LRU
    // eviction order follows what was actually shown.
    if (coverBitmap != null && !hasCustomCover && coverState is CoverState.Ready) {
        LaunchedEffect(coverPath) { onCoverShown(game.sha) }
    }
    // Alpha.60 — one gesture handler for the whole tile: a tap
    // anywhere launches the game, a long-press pops the menu. The
    // "Remove" button below keeps its own clickable, and the
    // long-press menu holds the cover actions + Move controls.
    var menuExpanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .width(216.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AtomicColors.surface)
            .combinedClickable(onClick = onPlay, onLongClick = { menuExpanded = true })
            .padding(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(144.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(AtomicColors.charcoal),
            contentAlignment = Alignment.Center,
        ) {
            if (coverBitmap != null) {
                // Alpha.64 — the blurred wash fills the art area
                // behind the sharp art, so a cover narrower than
                // the tile no longer sits on blank charcoal. The
                // wash is cropped to fill; the art itself is still
                // Fit, letterboxed, never cropped.
                blurBitmap?.let { wash ->
                    Image(
                        bitmap = wash,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Image(
                    bitmap = coverBitmap,
                    contentDescription = "Box art for ${game.title}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 6.dp)
                            .background(AtomicColors.indigo, RoundedCornerShape(3.dp)),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        displayName,
                        color = AtomicColors.onBackground,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "GAME BOY ADVANCE",
                        color = AtomicColors.muted,
                        fontSize = 10.sp,
                        letterSpacing = 2.sp,
                    )
                }
            }
            // Alpha.60 — the on-tile Retry is gone: a Failed tile's
            // retry lives in the long-press menu (and the status
            // line's Retry stays). The art area is a pure launch
            // surface now; a button sitting on it is visual noise
            // and a mis-tap target.
        }
        Spacer(Modifier.height(10.dp))
        // Alpha.67 — the music note at 24sp, in the tile next to
        // the game name (marked games only) — NOT on the art.
        // Alpha.63's 16sp note sat on the art's corner and was
        // still too small (Robert 2026-11-30); the note now rides
        // beside the name. Alpha.68: it is a drawn pixel note
        // (PixelMusicNote), not the text ♪. Alpha.69: redrawn at
        // 16dp with a slimmer stem — Robert found the 24dp note
        // too large and thick. Same place. The name keeps its
        // two-line wrap; the note is a plain element with no
        // handler, so taps on it launch the game like everywhere
        // else on the tile.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                displayName,
                color = AtomicColors.onBackground,
                fontSize = tileNameFontSizeSp(displayName).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (game.mp2kDetected) {
                PixelMusicNote(
                    color = AtomicColors.indigo,
                    size = 16.dp,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        Text(
            lastPlayedLabel(game.lastPlayedMillis),
            color = AtomicColors.muted,
            fontSize = 12.sp,
            style = AtomicMono,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onRemove) {
            Text("Remove", color = AtomicColors.muted, fontSize = 13.sp)
        }
        // Alpha.60 — the long-press menu, anchored to the tile.
        // "Set custom cover" always; "Remove custom cover" only
        // when one exists; "Retry cover download" only on a Failed
        // tile; "Move controls" launches the game with the layout
        // editor open. The MP2K switch, Remove game, and per-game
        // picture settings stay out (pause menu / visible button /
        // none since the lock-in). Alpha.63: a marked game also gets
        // an informational line explaining the music note — the
        // only place the app says what it means.
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (game.mp2kDetected) {
                Text(
                    "♪ Cleaner music mix available — toggle it in the pause menu.",
                    color = AtomicColors.muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            DropdownMenuItem(
                text = { Text("Set custom cover", color = AtomicColors.onBackground) },
                onClick = {
                    menuExpanded = false
                    onSetCustomCover()
                },
            )
            if (hasCustomCover) {
                DropdownMenuItem(
                    text = { Text("Remove custom cover", color = AtomicColors.onBackground) },
                    onClick = {
                        menuExpanded = false
                        onRemoveCustomCover()
                    },
                )
            }
            if (coverState is CoverState.Failed) {
                DropdownMenuItem(
                    text = { Text("Retry cover download", color = AtomicColors.onBackground) },
                    onClick = {
                        menuExpanded = false
                        onRetryCover()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Move controls", color = AtomicColors.onBackground) },
                onClick = {
                    menuExpanded = false
                    onMoveControls()
                },
            )
            // Alpha.64 — Rename opens the rename dialog (the
            // screen owns it); the name is stored per game and
            // shows on the tile and in the pause-menu header.
            DropdownMenuItem(
                text = { Text("Rename", color = AtomicColors.onBackground) },
                onClick = {
                    menuExpanded = false
                    onRename()
                },
            )
        }
    }
}

@Composable
private fun RenameGameDialog(
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename game", color = AtomicColors.onBackground) },
        text = {
            Column {
                Text(
                    "The name shows on the tile and in the pause menu. Leave it empty to go back to the game's own name.",
                    color = AtomicColors.onSurface,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name", color = AtomicColors.muted) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) {
                Text("Save", color = AtomicColors.indigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AtomicColors.onBackground)
            }
        },
        containerColor = AtomicColors.surface,
    )
}

@Composable
private fun RemoveGameDialog(
    entry: GameEntry,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove game", color = AtomicColors.onBackground) },
        text = {
            Text(
                "Remove ${entry.title}? Its copy, saves and states will be deleted.",
                color = AtomicColors.onSurface,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Remove", color = AtomicColors.indigo)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AtomicColors.onBackground)
            }
        },
        containerColor = AtomicColors.surface,
    )
}

private fun lastPlayedLabel(millis: Long): String {
    if (millis <= 0L) return "Never played"
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))
    return "Last played $date"
}
