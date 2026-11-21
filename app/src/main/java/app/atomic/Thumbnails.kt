package app.atomic

// Atomic — cover art matcher (alpha.56): port of Poing's Thumbnails.kt,
// GBA-only. Atomic is GBA-only, so there is no GB/GBC path and no
// GameSystem parameter anywhere: the repo is always
// Nintendo_-_Game_Boy_Advance.
//
// Ported verbatim: normalization, match steps (exact → word-boundary
// prefix → bare prefix → reverse prefix → contiguous phrase), ranking
// (non-variant first, shortest normalized title, USA/World, fewest
// parenthetical groups, shortest filename), parseBoxartsTreeSha,
// parseTreeJson (both "Named_Boxarts/<name>.png" and bare
// "<name>.png"), artUrl encoding.
//
// The one deviation from Poing, and the only matcher deviation in
// this build: the two-title denylist in resolveArtFile. Measured
// against the live 5,961-name index (audit §2), header-only matching
// is 7/14 correct, 5 misses, 2 WRONG games — CASTLEVANIA
// exact-matches the NES-classic port instead of Aria of Sorrow, and
// SUPER MARIO prefix-matches Super Mario Ball instead of Super Mario
// Advance 4. A wrong cover on the tile is worse than a miss, so a
// header match that lands on one of those two pinned files is
// treated as NoMatch. The denylist fires only on the header path:
// with a filename stem present the stem wins and these never fire.
// Pinned by ThumbnailsTest; no new matcher rules beyond this.
//
// Pure Kotlin, no Android — unit-testable on the plain JVM.
// SPDX-License-Identifier: GPL-3.0-or-later

object Thumbnails {

    /** The only libretro-thumbnails repo Atomic reads. */
    const val REPO = "Nintendo_-_Game_Boy_Advance"

    /** One art filename with its match key, computed once per index load. */
    data class IndexedArt(val fileName: String, val normalized: String)

    /**
     * Step (a) of the two-step index load: the top-level tree,
     * NON-recursive (~1.7 KB). Its Named_Boxarts entry carries the
     * subtree SHA that step (b) fetches. The SHA is fetched fresh
     * on every index load, never hardcoded.
     */
    fun topTreeUrl(): String =
        "https://api.github.com/repos/libretro-thumbnails/$REPO/git/trees/master"

    /** Step (b): the Named_Boxarts subtree itself (GBA 5,961 entries). */
    fun subtreeUrl(sha: String): String =
        "https://api.github.com/repos/libretro-thumbnails/$REPO/git/trees/$sha"

    /** The download URL for one box-art filename. */
    fun artUrl(fileName: String): String {
        val encoded = java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        return "https://raw.githubusercontent.com/libretro-thumbnails/$REPO/master/Named_Boxarts/$encoded"
    }

    /**
     * The Named_Boxarts subtree SHA from a top-level tree
     * response: the entry whose path is exactly "Named_Boxarts"
     * and whose type is "tree". Null when the entry is absent —
     * the caller fails the index with the reason instead of
     * guessing a SHA. Pure, unit-testable.
     */
    fun parseBoxartsTreeSha(json: String): String? {
        val pathAt = Regex(""""path"\s*:\s*"Named_Boxarts"""").find(json) ?: return null
        // The entry is one flat object: path, mode, type, sha,
        // url. Slice to its closing brace so a later entry's
        // sha can never be mistaken for this one's.
        val end = json.indexOf('}', pathAt.range.first).takeIf { it >= 0 } ?: return null
        val entry = json.substring(pathAt.range.first, end)
        if (!Regex(""""type"\s*:\s*"tree"""").containsMatchIn(entry)) return null
        return Regex(""""sha"\s*:\s*"([0-9a-fA-F]{40})"""")
            .find(entry)?.groupValues?.get(1)
    }

    /**
     * The filenames under Named_Boxarts/ in a git-trees
     * response — in EITHER form: the whole-repo tree lists
     * "Named_Boxarts/<name>.png" (prefix stripped), and the
     * subtree lists bare "<name>.png" (kept as-is). Anything
     * else — other directories, non-PNG files, the directory
     * entry itself — is not a boxart.
     */
    fun parseTreeJson(json: String): List<String> {
        val pattern = Regex(""""path"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        return pattern.findAll(json).mapNotNull { m ->
            val path = m.groupValues[1]
                .replace("\\\"", "\"").replace("\\\\", "\\")
            when {
                path.startsWith("Named_Boxarts/") &&
                    path.endsWith(".png", ignoreCase = true) ->
                    path.removePrefix("Named_Boxarts/")
                !path.contains('/') && path.endsWith(".png", ignoreCase = true) -> path
                else -> null
            }
        }.toList()
    }

    /** The index with match keys, computed once per index load. */
    fun normalizeIndex(index: List<String>): List<IndexedArt> =
        index.mapNotNull { name ->
            val base = name.removeSuffix(".png")
            val norm = normalizeTitle(base)
            if (norm.isEmpty()) null else IndexedArt(name, norm)
        }

    /**
     * The box-art filename for a game, from the folder index, or
     * null when nothing in the index matches. The filename stems
     * are tried first (they are usually the full No-Intro name) —
     * the outer name, then the name inside the zip (alpha.60: a
     * zip named after the set still matches by the game inside
     * it) — then the ROM header title (abbreviated by the hardware).
     *
     * Denylist (the only deviation from Poing — see the file
     * header): a header-only match that lands on one of the two
     * pinned wrong games is NoMatch, not a cover. A stem match
     * never passes through the denylist.
     */
    fun resolveArtFile(
        fileNameStem: String?,
        innerStem: String?,
        headerTitle: String?,
        index: List<IndexedArt>,
    ): String? {
        fileNameStem?.let { matchArtFile(it, index)?.let { found -> return found } }
        innerStem?.let { matchArtFile(it, index)?.let { found -> return found } }
        headerTitle?.let { header ->
            matchArtFile(header, index)?.let { found ->
                if (HEADER_DENYLIST[normalizeTitle(header)] == found) return null
                return found
            }
        }
        return null
    }

    /**
     * Header titles whose match is a pinned wrong game: the
     * normalized header → the file the verbatim matcher would
     * wrongly return. resolveArtFile turns those into NoMatch.
     * Two entries, and no more — this is a test pin, not a new
     * matching rule.
     */
    val HEADER_DENYLIST: Map<String, String> = mapOf(
        "castlevania" to "Castlevania (Europe).png",
        "super mario" to "Super Mario Ball (Europe).png",
    )

    /** The box-art filename for one title, from the folder index, or null. */
    fun matchArtFile(title: String, index: List<IndexedArt>): String? {
        val want = normalizeTitle(title)
        if (want.isEmpty()) return null
        // 1. Exact title.
        rank(index.filter { it.normalized == want })?.let { return it.fileName }
        // 2. Title prefix ("Pokemon Red" -> "Pokemon Red Version").
        // A real title only (>= 2 words): a bare series name must
        // never prefix-match a different game in the series.
        if (want.split(' ').size >= 2) {
            rank(index.filter { it.normalized.startsWith("$want ") })?.let { return it.fileName }
        }
        // 3. Bare prefix (truncated header titles: "POKEMON EMER" ->
        // "Pokemon Emerald"). The art must continue the SAME word:
        // a new word after the match is a different game.
        rank(index.filter {
            it.normalized.startsWith(want) &&
                it.normalized.length > want.length &&
                it.normalized[want.length] != ' '
        })?.let { return it.fileName }
        // 4. Reverse prefix: the title starts with the art title.
        index.filter { want.startsWith("${it.normalized} ") }
            .maxByOrNull { it.normalized.length }?.let { return it.fileName }
        // 5. Contiguous phrase (both >= 2 words, so a bare "zelda"
        // or "kirby" header title never matches the wrong game).
        if (want.split(' ').size >= 2) {
            val phrase = " $want "
            index.filter {
                it.normalized.split(' ').size >= 2 &&
                    (want == it.normalized || want.startsWith("${it.normalized} ") ||
                        want.endsWith(" ${it.normalized}") || phrase.contains(" ${it.normalized} "))
            }.maxByOrNull { it.normalized.length }?.let { return it.fileName }
        }
        return null
    }

    /**
     * Best of the candidates, or null. The order is the lesson of
     * the 50-game measurement: normalized-title length first (the
     * game ahead of its sequel), then USA/World first, then the
     * fewest parenthetical groups (the plain release ahead of a
     * re-release), then the shortest filename.
     */
    private fun rank(candidates: List<IndexedArt>): IndexedArt? =
        candidates.sortedWith(
            compareBy(
                { isVariantFile(it.fileName) },
                { it.normalized.length },
                { regionScore(it.fileName) },
                { groupCount(it.fileName) },
                { it.fileName.length },
            ),
        ).firstOrNull()

    /**
     * A title ready for art matching: parenthetical/bracket groups
     * stripped (they are edition/region tags, never the title),
     * ", The" dropped, "$" read as "s" (a libretro quirk in one
     * title), lower-cased on words, leading "the" dropped, trailing
     * region/language/edition tags stripped.
     */
    private val COMMA_THE = Regex(",\\s*the\\b", RegexOption.IGNORE_CASE)
    private val PARENS = Regex("\\([^)]*\\)")
    private val BRACKETS = Regex("\\[[^\\]]*\\]")

    fun normalizeTitle(title: String): String {
        var s = title.replace('$', 's')
        s = s.replace(COMMA_THE, "")
        s = s.replace(PARENS, " ")
        s = s.replace(BRACKETS, " ")
        val words = s.lowercase()
            .map { c -> if (c.isLetterOrDigit()) c else ' ' }
            .joinToString("")
            .split(' ').filter { it.isNotEmpty() }.toMutableList()
        if (words.size > 1 && words.first() == "the") words.removeAt(0)
        while (words.size > 1 && isRegionOrLangTag(words.last())) {
            words.removeAt(words.lastIndex)
        }
        return words.joinToString(" ")
    }

    private val REGION_WORDS = setOf(
        "japan", "usa", "us", "europe", "eu", "world", "asia",
        "korea", "brazil", "france", "germany", "spain", "italy",
        "uk", "australia", "canada", "netherlands", "china",
        "taiwan", "mexico", "argentina", "portugal",
    )

    private val TAG_CODES = setOf(
        "en", "ja", "fr", "de", "es", "it", "pt", "nl", "ko", "zh",
        "ru", "sv", "da", "fi", "no", "pl", "tr", "ar", "he", "cs",
        "hu", "el", "id", "ms", "th", "vi",
        "jp", "kr", "cn", "tw", "au", "ca", "mx", "br", "us", "uk", "eu",
    )

    private val EDITION_WORDS = setOf(
        "rev", "beta", "proto", "prototype", "demo", "kiosk", "sample",
    )

    /** A word that is a region tag, an edition tag, or a language/region-code word (2–6 letters, made of 2-letter codes). */
    private fun isRegionOrLangTag(word: String): Boolean {
        if (word in REGION_WORDS || word in EDITION_WORDS) return true
        return word.length in setOf(2, 4, 6) &&
            word.chunked(2).all { it in TAG_CODES }
    }

    /** A re-release / repack / demo file: same game, not the original box. Ranked last, never excluded. */
    private fun isVariantFile(fileName: String): Boolean {
        val low = fileName.lowercase()
        return "(beta)" in low || "(proto" in low || "(bootleg" in low ||
            "(demo" in low || "(kiosk" in low || "(sample" in low ||
            "(virtual console" in low || "collection" in low
    }

    private fun groupCount(fileName: String): Int = fileName.count { it == '(' }

    /** USA / World first, then Europe, then any other single region. */
    private fun regionScore(fileName: String): Int {
        val low = fileName.lowercase()
        return when {
            "(usa" in low || "(world" in low -> 0
            "(europe" in low -> 1
            else -> 2
        }
    }
}
