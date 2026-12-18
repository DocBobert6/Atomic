package app.atomic

// Atomic — launch-intent decision (alpha.76).
//
// Another app (a game-library frontend, a file manager) can hand
// Atomic a game to boot straight into, instead of the user
// re-picking it in the library. The shapes accepted:
//
//   - ACTION_VIEW with the game as the intent data URI — this is
//     what the manifest VIEW filters advertise (.gba/.gb/.gbc/.zip
//     by mime type and by extension), and it is also the shape an
//     explicit-component intent to MainActivity should use, with
//     FLAG_GRANT_READ_URI_PERMISSION on a content:// URI.
//   - ACTION_SEND with the game in EXTRA_STREAM.
//   - Any of the above (or the custom PLAY action below) carrying
//     the game URI in an extra instead of the data slot, for
//     launchers that cannot set data: EXTRA_GAME_URI first, then
//     the generic "game_uri" / "rom_uri" / "uri" string extras.
//
// Only content:// and file:// URIs are opened. content:// is the
// normal, grant-backed route; file:// is accepted and labelled as
// such in the trace, but scoped storage may still refuse the read
// — that lands in the same labelled library fallback as any other
// unreadable URI, never a crash. Every other scheme (http:, …)
// is rejected by name rather than followed.
//
// This file is pure — strings in, decision out, no Android types —
// so the whole parsing rule pins in plain JVM tests
// (LaunchIntentTest). MainActivity extracts the strings from the
// real Intent, applies the decision, and feeds an Open URI into
// the existing import path (LibraryRepository.importStream), so a
// launched game is validated, copied, and listed exactly like a
// picked one.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Custom action a launcher may use with an explicit component. */
internal const val ACTION_PLAY_GAME = "app.atomic.action.PLAY_GAME"

/** Extra key a launcher may use to carry the game URI as a string. */
internal const val EXTRA_GAME_URI = "app.atomic.extra.GAME_URI"

/** Generic extra keys also honoured, in priority order. */
internal val GENERIC_GAME_URI_EXTRAS = listOf("game_uri", "rom_uri", "uri")

/** Where the game URI was found in the intent. */
internal enum class LaunchSource {
    VIEW_DATA,
    SEND_STREAM,
    EXTRA,
}

/** Why a launch request was refused before any file was read. */
internal enum class LaunchReject {
    /** A launch was clearly requested but carried no URI at all. */
    NO_URI,

    /** The URI's scheme is not content:// or file://. */
    UNSUPPORTED_SCHEME,
}

/** What MainActivity should do with an incoming intent. */
internal sealed interface LaunchDecision {
    /** An ordinary launch (launcher icon, recents): show the library. */
    data object None : LaunchDecision

    /**
     * Open [uri] and boot into it. [scheme] is "content" or "file",
     * kept so the trace and any fallback message can label a
     * file:// launch as such.
     */
    data class Open(
        val uri: String,
        val scheme: String,
        val source: LaunchSource,
    ) : LaunchDecision

    /** A launch was requested but cannot be honoured; say why. */
    data class Reject(val reason: LaunchReject) : LaunchDecision
}

/**
 * Decides what an incoming intent means. [action] is the intent
 * action (null when absent), [dataUri] / [streamUri] / [extraUri]
 * are the candidate game URIs as strings (null when absent), and
 * [explicitComponent] says the intent named MainActivity directly.
 *
 * Priority is data, then stream, then extra — the documented
 * slots first. A URI in any slot is a launch request whatever the
 * action (an explicit-component intent with a data URI and no
 * action still boots the game). With no URI anywhere, only a
 * VIEW / SEND / PLAY action counts as a (broken) launch request;
 * anything else — MAIN, a bare explicit relaunch — is an ordinary
 * launch into the library, so the launcher icon and recents are
 * never greeted with an error message.
 */
internal fun decideLaunch(
    action: String?,
    dataUri: String?,
    streamUri: String?,
    extraUri: String?,
    explicitComponent: Boolean,
): LaunchDecision {
    val candidates = listOf(
        dataUri to LaunchSource.VIEW_DATA,
        streamUri to LaunchSource.SEND_STREAM,
        extraUri to LaunchSource.EXTRA,
    )
    val (uri, source) = candidates.firstOrNull { !it.first.isNullOrBlank() }
        ?: return if (
            action == "android.intent.action.VIEW" ||
            action == "android.intent.action.SEND" ||
            action == ACTION_PLAY_GAME
        ) {
            LaunchDecision.Reject(LaunchReject.NO_URI)
        } else {
            // explicitComponent alone is not a launch request: the
            // launcher and recents both deliver component intents.
            LaunchDecision.None
        }
    val trimmed = uri!!.trim()
    val scheme = trimmed.substringBefore(':', "").lowercase()
    return if (scheme == "content" || scheme == "file") {
        LaunchDecision.Open(trimmed, scheme, source)
    } else {
        LaunchDecision.Reject(LaunchReject.UNSUPPORTED_SCHEME)
    }
}

/** Extensions the launch path recognises (GBA is playable; the
 *  import header check labels .gb/.gbc as not-a-GBA-game). */
internal val LAUNCH_EXTENSIONS = listOf(".gba", ".gb", ".gbc", ".zip")

/**
 * The file name the import path should see for a launched URI.
 * importStream keys its zip handling and the cover-art stems off
 * the name, so the name must carry the right extension even when
 * the provider's display name is opaque (a document id with no
 * extension) or missing entirely:
 *
 *   1. A display name already ending in a known extension wins.
 *   2. Otherwise the URI's own last path segment, when it ends in
 *      a known extension, supplies the name (percent-escapes in
 *      the segment are decoded for the common %20 / %2F cases a
 *      document URI carries).
 *   3. Otherwise the display name (or "game") gains an extension
 *      from the mime type: zip mimes → .zip, everything else
 *      (including no mime) → .gba, and the header check gives the
 *      labelled verdict on whatever the bytes actually are.
 */
internal fun launchFileName(
    displayName: String?,
    uri: String,
    mimeType: String?,
): String {
    val display = displayName?.trim().orEmpty()
    if (LAUNCH_EXTENSIONS.any { display.endsWith(it, ignoreCase = true) }) {
        return display
    }
    val segment = uri.substringBefore('?').substringBefore('#')
        .substringAfterLast('/')
        .replace("%2F", "/", ignoreCase = true)
        .substringAfterLast('/')
        .replace("%20", " ", ignoreCase = true)
        .replace("%3A", ":", ignoreCase = true)
        .substringAfterLast(':')
        .trim()
    if (LAUNCH_EXTENSIONS.any { segment.endsWith(it, ignoreCase = true) }) {
        return segment
    }
    val base = display.ifBlank { segment }.ifBlank { "game" }
    val extension = when (mimeType?.lowercase()) {
        "application/zip", "application/x-zip-compressed",
        "application/x-zip" -> ".zip"
        else -> ".gba"
    }
    return base + extension
}
