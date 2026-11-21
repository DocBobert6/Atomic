package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.56 — wiring test: the cover-art UI and integration points,
// pinned by parsing the real sources (the alpha.50/51 pattern —
// the composable wiring itself is not host-runnable, so the source
// is the contract). The runner copies the sources as .txt next to
// the compiled tests; if a source is nowhere to be found the test
// assumes away instead of failing on a missing file.
// SPDX-License-Identifier: GPL-3.0-or-later
class CoverArtWiringTest {

    private fun source(name: String): String {
        val candidates = listOf("$name.txt", "app/src/main/java/app/atomic/$name")
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file.readText()
        }
        assumeTrue("$name not found under any known path", false)
        error("unreachable")
    }

    @Test
    fun `import preserves the filename stem`() {
        val library = source("Library.kt")
        assertTrue(library.contains("preset.copy(mp2kHookAddress = mp2kHookAddress, sourceName = fileName, innerName = innerName)"))
        assertTrue(library.contains("sourceName = preset.sourceName"))
        assertTrue(library.contains("sourceName = fileName,"))
    }

    @Test
    fun `remove deletes both covers with the game`() {
        val library = source("Library.kt")
        assertTrue(library.contains("store.coverFile(entry.sha).delete()"))
        assertTrue(library.contains("store.customCoverFile(entry.sha).delete()"))
    }

    @Test
    fun `tile shows fetched art letterboxed and retries on the tile`() {
        val library = source("Library.kt")
        assertTrue(library.contains("contentScale = ContentScale.Fit"))
        assertTrue(library.contains("coverRepository.retryGame(entry.sha)"))
        assertTrue(library.contains("coverRepository.retryFailed()"))
        assertTrue(library.contains("coverArtStatusLine("))
        // The generated label stays as the placeholder: the art
        // area still renders the title block when no bitmap is ready.
        assertTrue(library.contains("\"GAME BOY ADVANCE\""))
        // The MP2K dot is untouched by the art change.
        assertTrue(library.contains("if (game.mp2kDetected)"))
    }

    @Test
    fun `tile decodes on demand and never retains bitmaps`() {
        val bitmaps = source("CoverBitmaps.kt")
        assertTrue(bitmaps.contains("object CoverBitmapCache"))
        assertTrue(bitmaps.contains("MAX_ENTRIES: Int = 8"))
        // Ready carries only the file — the tile decodes on demand.
        val coverArt = source("CoverArt.kt")
        assertTrue(coverArt.contains("data class Ready(val file: File) : CoverState"))
        val repository = source("CoverRepository.kt")
        assertTrue(repository.contains("publish(game.sha, CoverState.Ready(file))"))
    }

    @Test
    fun `settings has the cover art section after display`() {
        val settings = source("Settings.kt")
        assertTrue(settings.contains("SectionTitle(\"Cover art\")"))
        assertTrue(settings.contains("const val KEY_COVER_ART_ENABLED = \"cover_art_enabled\""))
        assertTrue(settings.contains("const val KEY_COVER_ART_MOBILE_DATA = \"cover_art_mobile_data\""))
        assertTrue(settings.contains("prefs.getBoolean(KEY_COVER_ART_ENABLED, true)"))
        assertTrue(settings.contains("prefs.getBoolean(KEY_COVER_ART_MOBILE_DATA, false)"))
        assertTrue(settings.contains("\"Refresh index\""))
        assertTrue(settings.contains("coverRepository.refreshIndex(manual = true)"))
        // The section sits after Display and before Audio.
        val displayAt = settings.indexOf("SectionTitle(\"Display\")")
        val coverAt = settings.indexOf("SectionTitle(\"Cover art\")")
        val audioAt = settings.indexOf("SectionTitle(\"Audio\")")
        assertTrue(displayAt >= 0 && coverAt > displayAt && audioAt > coverAt)
    }

    @Test
    fun `photo picker is registered in MainActivity onCreate`() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("ActivityResultContracts.GetContent()"))
        assertTrue(main.contains("pickCoverLauncher"))
        assertTrue(main.contains("coverRepository = CoverRepository("))
        assertTrue(main.contains("assets.open(\"art-index-gba.txt\")"))
        assertTrue(main.contains("coverRepository.close()"))
        // The repository is created once, app-scoped — never with
        // rememberLauncherForActivityResult inside the library.
        val library = source("Library.kt")
        assertTrue(!library.contains("rememberLauncherForActivityResult"))
    }

    @Test
    fun `repository fixes the audit defects instead of porting them`() {
        val repository = source("CoverRepository.kt")
        // Bundled index first: no 1.7 MB download to show the first tile.
        assertTrue(repository.contains("bundledIndex"))
        assertTrue(repository.contains("Thumbnails.normalizeIndex(bundledIndex)"))
        // Total cache cap with LRU eviction.
        assertTrue(repository.contains("enforceCacheCap()"))
        assertTrue(repository.contains("selectEvictions(entries, COVER_CACHE_CAP_BYTES)"))
        // Parallel, visible-first downloads.
        assertTrue(repository.contains("Semaphore(COVER_FETCH_CONCURRENCY)"))
        // No terminal persistence of failure reasons.
        assertTrue(!repository.contains("cover-attempts.properties"))
        assertTrue(repository.contains("cover-attempts.txt"))
    }

    @Test
    fun `manifest comment records the permissions as deliberate`() {
        val manifest = File("AndroidManifest.xml").takeIf { it.isFile }
            ?: File("app/src/main/AndroidManifest.xml")
        assumeTrue(manifest.isFile)
        val text = manifest.readText()
        assertTrue(text.contains("android.permission.INTERNET"))
        assertTrue(text.contains("android.permission.ACCESS_NETWORK_STATE"))
        assertTrue(text.contains("alpha.56"))
    }
}
