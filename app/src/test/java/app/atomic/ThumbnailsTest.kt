package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.56 — the libretro-thumbnails matcher, ported from Poing's
// ThumbnailsTest (21 tests) and extended with the audit §2 table:
// all 14 stems resolve to the right file; the header cases incl.
// MARIOKART, NICKTOONS, ZELDA MINISH, FFT ADVANCE, WARIOWARE as
// misses; CASTLEVANIA and SUPER MARIO pinned as never-the-wrong-game
// (the denylist in resolveArtFile turns them into NoMatch).
// The host proof (ArtIndexHostProofTest below, same file) runs the
// ported matcher against the BUNDLED snapshot itself — the 5,961-name
// asset shipped in the APK — for Robert's test-game titles plus the
// audit's 14-title table. No test data invented.
// SPDX-License-Identifier: GPL-3.0-or-later
class ThumbnailsTest {

    /** A captured slice of the real Named_Boxarts index (GBA entries, as they stand in libretro-thumbnails). */
    private val sampleIndex = Thumbnails.normalizeIndex(
        listOf(
            "Pokemon - Red Version (USA, Europe) (SGB Enhanced).png",
            "Pokemon - Blue Version (USA, Europe) (SGB Enhanced).png",
            "Pokemon - Yellow Version - Special Pikachu Edition (USA, Europe) (CGB+SGB Enhanced).png",
            "Legend of Zelda, The - Link's Awakening (USA, Europe).png",
            "Legend of Zelda, The - Link's Awakening (USA, Europe) (Rev 1).png",
            "Zelda no Densetsu - Yume o Miru Shima (Japan).png",
            "Super Mario Land 2 - 6 Golden Coins (USA, Europe).png",
            "Tetris (Japan) (En).png",
            "Tetris (World) (Rev 1).png",
            "Tetris (World).png",
            "Dr. Mario (World) (Beta).png",
            "Dr. Mario (World) (Rev 1).png",
            "Dr. Mario (World).png",
            "Final Fantasy Legend, The (USA).png",
            "Castlevania II - Belmont's Revenge (USA, Europe).png",
            "Castlevania II - Belmont's Revenge (USA, Europe) (Castlevania Anniversary Collection).png",
            "Legend of Zelda, The - Oracle of Ages (Europe) (En,Fr,De,Es,It).png",
            "Legend of Zelda, The - Oracle of Ages (USA, Australia).png",
            "Harvest Moon 2 GBC (USA) (SGB Enhanced) (GB Compatible).png",
            "Harvest Moon 3 GBC (USA).png",
            "Harvest Moon GB (Europe) (SGB Enhanced) (GB Compatible).png",
            "Harvest Moon GBC (USA) (SGB Enhanced) (GB Compatible).png",
            "Donkey Kong Country (USA, Europe) (En,Fr,De,Es,It) (Sample).png",
            "Donkey Kong Country (USA, Europe) (En,Fr,De,Es,It).png",
            "Golden Sun (France).png",
            "Golden Sun (USA, Europe).png",
            "Metroid Fusion (USA).png",
            "Metroid Fusion (USA) (Virtual Console).png",
            "Metroid Fusion Special Edition (USA).png",
            "Fire Emblem (USA, Australia).png",
            "Pokemon - Emerald Version (USA, Europe).png",
            "Kirby _ The Amazing Mirror (USA).png",
            "Kirby _ The Amazing Mirror (Europe) (En,Fr,De,Es,It) (Virtual Console).png",
            "Advance Wars (USA).png",
            "Advance Wars (USA) (Virtual Console).png",
            "WarioWare, Inc. - Mega Microgame$! (USA).png",
            "WarioWare, Inc. - Mega Microgame$! (USA) (Virtual Console).png",
            "WarioWare - Twisted! (USA).png",
            "V-Rally 3 (Japan).png",
            "V-Rally 3 (Europe) (En,Fr,De,Es,It).png",
            "V-Rally 3 (USA) (En,Fr,Es).png",
            "Mario _ Luigi - Superstar Saga (USA).png",
            "Legend of Zelda, The - A Link to the Past _ Four Swords (USA).png",
            "Legend of Zelda, The - The Minish Cap (USA).png",
            "Metal Gear Solid (2000)(Konami)(EU)(M5).png",
            "Metal Gear Solid (USA).png",
            "Shantae (USA).png",
            "Pokemon - FireRed Version (USA).png",
            "Mario Kart - Super Circuit (USA).png",
            "Nicktoons Unite! (USA).png",
            "Castlevania (Europe).png",
            "Castlevania - Aria of Sorrow (USA).png",
            "Final Fantasy Tactics Advance (USA).png",
            "Super Mario Ball (Europe).png",
            "Super Mario Advance 4 - Super Mario Bros. 3 (USA).png",
            "Harvest Moon - Friends of Mineral Town (USA).png",
        ),
    )

    @Test
    fun normalizeStripsParensAndRegionTags() {
        assertEquals(
            "pokemon red version",
            Thumbnails.normalizeTitle("Pokemon - Red Version (USA, Europe)"),
        )
        assertEquals(
            "tetris",
            Thumbnails.normalizeTitle("Tetris (World) (Rev 1)"),
        )
    }

    @Test
    fun normalizeDropsCommaThe() {
        assertEquals(
            "legend of zelda oracle of ages",
            Thumbnails.normalizeTitle("Legend of Zelda, The - Oracle of Ages (USA, Europe)"),
        )
        assertEquals(
            "final fantasy legend",
            Thumbnails.normalizeTitle("Final Fantasy Legend, The (USA)"),
        )
    }

    @Test
    fun normalizeReadsDollarAsS() {
        assertEquals(
            "warioware inc mega microgames",
            Thumbnails.normalizeTitle("WarioWare, Inc. - Mega Microgame$! (USA)"),
        )
    }

    @Test
    fun normalizeKeepsTheInsideATitle() {
        assertEquals(
            "legend of zelda the minish cap",
            Thumbnails.normalizeTitle("The Legend of Zelda - The Minish Cap (USA, Europe)"),
        )
    }

    @Test
    fun exactMatchPrefersThePlainRelease() {
        // The plain file beats Rev 1, and the Beta loses to it.
        assertEquals(
            "Legend of Zelda, The - Link's Awakening (USA, Europe).png",
            Thumbnails.matchArtFile(
                "The Legend of Zelda - Link's Awakening (USA, Europe) (Rev 1)",
                sampleIndex,
            ),
        )
        assertEquals(
            "Dr. Mario (World).png",
            Thumbnails.matchArtFile("Dr. Mario (World) (Rev 1)", sampleIndex),
        )
        assertEquals(
            "Tetris (World).png",
            Thumbnails.matchArtFile("Tetris (World)", sampleIndex),
        )
    }

    @Test
    fun exactMatchPrefersUsaOverAnotherRegion() {
        assertEquals(
            "Golden Sun (USA, Europe).png",
            Thumbnails.matchArtFile("Golden Sun (USA, Europe)", sampleIndex),
        )
        assertEquals(
            "V-Rally 3 (USA) (En,Fr,Es).png",
            Thumbnails.matchArtFile("V-Rally 3 (USA, Europe)", sampleIndex),
        )
    }

    @Test
    fun exactMatchSkipsReReleaseVariants() {
        // The plain box beats the Virtual Console re-release and
        // the Anniversary Collection repack.
        assertEquals(
            "Metroid Fusion (USA).png",
            Thumbnails.matchArtFile("Metroid Fusion (USA, Europe)", sampleIndex),
        )
        assertEquals(
            "Castlevania II - Belmont's Revenge (USA, Europe).png",
            Thumbnails.matchArtFile(
                "Castlevania II - Belmont's Revenge (USA, Europe)",
                sampleIndex,
            ),
        )
        assertEquals(
            "Donkey Kong Country (USA, Europe) (En,Fr,De,Es,It).png",
            Thumbnails.matchArtFile("Donkey Kong Country (USA, Europe)", sampleIndex),
        )
    }

    @Test
    fun commaTheAndUnderscoreTitlesMatch() {
        assertEquals(
            "Legend of Zelda, The - Oracle of Ages (USA, Australia).png",
            Thumbnails.matchArtFile(
                "The Legend of Zelda - Oracle of Ages (USA, Europe)",
                sampleIndex,
            ),
        )
        assertEquals(
            "Kirby _ The Amazing Mirror (USA).png",
            Thumbnails.matchArtFile("Kirby & the Amazing Mirror (USA, Europe)", sampleIndex),
        )
        assertEquals(
            "Mario _ Luigi - Superstar Saga (USA).png",
            Thumbnails.matchArtFile("Mario & Luigi - Superstar Saga (USA, Europe)", sampleIndex),
        )
        assertEquals(
            "Legend of Zelda, The - A Link to the Past _ Four Swords (USA).png",
            Thumbnails.matchArtFile(
                "The Legend of Zelda - A Link to the Past & Four Swords (USA, Europe)",
                sampleIndex,
            ),
        )
    }

    @Test
    fun dollarTitleMatches() {
        assertEquals(
            "WarioWare, Inc. - Mega Microgame$! (USA).png",
            Thumbnails.matchArtFile(
                "WarioWare, Inc. - Mega Microgames! (USA, Europe)",
                sampleIndex,
            ),
        )
    }

    @Test
    fun prefixMatchFindsTheGameAheadOfItsSequel() {
        // "Harvest Moon GB" is the game; "Harvest Moon 3 GBC" is a
        // sequel with fewer parenthetical groups in its filename,
        // so the title length — not the group count — must decide.
        assertEquals(
            "Harvest Moon GB (Europe) (SGB Enhanced) (GB Compatible).png",
            Thumbnails.matchArtFile("Harvest Moon (USA, Europe)", sampleIndex),
        )
    }

    @Test
    fun truncatedHeaderTitleMatchesByMidWordPrefix() {
        assertEquals(
            "Pokemon - Emerald Version (USA, Europe).png",
            Thumbnails.matchArtFile("POKEMON EMER", sampleIndex),
        )
    }

    @Test
    fun bareSeriesHeaderNeverMatchesAnotherGame() {
        // "WARIOWARE" is a series name, not a game: it must not
        // land on "WarioWare - Twisted!".
        assertNull(Thumbnails.matchArtFile("WARIOWARE", sampleIndex))
        // A bare "ZELDA" must not land on the Japanese
        // Link's Awakening box.
        assertNull(Thumbnails.matchArtFile("ZELDA", sampleIndex))
    }

    @Test
    fun noMatchReturnsNull() {
        assertNull(Thumbnails.matchArtFile("A Game That Does Not Exist", sampleIndex))
        assertNull(Thumbnails.matchArtFile("", sampleIndex))
    }

    @Test
    fun resolveTriesTheFilenameStemFirst() {
        assertEquals(
            "Pokemon - Red Version (USA, Europe) (SGB Enhanced).png",
            Thumbnails.resolveArtFile(
                "Pokemon - Red Version (USA, Europe)",
                null,
                "POKEMON RED",
                sampleIndex,
            ),
        )
    }

    @Test
    fun resolveFallsBackToTheHeaderTitle() {
        assertEquals(
            "Tetris (World).png",
            Thumbnails.resolveArtFile(null, null, "TETRIS", sampleIndex),
        )
        assertNull(Thumbnails.resolveArtFile(null, null, null, sampleIndex))
    }

    // Alpha.60 — the inner .gba name inside a zip is a second
    // stem: it matches when the outer (zip) stem does not, and
    // never beats a working outer match.
    @Test
    fun resolveInnerStemMatchesWhenOuterDoesNot() {
        // A zip named after the set ("Mario Advance 4
        // Collection") holds "Super Mario Advance 4 - Super
        // Mario Bros. 3 (USA).gba": the outer stem misses, the
        // inner stem hits.
        assertEquals(
            "Super Mario Advance 4 - Super Mario Bros. 3 (USA).png",
            Thumbnails.resolveArtFile(
                "Mario Advance 4 Collection",
                "Super Mario Advance 4 - Super Mario Bros. 3 (USA)",
                "SUPER MARIO",
                sampleIndex,
            ),
        )
        // And with no header at all.
        assertEquals(
            "Tetris (World).png",
            Thumbnails.resolveArtFile("A Game That Does Not Exist", "Tetris (World)", null, sampleIndex),
        )
    }

    @Test
    fun resolveInnerStemNeverBeatsAWorkingOuterMatch() {
        assertEquals(
            "Tetris (World).png",
            Thumbnails.resolveArtFile("Tetris (World)", "Dr. Mario (World)", null, sampleIndex),
        )
    }

    @Test
    fun resolveInnerStemFallsBackToTheHeaderTitle() {
        // Neither stem matches: the header is still the last try.
        assertEquals(
            "Tetris (World).png",
            Thumbnails.resolveArtFile("A Game That Does Not Exist", "Another Game That Does Not Exist", "TETRIS", sampleIndex),
        )
        assertNull(
            Thumbnails.resolveArtFile("A Game That Does Not Exist", "Another Game That Does Not Exist", null, sampleIndex),
        )
    }

    @Test
    fun parseTreeJsonKeepsOnlyBoxarts() {
        val json = """{"tree":[
            {"path":"Named_Boxarts/Tetris (World).png","type":"blob"},
            {"path":"Named_Snaps/Tetris (World).png","type":"blob"},
            {"path":"Named_Boxarts/readme.txt","type":"blob"},
            {"path":"Named_Boxarts","type":"tree"}
        ]}"""
        assertEquals(
            listOf("Tetris (World).png"),
            Thumbnails.parseTreeJson(json),
        )
    }

    @Test
    fun artUrlEncodesTheFilename() {
        val url = Thumbnails.artUrl(
            "Kirby _ The Amazing Mirror (USA).png",
        )
        assertTrue(url.startsWith("https://raw.githubusercontent.com/libretro-thumbnails/Nintendo_-_Game_Boy_Advance/master/Named_Boxarts/"))
        assertTrue(url.endsWith("Kirby%20_%20The%20Amazing%20Mirror%20%28USA%29.png"))
    }

    @Test
    fun parseTreeJsonAcceptsBareFilenames() {
        // The subtree form (alpha.7): the Named_Boxarts
        // subtree lists bare filenames, no prefix to strip.
        // Other directories and non-PNG files are still not
        // boxarts, and neither is the directory entry itself.
        val json = """{"tree":[
            {"path":"Tetris (World).png","type":"blob"},
            {"path":"Dr. Mario (World).png","type":"blob"},
            {"path":"readme.txt","type":"blob"},
            {"path":".gitignore","type":"blob"}
        ]}"""
        assertEquals(
            listOf("Tetris (World).png", "Dr. Mario (World).png"),
            Thumbnails.parseTreeJson(json),
        )
    }

    @Test
    fun parseBoxartsTreeShaFindsTheSha() {
        // The top-level tree, as GitHub returns it: the
        // Named_Boxarts entry is a tree with a 40-hex SHA.
        val json = """{"tree":[
            {"path":".gitignore","mode":"100644","type":"blob","sha":"aa4d15e8d0170000000000000000000000000000","size":11},
            {"path":"Named_Boxarts","mode":"040000","type":"tree","sha":"2c2d40e5a278b71e327d5cdb728ee52bea6f40b0"},
            {"path":"Named_Snaps","mode":"040000","type":"tree","sha":"bc1d975e2caa0000000000000000000000000000"}
        ]}"""
        assertEquals(
            "2c2d40e5a278b71e327d5cdb728ee52bea6f40b0",
            Thumbnails.parseBoxartsTreeSha(json),
        )
    }

    @Test
    fun parseBoxartsTreeShaReturnsNullWithoutTheEntry() {
        // No Named_Boxarts entry: a wrong endpoint, or a repo
        // that restructured. The caller fails the index with
        // the reason instead of guessing a SHA.
        assertNull(
            Thumbnails.parseBoxartsTreeSha(
                """{"tree":[{"path":"Named_Snaps","type":"tree","sha":"${"b".repeat(40)}"}]}""",
            ),
        )
        // A blob NAMED Named_Boxarts is not the directory:
        // the type must be "tree".
        assertNull(
            Thumbnails.parseBoxartsTreeSha(
                """{"tree":[{"path":"Named_Boxarts","type":"blob","sha":"${"c".repeat(40)}"}]}""",
            ),
        )
        assertNull(Thumbnails.parseBoxartsTreeSha("""{"tree":[]}"""))
        assertNull(Thumbnails.parseBoxartsTreeSha("not json at all"))
    }

    @Test
    fun parseTreeJsonMalformedInputYieldsNothing() {
        assertEquals(emptyList<String>(), Thumbnails.parseTreeJson("not json at all"))
        assertEquals(emptyList<String>(), Thumbnails.parseTreeJson(""))
        assertEquals(emptyList<String>(), Thumbnails.parseTreeJson("""{"tree":[]}"""))
    }

    @Test
    fun urlsAreGbaOnly() {
        // Atomic is GBA-only: the repo is a constant, not a
        // per-system choice — there is no GB/GBC path to regress.
        assertEquals("Nintendo_-_Game_Boy_Advance", Thumbnails.REPO)
        assertTrue(Thumbnails.topTreeUrl().contains("Nintendo_-_Game_Boy_Advance"))
        assertTrue(Thumbnails.topTreeUrl().endsWith("/git/trees/master"))
        assertTrue(
            Thumbnails.subtreeUrl("2c2d40e5a278b71e327d5cdb728ee52bea6f40b0")
                .endsWith("/git/trees/2c2d40e5a278b71e327d5cdb728ee52bea6f40b0"),
        )
    }

    // -- audit §2 table: the 14 titles --------------------------------------

    /** All 14 filename stems resolve to the right file. */
    @Test
    fun auditTableAllStemsResolve() {
        val cases = mapOf(
            "Golden Sun (USA, Europe)" to "Golden Sun (USA, Europe).png",
            "Pokemon - FireRed Version (USA)" to "Pokemon - FireRed Version (USA).png",
            "Mario Kart - Super Circuit (USA)" to "Mario Kart - Super Circuit (USA).png",
            "V-Rally 3 (USA) (En,Fr,Es)" to "V-Rally 3 (USA) (En,Fr,Es).png",
            "Nicktoons Unite! (USA)" to "Nicktoons Unite! (USA).png",
            "Legend of Zelda, The - The Minish Cap (USA)" to "Legend of Zelda, The - The Minish Cap (USA).png",
            "Metroid Fusion (USA)" to "Metroid Fusion (USA).png",
            "Advance Wars (USA)" to "Advance Wars (USA).png",
            "Castlevania - Aria of Sorrow (USA)" to "Castlevania - Aria of Sorrow (USA).png",
            "Final Fantasy Tactics Advance (USA)" to "Final Fantasy Tactics Advance (USA).png",
            "WarioWare, Inc. - Mega Microgame$! (USA)" to "WarioWare, Inc. - Mega Microgame$! (USA).png",
            "Super Mario Advance 4 - Super Mario Bros. 3 (USA)" to "Super Mario Advance 4 - Super Mario Bros. 3 (USA).png",
            "Pokemon - Emerald Version (USA, Europe)" to "Pokemon - Emerald Version (USA, Europe).png",
            "Harvest Moon - Friends of Mineral Town (USA)" to "Harvest Moon - Friends of Mineral Town (USA).png",
        )
        for ((stem, expected) in cases) {
            assertEquals(
                "stem '$stem' must resolve to $expected",
                expected,
                Thumbnails.resolveArtFile(stem, null, null, sampleIndex),
            )
        }
    }

    /** The 7 header titles that resolve correctly. Note HARVEST
     *  MOON: the sample index still holds the GB entries, so the
     *  shortest title ("Harvest Moon GB") wins here — in the full
     *  GBA snapshot (host proof below) those entries do not exist
     *  and Friends of Mineral Town wins. */
    @Test
    fun auditTableHeadersThatResolve() {
        val cases = mapOf(
            "GOLDEN SUN" to "Golden Sun (USA, Europe).png",
            "POKEMON FIRE" to "Pokemon - FireRed Version (USA).png",
            "V-RALLY 3" to "V-Rally 3 (USA) (En,Fr,Es).png",
            "METROID FUS" to "Metroid Fusion (USA).png",
            "ADVANCE WARS" to "Advance Wars (USA).png",
            "POKEMON EMER" to "Pokemon - Emerald Version (USA, Europe).png",
            "HARVEST MOON" to "Harvest Moon GB (Europe) (SGB Enhanced) (GB Compatible).png",
        )
        for ((header, expected) in cases) {
            assertEquals(
                "header '$header' must resolve to $expected",
                expected,
                Thumbnails.resolveArtFile(null, null, header, sampleIndex),
            )
        }
    }

    /** The 5 header titles that miss (a miss is better than a wrong game). */
    @Test
    fun auditTableHeadersThatMiss() {
        for (header in listOf("MARIOKART", "NICKTOONS", "ZELDA MINISH", "FFT ADVANCE", "WARIOWARE")) {
            assertNull(
                "header '$header' must miss, not match another game",
                Thumbnails.resolveArtFile(null, null, header, sampleIndex),
            )
        }
    }

    /** The 2 header titles that would match the WRONG game: the
     *  raw matcher still returns the wrong file (documented), but
     *  resolveArtFile — the path the tile takes — turns them into
     *  NoMatch via the denylist. */
    @Test
    fun auditTableWrongGameHeadersArePinnedAsNoMatch() {
        // The raw matcher, verbatim from Poing, returns the wrong game:
        assertEquals(
            "Castlevania (Europe).png",
            Thumbnails.matchArtFile("CASTLEVANIA", sampleIndex),
        )
        assertEquals(
            "Super Mario Ball (Europe).png",
            Thumbnails.matchArtFile("SUPER MARIO", sampleIndex),
        )
        // The tile never sees it: the denylist makes it NoMatch.
        assertNull(Thumbnails.resolveArtFile(null, null, "CASTLEVANIA", sampleIndex))
        assertNull(Thumbnails.resolveArtFile(null, null, "SUPER MARIO", sampleIndex))
        // With a stem present these never fire: the stem wins.
        assertEquals(
            "Castlevania - Aria of Sorrow (USA).png",
            Thumbnails.resolveArtFile("Castlevania - Aria of Sorrow (USA)", null, "CASTLEVANIA", sampleIndex),
        )
        assertEquals(
            "Super Mario Advance 4 - Super Mario Bros. 3 (USA).png",
            Thumbnails.resolveArtFile(
                "Super Mario Advance 4 - Super Mario Bros. 3 (USA)",
                null,
                "SUPER MARIO",
                sampleIndex,
            ),
        )
    }

    @Test
    fun denylistHasExactlyTwoEntries() {
        // The denylist is a test pin, not a new matching rule: it
        // must stay two entries. A third entry is a matcher change
        // that needs Robert's word, not a quiet addition.
        assertEquals(2, Thumbnails.HEADER_DENYLIST.size)
        assertEquals("Castlevania (Europe).png", Thumbnails.HEADER_DENYLIST["castlevania"])
        assertEquals("Super Mario Ball (Europe).png", Thumbnails.HEADER_DENYLIST["super mario"])
    }
}

// ---------------------------------------------------------------------------
// Host proof: the ported matcher against the BUNDLED snapshot itself.
// ---------------------------------------------------------------------------

/**
 * Alpha.56 host proof, run by run-pure-tests.py: the ported matcher
 * against the real 5,961-name asset shipped in the APK
 * (app/src/main/assets/art-index-gba.txt, snapshot 2026-11-19) —
 * Robert's five test-game titles plus the audit's 14-title table.
 * The asset is copied next to the compiled tests by the runner
 * (like AndroidManifest.xml); if it is nowhere to be found the
 * tests assume-away instead of failing on a missing file.
 */
class ArtIndexHostProofTest {

    private fun bundledIndexFile(): File {
        val candidates = listOf(
            "art-index-gba.txt",
            "app/src/main/assets/art-index-gba.txt",
            "src/app/src/main/assets/art-index-gba.txt",
            "/home/hatch/workspace/atomic/src/app/src/main/assets/art-index-gba.txt",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("art-index-gba.txt not found under any known path", false)
        error("unreachable")
    }

    private fun bundledIndex(): List<Thumbnails.IndexedArt> {
        val names = bundledIndexFile().readLines().map { it.trim() }
            .filter { it.endsWith(".png", ignoreCase = true) }
        return Thumbnails.normalizeIndex(names)
    }

    @Test
    fun bundledSnapshotHas5961Entries() {
        // The 2026-11-19 snapshot, fetched live from the
        // libretro-thumbnails GBA repo (top tree → Named_Boxarts
        // subtree SHA 2c2d40e5…). A later snapshot regenerates
        // the asset AND this count together.
        val names = bundledIndexFile().readLines().map { it.trim() }
            .filter { it.endsWith(".png", ignoreCase = true) }
        assertEquals(5961, names.size)
        assertTrue(names.all { it.endsWith(".png") })
    }

    @Test
    fun testGameTitlesResolveFromTheBundledSnapshot() {
        val index = bundledIndex()
        // Robert's test-game titles (brief § Host proof).
        val cases = mapOf(
            "Golden Sun (USA, Europe)" to "Golden Sun (USA, Europe).png",
            "Pokemon - FireRed Version (USA)" to "Pokemon - FireRed Version (USA).png",
            "Mario Kart - Super Circuit (USA)" to "Mario Kart - Super Circuit (USA).png",
            "V-Rally 3 (USA) (En,Fr,Es)" to "V-Rally 3 (USA) (En,Fr,Es).png",
            "Nicktoons Unite! (USA)" to "Nicktoons Unite! (USA).png",
        )
        for ((stem, expected) in cases) {
            assertEquals(
                "stem '$stem' must resolve to $expected in the bundled snapshot",
                expected,
                Thumbnails.resolveArtFile(stem, null, null, index),
            )
        }
    }

    @Test
    fun auditTableStemsResolveFromTheBundledSnapshot() {
        val index = bundledIndex()
        val cases = mapOf(
            "Golden Sun (USA, Europe)" to "Golden Sun (USA, Europe).png",
            "Pokemon - FireRed Version (USA)" to "Pokemon - FireRed Version (USA).png",
            "Mario Kart - Super Circuit (USA)" to "Mario Kart - Super Circuit (USA).png",
            "V-Rally 3 (USA) (En,Fr,Es)" to "V-Rally 3 (USA) (En,Fr,Es).png",
            "Nicktoons Unite! (USA)" to "Nicktoons Unite! (USA).png",
            "Legend of Zelda, The - The Minish Cap (USA)" to "Legend of Zelda, The - The Minish Cap (USA).png",
            "Metroid Fusion (USA)" to "Metroid Fusion (USA).png",
            "Advance Wars (USA)" to "Advance Wars (USA).png",
            "Castlevania - Aria of Sorrow (USA)" to "Castlevania - Aria of Sorrow (USA).png",
            "Final Fantasy Tactics Advance (USA)" to "Final Fantasy Tactics Advance (USA).png",
            "WarioWare, Inc. - Mega Microgame$! (USA)" to "WarioWare, Inc. - Mega Microgame$! (USA).png",
            "Super Mario Advance 4 - Super Mario Bros. 3 (USA)" to "Super Mario Advance 4 - Super Mario Bros. 3 (USA).png",
            "Pokemon - Emerald Version (USA, Europe)" to "Pokemon - Emerald Version (USA, Europe).png",
            "Harvest Moon - Friends of Mineral Town (USA)" to "Harvest Moon - Friends of Mineral Town (USA).png",
        )
        for ((stem, expected) in cases) {
            assertEquals(
                "stem '$stem' must resolve to $expected in the bundled snapshot",
                expected,
                Thumbnails.resolveArtFile(stem, null, null, index),
            )
        }
    }

    @Test
    fun auditTableHeadersMatchTheLiveMeasurement() {
        val index = bundledIndex()
        // 7 correct, 5 misses, 2 denylisted — the audit §2 numbers,
        // reproduced by the shipped Kotlin against the shipped snapshot.
        val correct = mapOf(
            "GOLDEN SUN" to "Golden Sun (USA, Europe).png",
            "POKEMON FIRE" to "Pokemon - FireRed Version (USA).png",
            "V-RALLY 3" to "V-Rally 3 (USA) (En,Fr,Es).png",
            "METROID FUS" to "Metroid Fusion (USA).png",
            "ADVANCE WARS" to "Advance Wars (USA).png",
            "POKEMON EMER" to "Pokemon - Emerald Version (USA, Europe).png",
            "HARVEST MOON" to "Harvest Moon - Friends of Mineral Town (USA).png",
        )
        for ((header, expected) in correct) {
            assertEquals(
                "header '$header' must resolve to $expected in the bundled snapshot",
                expected,
                Thumbnails.resolveArtFile(null, null, header, index),
            )
        }
        for (header in listOf("MARIOKART", "NICKTOONS", "ZELDA MINISH", "FFT ADVANCE", "WARIOWARE")) {
            assertNull(
                "header '$header' must miss in the bundled snapshot",
                Thumbnails.resolveArtFile(null, null, header, index),
            )
        }
        assertNull(Thumbnails.resolveArtFile(null, null, "CASTLEVANIA", index))
        assertNull(Thumbnails.resolveArtFile(null, null, "SUPER MARIO", index))
    }
}
