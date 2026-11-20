package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Alpha.57 — the Default layout picker options (Settings →
// Controls → "Default layout"): factory first, then one entry per
// game with a saved layout, in title order. Pure, over the
// option-building function.
// SPDX-License-Identifier: GPL-3.0-or-later
class DefaultLayoutOptionsTest {

    private fun game(sha: String, title: String): GameEntry =
        GameEntry(sha = sha, title = title, fileName = "$title.gba")

    @Test
    fun `options are factory plus games with saved layouts in title order`() {
        val games = listOf(
            game("bbb", "Zelda"),
            game("aaa", "Mario"),
            game("ccc", "Metroid"),
        )
        val options = defaultLayoutOptions(games) { sha -> sha == "aaa" || sha == "ccc" }
        assertEquals(listOf("factory", "aaa", "ccc"), options.map { it.key })
        assertEquals(listOf("Factory default", "Mario", "Metroid"), options.map { it.label })
    }

    @Test
    fun `no saved layouts means factory only`() {
        val games = listOf(game("aaa", "Mario"))
        val options = defaultLayoutOptions(games) { false }
        assertEquals(listOf("factory"), options.map { it.key })
        assertEquals(listOf("Factory default"), options.map { it.label })
    }

    @Test
    fun `empty library means factory only`() {
        val options = defaultLayoutOptions(emptyList()) { true }
        assertEquals(listOf("factory"), options.map { it.key })
    }
}
