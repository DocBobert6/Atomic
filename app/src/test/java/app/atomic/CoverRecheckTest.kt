package app.atomic

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Alpha.60 — the cover re-checks: (fix 1) a re-import clears the
// attempt record, so the matcher runs again with the new stem;
// (fix 2) a manual Refresh re-checks NoMatch games even when the
// index has not changed. The repository runs here on the plain JVM
// (no Android imports): the HTTP layer is a fake, the decode is a
// fake (PNG magic only), and the index is the small bundled list
// passed in the constructor — the CoverFetchOnOpenTest pattern.
// SPDX-License-Identifier: GPL-3.0-or-later
class CoverRecheckTest {

    @get:Rule
    val temp = TemporaryFolder()

    companion object {
        private val TINY_PNG: ByteArray = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )
        private val BUNDLED = listOf("Tetris (World).png", "Dr. Mario (World).png")
        // The stub index SHA, returned by the fake top tree on
        // every refresh: the second manual refresh sees the same
        // SHA, which is the unchanged-index branch under test.
        private val INDEX_SHA = "a".repeat(40)
        private val TOP_JSON =
            """{"tree":[{"path":"Named_Boxarts","type":"tree","sha":"$INDEX_SHA"}]}"""
        private val SUBTREE_JSON =
            """{"tree":[{"path":"Tetris (World).png","type":"blob"},{"path":"Dr. Mario (World).png","type":"blob"}]}"""
    }

    private fun game(sha: String, title: String, stem: String) =
        CoverGame(sha = sha, stem = stem, headerTitle = title)

    private fun repo(
        httpGet: suspend (String, Int) -> HttpFetchResult,
    ) = CoverRepository(
        root = temp.root,
        bundledIndex = BUNDLED,
        bundledIndexDate = "2026-11-19",
        httpGet = httpGet,
        indexBudgetMs = 5_000,
        artBudgetMs = 5_000,
        decode = { bytes -> isPngOrJpeg(bytes) },
        reencodePng512 = { bytes -> if (isPngOrJpeg(bytes)) bytes else null },
    )

    /** Session 1: establish Ready / Failed / NoMatch on disk. */
    private fun seedLibrary(
        httpGet: suspend (String, Int) -> HttpFetchResult,
        games: List<CoverGame>,
    ) = runBlocking {
        val first = repo(httpGet)
        first.setGames(games)
        first.setGate(CoverArtGate.OPEN)
        assertTrue(first.awaitIdle())
        assertTrue(first.covers.value["g1"] is CoverState.Ready)
        assertTrue(first.covers.value["g2"] is CoverState.Failed)
        assertTrue(first.covers.value["g3"] is CoverState.NoMatch)
        first.close()
    }

    private fun games() = listOf(
        game("g1", "TETRIS", "Tetris (World)"),
        game("g2", "DR MARIO", "Dr. Mario (World)"),
        game("g3", "METROID", "Metroid"),
    )

    /** The art fake (CoverFetchOnOpenTest) plus the index fake:
     *  the top tree always reports the same subtree SHA, and the
     *  subtree always lists the same two boxarts. */
    private fun indexHttp(): suspend (String, Int) -> HttpFetchResult = { url, _ ->
        when {
            url == Thumbnails.topTreeUrl() -> HttpFetchResult.success(TOP_JSON.encodeToByteArray())
            url == Thumbnails.subtreeUrl(INDEX_SHA) -> HttpFetchResult.success(SUBTREE_JSON.encodeToByteArray())
            url.contains("Dr.%20Mario") -> HttpFetchResult.httpFailure(404)
            else -> HttpFetchResult.success(TINY_PNG)
        }
    }

    @Test
    fun `clearAttempt re-queues NoMatch and Failed and leaves Ready alone`() = runBlocking {
        val httpGet = indexHttp()
        val library = games()
        seedLibrary(httpGet, library)
        val second = repo(httpGet)
        second.setGames(library)
        second.setGate(CoverArtGate.OPEN)
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g1"] is CoverState.Ready)
        assertTrue(second.covers.value["g2"] is CoverState.Failed)
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        // A re-import clears the attempt record: NoMatch and
        // Failed re-queue as Missing; Ready is untouched (its
        // file is on disk).
        second.clearAttempt("g3")
        assertTrue(second.covers.value["g3"] is CoverState.Missing)
        second.clearAttempt("g2")
        assertTrue(second.covers.value["g2"] is CoverState.Missing)
        second.clearAttempt("g1")
        assertTrue(second.covers.value["g1"] is CoverState.Ready)
        // The record is gone from disk, not just from the live
        // map: a fresh open classifies the cleared games Missing
        // (a publish-only clear would leave them NoMatch/Failed
        // here, from the old record).
        second.close()
        val third = repo(httpGet)
        third.setGames(library)
        assertTrue(third.covers.value["g3"] is CoverState.Missing)
        assertTrue(third.covers.value["g2"] is CoverState.Missing)
        assertTrue(third.covers.value["g1"] is CoverState.Ready)
        // The next setGames — the library refresh after a
        // re-import — carries the new stem, and the matcher runs
        // with it: g3's new stem matches Tetris, so it is Ready;
        // g2's art 404s, so it is Failed again. The new stem lands
        // BEFORE the gate opens: opening the gate starts the
        // pipeline, and it must see the new stem, not the old one.
        third.setGames(library.map { entry ->
            if (entry.sha == "g3") game("g3", "METROID", "Tetris (World)") else entry
        })
        third.setGate(CoverArtGate.OPEN)
        assertTrue(third.awaitIdle())
        assertTrue(third.covers.value["g3"] is CoverState.Ready)
        assertTrue(third.covers.value["g2"] is CoverState.Failed)
        assertTrue(third.covers.value["g1"] is CoverState.Ready)
        third.close()
    }

    @Test
    fun `manual refresh with unchanged index re-checks NoMatch games`() = runBlocking {
        val httpGet = indexHttp()
        val library = games()
        seedLibrary(httpGet, library)
        val second = repo(httpGet)
        second.setGames(library)
        second.setGate(CoverArtGate.OPEN)
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        // First manual refresh: the index SHA differs from
        // "bundled", so the changed path runs and loads the
        // 2-entry index. g3 re-queues, finds nothing, and is
        // NoMatch again.
        second.refreshIndex(manual = true)
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        // Second manual refresh: the same SHA — the unchanged
        // branch. A manual Refresh is the user asking for a
        // re-check: g3 re-queues (its record clears) and the
        // detail says so. Pre-fix the detail read "up to date
        // (2 entries)" with no re-check.
        second.refreshIndex(manual = true)
        assertEquals(
            "up to date (2 entries) — re-checked 1 game",
            second.indexInfo.value?.lastRefreshDetail,
        )
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        second.close()
    }

    @Test
    fun `manual refresh re-check wording is plural for several games`() = runBlocking {
        val httpGet = indexHttp()
        val library = listOf(
            game("g1", "TETRIS", "Tetris (World)"),
            game("g2", "DR MARIO", "Dr. Mario (World)"),
            game("g3", "METROID", "Metroid"),
            game("g4", "ZELDA MINISH", "Zelda Minish"),
        )
        seedLibrary(httpGet, library)
        val second = repo(httpGet)
        second.setGames(library)
        second.setGate(CoverArtGate.OPEN)
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        assertTrue(second.covers.value["g4"] is CoverState.NoMatch)
        second.refreshIndex(manual = true)
        assertTrue(second.awaitIdle())
        second.refreshIndex(manual = true)
        assertEquals(
            "up to date (2 entries) — re-checked 2 games",
            second.indexInfo.value?.lastRefreshDetail,
        )
        assertTrue(second.awaitIdle())
        assertTrue(second.covers.value["g3"] is CoverState.NoMatch)
        assertTrue(second.covers.value["g4"] is CoverState.NoMatch)
        second.close()
    }
}
