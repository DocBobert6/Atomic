package app.atomic

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

// Alpha.56 — the cover-art permissions, pinned at the source
// manifest (same pattern as VibratePermissionTest, alpha.48).
//
// The defect (Poing 11-14): the app declared no INTERNET, so every
// socket open failed with a permission denial before the request
// left the phone, and no cover ever landed while the host tests
// stayed green. The merged manifest is pinned separately by
// ManifestTest (Robolectric, CI); this pins the source
// declaration, so the local pure run catches a removal too.
//
// The check parses the XML for real <uses-permission> elements —
// a substring search would be fooled, because the manifest's own
// header comment names the permissions in prose.
// SPDX-License-Identifier: GPL-3.0-or-later
class CoverArtPermissionTest {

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
    fun `internet permission is declared`() {
        assertTrue(
            "android.permission.INTERNET must be declared — without it " +
                "no cover art can ever download on device (Poing 11-14)",
            declaredPermissions().contains("android.permission.INTERNET"),
        )
    }

    @Test
    fun `access network state permission is declared`() {
        assertTrue(
            "android.permission.ACCESS_NETWORK_STATE must be declared — " +
                "without it the cover gate cannot read the network",
            declaredPermissions().contains("android.permission.ACCESS_NETWORK_STATE"),
        )
    }

    @Test
    fun `vibrate permission is still declared`() {
        assertTrue(
            "android.permission.VIBRATE must still be declared (alpha.48)",
            declaredPermissions().contains("android.permission.VIBRATE"),
        )
    }

    @Test
    fun `each permission is declared exactly once`() {
        val declared = declaredPermissions()
        for (permission in listOf(
            "android.permission.VIBRATE",
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )) {
            assertEquals(
                "$permission must be declared exactly once",
                1,
                declared.count { it == permission },
            )
        }
    }

    @Test
    fun `no other permission is declared`() {
        val allowed = setOf(
            "android.permission.VIBRATE",
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )
        val unexpected = declaredPermissions().filter { it !in allowed }
        assertTrue(
            "Expected no permissions beyond VIBRATE + INTERNET + " +
                "ACCESS_NETWORK_STATE, found: ${unexpected.joinToString()}",
            unexpected.isEmpty(),
        )
    }
}

// ---------------------------------------------------------------------------
// sourceName: the preserved filename stem.
// ---------------------------------------------------------------------------

class SourceNameTest {

    @Test
    fun `preset json round-trips sourceName`() {
        val preset = GamePreset(sourceName = "Golden Sun (USA, Europe).gba")
        val json = PresetStore.toJson(preset)
        assertTrue(json.contains("\"sourceName\":\"Golden Sun (USA, Europe).gba\""))
        assertEquals("Golden Sun (USA, Europe).gba", PresetStore.fromJson(json).sourceName)
    }

    @Test
    fun `preset without sourceName reads empty`() {
        // A game imported before alpha.56 has no sourceName in its
        // preset: it reads "" and keeps header-only matching until
        // re-imported. That is a documented limit, not a silent
        // behaviour change — no migration, no re-import prompt.
        val preset = PresetStore.fromJson("""{"mp2kHookAddress":12345}""")
        assertEquals("", preset.sourceName)
        assertEquals(12345L, preset.mp2kHookAddress)
    }

    @Test
    fun `preset json with sourceName keeps the other fields`() {
        val preset = GamePreset(
            upscaler = PresetStore.UPSCALER_MMPX,
            mp2kHookAddress = 999L,
            mp2kHleEnabled = true,
            sourceName = "Mario Kart - Super Circuit (USA).gba",
        )
        val restored = PresetStore.fromJson(PresetStore.toJson(preset))
        assertEquals(PresetStore.UPSCALER_MMPX, restored.upscaler)
        assertEquals(999L, restored.mp2kHookAddress)
        assertEquals(true, restored.mp2kHleEnabled)
        assertEquals("Mario Kart - Super Circuit (USA).gba", restored.sourceName)
    }

    @Test
    fun `empty sourceName is omitted from the json`() {
        // An empty stem writes no key at all, so old presets stay
        // byte-identical when nothing else changed.
        assertEquals("{}", PresetStore.toJson(GamePreset()))
    }

    @Test
    fun `entryForFile reads sourceName from the preset`() {
        val root = java.nio.file.Files.createTempDirectory("atomic-sourcename-").toFile()
        val store = AtomicStore(File(root, "store"))
        store.ensureDirs()
        // A minimal valid GBA header: the logo, the fixed byte,
        // the title, and a correct checksum. (The logo bytes are
        // RomHeader.NINTENDO_LOGO; the checksum covers 0xA0-0xBC.)
        val header = ByteArray(RomHeader.HEADER_SIZE)
        RomHeader.NINTENDO_LOGO.copyInto(header, destinationOffset = 0x04)
        header[RomHeader.FIXED_BYTE_OFFSET] = RomHeader.FIXED_BYTE_VALUE
        val title = "GOLDEN SUN"
        title.toByteArray(Charsets.US_ASCII).copyInto(header, destinationOffset = RomHeader.TITLE_OFFSET)
        header[RomHeader.CHECKSUM_OFFSET] = RomHeader.headerChecksum(header)
        val rom = header + ByteArray(1024)
        val sha = store.sha256(rom)
        val file = File(store.gamesDir, "$sha.gba").apply { writeBytes(rom) }
        // No preset yet: the entry reads "" (header-only).
        val repo = LibraryRepository(store)
        val without = repo.entryForFile(file, emptyMap(), store::sha256)
        assertEquals("", without?.sourceName)
        assertEquals("GOLDEN SUN", without?.title)
        // With a preset carrying a stem: the entry reads it.
        assertTrue(store.savePreset(sha, GamePreset(sourceName = "Golden Sun (USA, Europe).gba")))
        val with = repo.entryForFile(file, emptyMap(), store::sha256)
        assertEquals("Golden Sun (USA, Europe).gba", with?.sourceName)
        root.deleteRecursively()
    }
}
