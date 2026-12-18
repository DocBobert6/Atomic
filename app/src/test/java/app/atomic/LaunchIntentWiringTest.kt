package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.76 — launch-intent wiring, pinned at the source in the
// style of GamepadWiringTest: the pure decision is pinned in
// LaunchIntentTest and the manifest filters in ManifestTest;
// this pins that MainActivity actually applies the decision on
// both the cold and warm paths, reuses the import path, and
// falls back to a labelled library message instead of crashing.
// SPDX-License-Identifier: GPL-3.0-or-later
class LaunchIntentWiringTest {

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun source(name: String): String = sourceFile(
        "$name.txt",
        "src/main/java/app/atomic/$name",
        "app/src/main/java/app/atomic/$name",
    ).readText()

    @Test
    fun `cold launch intent is handled once, warm relaunch via onNewIntent`() {
        val src = source("MainActivity.kt")
        // Fresh create only: a recreation carries the same intent
        // and must not re-import or restart the game.
        assertTrue(src.contains("if (savedInstanceState == null) {"))
        assertTrue(src.contains("handleLaunchIntent(intent)"))
        assertTrue(src.contains("override fun onNewIntent(intent: Intent)"))
        assertTrue(src.contains("setIntent(intent)"))
    }

    @Test
    fun `launched game reuses the import path and boots over the library`() {
        val src = source("MainActivity.kt")
        assertTrue(src.contains("repository.importStream(name)"))
        assertTrue(src.contains("contentResolver.openInputStream(uri)"))
        assertTrue(
            src.contains(
                "stack = listOf(AtomicScreen.Library, AtomicScreen.Player(request.entry))",
            ),
        )
        assertTrue(src.contains("onLaunchRequestConsumed()"))
    }

    @Test
    fun `bad launch falls back to a labelled library message`() {
        val src = source("MainActivity.kt")
        assertTrue(src.contains("R.string.launch_no_uri"))
        assertTrue(src.contains("R.string.launch_unsupported_scheme"))
        assertTrue(src.contains("R.string.launch_rejected"))
        assertTrue(src.contains("R.string.launch_unexpected"))
    }
}
