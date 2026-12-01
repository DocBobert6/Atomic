package app.atomic

// Alpha.69 — the pixel music note for the library tile, as pure
// data. Robert 2026-11-30: the tile mark on a detected MP2K game
// should be a drawn pixel-art music note (era-appropriate, 8-bit
// style), not the text ♪ — same place (in the tile next to the
// game name, marked games only). Alpha.68 drew it at 24dp; Robert
// found it too large and thick, so alpha.69 redraws it at 16sp
// with a slimmer stem: the stem is one cell wide throughout and
// the flag is a two-cell nub at the top-right.
//
// The map is 8 wide x 12 tall: a single eighth note — a filled
// oval head at the bottom-left, a one-cell vertical stem up its
// right side, and the flag nub at the top-right. Rendered to a
// PNG and checked by sight at true size before it shipped: it
// reads as a quaver at a glance. The composable that draws it
// (PixelMusicNote.kt) needs compose-ui Canvas, so it is NOT in
// the pure-test runner — only this file is; the drawing is one
// filled rect per set pixel.
// SPDX-License-Identifier: GPL-3.0-or-later
val PIXEL_NOTE_ROWS: List<String> = listOf(
    ".....#..",
    ".....##.",
    ".....##.",
    ".....#..",
    ".....#..",
    ".....#..",
    ".....#..",
    ".....#..",
    "..####..",
    ".#####..",
    ".####...",
    "..##....",
)

/** Whether the pixel at (col, row) is filled. Out of bounds is empty. */
fun pixelNoteFilled(col: Int, row: Int): Boolean {
    if (row !in PIXEL_NOTE_ROWS.indices) return false
    val line = PIXEL_NOTE_ROWS[row]
    if (col !in line.indices) return false
    return line[col] == '#'
}

/** What music mark a tile shows: the pixel note, or nothing. */
enum class TileMusicMark {
    NONE,
    PIXEL_NOTE,
}

/** A detected MP2K game gets the pixel note; any other game gets no mark. */
fun tileMusicMarkKind(mp2kDetected: Boolean): TileMusicMark =
    if (mp2kDetected) TileMusicMark.PIXEL_NOTE else TileMusicMark.NONE
