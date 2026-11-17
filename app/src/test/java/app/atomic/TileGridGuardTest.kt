package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — tile-grid guard tests (Phase 2.3, pure Kotlin).
//
// The cross-tile sampling guard (PHASE-2-3-PLAN.md §4.2): every 2x
// producer samples the layer texture, never an isolated tile texture
// and never a clamped tile patch. The atlas fill renders a 16x16 slot
// with layer-upscale-2x.frag unchanged, its UVs mapped over the
// cell's 8x8 region in the layer texture, so the shader's ±2 halo
// reads the true neighbours from the layer texture. fillUvForCell
// is that UV arithmetic, extracted verbatim from drawFillQuads; an
// off-by-one here would shift the halo and reintroduce a seam (the
// host proof's naive per-tile failure: 35,504 mismatching pixels,
// verify-alpha12/tilegrid_proof.py §2.4). These tests pin the rect:
// exactly the cell region, not inset, not clamped, not
// tile-relative, and the 30x20 rects tile the layer texture exactly
// with no gaps or overlaps.
// SPDX-License-Identifier: GPL-3.0-or-later

class TileGridGuardTest {

    private val eps = 1e-6f

    @Test
    fun originCellIsZeroToOneCell() {
        val uv = fillUvForCell(0, 0)
        assertEquals(0f, uv[0], 0f)
        assertEquals(0f, uv[1], 0f)
        assertEquals(8f / 240f, uv[2], 0f)
        assertEquals(8f / 160f, uv[3], 0f)
    }

    @Test
    fun interiorCellMatchesCellRegionFormula() {
        // u0 = cx*8/240, u1 = (cx*8+8)/240, v0 = cy*8/160,
        // v1 = (cy*8+8)/160 — checked against double arithmetic,
        // not the same float expression, so a slip fails loudly.
        for ((cx, cy) in listOf(1 to 1, 7 to 3, 15 to 10, 29 to 19, 0 to 19, 29 to 0)) {
            val uv = fillUvForCell(cx, cy)
            assertEquals((cx * 8.0 / 240.0).toFloat(), uv[0], eps)
            assertEquals((cy * 8.0 / 160.0).toFloat(), uv[1], eps)
            assertEquals(((cx * 8 + 8.0) / 240.0).toFloat(), uv[2], eps)
            assertEquals(((cy * 8 + 8.0) / 160.0).toFloat(), uv[3], eps)
        }
    }

    @Test
    fun edgeCellsAreNotInset() {
        // Left / top edges start exactly at 0; right / bottom edges
        // end exactly at 1. An inset or clamp would move these.
        for (cy in 0 until TileKey.CELLS_Y) {
            assertEquals(0f, fillUvForCell(0, cy)[0], 0f)
            assertEquals(1f, fillUvForCell(TileKey.CELLS_X - 1, cy)[2], 0f)
        }
        for (cx in 0 until TileKey.CELLS_X) {
            assertEquals(0f, fillUvForCell(cx, 0)[1], 0f)
            assertEquals(1f, fillUvForCell(cx, TileKey.CELLS_Y - 1)[3], 0f)
        }
    }

    @Test
    fun everyCellHasExactlyOneCellSize() {
        for (cy in 0 until TileKey.CELLS_Y) {
            for (cx in 0 until TileKey.CELLS_X) {
                val uv = fillUvForCell(cx, cy)
                assertEquals(8f / GAME_WIDTH, uv[2] - uv[0], eps)
                assertEquals(8f / GAME_HEIGHT, uv[3] - uv[1], eps)
                assertTrue(uv[0] < uv[2])
                assertTrue(uv[1] < uv[3])
            }
        }
    }

    @Test
    fun rectsTileHorizontallyWithNoGapsOrOverlaps() {
        for (cy in 0 until TileKey.CELLS_Y) {
            assertEquals(0f, fillUvForCell(0, cy)[0], 0f)
            for (cx in 0 until TileKey.CELLS_X - 1) {
                // Adjacent rects share an edge exactly: the right
                // edge of one cell is the left edge of the next.
                assertEquals(fillUvForCell(cx + 1, cy)[0], fillUvForCell(cx, cy)[2], 0f)
            }
            assertEquals(1f, fillUvForCell(TileKey.CELLS_X - 1, cy)[2], 0f)
        }
    }

    @Test
    fun rectsTileVerticallyWithNoGapsOrOverlaps() {
        for (cx in 0 until TileKey.CELLS_X) {
            assertEquals(0f, fillUvForCell(cx, 0)[1], 0f)
            for (cy in 0 until TileKey.CELLS_Y - 1) {
                assertEquals(fillUvForCell(cx, cy + 1)[1], fillUvForCell(cx, cy)[3], 0f)
            }
            assertEquals(1f, fillUvForCell(cx, TileKey.CELLS_Y - 1)[3], 0f)
        }
    }
}
