package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.69 — the pixel music note for the library tile, as pure
// data (PixelNoteMap.kt): an 8-wide x 12-tall eighth note — a
// filled head at the bottom-left, a one-cell stem up its right
// side, and a two-cell flag nub at the top-right. Alpha.68 drew
// it at 24dp; Robert 2026-11-30 found that too large and thick,
// so alpha.69 redraws it at 16sp with a slimmer stem. Rendered
// to a PNG and checked by sight at true size before it shipped:
// it reads as a quaver at a glance. The composable that draws it
// (PixelMusicNote.kt) is pinned at the source below: one filled
// rect per set pixel.
// SPDX-License-Identifier: GPL-3.0-or-later
class PixelNoteTest {

    // ---- The map (pure) ----

    @Test
    fun `map is twelve rows of eight`() {
        assertEquals(12, PIXEL_NOTE_ROWS.size)
        for (row in PIXEL_NOTE_ROWS) {
            assertEquals(8, row.length)
        }
    }

    @Test
    fun `rows use only dot and hash`() {
        for (row in PIXEL_NOTE_ROWS) {
            assertTrue(row.all { it == '.' || it == '#' })
        }
        assertTrue(PIXEL_NOTE_ROWS.any { it.contains('#') })
    }

    @Test
    fun `stem column is filled from the flag to the head`() {
        // Column 5: the stem, from the top (row 0) down to the
        // head (row 7). Alpha.69: the stem is one cell wide
        // throughout — no row above it is empty any more.
        for (row in 0..7) {
            assertTrue("stem pixel missing at row $row", pixelNoteFilled(5, row))
        }
    }

    @Test
    fun `stem is one cell wide outside the flag`() {
        // Alpha.69 — slimmer: outside the flag nub (rows 1-2),
        // nothing sits right of the stem column at all, and
        // nothing ever reaches column 7.
        for (row in listOf(0, 3, 4, 5, 6, 7)) {
            assertFalse("stem too thick at row $row", pixelNoteFilled(6, row))
        }
        for (row in 0..11) {
            assertFalse("note strays to column 7 at row $row", pixelNoteFilled(7, row))
        }
    }

    @Test
    fun `head block is filled at the bottom`() {
        // The oval head, bottom-left: rows 8-11, columns 1-5.
        assertTrue(pixelNoteFilled(2, 8))
        assertTrue(pixelNoteFilled(3, 8))
        assertTrue(pixelNoteFilled(4, 8))
        assertTrue(pixelNoteFilled(5, 8))
        assertTrue(pixelNoteFilled(1, 9))
        assertTrue(pixelNoteFilled(5, 9))
        assertTrue(pixelNoteFilled(1, 10))
        assertTrue(pixelNoteFilled(4, 10))
        assertTrue(pixelNoteFilled(2, 11))
        assertTrue(pixelNoteFilled(3, 11))
        // Nothing of the head strays right of the stem.
        for (row in 8..11) {
            assertFalse(pixelNoteFilled(6, row))
            assertFalse(pixelNoteFilled(7, row))
        }
    }

    @Test
    fun `flag pixels are present at the top right`() {
        // The slim flag nub at the top of the stem: rows 1-2,
        // columns 5-6. Alpha.69: two cells wide, never three.
        assertTrue(pixelNoteFilled(6, 1))
        assertTrue(pixelNoteFilled(6, 2))
        // No flag pixel anywhere else: nothing at column 7, and
        // nothing right of the stem below row 2.
        assertFalse(pixelNoteFilled(7, 1))
        assertFalse(pixelNoteFilled(7, 2))
        assertFalse(pixelNoteFilled(6, 3))
        assertFalse(pixelNoteFilled(6, 4))
        assertFalse(pixelNoteFilled(4, 2))
    }

    @Test
    fun `out of bounds cells are empty`() {
        assertFalse(pixelNoteFilled(-1, 0))
        assertFalse(pixelNoteFilled(8, 0))
        assertFalse(pixelNoteFilled(0, -1))
        assertFalse(pixelNoteFilled(0, 12))
    }

    @Test
    fun `marked games get the pixel note and unmarked games get none`() {
        assertEquals(TileMusicMark.PIXEL_NOTE, tileMusicMarkKind(true))
        assertEquals(TileMusicMark.NONE, tileMusicMarkKind(false))
    }

    // ---- The drawing (source) ----

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun pixelMusicNote(): String = sourceFile(
        "PixelMusicNote.kt.txt",
        "src/main/java/app/atomic/PixelMusicNote.kt",
        "app/src/main/java/app/atomic/PixelMusicNote.kt",
    ).readText()

    @Test
    fun `composable draws one filled rect per set pixel from the map`() {
        val text = pixelMusicNote()
        assertTrue(text.contains("fun PixelMusicNote("))
        assertTrue(text.contains("Canvas("))
        assertTrue(text.contains("pixelNoteFilled(col, row)"))
        assertTrue(text.contains("drawRect("))
        // 8 columns by 12 rows: the cell is size/8 by size/12.
        assertTrue(text.contains("/ 8f"))
        assertTrue(text.contains("/ 12f"))
        // Alpha.69: 16dp default — Robert 2026-11-30 found the
        // 24dp note too large and thick.
        assertTrue(text.contains("size: Dp = 16.dp"))
    }
}
