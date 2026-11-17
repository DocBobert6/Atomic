package app.atomic

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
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
 * The logo area (0x04-0x9F, 156 bytes) holds Huffman-compressed data
 * that the BIOS compares against its own copy; the reference
 * documentation does not publish the full 156-byte dump, so Atomic
 * validates the 48-byte prefix that is published and verified
 * (CE ED 66 66 ... 33 3E), together with the fixed byte at 0xB2
 * (0x96) and the header checksum at 0xBD, which covers 0xA0-0xBC.
 * Together those three checks reject non-GBA files. Verified by
 * LibraryImportTest against a synthetic header built from the
 * independent standard checksum formula.
 */
object RomHeader {
    const val HEADER_SIZE = 0xC0
    const val TITLE_OFFSET = 0xA0
    const val TITLE_LENGTH = 12
    const val FIXED_BYTE_OFFSET = 0xB2
    const val FIXED_BYTE_VALUE: Byte = 0x96.toByte()
    const val CHECKSUM_OFFSET = 0xBD

    /** Verified first 48 bytes of the Nintendo logo area. */
    val NINTENDO_LOGO_PREFIX = byteArrayOf(
        0xCE.toByte(), 0xED.toByte(), 0x66, 0x66, 0xCC.toByte(), 0x0D, 0x00, 0x0B,
        0x03, 0x73, 0x00, 0x83.toByte(), 0x00, 0x0C, 0x00, 0x0D,
        0x00, 0x08, 0x11, 0x1F, 0x88.toByte(), 0x89.toByte(), 0x00, 0x0E,
        0xDC.toByte(), 0xCC.toByte(), 0x6E, 0xE6.toByte(), 0xDD.toByte(), 0xDD.toByte(),
        0xD9.toByte(), 0x99.toByte(), 0xBB.toByte(), 0xBB.toByte(), 0x67, 0x63,
        0x6E, 0x0E, 0xEC.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xDC.toByte(),
        0x99.toByte(), 0x9F.toByte(), 0xBB.toByte(), 0xB9.toByte(), 0x33, 0x3E,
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
        for (i in NINTENDO_LOGO_PREFIX.indices) {
            if (header[0x04 + i] != NINTENDO_LOGO_PREFIX[i]) return false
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
        for (i in NINTENDO_LOGO_PREFIX.indices) {
            if (header[0x04 + i] != NINTENDO_LOGO_PREFIX[i]) {
                mismatch = i
                break
            }
        }
        return HeaderDiagnosis(
            logoMismatchIndex = mismatch,
            logoExpected = mismatch?.let { NINTENDO_LOGO_PREFIX[it] },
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
            lines.add("header: logo OK (48-byte prefix matches)")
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
)

/** Why an import was rejected — every failure path reports one of
 *  these, so a failed import can always say why. */
enum class ImportFailure {
    STREAM_UNAVAILABLE,
    TOO_SMALL,
    BAD_HEADER,
    EMPTY_ZIP,
    WRITE_ERROR;

    /** User-facing string for this reason. */
    fun messageRes(): Int = when (this) {
        STREAM_UNAVAILABLE -> R.string.import_stream_unavailable
        TOO_SMALL -> R.string.import_too_small
        BAD_HEADER -> R.string.import_bad_header
        EMPTY_ZIP -> R.string.import_empty_zip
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
    fun summary(): FolderSummary = when {
        unreadable -> FolderSummary.UNREADABLE
        examined == 0 -> FolderSummary.NONE_FOUND
        added == examined -> FolderSummary.ADDED_ALL
        added > 0 -> FolderSummary.ADDED_SOME
        else -> FolderSummary.NONE_ADDED
    }
}

/**
 * Owns the games directory. Reads the first 0xC0 bytes of a candidate
 * file, validates the header, and copies valid ROMs into games/.
 * A .zip is opened and its first .gba entry is used.
 */
class LibraryRepository(private val store: AtomicStore) {
    private val lastPlayedFile: File get() = File(store.gamesDir, ".last-played")

    fun listGames(): List<GameEntry> {
        store.ensureDirs()
        val played = readLastPlayed()
        return store.gamesDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("gba", ignoreCase = true) }
            ?.mapNotNull { file ->
                val header = readHeader(file) ?: return@mapNotNull null
                val title = RomHeader.parseTitle(header) ?: file.nameWithoutExtension
                GameEntry(
                    sha = store.sha256(file),
                    title = title,
                    fileName = file.name,
                    lastPlayedMillis = played[file.name] ?: 0L,
                )
            }
            ?.sortedBy { it.title.lowercase(Locale.ROOT) }
            ?: emptyList()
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
        val bytes = when (val read = readRomBytes(fileName, openStream)) {
            is RomBytes.Ok -> read.bytes
            RomBytes.StreamUnavailable -> {
                ImportTrace.add("IMPORT", "result: Rejected STREAM_UNAVAILABLE")
                return ImportResult.Rejected(ImportFailure.STREAM_UNAVAILABLE)
            }
            RomBytes.EmptyZip -> {
                ImportTrace.add("IMPORT", "result: Rejected EMPTY_ZIP (zip has no .gba entry)")
                return ImportResult.Rejected(ImportFailure.EMPTY_ZIP)
            }
        }
        ImportTrace.add("IMPORT", "bytes read: ${bytes.size}")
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
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\')
            .takeIf { it.endsWith(".gba", ignoreCase = true) }
            ?: "$title.gba"
        val target = File(store.gamesDir, safeName)
        return try {
            target.writeBytes(bytes)
            ImportTrace.add("IMPORT", "write: OK -> ${target.name} (${bytes.size} bytes)")
            ImportTrace.add("IMPORT", "result: Added '$title'")
            ImportResult.Added(
                GameEntry(
                    sha = store.sha256(target),
                    title = title,
                    fileName = target.name,
                    lastPlayedMillis = 0L,
                ),
            )
        } catch (e: Exception) {
            ImportTrace.add("IMPORT", "write: FAILED ${e::class.simpleName}: ${e.message}")
            ImportTrace.add("IMPORT", "result: Rejected WRITE_ERROR")
            ImportResult.Rejected(ImportFailure.WRITE_ERROR)
        }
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

    /** Removes a game: its copy, its saves, its states, its preset. */
    fun remove(entry: GameEntry) {
        File(store.gamesDir, entry.fileName).delete()
        store.saveRamFile(entry.sha).delete()
        store.rtcFile(entry.sha).delete()
        store.presetFile(entry.sha).delete()
        for (slot in 0..3) store.stateFile(entry.sha, slot).delete()
        val played = readLastPlayed().toMutableMap()
        played.remove(entry.fileName)
        writeLastPlayed(played)
    }

    fun markPlayed(entry: GameEntry) {
        val played = readLastPlayed().toMutableMap()
        played[entry.fileName] = System.currentTimeMillis()
        writeLastPlayed(played)
    }

    fun gameFile(entry: GameEntry): File = File(store.gamesDir, entry.fileName)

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
        data class Ok(val bytes: ByteArray) : RomBytes
        data object StreamUnavailable : RomBytes
        data object EmptyZip : RomBytes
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
                                val bytes = zip.readBytes()
                                ImportTrace.add(
                                    "IMPORT",
                                    "zip: using entry '${entry.name}' (${bytes.size} bytes)",
                                )
                                return RomBytes.Ok(bytes)
                            }
                            entry = zip.nextEntry
                        }
                        RomBytes.EmptyZip
                    }
                } else {
                    RomBytes.Ok(input.readBytes())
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
        runCatching {
            lastPlayedFile.writeText(
                played.entries.joinToString("\n") { "${it.key}=${it.value}" },
            )
        }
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
) {
    var games by remember { mutableStateOf<List<GameEntry>>(emptyList()) }
    var pendingRemove by remember { mutableStateOf<GameEntry?>(null) }

    fun refresh() {
        games = repository.listGames()
        ImportTrace.add("LIB", "refresh: ${games.size} game(s) in library")
    }

    LaunchedEffect(refreshTick) { refresh() }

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
        Spacer(Modifier.height(16.dp))
        if (games.isEmpty()) {
            LibraryEmptyState()
        } else {
            CartridgeTray(
                games = games,
                onPlay = { entry ->
                    repository.markPlayed(entry)
                    onPlay(entry)
                },
                onRemove = { entry -> pendingRemove = entry },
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
    onPlay: (GameEntry) -> Unit,
    onRemove: (GameEntry) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(games, key = { it.sha }) { game ->
            CartridgeCard(game = game, onPlay = { onPlay(game) }, onRemove = { onRemove(game) })
        }
    }
}

/** One cartridge: a 3:2 art area with a generated label, title facing
 *  the user. v1 art is generated, never downloaded. */
@Composable
private fun CartridgeCard(
    game: GameEntry,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(216.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AtomicColors.surface)
            .clickable(onClick = onPlay)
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
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(width = 48.dp, height = 6.dp)
                        .background(AtomicColors.indigo, RoundedCornerShape(3.dp)),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    game.title,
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
        Spacer(Modifier.height(10.dp))
        Text(
            game.title,
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    }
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
