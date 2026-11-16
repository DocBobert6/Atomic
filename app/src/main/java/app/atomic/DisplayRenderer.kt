package app.atomic

import android.graphics.Bitmap

// Atomic — display path stub (Phase 0 scaffolding).
//
// The real renderer (a GLSurfaceView chain) replaces this stub in a
// later build. The interface it must keep is already fixed here:
// the session hands it a fresh frame Bitmap, and the player draws it.
// The Compose Image path below is also the no-GL fallback in the
// real build, so it stays even after the GL renderer lands.
//
// Framing is a parameter, not a constant: the final resample target
// is 1080p now and 4K later (see CORE.md). In both stages the rule
// is the same — scale to the limiting dimension, keep the 3:2 game
// aspect exactly, pillarbox the sides, never stretch or crop.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The GBA's native picture: 240 x 160, exactly 3:2. */
const val GAME_WIDTH = 240
const val GAME_HEIGHT = 160

/** Final resample targets, in output height pixels. */
object OutputTarget {
    /** Stage 1 (now): 1080p — 6.75x, game area 1620x1080. */
    const val HEIGHT_1080P = 1080

    /** Stage 2 (later): 4K — 13.5x, game area 3240x2160. */
    const val HEIGHT_4K = 2160

    /** The current stage's target. */
    const val CURRENT_HEIGHT = HEIGHT_1080P
}

/**
 * Framing math, shared by the stub and the real renderer.
 *
 * [gameArea] returns the largest 3:2 rectangle that fits inside a
 * display of [displayWidth] x [displayHeight] without exceeding the
 * current output target's height. The leftover width is pillarbox:
 * the game area is centred and the sides stay charcoal.
 */
object Framing {
    data class Area(val width: Int, val height: Int, val offsetX: Int, val offsetY: Int)

    fun gameArea(
        displayWidth: Int,
        displayHeight: Int,
        targetHeight: Int = OutputTarget.CURRENT_HEIGHT,
    ): Area {
        if (displayWidth <= 0 || displayHeight <= 0) return Area(0, 0, 0, 0)
        val scale = minOf(
            displayWidth.toFloat() / GAME_WIDTH,
            displayHeight.toFloat() / GAME_HEIGHT,
            targetHeight.toFloat() / GAME_HEIGHT,
        ).coerceAtLeast(1f)
        val width = (GAME_WIDTH * scale).toInt()
        val height = (GAME_HEIGHT * scale).toInt()
        return Area(
            width = width,
            height = height,
            offsetX = (displayWidth - width) / 2,
            offsetY = (displayHeight - height) / 2,
        )
    }

    /** Integer upscale factor at the current target (6.75 at 1080p). */
    fun scaleAtTarget(targetHeight: Int = OutputTarget.CURRENT_HEIGHT): Float =
        targetHeight.toFloat() / GAME_HEIGHT
}

/**
 * Minimal frame sink. The session calls [setFrame] once per emulated
 * frame; the player reads [latestFrame] to draw it.
 */
class DisplayRenderer {
    @Volatile
    var latestFrame: Bitmap? = null
        private set

    @Volatile
    var frameConsumed: Boolean = true
        private set

    fun setFrame(bitmap: Bitmap) {
        latestFrame = bitmap
        frameConsumed = false
    }

    /** Which draw path this renderer uses. The stub draws a plain
     *  bitmap; the real renderer reports its GL chain here. */
    fun drawPath(): String = "plain-bitmap"

    /** Called by the player after a frame has been drawn. */
    fun markConsumed() {
        frameConsumed = true
    }
}
