package app.atomic

// Atomic — batched ScaleFX stamp: patch-sheet quad construction (alpha.59).
//
// One patch sheet per ScaleFX stage, one pass sequence per frame. All of a
// frame's fills (both layers' distinct missing keys, at most 256) are packed
// row-major on a square grid; each stage renders all its blocks in a single
// draw (except passes 0 and 4, which sample the layer texture and so run
// once per layer). The atlas, fill list, cap, and stamp path are otherwise
// unchanged.
//
// Pure Kotlin, no GL / Android imports: the quad lists are data, built from
// the fill list, and unit-testable without a device. The GL side
// (GlRenderer.drawSheetFills) only converts these quads to vertices.
//
// Spec: ~/workspace/atomic/fill-cap/ALPHA59-BRIEF.md §3.3–§3.5. Orientation
// ("version M", brief §2.3): FBO passes flip y only, never x — p0 FLIPPED,
// p1 SAME, p2 FLIPPED, p3 SAME, tex3 FLIPPED, slot FLIPPED. A quad is
// putQuad6-style unless `flipped`: TL vertex samples the rect's low-v edge,
// BL vertex the high-v edge (exactly `drawFillQuads` today); a y-flipped
// quad swaps v0/v1 between TL and BL.
//
// Regions (minimal set, brief §3.3): pass 0 ±5 (18×18), pass 1 ±4 (16×16),
// pass 2 ±3 (14×14), pass 3 ±0 (8×8, the cell), pass 4 tag = the cell
// (8×8 over a 24×24 tex3 block), downsample 24×24 tex3 window → 16×16
// atlas slot, direct (no 32×32 intermediate, no crop).
//
// Frame-edge guard quads (brief §2.2, §3.5): the full chain clamps EACH
// pass's output (per-pass clamping), so a frame-edge block's out-of-frame
// rows/cols must hold the edge row/col's OUTPUT value — not the value
// computed from clamped source reads (that is Mode A, which fails the
// diagonal fixture at 119.905 LSB). Each block of passes 0–2 therefore
// splits into up to 5 quads in the same draw: the in-frame centre plus
// guard strips whose UVs are degenerate in the out-of-frame direction
// (sampling the frame-edge row/col, so the strip computes the edge row's
// output value). Same fragments, different quads — no extra draws or
// texels. Pass 3 needs no correction (the cell is always fully in-frame);
// pass 4 / downsample need none (tag input is the cell; layer input is
// hardware-clamped, full-chain semantics; downsample UVs stay in-block).
// SPDX-License-Identifier: GPL-3.0-or-later

/** One fill to stamp: a distinct missing cell-key, its atlas slot, the
 *  layer it came from, and its block index in the shared sheets (row-major
 *  over ALL fills of the frame, both layers). */
data class SheetFill(
    val cx: Int,
    val cy: Int,
    val slot: Int,
    val layer: Int,
    val gridIndex: Int,
)

/**
 * One quad: an output sub-rect (in output-sheet texels) + primary UV rect
 * + optional second UV rect (both normalized), and whether the quad is
 * y-flipped. `v0` is the rect's low-v edge, `v1` the high-v edge; when
 * `flipped` is false the TL vertex samples `v0` and the BL vertex `v1`
 * (putQuad6-style); when true they swap. A guard strip has a degenerate
 * UV direction (`u0 == u1` or `v0 == v1`): the constant edge-texel
 * coordinate. Columns are never flipped.
 *
 * `uv2Flipped` is the same flag for the SECOND UV set (pass 2: the
 * metric UVs are y-flipped relative to the strength UVs, while the
 * quad itself is putQuad6-style).
 */
data class SheetQuad(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val u0: Float,
    val v0: Float,
    val u1: Float,
    val v1: Float,
    val u20: Float = 0f,
    val v20: Float = 0f,
    val u21: Float = 0f,
    val v21: Float = 0f,
    val hasUv2: Boolean = false,
    val flipped: Boolean = false,
    val uv2Flipped: Boolean = false,
)

/** Frame size in layer texels (the GBA layer is 240×160). */
internal const val SHEET_FRAME_W = GAME_WIDTH // 240
internal const val SHEET_FRAME_H = GAME_HEIGHT // 160

/** Sheet block sizes (texels) per stage — the minimal regions. */
internal const val SHEET_P0_BLOCK = 18
internal const val SHEET_P1_BLOCK = 16
internal const val SHEET_P2_BLOCK = 14
internal const val SHEET_P3_BLOCK = 8
internal const val SHEET_TEX3_BLOCK = 24

/**
 * Max quads in one sheet draw: 256 fills × 5 guard parts (passes
 * 1–2 split a frame-edge block into at most 5 quads). The GL vertex
 * buffer is allocated once at this size.
 */
internal const val SHEET_MAX_QUADS = 1280

/** Side of the square grid holding `fillCount` blocks: `ceil(sqrt(n))`. */
fun sheetGridSize(fillCount: Int): Int {
    if (fillCount <= 0) return 0
    var g = 1
    while (g * g < fillCount) g++
    return g
}

/** Block origin (bx0, by0) in sheet texels for grid index `index`. */
fun sheetBlockOrigin(g: Int, blockSize: Int, index: Int): Pair<Int, Int> =
    Pair((index % g) * blockSize, (index / g) * blockSize)

/** A sub-rect of a block, in layer coordinates, plus which of its edges
 *  are guard strips (out-of-frame in that direction). At most one of top /
 *  bottom and one of left / right is set; the centre has none set. */
internal data class GuardPart(
    val r0: Int,
    val c0: Int,
    val r1: Int,
    val c1: Int,
    val top: Boolean = false,
    val bottom: Boolean = false,
    val left: Boolean = false,
    val right: Boolean = false,
)

/**
 * Splits a block's layer rect [rLo, rHi) x [cLo, cHi) against the frame
 * into up to 5 parts: the in-frame centre, the top/bottom guard strips
 * (full block width, out-of-frame rows), and the left/right guard strips
 * (in-frame rows only, out-of-frame cols). The centre is always present
 * (the block always contains its cell, which is in-frame). Corner regions
 * belong to the row strips (their columns read the input block's
 * guard-corrected corner entries — see the brief §3.5).
 */
internal fun splitBlockGuards(rLo: Int, rHi: Int, cLo: Int, cHi: Int): List<GuardPart> {
    val inR0 = maxOf(rLo, 0)
    val inR1 = minOf(rHi, SHEET_FRAME_H)
    val inC0 = maxOf(cLo, 0)
    val inC1 = minOf(cHi, SHEET_FRAME_W)
    val parts = ArrayList<GuardPart>(5)
    if (rLo < 0) parts.add(GuardPart(rLo, cLo, 0, cHi, top = true))
    if (rHi > SHEET_FRAME_H) parts.add(GuardPart(SHEET_FRAME_H, cLo, rHi, cHi, bottom = true))
    if (cLo < 0) parts.add(GuardPart(inR0, cLo, inR1, 0, left = true))
    if (cHi > SHEET_FRAME_W) parts.add(GuardPart(inR0, SHEET_FRAME_W, inR1, cHi, right = true))
    parts.add(GuardPart(inR0, inC0, inR1, inC1))
    return parts
}

/**
 * Maps one guard part to a quad. `blockR0/blockC0` is the block's layer
 * origin (top-left), `outX0/outY0` the block's origin in the output sheet,
 * `blockSize` the block's side in texels (output and input regions are
 * 1:1 for passes 0–2). `uvFor` maps the part's layer rect + strip flags to
 * the (u0, v0, u1, v1) primary UV rect and the optional second UV rect;
 * it returns the low/high edges (v0 ≤ v1) and the quad's `flipped` flag is
 * supplied separately.
 */
internal fun guardPartToQuad(
    part: GuardPart,
    blockR0: Int,
    blockC0: Int,
    outX0: Int,
    outY0: Int,
    uvFor: (GuardPart) -> QuadUvs,
    flipped: Boolean,
): SheetQuad {
    val (u0, v0, u1, v1, u20, v20, u21, v21, hasUv2) = uvFor(part)
    return SheetQuad(
        x0 = (outX0 + (part.c0 - blockC0)).toFloat(),
        y0 = (outY0 + (part.r0 - blockR0)).toFloat(),
        x1 = (outX0 + (part.c1 - blockC0)).toFloat(),
        y1 = (outY0 + (part.r1 - blockR0)).toFloat(),
        u0 = u0, v0 = v0, u1 = u1, v1 = v1,
        u20 = u20, v20 = v20, u21 = u21, v21 = v21,
        hasUv2 = hasUv2, flipped = flipped,
    )
}

/** The UV rects of one quad: primary (u0, v0, u1, v1) + optional second
 *  set (u20, v20, u21, v21). All normalized; v0 ≤ v1 (the `flipped` flag
 *  on the quad, not the rect, decides which vertex samples which edge). */
internal data class QuadUvs(
    val u0: Float,
    val v0: Float,
    val u1: Float,
    val v1: Float,
    val u20: Float = 0f,
    val v20: Float = 0f,
    val u21: Float = 0f,
    val v21: Float = 0f,
    val hasUv2: Boolean = false,
)

/** Pass 0 quads for one layer's fills. Input = that layer's texture
 *  (240×160); output = p0 sheet (block 18×18, cell ±5). putQuad6-style.
 *  Guard strips sample the layer texture's frame-edge row/col. */
fun pass0Quads(fills: List<SheetFill>, g: Int, layer: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    for (fill in fills) {
        if (fill.layer != layer) continue
        val r0 = fill.cy * 8
        val c0 = fill.cx * 8
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_P0_BLOCK, fill.gridIndex)
        val blockR0 = r0 - 5
        val blockC0 = c0 - 5
        // A guard strip is degenerate in the out-of-frame
        // direction: BOTH edges collapse to the frame-edge texel's
        // centre (row 0: 0.5/160, row 159: 159.5/160, col 0:
        // 0.5/240, col 239: 239.5/240).
        val uvFor: (GuardPart) -> QuadUvs = { part ->
            val u0 = when {
                part.left -> 0.5f / SHEET_FRAME_W
                part.right -> (SHEET_FRAME_W - 0.5f) / SHEET_FRAME_W
                else -> part.c0.toFloat() / SHEET_FRAME_W
            }
            val u1 = when {
                part.left -> 0.5f / SHEET_FRAME_W
                part.right -> (SHEET_FRAME_W - 0.5f) / SHEET_FRAME_W
                else -> part.c1.toFloat() / SHEET_FRAME_W
            }
            val v0 = when {
                part.top -> 0.5f / SHEET_FRAME_H
                part.bottom -> (SHEET_FRAME_H - 0.5f) / SHEET_FRAME_H
                else -> part.r0.toFloat() / SHEET_FRAME_H
            }
            val v1 = when {
                part.top -> 0.5f / SHEET_FRAME_H
                part.bottom -> (SHEET_FRAME_H - 0.5f) / SHEET_FRAME_H
                else -> part.r1.toFloat() / SHEET_FRAME_H
            }
            QuadUvs(u0, v0, u1, v1)
        }
        for (part in splitBlockGuards(blockR0, blockR0 + SHEET_P0_BLOCK, blockC0, blockC0 + SHEET_P0_BLOCK)) {
            out.add(guardPartToQuad(part, blockR0, blockC0, bx0, by0, uvFor, flipped = false))
        }
    }
    return out
}

/** Pass 1 quads for all fills. Input = p0 sheet (block 18); output = p1
 *  sheet (block 16×16, cell ±4). The quad UVs span the p0 block's rows
 *  [1,17) × cols [1,17). putQuad6-style. Guard strips sample the p0
 *  sheet's frame-edge row/col (the p0 block row/col for layer row 0/159
 *  or col 0/239 — the p0 block's own guard-corrected entries). */
fun pass1Quads(fills: List<SheetFill>, g: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    val s0 = (g * SHEET_P0_BLOCK).toFloat()
    for (fill in fills) {
        val r0 = fill.cy * 8
        val c0 = fill.cx * 8
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_P1_BLOCK, fill.gridIndex)
        val (pbx0, pby0) = sheetBlockOrigin(g, SHEET_P0_BLOCK, fill.gridIndex)
        val blockR0 = r0 - 4
        val blockC0 = c0 - 4
        // Layer row r -> p0 block row (r - (r0-5)); layer col c -> p0 block
        // col (c - (c0-5)). The UVs are in p0-sheet texels over s0.
        // A guard strip is degenerate in the out-of-frame direction:
        // BOTH edges collapse to the p0 block row/col for the
        // frame-edge layer row/col (row 0 / 159, col 0 / 239).
        val uvFor: (GuardPart) -> QuadUvs = { part ->
            fun uEdge(): Float? = when {
                part.left -> (0 - (c0 - 5)) + 0.5f
                part.right -> (239 - (c0 - 5)) + 0.5f
                else -> null
            }
            fun vEdge(): Float? = when {
                part.top -> (0 - (r0 - 5)) + 0.5f
                part.bottom -> (159 - (r0 - 5)) + 0.5f
                else -> null
            }
            fun uFor(col: Int): Float {
                val e = uEdge()
                return if (e != null) (pbx0 + e) / s0 else (pbx0 + (col - (c0 - 5))).toFloat() / s0
            }
            fun vFor(row: Int): Float {
                val e = vEdge()
                return if (e != null) (pby0 + e) / s0 else (pby0 + (row - (r0 - 5))).toFloat() / s0
            }
            QuadUvs(uFor(part.c0), vFor(part.r0), uFor(part.c1), vFor(part.r1))
        }
        for (part in splitBlockGuards(blockR0, blockR0 + SHEET_P1_BLOCK, blockC0, blockC0 + SHEET_P1_BLOCK)) {
            out.add(guardPartToQuad(part, blockR0, blockC0, bx0, by0, uvFor, flipped = false))
        }
    }
    return out
}

/** Pass 2 quads for all fills. Inputs = p1 sheet (strength, TEX0) + p0
 *  sheet (metric, TEX1); output = p2 sheet (block 14×14, cell ±3).
 *  TEX0 (putQuad6-style) spans the p1 block's rows [1,15) × cols [1,15);
 *  TEX1 (y-flipped) spans the p0 block's rows [2,16) × cols [2,16).
 *  Guard strips apply to both UV sets (same block geometry). */
fun pass2Quads(fills: List<SheetFill>, g: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    val s0 = (g * SHEET_P0_BLOCK).toFloat()
    val s1 = (g * SHEET_P1_BLOCK).toFloat()
    for (fill in fills) {
        val r0 = fill.cy * 8
        val c0 = fill.cx * 8
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_P2_BLOCK, fill.gridIndex)
        val (p0bx0, p0by0) = sheetBlockOrigin(g, SHEET_P0_BLOCK, fill.gridIndex)
        val (p1bx0, p1by0) = sheetBlockOrigin(g, SHEET_P1_BLOCK, fill.gridIndex)
        val blockR0 = r0 - 3
        val blockC0 = c0 - 3
        // A guard strip is degenerate in the out-of-frame direction
        // for BOTH UV sets: both edges collapse to the block row/col
        // for the frame-edge layer row/col.
        val uvFor: (GuardPart) -> QuadUvs = { part ->
            // Strength (p1 sheet): layer row r -> p1 block row (r-(r0-4)).
            fun u1Edge(): Float? = when {
                part.left -> (0 - (c0 - 4)) + 0.5f
                part.right -> (239 - (c0 - 4)) + 0.5f
                else -> null
            }
            fun v1Edge(): Float? = when {
                part.top -> (0 - (r0 - 4)) + 0.5f
                part.bottom -> (159 - (r0 - 4)) + 0.5f
                else -> null
            }
            fun u1For(col: Int): Float {
                val e = u1Edge()
                return if (e != null) (p1bx0 + e) / s1 else (p1bx0 + (col - (c0 - 4))).toFloat() / s1
            }
            fun v1For(row: Int): Float {
                val e = v1Edge()
                return if (e != null) (p1by0 + e) / s1 else (p1by0 + (row - (r0 - 4))).toFloat() / s1
            }
            // Metric (p0 sheet): layer row r -> p0 block row (r-(r0-5)).
            fun u0Edge(): Float? = when {
                part.left -> (0 - (c0 - 5)) + 0.5f
                part.right -> (239 - (c0 - 5)) + 0.5f
                else -> null
            }
            fun v0Edge(): Float? = when {
                part.top -> (0 - (r0 - 5)) + 0.5f
                part.bottom -> (159 - (r0 - 5)) + 0.5f
                else -> null
            }
            fun u0For(col: Int): Float {
                val e = u0Edge()
                return if (e != null) (p0bx0 + e) / s0 else (p0bx0 + (col - (c0 - 5))).toFloat() / s0
            }
            fun v0For(row: Int): Float {
                val e = v0Edge()
                return if (e != null) (p0by0 + e) / s0 else (p0by0 + (row - (r0 - 5))).toFloat() / s0
            }
            QuadUvs(
                u1For(part.c0), v1For(part.r0), u1For(part.c1), v1For(part.r1),
                u0For(part.c0), v0For(part.r0), u0For(part.c1), v0For(part.r1),
                hasUv2 = true,
            )
        }
        for (part in splitBlockGuards(blockR0, blockR0 + SHEET_P2_BLOCK, blockC0, blockC0 + SHEET_P2_BLOCK)) {
            // TEX0 putQuad6-style; TEX1 (the metric UVs) y-flipped.
            val quad = guardPartToQuad(part, blockR0, blockC0, bx0, by0, uvFor, flipped = false)
            out.add(quad.copy(uv2Flipped = true))
        }
    }
    return out
}

/** Pass 3 quads for all fills. Input = p2 sheet (block 14); output = p3
 *  sheet (block 8×8, the cell). The quad UVs span the p2 block's rows
 *  [3,11) × cols [3,11). putQuad6-style. No guards (the cell is always
 *  fully in-frame). */
fun pass3Quads(fills: List<SheetFill>, g: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    val s2 = (g * SHEET_P2_BLOCK).toFloat()
    for (fill in fills) {
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_P3_BLOCK, fill.gridIndex)
        val (p2bx0, p2by0) = sheetBlockOrigin(g, SHEET_P2_BLOCK, fill.gridIndex)
        out.add(
            SheetQuad(
                x0 = bx0.toFloat(), y0 = by0.toFloat(),
                x1 = (bx0 + SHEET_P3_BLOCK).toFloat(), y1 = (by0 + SHEET_P3_BLOCK).toFloat(),
                u0 = (p2bx0 + 3) / s2, v0 = (p2by0 + 3) / s2,
                u1 = (p2bx0 + 11) / s2, v1 = (p2by0 + 11) / s2,
                flipped = false,
            ),
        )
    }
    return out
}

/** Pass 4 quads for one layer's fills. Inputs = p3 sheet (tag, TEX0) +
 *  that layer's texture (uv2); output = tex3 sheet (block 24×24).
 *  TEX0 (putQuad6-style) spans the whole p3 block (the cell); uv2
 *  (putQuad6-style) spans the cell in the layer texture — the shader's
 *  ±2 `res` reads reach the true neighbours from the layer texture.
 *  No guards (tag input is the cell; layer input is hardware-clamped). */
fun pass4Quads(fills: List<SheetFill>, g: Int, layer: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    val s3 = (g * SHEET_P3_BLOCK).toFloat()
    for (fill in fills) {
        if (fill.layer != layer) continue
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_TEX3_BLOCK, fill.gridIndex)
        val (p3bx0, p3by0) = sheetBlockOrigin(g, SHEET_P3_BLOCK, fill.gridIndex)
        // uv2 = the cell's rect in the layer texture (fillUvForCell).
        val layerUv = fillUvForCell(fill.cx, fill.cy)
        out.add(
            SheetQuad(
                x0 = bx0.toFloat(), y0 = by0.toFloat(),
                x1 = (bx0 + SHEET_TEX3_BLOCK).toFloat(), y1 = (by0 + SHEET_TEX3_BLOCK).toFloat(),
                u0 = p3bx0 / s3, v0 = p3by0 / s3,
                u1 = (p3bx0 + SHEET_P3_BLOCK) / s3, v1 = (p3by0 + SHEET_P3_BLOCK) / s3,
                u20 = layerUv[0], v20 = layerUv[1], u21 = layerUv[2], v21 = layerUv[3],
                hasUv2 = true, flipped = false,
            ),
        )
    }
    return out
}

/** The atlas pixel origin (sx, sy) of [slot] — mirrors
 *  [TileAtlas.slotOrigin] (an instance method there; this pure
 *  helper keeps the quad builders instance-free). */
internal fun atlasSlotOrigin(slot: Int): Pair<Int, Int> =
    Pair(
        (slot % TileAtlas.SLOTS_PER_ROW) * TileAtlas.SLOT_PX,
        (slot / TileAtlas.SLOTS_PER_ROW) * TileAtlas.SLOT_PX,
    )

/** Downsample quads for all fills. Input = tex3 sheet (block 24); output
 *  = the atlas slot directly (16×16). The UV rect is the tex3 block;
 *  the quad is y-flipped (the sheet form of the full chain's flipV=true
 *  on this step — the slot must match `drawFillQuads`' orientation).
 *  No guards (UVs stay inside the block). */
fun downsampleQuads(fills: List<SheetFill>, g: Int): List<SheetQuad> {
    val out = ArrayList<SheetQuad>()
    val s4 = (g * SHEET_TEX3_BLOCK).toFloat()
    for (fill in fills) {
        val (sx, sy) = atlasSlotOrigin(fill.slot)
        val (bx0, by0) = sheetBlockOrigin(g, SHEET_TEX3_BLOCK, fill.gridIndex)
        out.add(
            SheetQuad(
                x0 = sx.toFloat(), y0 = sy.toFloat(),
                x1 = (sx + TileAtlas.SLOT_PX).toFloat(), y1 = (sy + TileAtlas.SLOT_PX).toFloat(),
                u0 = bx0 / s4, v0 = by0 / s4,
                u1 = (bx0 + SHEET_TEX3_BLOCK) / s4, v1 = (by0 + SHEET_TEX3_BLOCK) / s4,
                flipped = true,
            ),
        )
    }
    return out
}

/** Sheet side (texels) for a stage's block size at grid `g`. */
fun sheetSize(g: Int, blockSize: Int): Int = g * blockSize
