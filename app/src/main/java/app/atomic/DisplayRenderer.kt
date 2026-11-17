package app.atomic

import android.graphics.Bitmap
import android.opengl.GLSurfaceView

// Atomic — display path (Phase 1: real GLES renderer).
//
// The session hands this a fresh frame Bitmap per emulated frame;
// the GL chain (AtomicGlRenderer, see GlRenderer.kt) draws it, and
// the Compose Image path in GameScreen stays as the no-GL fallback
// when GL is unavailable or the chain fails to initialise.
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

    /** The current stage's target. Change this one constant for 4K:
     *  the chain is resolution-independent, so nothing else moves —
     *  Framing.gameArea() and the JINC2 target follow it. */
    const val CURRENT_HEIGHT = HEIGHT_1080P
}

/**
 * Framing math, shared by the GL renderer and the fallback path.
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
 * Frame sink + GL host. The session calls [setFrame] once per
 * emulated frame; the GL view renders on demand (RENDERMODE_WHEN_DIRTY)
 * and the Compose Image fallback reads [latestFrame].
 *
 * The frame Bitmap is double-buffered and reused by the session, so
 * [setFrame] takes a copy: the GL thread may upload it after the
 * session has already overwritten the original.
 */
class DisplayRenderer {
    /** Resolved per-game preset (upscaler + de-dither). Set by the
     *  player before the GL view starts; read by the GL thread. */
    @Volatile
    var preset: PresetStore.ResolvedPreset = PresetStore.resolve(
        PresetStore.defaultPreset(),
        GlobalDisplayDefaults(),
    )

    @Volatile
    var latestFrame: Bitmap? = null
        private set

    @Volatile
    var frameConsumed: Boolean = true
        private set

    /** The next frame for the GL thread to upload, or null. */
    @Volatile
    var pendingFrame: Bitmap? = null
        private set

    /** True once the GL chain has failed; the player falls back to the
     *  Compose Image path. Set only on the GL thread. */
    @Volatile
    var glFailed: Boolean = false
        private set

    /** Called (on the GL thread) the first time the chain fails. The
     *  player uses it to switch to the fallback path. */
    var onGlUnavailable: (() -> Unit)? = null

    private var glView: GLSurfaceView? = null

    fun setFrame(bitmap: Bitmap) {
        val copy = Bitmap.createBitmap(bitmap)
        latestFrame = copy
        pendingFrame = copy
        frameConsumed = false
        glView?.requestRender()
    }

    /** Called by the GL thread once it has uploaded [bitmap]. Only
     *  clears the pending slot if no newer frame has arrived since. */
    fun clearPendingFrame(bitmap: Bitmap) {
        if (pendingFrame === bitmap) pendingFrame = null
    }

    /** Called by the GL view's owner once the view exists. */
    fun attachGlView(view: GLSurfaceView) {
        glView = view
    }

    /** Called by the GL renderer when the chain fails for good. */
    fun onGlFailed() {
        glFailed = true
        onGlUnavailable?.invoke()
    }

    /** Which draw path this renderer uses: the GL chain (e.g.
     *  "gl:dedither>scalefx3x+raa>jinc2>rcas"), or "plain-bitmap"
     *  while GL is unavailable or has failed. */
    fun drawPath(): String {
        val gl = glView
        if (gl == null || glFailed) return "plain-bitmap"
        return glRenderer?.chainName() ?: "plain-bitmap"
    }

    /** The GL renderer bound to this host, if the player created one. */
    @Volatile
    var glRenderer: AtomicGlRenderer? = null

    /** Called by the player after a frame has been drawn. */
    fun markConsumed() {
        frameConsumed = true
    }
}
