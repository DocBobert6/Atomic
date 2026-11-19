package app.atomic

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

// Alpha.34 — landscape lock, pinned at the source manifest.
//
// The manifest declaration is XML, not Kotlin, so the host-side
// pure runner pins it by parsing the real AndroidManifest.xml:
// the MainActivity activity must declare
// android:screenOrientation="sensorLandscape", and configChanges
// must still list orientation (so rotating between the two
// landscape orientations does not recreate the activity).
// The merged manifest is pinned separately by ManifestTest
// (Robolectric, CI) via PackageManager.
//
// The manifest is found where the test runs: the pure runner
// copies it next to the compiled tests, and Gradle unit tests
// run with the app/ module directory as the working directory.
// If it is nowhere to be found, the tests assume-away instead of
// failing on a missing file — the declaration is what is pinned,
// not the working directory.
// SPDX-License-Identifier: GPL-3.0-or-later
class LandscapeLockTest {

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

    private fun mainActivityElement(): Element {
        val doc = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(manifestFile())
        val activities = doc.getElementsByTagName("activity")
        for (i in 0 until activities.length) {
            val el = activities.item(i) as Element
            if (el.getAttribute("android:name") == ".MainActivity") return el
        }
        throw AssertionError("no .MainActivity activity in AndroidManifest.xml")
    }

    @Test
    fun `activity declares sensorLandscape`() {
        assertEquals(
            "sensorLandscape",
            mainActivityElement().getAttribute("android:screenOrientation"),
        )
    }

    @Test
    fun `configChanges still lists orientation`() {
        val configChanges = mainActivityElement()
            .getAttribute("android:configChanges")
        assertTrue(
            "configChanges must still declare orientation, found: $configChanges",
            "orientation" in configChanges.split("|"),
        )
    }

    @Test
    fun `no activity declares a portrait orientation`() {
        val doc = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(manifestFile())
        val activities = doc.getElementsByTagName("activity")
        for (i in 0 until activities.length) {
            val el = activities.item(i) as Element
            val orientation = el.getAttribute("android:screenOrientation")
            assertTrue(
                "activity ${el.getAttribute("android:name")} declares " +
                    "portrait orientation: $orientation",
                orientation !in setOf("portrait", "sensorPortrait", "reversePortrait"),
            )
        }
    }
}
