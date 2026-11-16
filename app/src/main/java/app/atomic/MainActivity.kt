package app.atomic

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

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
// SPDX-License-Identifier: GPL-3.0-or-later

sealed interface AtomicScreen {
    data object Library : AtomicScreen
    data class Player(val entry: GameEntry) : AtomicScreen
    data object Settings : AtomicScreen
    data object Licences : AtomicScreen
    data object Developer : AtomicScreen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Deliberately no native loading here. Bridge.ensureLoaded()
        // runs only when a game starts (PlayerSession).
        setContent {
            AtomicTheme {
                AtomicApp()
            }
        }
    }
}

@Composable
private fun AtomicApp() {
    val context = LocalContext.current
    val store = remember { AtomicStore(context.filesDir) }
    var stack by remember { mutableStateOf<List<AtomicScreen>>(listOf(AtomicScreen.Library)) }

    fun push(screen: AtomicScreen) {
        stack = stack + screen
    }

    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1)
    }

    when (val screen = stack.last()) {
        AtomicScreen.Library -> LibraryScreen(
            store = store,
            onPlay = { entry -> push(AtomicScreen.Player(entry)) },
            onOpenSettings = { push(AtomicScreen.Settings) },
            onOpenLicences = { push(AtomicScreen.Licences) },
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
