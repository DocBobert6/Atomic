package app.atomic

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

// Atomic — display path (Phase 1: real GLES renderer).
//
// The session hands this a fresh frame Bitmap per emulated frame;
// the GL chain (AtomicGlRenderer, see GlRenderer.kt) draws it.
// There is no fallback picture (alpha.38): if GL is unavailable or
// the chain fails to initialise, the player shows an honest error
// instead of a picture.
//
// Framing is a parameter, not a constant: the final resample target
// comes from the Render resolution setting (Auto / 1080p / 4K, see
// resolveTargetHeight). In every case the rule is the same — scale
// to the limiting dimension, keep the 3:2 game aspect exactly,
// pillarbox the sides, never stretch or crop. The internal render
// target and the on-screen rect are separate: on a 1080p display
// with 4K forced, the chain renders at 3240x2160 and the final
// pass downsamples it to the 1620x1080 screen rect (supersampling).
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

    /**
     * The stage-1 default target, used when no setting has resolved
     * a height yet (benchmark default, framing default). The active
     * height at runtime comes from the Render resolution setting via
     * [resolveTargetHeight]; this constant is not the active target.
     */
    const val CURRENT_HEIGHT = HEIGHT_1080P
}

/**
 * Resolves a Render resolution setting to the internal render
 * target height, in pixels, for a display of [displayWidth] x
 * [displayHeight]. Pure, so the rule is unit-testable (see
 * RenderResolutionTest).
 *
 *   * "1080p" locks the 6.75x path (target 1080), whatever the display.
 *   * "4k" forces the 13.5x path (target 2160), whatever the display.
 *   * "auto" (and any unknown value) follows the display: the
 *     limiting dimension as a height — 1080 on a 1080p display,
 *     2160 on a 4K display, the display's own game-area height on
 *     anything else (e.g. 1440 on a 1440p display).
 */
fun resolveTargetHeight(setting: String, displayWidth: Int, displayHeight: Int): Int =
    when (setting) {
        PresetStore.RESOLUTION_1080P -> OutputTarget.HEIGHT_1080P
        PresetStore.RESOLUTION_4K -> OutputTarget.HEIGHT_4K
        else -> {
            val scale = minOf(
                displayWidth.toFloat() / GAME_WIDTH,
                displayHeight.toFloat() / GAME_HEIGHT,
            ).coerceAtLeast(1f)
            (GAME_HEIGHT * scale).toInt()
        }
    }

/**
 * Framing math for the GL renderer.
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

    /**
     * The internal render target for a resolved height: the GBA
     * picture scaled by targetHeight/160, with no display involved.
     * 1080 -> 1620x1080, 2160 -> 3240x2160. The JINC2 pass renders
     * into this size; the final pass then draws it into the
     * on-screen [gameArea] rect (a downsample when the target is
     * taller than the display allows, e.g. 4K forced on a 1080p
     * display — supersampling — and 1:1 otherwise).
     */
    fun targetGameArea(targetHeight: Int): Area {
        val scale = (targetHeight.coerceAtLeast(1) / GAME_HEIGHT.toFloat())
            .coerceAtLeast(1f)
        return Area(
            width = (GAME_WIDTH * scale).toInt(),
            height = (GAME_HEIGHT * scale).toInt(),
            offsetX = 0,
            offsetY = 0,
        )
    }

    /** Integer upscale factor at the current target (6.75 at 1080p). */
    fun scaleAtTarget(targetHeight: Int = OutputTarget.CURRENT_HEIGHT): Float =
        targetHeight.toFloat() / GAME_HEIGHT
}

/** One frame of per-layer data (Phase 2.1): five RGBA8888 layer
 *  buffers (BG0-3, then OBJ), each 240*160*4 bytes with the core's
 *  flag byte in the alpha channel, plus the 160 per-scanline metadata
 *  structs (160 * 144 bytes). The buffers are owned by the session
 *  and double-buffered there; the GL thread uploads them on the
 *  frame they arrive, before the session reuses that set. */
class LayerFrame(
    val layers: Array<ByteBuffer>,
    val meta: ByteBuffer,
) {
    init {
        require(layers.size == LAYER_COUNT) { "a LayerFrame holds exactly 5 layers" }
    }

    companion object {
        const val LAYER_COUNT = 5
        const val LAYER_BYTES = GAME_WIDTH * GAME_HEIGHT * 4
        const val META_BYTES = ScanlineMeta.FRAME_BYTES
    }
}

/** One frame of tile-dedup data (Phase 2.2): the 4 BG tile-key grids
 *  (81920 bytes: 4 layers x 160 rows x 32 cols of u32 keys) plus the
 *  invalidation state (12424 bytes). The buffers are owned by the
 *  session and double-buffered there; the GL thread reads them on the
 *  frame they arrive, before the session reuses that set.
 *  Layout of [versions] (u32s, native order): palette generations
 *  [0..31], VRAM-slot generations [32..3103], epoch [3104], flags
 *  [3105] (bit 0: grid overflow — drop dedup for the frame). */
class TileFrame(
    val grid: ByteBuffer,
    val versions: ByteBuffer,
) {
    companion object {
        const val GRID_BYTES = 4 * 160 * 32 * 4 // 81920
        const val PALETTE_GENS = 32
        const val VRAM_SLOTS = 3072
        const val VERSIONS_BYTES = (PALETTE_GENS + VRAM_SLOTS) * 4 + 4 + 4 // 12424
        const val EPOCH_INDEX = PALETTE_GENS + VRAM_SLOTS // u32 index in versions
        const val FLAGS_INDEX = EPOCH_INDEX + 1
        const val FLAG_GRID_OVERFLOW = 1
    }
}

/** One frame of affine-supersampling data (Phase 2.5): the game's
 *  VRAM (98304 bytes, raw), the per-scanline palette history (160
 *  rows x 512 entries, RGBA8888, 327680 bytes), and the
 *  invalidation state (136 bytes). The buffers are owned by the
 *  session and double-buffered there; the GL thread uploads them
 *  on the frame they arrive, before the session reuses that set.
 *  Layout of [versions] (u32s, native order): VRAM version [0],
 *  epoch [1], palette generations [2..33]. */
class AffineFrame(
    val vram: ByteBuffer,
    val paletteHistory: ByteBuffer,
    val versions: ByteBuffer,
) {
    companion object {
        const val VRAM_BYTES = 98304
        const val PALETTE_ROWS = 160
        const val PALETTE_COLS = 512
        const val PALETTE_HISTORY_BYTES = PALETTE_ROWS * PALETTE_COLS * 4 // 327680
        const val PALETTE_GENS = 32
        const val VERSIONS_U32 = 2 + PALETTE_GENS // 34
        const val VERSIONS_BYTES = VERSIONS_U32 * 4 // 136
        const val VRAM_VERSION_INDEX = 0
        const val EPOCH_INDEX = 1
        const val PALETTE_GENS_INDEX = 2
    }
}

/**
 * Alpha.63 (item 17): the per-frame affine-sprite (OAM) data for the
 * GL thread. The fork's atomic_oam_* export carries the raw OAM
 * snapshot (1024 bytes: 128 sprites x attr0/1/2 + fill), the
 * per-pixel winning-sprite-index plane (240x160 bytes, 0-127 is the
 * winning sprite's OAM index, 0xFF is none — written by the core's
 * _atomicObjStore alongside the OBJ colour plane), and the
 * per-scanline OAM generations (160 u32s, one per scanline). The
 * buffers are owned by the session and double-buffered there; the
 * GL thread uploads them on the frame they arrive, before the
 * session reuses that set. Layout of [generations] (u32s, native
 * order): one generation per scanline [0..159]; [GENERATIONS_INDEX]
 * is scanline 0's, the reference the shader compares each scanline
 * against. [hasAffineSprite] is decided on the session thread from
 * the decoded OAM (see OamDecode.hasRenderableAffineSprite): when
 * false the GL thread skips the sprite pass entirely.
 */
class OamFrame(
    val oam: ByteBuffer,
    val spriteIndex: ByteBuffer,
    val generations: ByteBuffer,
    val hasAffineSprite: Boolean,
) {
    companion object {
        const val OAM_BYTES = 1024
        const val SPRITE_INDEX_BYTES = 240 * 160 // 38400
        const val GENERATIONS_U32 = 160
        const val GENERATIONS_BYTES = GENERATIONS_U32 * 4 // 640
        const val GENERATIONS_INDEX = 0
        const val SPRITE_INDEX_NONE = 0xFF
    }
}

/**
 * Alpha.27 (P4): the per-frame bitmap-copy skip decision. Pure, so the
 * rule is unit-testable (see BitmapCopySkipTest).
 *
 * The 150 KiB `Bitmap.createBitmap` copy in [DisplayRenderer.setFrame]
 * is dead weight on the layer path — the GL thread never reads the
 * bitmap when a layer frame is pending (onDrawFrame clears the slot
 * without uploading it). So the copy is skipped exactly when the
 * layer chain will draw this frame:
 *
 *   * [layersEnabled] — the preset wants the layer path at all;
 *   * [glReady] — a GL renderer is bound (false before the first
 *     frame's view exists, so the first frames always copy);
 *   * [glFailed] — false (a failed chain draws nothing: the player
 *     shows the error and stops the session, so no frame should
 *     arrive after failure — copying one already in flight is the
 *     safe direction, at the cost of one copy);
 *   * [layerFramePending] — a layer frame is actually in the slot
 *     for this frame. This is the transition guard: the session's
 *     layer fetch can fail for a frame (deliverLayers just skips
 *     it), and then onDrawFrame degrades to the Phase 1 chain from
 *     the composited Bitmap — so a frame with no layer frame must
 *     still copy, or the Phase 1 chain would draw a stale bitmap. A
 *     persistent fetch failure therefore keeps copying every frame
 *     (live Phase 1 picture) instead of freezing on one stale
 *     bitmap. The check is read at effect time, by which point the
 *     session thread has normally already delivered this frame's
 *     layers (the Bitmap lands last — alpha.22); if the effect ever
 *     races ahead of the delivery, the safe direction is taken and
 *     the frame copies.
 */
fun shouldSkipBitmapCopy(
    layersEnabled: Boolean,
    glReady: Boolean,
    glFailed: Boolean,
    layerFramePending: Boolean,
): Boolean = layersEnabled && glReady && !glFailed && layerFramePending

/**
 * Alpha.38: the pure core of [DisplayRenderer.drawPath] — which
 * draw-path label a renderer state reports. Pure, so the label
 * table is unit-testable without a GL view (see GlFailureTest).
 *
 *   * failed chain → "gl:failed" (the player shows the error);
 *   * no GL view yet → "gl:pending" (boot, before the first draw);
 *   * otherwise the chain that actually drew, or the chain name
 *     when nothing has drawn yet.
 */
internal fun drawPathLabel(
    glViewPresent: Boolean,
    glFailed: Boolean,
    activeChain: String?,
    chainName: String?,
): String = when {
    glFailed -> "gl:failed"
    !glViewPresent -> "gl:pending"
    else -> activeChain?.takeIf { it.isNotEmpty() } ?: chainName ?: "gl:pending"
}

/**
 * Frame sink + GL host. The session calls [setFrame] once per
 * emulated frame; the GL view renders on demand (RENDERMODE_WHEN_DIRTY)
 * and the chain reads [pendingFrame] (Phase 1) or the layer slots.
 *
 * The frame Bitmap is double-buffered and reused by the session, so
 * [setFrame] takes a copy: the GL thread may upload it after the
 * session has already overwritten the original. The copy is NOT
 * fallback-only (alpha.38): the Phase 1 chain draws from it when
 * layers are off, and the layer chain degrades to it when a layer
 * frame is missing — removing it would break both.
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
    var frameConsumed: Boolean = true
        private set

    /**
     * Alpha.72 (A): input since the last GL draw. Set by the UI
     * thread on any gameplay input event (touch buttons, stick,
     * gamepad) and consumed by the GL thread once per drawFrame —
     * any input forces a fresh draw, so a frame can never go stale
     * on an input the fingerprint has not seen yet. A set-and-clear
     * that races a draw is safe in both directions: the flag is
     * either seen (draw) or seen on the next frame (draw then).
     */
    private val inputDirty = AtomicBoolean(false)

    /** UI thread: an input event happened — the next frame draws. */
    fun noteInput() {
        inputDirty.set(true)
    }

    /** GL thread: true when any input arrived since the last call. */
    fun takeInputDirty(): Boolean = inputDirty.getAndSet(false)

    /** The next frame for the GL thread to upload, or null. */
    @Volatile
    var pendingFrame: Bitmap? = null
        private set

    /** The next per-layer frame for the GL thread to upload, or null.
     *  Set by the session when layer mode is on and the core
     *  delivered layers; the GL thread uploads it and clears the
     *  slot. Null means "no layer frame for this frame" — the GL
     *  thread then draws the Phase 1 chain from [pendingFrame]. */
    @Volatile
    var pendingLayers: LayerFrame? = null
        private set

    /** The next tile-dedup frame for the GL thread, or null. Set by
     *  the session when dedup is on and the core delivered tiles;
     *  the GL thread reads it alongside [pendingLayers] and clears
     *  the slot. Null means "no tile frame for this frame" — the
     *  layer chain runs without dedup (the full-screen MMPX pass). */
    @Volatile
    var pendingTiles: TileFrame? = null
        private set

    /** The next affine frame for the GL thread, or null. Set by the
     *  session when layers are on and the core delivered affine
     *  data; the GL thread uploads it alongside [pendingLayers]
     *  and clears the slot. Null means "no affine data for this
     *  frame" — affine layers just take the MMPX pass for the
     *  frame. */
    @Volatile
    var pendingAffine: AffineFrame? = null
        private set

    /**
     * Alpha.22 double-render fix: exactly one render request per
     * emulated frame. The frame's deliveries arrive on two threads
     * (layers/tiles/affine on the session thread, the Bitmap on the
     * main thread via [setFrame]), so neither side alone knows the
     * frame is complete — the gate is the meeting point. See
     * [FrameRenderGate].
     */
    val frameGate = FrameRenderGate()

    /** True once the GL chain has failed; the player falls back to the
     *  Compose Image path. Set only on the GL thread. */
    @Volatile
    var glFailed: Boolean = false
        private set

    /** Called (on the GL thread) the first time the chain fails. The
     *  player uses it to show the error (alpha.38). F15
     *  (alpha.33): @Volatile — written on the main thread (GameGlView
     *  assigns it in DisposableEffect), read on the GL thread in
     *  onGlFailed(). */
    @Volatile
    var onGlUnavailable: (() -> Unit)? = null

    // F15 (alpha.33): @Volatile — set in attachGlView (main thread),
    // read from the emu/main threads (setFrame/noteFrameLanded/
    // commitFrame/drawPath).
    @Volatile
    private var glView: GLSurfaceView? = null

    fun setFrame(bitmap: Bitmap) {
        val copy = Bitmap.createBitmap(bitmap)
        pendingFrame = copy
        frameConsumed = false
        // Alpha.22: the Bitmap alone does not complete the frame —
        // the session may not have delivered its layers yet. The
        // gate requests the render, exactly once, when both sides
        // have reported (or now, if the session already finished).
        if (frameGate.onFrameLanded()) glView?.requestRender()
    }

    /**
     * Alpha.27 (P4): the frame Bitmap landed, but on the layer path
     * there is no bitmap to hand the GL thread — it reads the layer
     * slots, not the bitmap. Only runs the frame gate (which requests
     * the render when the session has also finished delivering, exactly
     * as [setFrame] does). The caller must have decided via
     * [shouldSkipBitmapCopy] that the copy is safe to skip for this
     * frame; the non-layer path still uses [setFrame], so
     * [pendingFrame] keeps flowing exactly as before whenever the
     * layer chain is not drawing.
     */
    fun noteFrameLanded() {
        if (frameGate.onFrameLanded()) glView?.requestRender()
    }

    /** Called by the GL thread once it has uploaded [bitmap]. Only
     *  clears the pending slot if no newer frame has arrived since. */
    fun clearPendingFrame(bitmap: Bitmap) {
        if (pendingFrame === bitmap) pendingFrame = null
    }

    /** Hands a per-layer frame to the GL thread (Phase 2.1). Slot
     *  assignment only — no requestRender(): the frame is not
     *  complete until the session has finished delivering it; the
     *  gate requests the render once, via [commitFrame] (alpha.22). */
    fun setLayers(frame: LayerFrame) {
        pendingLayers = frame
    }

    /** Called by the GL thread once it has uploaded [frame]. Only
     *  clears the pending slot if no newer layer frame has arrived. */
    fun clearPendingLayers(frame: LayerFrame) {
        if (pendingLayers === frame) pendingLayers = null
    }

    /** Hands a tile-dedup frame to the GL thread (Phase 2.2). The
     *  tile frame rides alongside its layer frame; the GL thread
     *  reads both on the frame they arrive. Slot assignment only —
     *  no requestRender() (alpha.22: the gate requests once per
     *  frame, via [commitFrame]). */
    fun setTiles(frame: TileFrame) {
        pendingTiles = frame
    }

    /** Called by the GL thread once it has read [frame]. Only
     *  clears the pending slot if no newer tile frame has arrived. */
    fun clearPendingTiles(frame: TileFrame) {
        if (pendingTiles === frame) pendingTiles = null
    }

    /** Hands an affine frame to the GL thread (Phase 2.5). The
     *  affine frame rides alongside its layer frame; the GL thread
     *  uploads it on the frame it arrives. Slot assignment only —
     *  no requestRender() (alpha.22: the gate requests once per
     *  frame, via [commitFrame]). */
    fun setAffine(frame: AffineFrame) {
        pendingAffine = frame
    }

    /** Called by the GL thread once it has uploaded [frame]. Only
     *  clears the pending slot if no newer affine frame has
     *  arrived. */
    fun clearPendingAffine(frame: AffineFrame) {
        if (pendingAffine === frame) pendingAffine = null
    }

    /** The next OAM frame for the GL thread, or null. Set by the
     *  session when layers are on and the core delivered OAM data;
     *  the GL thread uploads it alongside [pendingLayers] and
     *  clears the slot. Null means "no OAM data for this frame" —
     *  affine sprites just take the ScaleFX pass for the frame. */
    @Volatile
    var pendingOam: OamFrame? = null
        private set

    /** Hands an OAM frame to the GL thread (alpha.63). The OAM frame
     *  rides alongside its layer frame; the GL thread uploads it on
     *  the frame it arrives. Slot assignment only — no
     *  requestRender() (alpha.22: the gate requests once per frame,
     *  via [commitFrame]). */
    fun setOam(frame: OamFrame) {
        pendingOam = frame
    }

    /** Called by the GL thread once it has uploaded [frame]. Only
     *  clears the pending slot if no newer OAM frame has
     *  arrived. */
    fun clearPendingOam(frame: OamFrame) {
        if (pendingOam === frame) pendingOam = null
    }

    /**
     * Session thread, called by PlayerSession after it has finished
     * delivering a frame (after deliverAffine, the last delivery):
     * the frame is complete. Requests a render iff the frame Bitmap
     * has also landed (alpha.22: exactly one request per frame, by
     * whichever side completes the frame second).
     */
    fun commitFrame() {
        if (frameGate.onFrameComplete()) glView?.requestRender()
    }

    /** Called by the GL view's owner once the view exists. */
    fun attachGlView(view: GLSurfaceView) {
        glView = view
    }

    /**
     * Alpha.67: the GL view's surface, for a PixelCopy picture
     * capture — null before the view exists or after it is gone.
     * The capture reads the surface as presented; it never
     * redraws, so a paused game captures the paused frame.
     */
    fun glSurface(): Surface? = glView?.holder?.surface

    /**
     * Alpha.67: the GL view's size in pixels, for sizing the
     * PixelCopy target bitmap — null before the view exists.
     */
    fun glViewSize(): Pair<Int, Int>? = glView?.let { it.width to it.height }

    /** Called by the GL renderer when the chain fails for good. */
    fun onGlFailed() {
        glFailed = true
        // Alpha.25: the benchmark harness records the failure, so a
        // capture on a failed chain is flagged, never passed.
        Benchmark.noteGlFailed()
        onGlUnavailable?.invoke()
    }

    /** Which draw path this renderer uses: the GL chain (e.g.
     *  "gl:dedither>scalefx3x+raa>jinc2>rcas"); "gl:pending" before
     *  the GL view exists, "gl:failed" once the chain has failed
     *  (alpha.38 — there is no plain-bitmap path any more). */
    fun drawPath(): String {
        // Alpha.22: chainName() always builds the Phase 1 label; the
        // renderer already tracks which chain actually drew in
        // activeChain — report that, so the benchmark JSON tells the
        // truth about the chain that drew the frames.
        return drawPathLabel(
            glViewPresent = glView != null,
            glFailed = glFailed,
            activeChain = glRenderer?.activeChain,
            chainName = glRenderer?.chainName(),
        )
    }

    /** The GL renderer bound to this host, if the player created one. */
    @Volatile
    var glRenderer: AtomicGlRenderer? = null

    /** Called by the player after a frame has been drawn. */
    fun markConsumed() {
        frameConsumed = true
    }
}
