package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.35 — default flip: per-layer framebuffers ON by default.
//
// Alpha.58 — graphics lock-in: layers (and every other locked
// display value) is no longer a default that a stored choice can
// override — it is a LOCKED constant. The Android
// SharedPreferences half (SettingsStore) is not unit-testable on
// the host JVM, so the lock itself is pinned here at the real
// Settings.kt source, the way LandscapeLockTest pins the manifest:
// the layersEnabled getter must return the locked constant, with
// no setter and no getBoolean read behind it, and its KDoc must
// say the value is LOCKED ON. The runtime half — a fresh
// SharedPreferences reads the locked values, and a stored OFF
// still reads them — is pinned by SettingsDefaultsTest
// (Robolectric, CI).
//
// The resolve half is pure and pinned here against the real
// PresetStore: a per-game preset that explicitly turns layers OFF
// (or picks MMPX) still resolves to the locked values — the lock
// applies over a stored choice, not only when the preference was
// never set. Dedup still resolves preset → global.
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

    /** The lines of the layersEnabled property declaration. */
    private fun layersPropertyLines(): List<String> {
        val lines = settingsFile().readLines()
        val decl = lines.indexOfFirst { it.trimStart().startsWith("val layersEnabled") }
        assertTrue("no layersEnabled declaration in Settings.kt", decl >= 0)
        // The property ends at the next blank line after the getter.
        val end = (decl until lines.size).firstOrNull { lines[it].isBlank() } ?: lines.size
        return lines.subList(decl, end)
    }

    @Test
    fun `layersEnabled returns the locked constant`() {
        val body = layersPropertyLines().joinToString("\n")
        assertTrue(
            "layersEnabled getter must return LockedDisplay.LAYERS_ENABLED, found: $body",
            "LockedDisplay.LAYERS_ENABLED" in body,
        )
    }

    @Test
    fun `layersEnabled has no setter and no stored read`() {
        val body = layersPropertyLines().joinToString("\n")
        assertFalse(
            "a locked value must have no setter: $body",
            "set(value)" in body,
        )
        assertFalse(
            "a locked value must not read SharedPreferences: $body",
            "getBoolean(KEY_LAYERS_ENABLED" in body,
        )
    }

    @Test
    fun `layersEnabled KDoc says the value is LOCKED ON`() {
        val lines = settingsFile().readLines()
        val decl = lines.indexOfFirst { it.trimStart().startsWith("val layersEnabled") }
        assertTrue("no layersEnabled declaration in Settings.kt", decl >= 0)
        // The KDoc block immediately above the declaration: walk
        // back to its opening "/**" and check only that block, so
        // the "LOCKED ON" of another setting cannot mask this one.
        val open = (decl - 1 downTo 0).firstOrNull {
            lines[it].trimStart().startsWith("/**")
        } ?: throw AssertionError("no KDoc above layersEnabled in Settings.kt")
        val block = lines.subList(open, decl).joinToString("\n")
        assertTrue(
            "layersEnabled KDoc must say LOCKED ON, found: $block",
            "LOCKED ON" in block,
        )
    }

    @Test
    fun `explicit per-game OFF still resolves to locked ON`() {
        val resolved = PresetStore.resolve(
            GamePreset(layersEnabled = false),
            GlobalDisplayDefaults(layersEnabled = true),
        )
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun `explicit per-game OFF resolves locked ON even when the global default is OFF`() {
        val resolved = PresetStore.resolve(
            GamePreset(layersEnabled = false),
            GlobalDisplayDefaults(layersEnabled = false),
        )
        assertTrue(resolved.layersEnabled)
    }

    @Test
    fun `explicit per-game MMPX still resolves to locked ScaleFX`() {
        val resolved = PresetStore.resolve(
            GamePreset(upscaler = PresetStore.UPSCALER_MMPX),
            GlobalDisplayDefaults(upscaler = PresetStore.UPSCALER_MMPX),
        )
        assertEquals(PresetStore.UPSCALER_SCALFX, resolved.upscaler)
    }

    @Test
    fun `dedup still resolves preset over global`() {
        val resolved = PresetStore.resolve(
            GamePreset(tileDedupEnabled = true),
            GlobalDisplayDefaults(tileDedupEnabled = false),
        )
        assertTrue(resolved.tileDedupEnabled)
    }
}
