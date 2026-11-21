package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — batched ScaleFX stamp: patch-sheet quad construction
// (alpha.59, pure Kotlin). The quad lists are data: the grid
// packing, the per-stage block rects and UV rects, the y-flip flags,
// and the frame-edge guard splitting are all pinned here, exactly
// (float tolerance 1e-6), against the brief
// (fill-cap/ALPHA59-BRIEF.md §3.3–§3.5). The GL side only converts
// these quads to vertices, so a quad error here is a picture error
// on device — the numbers below are the picture.
// SPDX-License-Identifier: GPL-3.0-or-later

class SheetQuadsTest {

    private val eps = 1e-6f

    private fun assertQuad(
        q: SheetQuad,
        x0: Float, y0: Float, x1: Float, y1: Float,
        u0: Float, v0: Float, u1: Float, v1: Float,
        flipped: Boolean = false,
    ) {
        assertEquals(x0, q.x0, eps)
        assertEquals(y0, q.y0, eps)
        assertEquals(x1, q.x1, eps)
        assertEquals(y1, q.y1, eps)
        assertEquals(u0, q.u0, eps)
        assertEquals(v0, q.v0, eps)
        assertEquals(u1, q.u1, eps)
        assertEquals(v1, q.v1, eps)
        assertEquals("flipped", flipped, q.flipped)
    }

    private fun fill(cx: Int, cy: Int, slot: Int, layer: Int, gridIndex: Int) =
        SheetFill(cx, cy, slot, layer, gridIndex)

    @Test
    fun `grid size is ceil sqrt`() {
        assertEquals(0, sheetGridSize(0))
        assertEquals(1, sheetGridSize(1))
        assertEquals(2, sheetGridSize(2))
        assertEquals(2, sheetGridSize(4))
        assertEquals(3, sheetGridSize(5))
        assertEquals(6, sheetGridSize(33))
        assertEquals(16, sheetGridSize(256))
        assertEquals(17, sheetGridSize(257))
    }

    @Test
    fun `block origins are row-major`() {
        assertEquals(0 to 0, sheetBlockOrigin(16, 18, 0))
        assertEquals(18 to 0, sheetBlockOrigin(16, 18, 1))
        assertEquals(0 to 18, sheetBlockOrigin(16, 18, 16))
        assertEquals(18 to 18, sheetBlockOrigin(16, 18, 17))
        assertEquals(270 to 270, sheetBlockOrigin(16, 18, 255))
    }

    @Test
    fun `pass0 interior cell is one putQuad6-style quad`() {
        // Cell (10,10): rows 80..87, cols 80..87; block ±5.
        val quads = pass0Quads(listOf(fill(10, 10, 0, 0, 0)), 1, 0)
        assertEquals(1, quads.size)
        assertQuad(
            quads[0],
            0f, 0f, 18f, 18f,
            75f / 240, 75f / 160, 93f / 240, 93f / 160,
        )
        assertFalse(quads[0].hasUv2)
    }

    @Test
    fun `pass0 other layer is skipped`() {
        val quads = pass0Quads(listOf(fill(10, 10, 0, 1, 0)), 1, 0)
        assertTrue(quads.isEmpty())
        assertEquals(1, pass0Quads(listOf(fill(10, 10, 0, 1, 0)), 1, 1).size)
    }

    @Test
    fun `pass0 top-left corner splits into three quads with degenerate guard UVs`() {
        // Cell (0,0): block rows [-5,13), cols [-5,13). Row strips
        // span the full block width; col strips cover in-frame rows
        // only; the centre is the in-frame part.
        val quads = pass0Quads(listOf(fill(0, 0, 0, 0, 0)), 1, 0)
        assertEquals(3, quads.size)
        // Top strip: output rows [0,5), full width; v degenerate at
        // the frame-edge row 0 (0.5/160); u spans the block's cols
        // (negative on the left — CLAMP_TO_EDGE reads col 0 there).
        assertQuad(
            quads[0], 0f, 0f, 18f, 5f,
            -5f / 240, 0.5f / 160, 13f / 240, 0.5f / 160,
        )
        // Left strip: output cols [0,5), in-frame rows [5,18); u
        // degenerate at the frame-edge col 0 (0.5/240).
        assertQuad(
            quads[1], 0f, 5f, 5f, 18f,
            0.5f / 240, 0f / 160, 0.5f / 240, 13f / 160,
        )
        // Centre: output [5,18) x [5,18); normal UVs.
        assertQuad(
            quads[2], 5f, 5f, 18f, 18f,
            0f / 240, 0f / 160, 13f / 240, 13f / 160,
        )
    }

    @Test
    fun `pass0 bottom-right corner uses the far edge texels`() {
        // Cell (29,19): block rows [147,165), cols [227,245).
        val quads = pass0Quads(listOf(fill(29, 19, 0, 0, 0)), 1, 0)
        assertEquals(3, quads.size)
        // Bottom strip: v degenerate at row 159 (159.5/160).
        assertQuad(
            quads[0], 0f, 13f, 18f, 18f,
            227f / 240, 159.5f / 160, 245f / 240, 159.5f / 160,
        )
        // Right strip: u degenerate at col 239 (239.5/240).
        assertQuad(
            quads[1], 13f, 0f, 18f, 13f,
            239.5f / 240, 147f / 160, 239.5f / 240, 160f / 160,
        )
        // Centre.
        assertQuad(
            quads[2], 0f, 0f, 13f, 13f,
            227f / 240, 147f / 160, 240f / 240, 160f / 160,
        )
    }

    @Test
    fun `pass1 interior spans the p0 block rows 1 to 17`() {
        val quads = pass1Quads(listOf(fill(10, 10, 0, 0, 0)), 1)
        assertEquals(1, quads.size)
        assertQuad(
            quads[0], 0f, 0f, 16f, 16f,
            1f / 18, 1f / 18, 17f / 18, 17f / 18,
        )
        assertFalse(quads[0].hasUv2)
    }

    @Test
    fun `pass2 interior has strength and flipped metric UV sets`() {
        val quads = pass2Quads(listOf(fill(10, 10, 0, 0, 0)), 1)
        assertEquals(1, quads.size)
        val q = quads[0]
        assertQuad(
            q, 0f, 0f, 14f, 14f,
            1f / 16, 1f / 16, 15f / 16, 15f / 16,
        )
        // TEX0 (strength, p1 sheet): rows [1,15). TEX1 (metric, p0
        // sheet): rows [2,16) — y-flipped relative to TEX0.
        assertTrue(q.hasUv2)
        assertEquals(2f / 18, q.u20, eps)
        assertEquals(2f / 18, q.v20, eps)
        assertEquals(16f / 18, q.u21, eps)
        assertEquals(16f / 18, q.v21, eps)
        assertFalse(q.flipped)
        assertTrue(q.uv2Flipped)
    }

    @Test
    fun `pass2 edge cell guards apply to both UV sets`() {
        // Cell (0,0): block rows [-3,11), cols [-3,11). The top
        // strip's TEX0 v is degenerate at the p1 block row for
        // layer row 0 ((0-(0-4))+0.5 = 4.5 over 16); its TEX1 v at
        // the p0 block row for layer row 0 ((0-(0-5))+0.5 = 5.5
        // over 18).
        val quads = pass2Quads(listOf(fill(0, 0, 0, 0, 0)), 1)
        assertEquals(3, quads.size)
        val top = quads[0]
        assertEquals(0f, top.x0, eps)
        assertEquals(0f, top.y0, eps)
        assertEquals(14f, top.x1, eps)
        assertEquals(3f, top.y1, eps)
        assertEquals(4.5f / 16, top.v0, eps)
        assertEquals(4.5f / 16, top.v1, eps)
        assertEquals(5.5f / 18, top.v20, eps)
        assertEquals(5.5f / 18, top.v21, eps)
        assertTrue(top.uv2Flipped)
    }

    @Test
    fun `pass3 interior spans the p2 block rows 3 to 11`() {
        val quads = pass3Quads(listOf(fill(10, 10, 0, 0, 0)), 1)
        assertEquals(1, quads.size)
        assertQuad(
            quads[0], 0f, 0f, 8f, 8f,
            3f / 14, 3f / 14, 11f / 14, 11f / 14,
        )
    }

    @Test
    fun `pass4 interior is the whole p3 block plus the cell uv2`() {
        val quads = pass4Quads(listOf(fill(10, 10, 5, 0, 0)), 1, 0)
        assertEquals(1, quads.size)
        val q = quads[0]
        assertQuad(q, 0f, 0f, 24f, 24f, 0f, 0f, 1f, 1f)
        // uv2 = the cell rect in the layer texture.
        assertTrue(q.hasUv2)
        assertEquals(80f / 240, q.u20, eps)
        assertEquals(80f / 160, q.v20, eps)
        assertEquals(88f / 240, q.u21, eps)
        assertEquals(88f / 160, q.v21, eps)
        assertFalse(q.uv2Flipped)
    }

    @Test
    fun `downsample is y-flipped into the atlas slot`() {
        // Slot 5 -> origin (80, 0).
        val quads = downsampleQuads(listOf(fill(10, 10, 5, 0, 0)), 1)
        assertEquals(1, quads.size)
        assertQuad(
            quads[0], 80f, 0f, 96f, 16f,
            0f, 0f, 1f, 1f, flipped = true,
        )
        assertFalse(quads[0].hasUv2)
    }

    @Test
    fun `grid packs blocks row-major across fills`() {
        val fills = (0 until 4).map { fill(10, 10, it, 0, it) }
        val quads = pass3Quads(fills, 2)
        assertEquals(4, quads.size)
        assertEquals(0f, quads[0].x0, eps)
        assertEquals(0f, quads[0].y0, eps)
        assertEquals(8f, quads[1].x0, eps)
        assertEquals(0f, quads[1].y0, eps)
        assertEquals(0f, quads[2].x0, eps)
        assertEquals(8f, quads[2].y0, eps)
        assertEquals(8f, quads[3].x0, eps)
        assertEquals(8f, quads[3].y0, eps)
        // Block 1's UVs sit in the second p2 block column (p2 block
        // size 14, grid 2 -> sheet 28).
        assertEquals((14f + 3) / 28, quads[1].u0, eps)
        assertEquals((14f + 11) / 28, quads[1].u1, eps)
    }

    @Test
    fun `sheet sizes follow the grid`() {
        assertEquals(288, sheetSize(16, SHEET_P0_BLOCK))
        assertEquals(256, sheetSize(16, SHEET_P1_BLOCK))
        assertEquals(224, sheetSize(16, SHEET_P2_BLOCK))
        assertEquals(128, sheetSize(16, SHEET_P3_BLOCK))
        assertEquals(384, sheetSize(16, SHEET_TEX3_BLOCK))
        assertEquals(108, sheetSize(6, SHEET_P0_BLOCK))
        assertEquals(144, sheetSize(6, SHEET_TEX3_BLOCK))
    }
}
