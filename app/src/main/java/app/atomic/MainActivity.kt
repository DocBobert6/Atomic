package app.atomic

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.documentfile.provider.DocumentFile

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
// a game starts, which is what the startup test proves.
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
    data class Player(val entry: GameEntry) : AtomicScreen
    data object Settings : AtomicScreen
    data object Licences : AtomicScreen
    data object Developer : AtomicScreen
}

class MainActivity : ComponentActivity() {
    private lateinit var store: AtomicStore
    private lateinit var repository: LibraryRepository

    /** Latest import outcome, shown under the library header. */
    private val importMessage = mutableStateOf<String?>(null)

    /** Bumped after every successful import so the library re-reads. */
    private val libraryRefreshTick = mutableIntStateOf(0)

    private lateinit var pickGameLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var pickFolderLauncher: ActivityResultLauncher<Uri?>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Deliberately no native loading here. Bridge.ensureLoaded()
        // runs only when a game starts (PlayerSession).
        store = AtomicStore(filesDir)
        repository = LibraryRepository(store)
        // Registered in onCreate, in a fixed order, so the keys are
        // stable across recreation and a pending picker result is
        // always delivered to these callbacks.
        pickGameLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri -> onGamePicked(uri) }
        pickFolderLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocumentTree(),
        ) { uri -> onFolderPicked(uri) }
        setContent {
            AtomicTheme {
                AtomicApp(
                    store = store,
                    repository = repository,
                    importMessage = importMessage.value,
                    libraryRefreshTick = libraryRefreshTick.intValue,
                    onAddGame = { pickGameLauncher.launch(arrayOf("*/*")) },
                    onAddFolder = { pickFolderLauncher.launch(null) },
                )
            }
        }
    }

    /** Single-file pick: .gba directly, or a .zip holding a .gba.
     *  A null uri (picker dismissed) is reported, never swallowed. */
    private fun onGamePicked(uri: Uri?) {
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
            }
            is ImportResult.Rejected ->
                importMessage.value = getString(result.reason.messageRes())
        }
    }

    /** Folder pick: every .gba/.zip under the tree, reported with a
     *  count — never a silent zero. */
    private fun onFolderPicked(uri: Uri?) {
        if (uri == null) {
            importMessage.value = getString(R.string.import_cancelled)
            return
        }
        // Best effort: keep the grant so the tree stays readable.
        // The import reads the tree right now regardless.
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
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
        if (result.added > 0) libraryRefreshTick.intValue++
    }

    /** Display name for a picked document. DocumentFile name lookup
     *  can throw for non-document URIs — never let a name lookup
     *  kill the import; fall back to the URI's last segment. */
    private fun resolvePickedName(uri: Uri): String {
        val docName = runCatching {
            DocumentFile.fromSingleUri(this, uri)?.name
        }.getOrNull()
        if (!docName.isNullOrBlank()) return docName
        val segment = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
        if (!segment.isNullOrBlank()) return segment
        return "game.gba"
    }
}

@Composable
private fun AtomicApp(
    store: AtomicStore,
    repository: LibraryRepository,
    importMessage: String?,
    libraryRefreshTick: Int,
    onAddGame: () -> Unit,
    onAddFolder: () -> Unit,
) {
    var stack by remember { mutableStateOf<List<AtomicScreen>>(listOf(AtomicScreen.Library)) }

    fun push(screen: AtomicScreen) {
        stack = stack + screen
    }

    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1)
    }

    when (val screen = stack.last()) {
        AtomicScreen.Library -> LibraryScreen(
            repository = repository,
            onPlay = { entry -> push(AtomicScreen.Player(entry)) },
            onOpenSettings = { push(AtomicScreen.Settings) },
            onOpenLicences = { push(AtomicScreen.Licences) },
            onAddGame = onAddGame,
            onAddFolder = onAddFolder,
            importMessage = importMessage,
            refreshTick = libraryRefreshTick,
            modifier = Modifier.fillMaxSize(),
        )
        is AtomicScreen.Player -> GameScreen(
            entry = screen.entry,
            store = store,
            onExit = { pop() },
            modifier = Modifier.fillMaxSize(),
        )
        AtomicScreen.Settings -> SettingsScreen(
            store = store,
            onOpenLicences = { push(AtomicScreen.Licences) },
            onOpenDev = { push(AtomicScreen.Developer) },
            onBack = { pop() },
            modifier = Modifier.fillMaxSize(),
        )
        AtomicScreen.Licences -> LicencesScreen(
            onBack = { pop() },
            modifier = Modifier.fillMaxSize(),
        )
        AtomicScreen.Developer -> DevScreen(
            onBack = { pop() },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
