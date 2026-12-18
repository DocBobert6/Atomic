package app.atomic

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.delay

// Atomic — single activity.
//
// Navigation is a small explicit back stack over a sealed screen
// type: Library, Player, Settings, Licences, Developer. No navigation
// library, no extra dependency — the stack is a plain list and the
// back button pops it.
//
// Boot behaviour: there is no splash screen beyond the system
// default. The logo-sweep boot happens when a GAME launches, inside
// the player (see GameScreen). The app launches straight into the
// Library with NO native code loaded — Bridge is only touched when
// a game starts, which is what the startup test proves. The one
// exception is a launch intent (alpha.76, LaunchIntent.kt): a
// VIEW / explicit-component intent carrying a game URI boots
// straight into that game through the normal import path, and a
// bad or unreadable URI falls back to the Library with a labelled
// message — never a crash, never a silent library.
//
// Import launchers are registered HERE, in onCreate, with the
// Activity Result API — never in a composable. Alpha.1 registered
// them with rememberLauncherForActivityResult inside LibraryScreen:
// picker opened, file picked, nothing happened, no message. A
// composable-owned launcher is only re-registered if that composable
// recomposes after the activity is recreated while the picker is
// open; activity-level registration in onCreate is the documented
// recreation-safe pattern, and every outcome reports a message.
// SPDX-License-Identifier: GPL-3.0-or-later

sealed interface AtomicScreen {
    data object Library : AtomicScreen
    /**
     * Alpha.60 — [startInEditor] launches the game with the
     * layout editor open (the library long-press menu's "Move
     * controls"). It is transient: the nav key carries only the
     * SHA, so a restored stack reopens the game without the
     * editor — the editor is a UI state, not a destination.
     */
    data class Player(val entry: GameEntry, val startInEditor: Boolean = false) : AtomicScreen
    data object Settings : AtomicScreen
    data object Licences : AtomicScreen
    data object Developer : AtomicScreen
    data object Trace : AtomicScreen
}

/**
 * Navigation-stack persistence (alpha.33, audit F18): one screen
 * as a string key, for rememberSaveable. A Player entry is keyed
 * by its game's SHA, not its title or file name — the SHA is the
 * stable per-game identity. Pure, so the encoding is host-testable.
 */
internal fun encodeNavScreen(screen: AtomicScreen): String = when (screen) {
    AtomicScreen.Library -> "library"
    is AtomicScreen.Player -> "player:${screen.entry.sha}"
    AtomicScreen.Settings -> "settings"
    AtomicScreen.Licences -> "licences"
    AtomicScreen.Developer -> "developer"
    AtomicScreen.Trace -> "trace"
}

/**
 * Rebuilds a navigation stack from saved string keys (alpha.33,
 * audit F18). Player entries are rebuilt from the library by SHA
 * via [lookup]; a key whose game is gone (removed while the app
 * was dead) drops that entry and the stack falls back to the
 * Library — never a dangling Player for a missing game. Unknown
 * keys are dropped the same way, and an empty result is the
 * Library. Pure, so the rebuild rules are host-testable; the real
 * lookup is LibraryRepository.findBySha.
 */
internal fun decodeNavStack(
    keys: List<String>,
    lookup: (String) -> GameEntry?,
): List<AtomicScreen> {
    val decoded = keys.mapNotNull { key ->
        when {
            key == "library" -> AtomicScreen.Library
            key == "settings" -> AtomicScreen.Settings
            key == "licences" -> AtomicScreen.Licences
            key == "developer" -> AtomicScreen.Developer
            key == "trace" -> AtomicScreen.Trace
            key.startsWith("player:") ->
                lookup(key.removePrefix("player:"))?.let { AtomicScreen.Player(it) }
            else -> null
        }
    }
    return decoded.ifEmpty { listOf(AtomicScreen.Library) }
}

/**
 * Immersive mode in a game (alpha.42): applies the window flags
 * for [screen], driven by the pure [shouldHideSystemBars]
 * decision. In a game the window lays out edge-to-edge
 * ([WindowCompat.setDecorFitsSystemWindows] false) and both
 * system bars are hidden, so the content view keeps the full
 * screen size whether the bars are up or down — the top row, the
 * transient message line (top 64 dp) and the benchmark live line
 * (top 16 dp) sit in the same place with the bars hidden as with
 * them shown, and nothing jumps at the transition. The behaviour
 * is [WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE]:
 * a swipe from the screen edge brings the bars back transiently
 * and they re-hide on their own afterwards; transient bars float
 * over the content and never resize it. Leaving the game restores
 * the default: the content is inset by the system bars again and
 * the bars are shown, exactly as every other screen has them
 * today. Called from a SideEffect in [AtomicApp], so it runs on
 * the first frame the screen composes and again after a
 * recreation restores a Player stack. Not host-testable — the
 * decision it applies is pinned by SystemBarsTest; this wiring
 * is verified by inspection (see INSPECTION.md) and CI is the
 * gate.
 */
internal fun applySystemBars(window: Window, screen: AtomicScreen) {
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (shouldHideSystemBars(screen)) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * Double-back-to-exit state machine (alpha.36): the library is
 * the only screen a system back gesture can leave the app from,
 * and only on a second press inside the window. The first press
 * arms; a second press within [windowMs] exits; a press after
 * the window lapses re-arms instead of exiting. The clock is
 * [android.os.SystemClock.uptimeMillis] at the call site
 * (monotonic — no wall-clock jumps) and is passed in here so
 * the machine is host-testable with fake times. Pure, so the
 * arming/expiry rules are host-testable; the BackHandler wiring
 * itself is verified by inspection (see INSPECTION.md).
 *
 * The window is 2 s — the standard double-back window. Chosen,
 * not measured: long enough for a deliberate second press, short
 * enough that a stray press an hour later cannot exit the app.
 */
internal class DoubleBackExit(val windowMs: Long = 2000L) {
    private var armedAtMs: Long? = null

    /**
     * Records a back press at [nowMs]. Returns true when this
     * press should exit the app (a second press inside the
     * window), false when it only arms (first press, or the
     * previous arming lapsed).
     */
    fun press(nowMs: Long): Boolean {
        val armedAt = armedAtMs
        return if (armedAt != null && nowMs - armedAt in 0..windowMs) {
            armedAtMs = null
            true
        } else {
            armedAtMs = nowMs
            false
        }
    }
}

/** Message shown on the first back press in the library. */
internal const val DOUBLE_BACK_EXIT_PROMPT = "Press back again to exit"

/**
 * Alpha.56 — the bundled box-art index's snapshot date
 * ("yyyy-MM-dd"), as fetched live from the libretro-thumbnails
 * GBA repo when the asset was built. Shown in Settings → Cover art.
 */
internal const val BUNDLED_INDEX_DATE = "2026-11-19"

class MainActivity : ComponentActivity() {
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    /** Alpha.56 — the app-scoped cover repository (created once, closed on root dispose). */
    private lateinit var coverRepository: CoverRepository

    /** Latest import outcome, shown under the library header. */
    private val importMessage = mutableStateOf<String?>(null)

    /** Bumped after every successful import so the library re-reads. */
    private val libraryRefreshTick = mutableIntStateOf(0)

    /** Alpha.56 — the game a pending custom-cover pick belongs to. */
    private val pendingCoverGame = mutableStateOf<GameEntry?>(null)

    /**
     * Alpha.76 — a game handed over by a launch intent, waiting
     * for AtomicApp to navigate to it. The sequence number makes
     * each request distinct, so launching the same game twice in
     * a row still navigates the second time; AtomicApp consumes
     * the request (clears it) once applied, so a recreation does
     * not replay it.
     */
    private val launchRequest = mutableStateOf<LaunchRequest?>(null)
    private var launchSequence = 0

    private lateinit var pickGameLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var pickFolderLauncher: ActivityResultLauncher<Uri?>
    private lateinit var pickCoverLauncher: ActivityResultLauncher<String>

    // Alpha.57 — physical gamepad: gamepad keys and stick/hat
    // motion go to GamepadInput first; anything it does not
    // consume (keyboard keys, unmapped pad keys, and every event
    // while the player is not showing) falls through to the
    // default dispatch — Back is never swallowed.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (GamepadInput.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (GamepadInput.handleMotionEvent(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Deliberately no native loading here. Bridge.ensureLoaded()
        // runs only when a game starts (PlayerSession).
        // The import trace starts first: every step below is a line
        // in it, and a BOOT line here also records each activity
        // recreation (e.g. while the picker is open).
        ImportTrace.init(filesDir)
        // Crash report (alpha.37): install the uncaught-exception
        // handler first, next to the trace init — it writes the
        // report for the NEXT launch's Settings screen, then chains
        // to the previous default handler so the crash still
        // behaves normally (the handler never swallows it).
        CrashReport.install(filesDir)
        ImportTrace.add(
            "BOOT",
            "onCreate savedInstanceState=" +
                if (savedInstanceState == null) "null (fresh)" else "present (recreated)",
        )
        store = AtomicStore(filesDir)
        // Alpha.56 — the cover repository, created once from the
        // bundled index snapshot in the APK assets. The decode is
        // the real Bitmap decode (never a magic-bytes-only check),
        // and the re-encode is the real 512 px PNG path.
        val bundledIndex = runCatching {
            assets.open("art-index-gba.txt").bufferedReader().use { it.readLines() }
                .map { line -> line.trim() }
                .filter { it.endsWith(".png", ignoreCase = true) }
        }.getOrElse {
            ImportTrace.add("BOOT", "bundled art index unreadable: ${it::class.simpleName}")
            emptyList()
        }
        ImportTrace.add("BOOT", "bundled art index: ${bundledIndex.size} entries")
        coverRepository = CoverRepository(
            root = filesDir,
            bundledIndex = bundledIndex,
            bundledIndexDate = BUNDLED_INDEX_DATE,
            decode = { bytes -> decodeCoverBytes(bytes) != null },
            reencodePng512 = ::reencodeCoverPng512,
        )
        // Alpha.60 — the import hook: a re-import clears that
        // game's cover-attempt record, so the matcher runs again
        // with the new stem. The repository is built after the
        // cover repository for exactly this reason.
        repository = LibraryRepository(store) { sha -> coverRepository.clearAttempt(sha) }
        // Registered in onCreate, in a fixed order, so the keys are
        // stable across recreation and a pending picker result is
        // always delivered to these callbacks.
        pickGameLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri -> onGamePicked(uri) }
        pickFolderLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocumentTree(),
        ) { uri -> onFolderPicked(uri) }
        pickCoverLauncher = registerForActivityResult(
            ActivityResultContracts.GetContent(),
        ) { uri -> onCoverPicked(uri) }
        ImportTrace.add(
            "BOOT",
            "launchers registered: pickGame=OpenDocument pickFolder=OpenDocumentTree pickCover=GetContent",
        )
        // Alpha.76 — a cold launch intent boots straight into its
        // game. Only on a fresh create: a recreation (font scale,
        // process-death restore) carries the same intent again,
        // and re-handling it would re-import and restart the game
        // under the restored stack. A warm relaunch arrives via
        // onNewIntent instead (launchMode singleTop).
        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        }
        setContent {
            AtomicTheme {
                AtomicApp(
                    store = store,
                    repository = repository,
                    coverRepository = coverRepository,
                    importMessage = importMessage.value,
                    libraryRefreshTick = libraryRefreshTick.intValue,
                    launchRequest = launchRequest.value,
                    onLaunchRequestConsumed = { launchRequest.value = null },
                    onExitApp = { finish() },
                    onAddGame = {
                        ImportTrace.add("TAP", "Add game tapped -> launch OpenDocument(*/*)")
                        pickGameLauncher.launch(arrayOf("*/*"))
                    },
                    onAddFolder = {
                        ImportTrace.add("TAP", "Add folder tapped -> launch OpenDocumentTree()")
                        pickFolderLauncher.launch(null)
                    },
                    onPickCustomCover = { entry ->
                        pendingCoverGame.value = entry
                        ImportTrace.add("TAP", "Set custom cover tapped for '${entry.title}' -> launch GetContent(image/*)")
                        pickCoverLauncher.launch("image/*")
                    },
                )
            }
        }
    }

    /**
     * Alpha.76 — warm relaunch: singleTop delivers a new launch
     * intent here instead of stacking a second activity, so a
     * game handed over while Atomic is already running (in the
     * library or in another game) boots the same way a cold one
     * does. The old player, if any, leaves composition when the
     * stack is replaced, which stops its session as usual.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    /**
     * Alpha.76 — applies the pure [decideLaunch] decision to a
     * real intent. An Open URI goes through the existing import
     * path ([LibraryRepository.importStream]) exactly like a
     * picked file — same header validation, same copy into the
     * library, same cover stems — and the imported entry becomes
     * a [launchRequest] so AtomicApp boots into it over the
     * library (back from the game lands in the library). Every
     * refusal — no URI, an unsupported scheme, an unreadable or
     * non-GBA file, an unexpected exception — is a labelled
     * message in the library, never a crash and never silent.
     * A content:// URI is read under the sender's
     * FLAG_GRANT_READ_URI_PERMISSION grant; a file:// URI is
     * labelled as such in the trace and may still be refused by
     * scoped storage, which is the same labelled fallback.
     */
    private fun handleLaunchIntent(intent: Intent?) {
        try {
            if (intent == null) return
            val decision = decideLaunch(
                action = intent.action,
                dataUri = intent.dataString,
                streamUri = launchStreamUri(intent),
                extraUri = launchExtraUri(intent),
                explicitComponent = intent.component != null,
            )
            when (decision) {
                LaunchDecision.None ->
                    ImportTrace.add("LAUNCH", "ordinary launch (action=${intent.action})")
                is LaunchDecision.Reject -> {
                    ImportTrace.add(
                        "LAUNCH",
                        "rejected ${decision.reason} (action=${intent.action}) — library fallback",
                    )
                    importMessage.value = getString(
                        when (decision.reason) {
                            LaunchReject.NO_URI -> R.string.launch_no_uri
                            LaunchReject.UNSUPPORTED_SCHEME ->
                                R.string.launch_unsupported_scheme
                        },
                    )
                }
                is LaunchDecision.Open -> openLaunchedGame(intent, decision)
            }
        } catch (e: Exception) {
            ImportTrace.add(
                "ERROR",
                "handleLaunchIntent threw ${e::class.simpleName}: ${e.message}",
            )
            importMessage.value = getString(R.string.launch_unexpected)
        }
    }

    /** Imports a launched game and requests navigation to it. */
    private fun openLaunchedGame(intent: Intent, decision: LaunchDecision.Open) {
        val uri = Uri.parse(decision.uri)
        val name = launchFileName(
            displayName = runCatching {
                DocumentFile.fromSingleUri(this, uri)?.name
            }.getOrNull(),
            uri = decision.uri,
            mimeType = intent.type ?: runCatching {
                contentResolver.getType(uri)
            }.getOrNull(),
        )
        ImportTrace.add(
            "LAUNCH",
            "open '${name}' via ${decision.source} scheme=${decision.scheme}" +
                if (decision.scheme == "file") {
                    " (file:// — scoped storage may refuse the read)"
                } else {
                    ""
                },
        )
        val result = repository.importStream(name) {
            runCatching { contentResolver.openInputStream(uri) }.getOrNull()
        }
        when (result) {
            is ImportResult.Added -> {
                libraryRefreshTick.intValue++
                launchSequence++
                launchRequest.value = LaunchRequest(launchSequence, result.entry)
                ImportTrace.add(
                    "LAUNCH",
                    "booting into '${result.entry.title}' (request $launchSequence)",
                )
            }
            is ImportResult.Rejected -> {
                ImportTrace.add(
                    "LAUNCH",
                    "rejected ${result.reason} — library fallback",
                )
                importMessage.value = getString(
                    R.string.launch_rejected,
                    getString(result.reason.messageRes()),
                )
            }
        }
    }

    /** The EXTRA_STREAM URI as a string, or null. The typed
     *  overload needs API 33; the deprecated one is guarded by
     *  runCatching + a type check, so a sender putting something
     *  else in the slot is a null, not a crash. */
    @Suppress("DEPRECATION")
    private fun launchStreamUri(intent: Intent): String? = runCatching {
        intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.toString()
    }.getOrNull()

    /** The first game-URI string extra present, in priority order. */
    @Suppress("DEPRECATION")
    private fun launchExtraUri(intent: Intent): String? {
        for (key in listOf(EXTRA_GAME_URI) + GENERIC_GAME_URI_EXTRAS) {
            val value = runCatching { intent.getStringExtra(key) }.getOrNull()
            if (!value.isNullOrBlank()) return value
            val parcelled = runCatching {
                intent.getParcelableExtra<Uri>(key)?.toString()
            }.getOrNull()
            if (!parcelled.isNullOrBlank()) return parcelled
        }
        return null
    }

    /** Single-file pick: .gba directly, or a .zip holding a .gba.
     *  A null uri (picker dismissed) is reported, never swallowed.
     *  The whole callback is traced and never throws: an unexpected
     *  exception is a trace line + a message, not a silent death. */
    private fun onGamePicked(uri: Uri?) {
        try {
            ImportTrace.add(
                "PICK",
                "Add game result: ${uri?.toString() ?: "NULL (dismissed or no data)"}",
            )
            if (uri == null) {
                importMessage.value = getString(R.string.import_cancelled)
                return
            }
            val name = resolvePickedName(uri)
            val result = repository.importStream(name) {
                runCatching { contentResolver.openInputStream(uri) }.getOrNull()
            }
            when (result) {
                is ImportResult.Added -> {
                    importMessage.value = getString(R.string.import_added, result.entry.title)
                    libraryRefreshTick.intValue++
                    ImportTrace.add(
                        "PICK",
                        "Add game done: Added '${result.entry.title}', " +
                            "refresh tick=${libraryRefreshTick.intValue}",
                    )
                }
                is ImportResult.Rejected -> {
                    importMessage.value = getString(result.reason.messageRes())
                    ImportTrace.add("PICK", "Add game done: Rejected ${result.reason}")
                }
            }
        } catch (e: Exception) {
            ImportTrace.add("ERROR", "onGamePicked threw ${e::class.simpleName}: ${e.message}")
            importMessage.value = getString(R.string.import_unexpected)
        }
    }

    /** Folder pick: every .gba/.zip under the tree, reported with a
     *  count — never a silent zero. Traced and never throws, as
     *  above. */
    private fun onFolderPicked(uri: Uri?) {
        try {
            ImportTrace.add(
                "PICK",
                "Add folder result: ${uri?.toString() ?: "NULL (dismissed or no data)"}",
            )
            if (uri == null) {
                importMessage.value = getString(R.string.import_cancelled)
                return
            }
            // Best effort: keep the grant so the tree stays readable.
            // The import reads the tree right now regardless.
            val persisted = runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            }.getOrDefault(false)
            ImportTrace.add(
                "PICK",
                "persistable permission: " +
                    if (persisted) "granted" else "NOT granted (import reads now regardless)",
            )
            val result = repository.importFolder(this, uri)
            importMessage.value = when (result.summary()) {
                FolderSummary.ADDED_ALL ->
                    getString(R.string.import_folder_added, result.added)
                FolderSummary.ADDED_SOME ->
                    getString(
                        R.string.import_folder_partial,
                        result.added, result.examined,
                    )
                FolderSummary.NONE_FOUND ->
                    getString(R.string.import_folder_none)
                FolderSummary.NONE_ADDED ->
                    getString(R.string.import_folder_all_rejected, result.examined)
                FolderSummary.UNREADABLE ->
                    getString(R.string.import_folder_unreadable)
            }
            ImportTrace.add(
                "PICK",
                "Add folder done: added=${result.added} examined=${result.examined} " +
                    "unreadable=${result.unreadable}",
            )
            if (result.added > 0) libraryRefreshTick.intValue++
        } catch (e: Exception) {
            ImportTrace.add("ERROR", "onFolderPicked threw ${e::class.simpleName}: ${e.message}")
            importMessage.value = getString(R.string.import_unexpected)
        }
    }

    /** Custom-cover pick (alpha.56): the photo picker result for
     *  the game in [pendingCoverGame]. A null uri (picker
     *  dismissed) is reported, never swallowed. The image bytes
     *  are capped at 16 MB on read — a picked photo is a few MB
     *  at most, and an uncapped readBytes() would trust the
     *  provider. The repository decodes + re-encodes at 512 px;
     *  an unusable image is a trace line, not a crash. */
    private fun onCoverPicked(uri: Uri?) {
        val game = pendingCoverGame.value
        pendingCoverGame.value = null
        try {
            ImportTrace.add(
                "PICK",
                "Set custom cover result: ${uri?.toString() ?: "NULL (dismissed or no data)"} " +
                    "game='${game?.title ?: "?"}'",
            )
            if (uri == null || game == null) return
            val bytes = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        if (total + read > MAX_COVER_PICK_BYTES) return@runCatching null
                        out.write(buf, 0, read)
                        total += read
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: run {
                ImportTrace.add("PICK", "Set custom cover: could not read the picked image")
                return
            }
            coverRepository.setCustomCoverAsync(game.sha, bytes)
            ImportTrace.add("PICK", "Set custom cover: ${bytes.size} bytes read for '${game.title}'")
        } catch (e: Exception) {
            ImportTrace.add("ERROR", "onCoverPicked threw ${e::class.simpleName}: ${e.message}")
        }
    }

    /** Display name for a picked document. DocumentFile name lookup
     *  can throw for non-document URIs — never let a name lookup
     *  kill the import; fall back to the URI's last segment. */
    private fun resolvePickedName(uri: Uri): String {
        val docName = runCatching {
            DocumentFile.fromSingleUri(this, uri)?.name
        }.getOrNull()
        if (!docName.isNullOrBlank()) {
            ImportTrace.add("NAME", "resolved '$docName' via DocumentFile")
            return docName
        }
        val segment = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
        if (!segment.isNullOrBlank()) {
            ImportTrace.add(
                "NAME",
                "resolved '$segment' via URI last segment (DocumentFile gave nothing)",
            )
            return segment
        }
        ImportTrace.add("NAME", "no name found — fallback 'game.gba'")
        return "game.gba"
    }
}

/**
 * Alpha.76 — one launch-intent navigation request: boot into
 * [entry]. [sequence] distinguishes repeat launches of the same
 * game. Transient by design — it is consumed once applied and
 * never saved; the nav stack's own persistence (by SHA) is what
 * survives recreation.
 */
internal data class LaunchRequest(val sequence: Int, val entry: GameEntry)

/** Largest picked custom-cover image, in bytes (alpha.56). */
internal const val MAX_COVER_PICK_BYTES: Int = 16 * 1024 * 1024

@Composable
private fun AtomicApp(
    store: AtomicStore,
    repository: LibraryRepository,
    coverRepository: CoverRepository,
    importMessage: String?,
    libraryRefreshTick: Int,
    launchRequest: LaunchRequest?,
    onLaunchRequestConsumed: () -> Unit,
    onExitApp: () -> Unit,
    onAddGame: () -> Unit,
    onAddFolder: () -> Unit,
    onPickCustomCover: (GameEntry) -> Unit,
) {
    // F18 (alpha.33): the stack survives recreation (e.g. a
    // font-scale change, which is NOT in configChanges) via
    // rememberSaveable with a string-key saver; Player entries are
    // rebuilt from the library by SHA. The saver wraps the
    // MutableState itself — rememberSaveable holds the state object
    // (init returns mutableStateOf(...)), so a saver for the plain
    // list does not compile as the `by` delegate (first fix CI
    // caught exactly that: getValue/setValue delegate mismatch).
    // Known limitation: the session itself is NOT preserved across
    // recreation — the old composition's onDispose still stops it
    // and the new composition starts a fresh session (the battery
    // save is written on stop, so progress is safe; the game
    // restarts). Only the stack persistence is in scope for this
    // build.
    var stack by rememberSaveable(
        saver = Saver(
            save = { state: MutableState<List<AtomicScreen>> ->
                state.value.map(::encodeNavScreen)
            },
            restore = { saved ->
                val keys = (saved as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                mutableStateOf(decodeNavStack(keys, repository::findBySha))
            },
        ),
    ) { mutableStateOf(listOf(AtomicScreen.Library)) }

    // Alpha.56 — the cover repository is app-scoped: it is created
    // once in onCreate and closed when the root composition leaves,
    // so pipelines survive navigation to Settings or the player.
    DisposableEffect(Unit) {
        onDispose { coverRepository.close() }
    }

    // Alpha.56 — the cover toggles. The store object is remembered,
    // but the values are read live at each call site (the getters
    // read SharedPreferences on every access): a toggle flipped in
    // Settings is picked up when the library recomposes on return.
    // Never freeze them in a remember { mutableStateOf(...) } — the
    // library would keep the value from the first composition.
    // LocalContext.current is a @Composable read: it must happen
    // in the composable body, not inside remember's lambda (the
    // lambda is not a @Composable scope — CI caught exactly that).
    val appContext = LocalContext.current.applicationContext
    val settings = remember { SettingsStore(appContext) }

    // Alpha.42 (immersive mode): the system bars follow the
    // screen — hidden in a game, shown everywhere else. A
    // SideEffect, so the flags are applied on the first frame the
    // screen composes (and re-applied after a recreation), not
    // only after an effect delay. The decision is the pure
    // shouldHideSystemBars; this is the only place that touches
    // the window flags.
    val activity = LocalContext.current as? Activity
    SideEffect {
        activity?.window?.let { window -> applySystemBars(window, stack.last()) }
    }

    fun push(screen: AtomicScreen) {
        stack = stack + screen
    }

    // Alpha.76 — a launch-intent request replaces the stack with
    // Library + Player, so the game boots immediately and back
    // from it lands in the library (which now lists the imported
    // game). Consumed as soon as it is applied, so neither a
    // recomposition nor a recreation replays it; a repeat launch
    // carries a new sequence number and applies again.
    LaunchedEffect(launchRequest?.sequence) {
        val request = launchRequest ?: return@LaunchedEffect
        stack = listOf(AtomicScreen.Library, AtomicScreen.Player(request.entry))
        onLaunchRequestConsumed()
    }

    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1)
    }

    // Alpha.53 (back-gap fix): a system back press on the
    // Settings, Licences, Developer and Trace screens used to
    // fall through to the activity default and finish the app —
    // those branches had no BackHandler, even though each screen
    // already receives onBack = { pop() } for its visible back
    // affordance. Each branch now carries BackHandler { pop() },
    // so back always goes to the previous screen; only the
    // library can exit, on a second press inside the window.
    when (val screen = stack.last()) {
        AtomicScreen.Library -> {
            // Alpha.36 (back-gesture rule): the library is the
            // only screen a system back gesture can leave the app
            // from, and only on a second press inside the window.
            // The first press arms and shows the prompt in the
            // same slot the import message uses; the prompt clears
            // itself when the window lapses, so a single press
            // followed by waiting does nothing. Leaving the
            // library drops this state (the remembers are scoped
            // to this branch), so arming never survives navigating
            // away. The prompt takes precedence over a stale
            // import message while it is showing.
            val exitArms = remember { DoubleBackExit() }
            var exitPrompt by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(exitPrompt) {
                if (exitPrompt != null) {
                    delay(exitArms.windowMs)
                    exitPrompt = null
                }
            }
            BackHandler {
                if (exitArms.press(SystemClock.uptimeMillis())) {
                    onExitApp()
                } else {
                    exitPrompt = DOUBLE_BACK_EXIT_PROMPT
                }
            }
            LibraryScreen(
                repository = repository,
                onPlay = { entry -> push(AtomicScreen.Player(entry)) },
                onMoveControls = { entry -> push(AtomicScreen.Player(entry, startInEditor = true)) },
                onOpenSettings = { push(AtomicScreen.Settings) },
                onOpenLicences = { push(AtomicScreen.Licences) },
                onAddGame = onAddGame,
                onAddFolder = onAddFolder,
                importMessage = exitPrompt ?: importMessage,
                refreshTick = libraryRefreshTick,
                modifier = Modifier.fillMaxSize(),
                coverRepository = coverRepository,
                coverArtEnabled = settings.coverArtEnabled,
                allowMobileData = settings.coverArtMobileData,
                onPickCustomCover = onPickCustomCover,
            )
        }
        is AtomicScreen.Player -> GameScreen(
            entry = screen.entry,
            store = store,
            onExit = { pop() },
            startInEditor = screen.startInEditor,
            // Alpha.64 — the pause-menu header's full name.
            coverRepository = coverRepository,
            modifier = Modifier.fillMaxSize(),
        )
        AtomicScreen.Settings -> {
            BackHandler { pop() }
            SettingsScreen(
                store = store,
                onOpenLicences = { push(AtomicScreen.Licences) },
                onOpenDev = { push(AtomicScreen.Developer) },
                onOpenTrace = { push(AtomicScreen.Trace) },
                onBack = { pop() },
                modifier = Modifier.fillMaxSize(),
                coverRepository = coverRepository,
            )
        }
        AtomicScreen.Licences -> {
            BackHandler { pop() }
            LicencesScreen(
                onBack = { pop() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        AtomicScreen.Developer -> {
            BackHandler { pop() }
            DevScreen(
                onBack = { pop() },
                onOpenTrace = { push(AtomicScreen.Trace) },
                modifier = Modifier.fillMaxSize(),
            )
        }
        AtomicScreen.Trace -> {
            BackHandler { pop() }
            TraceScreen(
                onBack = { pop() },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
