package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.35 — default flip: per-layer framebuffers ON by default.
//
// The Android SharedPreferences half (SettingsStore) is not
// unit-testable on the host JVM, so the default itself is pinned
// here at the real Settings.kt source, the way LandscapeLockTest
// pins the manifest: the layersEnabled getter must read
// getBoolean(KEY_LAYERS_ENABLED, true), and its KDoc must say the
// default is ON. The runtime half — a fresh SharedPreferences
// really reads true, and an explicit OFF still sticks — is pinned
// by SettingsDefaultsTest (Robolectric, CI).
//
// The resolve half is pure and pinned here against the real
// PresetStore: with the global default on, no per-game override
// resolves ON, and a per-game preset that explicitly turns layers
// OFF still resolves OFF — the default applies only when the
// preference was never set, never over a stored choice.
//
// Settings.kt is found where the test runs: the pure runner copies
// it next to the compiled tests as Settings.kt.txt, and Gradle unit
// tests run with the app/ module directory as the working directory. If it is
// nowhere to be found, the tests assume-away instead of failing
// on a missing file — the declaration is what is pinned, not the
// working directory.
// SPDX-License-Identifier: GPL-3.0-or-later
class DefaultFlipTest {

    private fun settingsFile(): File {
        val candidates = listOf(
            // The pure runner copies Settings.kt as Settings.kt.txt
            // (a .kt copy would be compiled as a source file and
            // fail on its Android imports).
            "Settings.kt.txt",
            "Settings.kt",
            "src/main/java/app/atomic/Settings.kt",
            "app/src/main/java/app/atomic/Settings.kt",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("Settings.kt not found under any known path", false)
        error("unreachable")
    }

    private fun layersGetterLine(): String {
        val lines = settingsFile().readLines()
        val decl = lines.indexOfFirst { it.trimStart().startsWith("var layersEnabled") }
        assertTrue("no layersEnabled declaration in Settings.kt", decl >= 0)
        val getter = lines.subList(decl, lines.size)
            .firstOrNull { "getBoolean(KEY_LAYERS_ENABLED" in it }
            ?: throw AssertionError("no getBoolean(KEY_LAYERS_ENABLED, ...) getter in Settings.kt")
        return getter
    }

    @Test
    fun `layersEnabled defaults to true on a fresh install`() {
        assertTrue(
            "layersEnabled getter must default to true, found: ${layersGetterLine().trim()}",
            "KEY_LAYERS_ENABLED, true" in layersGetterLine(),
        )
    }

    @Test
    fun `layersEnabled KDoc says the default is ON`() {
        val lines = settingsFile().readLines()
        val decl = lines.indexOfFirst { it.trimStart().startsWith("var layersEnabled") }
        assertTrue("no layersEnabled declaration in Settings.kt", decl >= 0)
        // The KDoc block immediately above the declaration: walk
        // back to its opening "/**" and check only that block, so
        // the "Default ON" of another setting cannot mask this one.
        val open = (decl - 1 downTo 0).firstOrNull {
            lines[it].trimStart().startsWith("/**")
        } ?: throw AssertionError("no KDoc above layersEnabled in Settings.kt")
        val block = lines.subList(open, decl).joinToString("\n")
        assertTrue(
            "layersEnabled KDoc must say Default ON, found: $block",
            "Default ON" in block,
        )
    }

    @Test
    fun `no per-game override resolves ON from the global default`() {
        val resolved = PresetStore.resolve(
            GamePreset(),
            GlobalDisplayDefaults(layersEnabled = true),
        )
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun `explicit per-game OFF still resolves OFF when the global default is ON`() {
        val resolved = PresetStore.resolve(
            GamePreset(layersEnabled = false),
            GlobalDisplayDefaults(layersEnabled = true),
        )
        assertFalse(resolved.layersEnabled)
    }

    @Test
    fun `explicit per-game ON resolves ON`() {
        val resolved = PresetStore.resolve(
            GamePreset(layersEnabled = true),
            GlobalDisplayDefaults(layersEnabled = true),
        )
        assertTrue(resolved.layersEnabled)
    }
}
