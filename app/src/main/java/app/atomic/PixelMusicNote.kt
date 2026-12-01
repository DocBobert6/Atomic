package app.atomic

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Alpha.68 — the pixel music note, drawn. One filled rect per set
// pixel of PIXEL_NOTE_ROWS (see PixelNoteMap.kt): 8 columns by 12
// rows, so each cell is size/8 wide and size/12 tall. The tile
// uses it at 16.dp — alpha.69: Robert 2026-11-30 found the 24dp
// note too large and thick, so the redraw is 16sp with a slimmer
// stem. This file is
// NOT in the pure-test runner's verbatim list (Canvas needs
// compose-ui); only PixelNoteMap.kt is — the map itself is what
// the pure tests pin.
// SPDX-License-Identifier: GPL-3.0-or-later
@Composable
fun PixelMusicNote(
    color: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val cellWidth = this.size.width / 8f
        val cellHeight = this.size.height / 12f
        for (row in PIXEL_NOTE_ROWS.indices) {
            for (col in 0 until 8) {
                if (pixelNoteFilled(col, row)) {
                    drawRect(
                        color = color,
                        topLeft = Offset(col * cellWidth, row * cellHeight),
                        size = Size(cellWidth, cellHeight),
                    )
                }
            }
        }
    }
}
