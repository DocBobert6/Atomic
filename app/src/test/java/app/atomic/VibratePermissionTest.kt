package app.atomic

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

// Alpha.48 — the missing VIBRATE permission, pinned at the source manifest.
//
// The defect (alpha.39, every effect Threw, nothing felt): Atomic's
// manifest declared zero permissions — no android.permission.VIBRATE
// — so every vibrator.vibrate() threw SecurityException and
// Haptics.play() swallowed it silently. Poing declares it. The
// merged manifest is pinned separately by ManifestTest (Robolectric,
// CI) via PackageManager; this pins the source declaration, so the
// local pure run catches a removal too.
//
// The check parses the XML for a real <uses-permission> element —
// a substring search would be fooled, because the manifest's own
// header comment names the permission in prose.
//
// The manifest is found where the test runs: the pure runner
// copies it next to the compiled tests, and Gradle unit tests
// run with the app/ module directory as the working directory.
// If it is nowhere to be found, the tests assume-away instead of
// failing on a missing file — the declaration is what is pinned,
// not the working directory.
// SPDX-License-Identifier: GPL-3.0-or-later
class VibratePermissionTest {

    private fun manifestFile(): File {
        val candidates = listOf(
            "AndroidManifest.xml",
            "src/main/AndroidManifest.xml",
            "app/src/main/AndroidManifest.xml",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("AndroidManifest.xml not found under any known path", false)
        error("unreachable")
    }

    private fun declaredPermissions(): List<String> {
        val doc = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(manifestFile())
        val elements = doc.getElementsByTagName("uses-permission")
        return (0 until elements.length).map { i ->
            (elements.item(i) as Element).getAttribute("android:name")
        }
    }

    @Test
    fun `vibrate permission is declared`() {
        assertTrue(
            "android.permission.VIBRATE must be declared — without it " +
                "every vibrator.vibrate() throws SecurityException and " +
                "every button press fails silently (alpha.39)",
            declaredPermissions().contains("android.permission.VIBRATE"),
        )
    }

    @Test
    fun `vibrate permission is declared exactly once`() {
        assertEquals(
            "android.permission.VIBRATE must be declared exactly once",
            1,
            declaredPermissions().count { it == "android.permission.VIBRATE" },
        )
    }
}
