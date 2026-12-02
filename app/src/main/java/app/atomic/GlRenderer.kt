package app.atomic

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

// Atomic — Phase 1 display chain, GLES 3.0 renderer.
//
// Chain order (fixed by the plan; never any known-bad ordering):
//   de-dither @1x (Atomic's own pass; mdapt is NOT used) — optional,
//     skipped entirely when the preset turns de-dither off
//   -> upscaler: ScaleFX 3x + rAA (default), or MMPX 2x (per-game)
//      xBRZ has no verified GPU implementation in this pipeline, so a
//      preset asking for xbrz falls back to ScaleFX (see chainName())
//   -> JINC2-sharper resample to the game area (1620x1080 at 1080p)
//   -> RCAS gentle sharpen LAST, straight to the screen
//   Interframe blending: OFF, always. Colour correction: NOT here —
//   it happens in the core (bridge track); this renderer adds no
//   second gamma/colour pass.
//
// Two rules the chain must never break again (alpha.6; both were
// broken and both showed on Robert's Pixel 10a):
//   1. Target pool: a render target is never handed out twice in
//      one frame. The chain re-reads some textures later in the
//      same frame (ScaleFX pass 4 reads the chain source; pass 2
//      reads the pass-0 output), so the old first-fit reuse let
//      ScaleFX pass 1 render into the chain-source texture with
//      de-dither on — pass 4 then sampled tag data as colours and
//      the screen filled with random RGB speckles. See
//      selectReusableTarget() and the per-frame used set.
//   2. Orientation: every FBO pass toggles the image vertically
//      (an FBO texture's v=0 is the bottom row of what was
//      rendered; a bitmap texture's v=0 is the top row), so the
//      final screen pass must sample its input flipped whenever
//      the FBO-pass count is odd — which is exactly when de-dither
//      is on. Without that, MMPX + de-dither shows upside down
//      (and ScaleFX + de-dither would too, once the speckles are
//      gone). See chainNeedsFinalFlip().
//
// Cost shape (the survey's budget): the expensive pattern work runs
// at 1x-3x intermediates (240x160 / 720x480 / 480x320); only JINC2
// and RCAS touch full game-area resolution — two full-res passes,
// not ten. The chain is resolution-independent: the Render
// resolution setting (Auto / 1080p / 4K) resolves a target height
// (see resolveTargetHeight), JINC2 renders into the internal game
// area at that height, and the final pass draws it into the
// on-screen game-area rect. On a 1080p display with 4K forced the
// final pass downsamples 3240x2160 to 1620x1080 (supersampling);
// the game target uses linear filtering so that downsample is a
// real filter, not a point sample.
//
// A resolution change must rebuild the render-target pool (see
// runChain): the pool is keyed by size, and the game target lives
// at the internal area size, so a stale pool across a change would
// hand the chain a target of the old size. The pool is dropped and
// rebuilt whenever the resolved height changes — never reused
// across the change.
//
// Shaders live in app/src/main/assets/shaders/. The libretro passes
// (ScaleFX, rAA, JINC2, RCAS) are MIT adaptations to ES 3.00 — see
// scripts/adapt-shaders.py; dedither + mmpx are Atomic's own code.
// SPDX-License-Identifier: GPL-3.0-or-later

private const val TAG = "AtomicGL"

/** Which extra texture a pass reads besides its main input. */
internal enum class Extra {
    NONE,
    /** ScaleFX pass 2 reads the pass-0 metric output. */
    PASS0,
    /** ScaleFX pass 4 reads the chain source (the de-dithered frame). */
    SOURCE,
}

internal data class PassSpec(
    val name: String,
    val vertAsset: String,
    val fragAsset: String,
    /** Output width/height as a multiple of the input size. */
    val outScaleX: Float,
    val outScaleY: Float,
    val extra: Extra = Extra.NONE,
    /** Sample the input vertically flipped. Only the layer
     *  ScaleFX downsample uses this (alpha.23): six FBO passes
     *  is even, so without the flip the 2x texture would be
     *  unflipped and break the per-texture once-flipped
     *  invariant. The final screen pass has its own flipV
     *  parameter (drawPassToScreen) and does not use this. */
    val flipV: Boolean = false,
) {
    init {
        require(outScaleX > 0f && outScaleY > 0f) { "PassSpec $name has a non-positive scale" }
    }
}

private class GlTarget(val width: Int, val height: Int) {
    var fbo = 0
    var texture = 0
    var floatFormat = false
    /** Min/mag filtering this target was created with (see
     *  [getTarget]): the pool is keyed by size only, so the
     *  filter is part of the reuse decision, not the key. */
    var linearFilter = false
}

/**
 * Alpha.30 (audit S6 + S7): the GL failure latch. The renderer owns
 * one of these; it is the only state that decides whether the GL
 * path is live.
 *
 * S6 — any throw in onDrawFrame latches the failure ([markFailed]):
 * the next frame early-returns to charcoal and the host is told
 * (onGlFailed) so the player shows the error and stops the session,
 * instead of audio and a black screen.
 *
 * S7 — a successful surface rebuild clears the latch
 * ([clearOnSurfaceRebuilt]): the programs, targets, and textures
 * are all fresh on the new context, so a latch from the old context
 * is stale. If the failure repeats on the new context the next
 * frame re-latches (see failGl in the renderer), so a genuinely
 * broken chain stays failed instead of flapping.
 *
 * Pure so the latch contract is unit-testable without GL (see
 * GlFailureLatchTest). The renderer calls markFailed from its
 * failure path and clearOnSurfaceRebuilt at the end of
 * onSurfaceCreated; the wiring itself is verified by inspection.
 */
internal class GlFailureLatch {
    @Volatile
    var failed: Boolean = false
        private set

    /** S6: latch a failure. Idempotent — already failed stays failed. */
    fun markFailed() {
        failed = true
    }

    /** S7: a successful surface rebuild unlatches. Idempotent. */
    fun clearOnSurfaceRebuilt() {
        failed = false
    }
}

/**
 * Alpha.70 — the alpha.63 affine-sprite pass, FIXED and re-enabled.
 * The alpha.66 revert is lifted: the host GL run of the real shader
 * (alpha.70 proof) showed the flip was in the pass-through, not the
 * affine math — the ScaleFX 2x texture is an FBO output written
 * flipped once, and the shader sampled it as if unflipped. The
 * shader now mirrors the pass-through row, and the pass renders the
 * sprite layer the right way up, upscaled. Alpha.71 removed the
 * OAM fallback (Robert's standing rule: no fallbacks in the
 * final product) — a drawOamAffinePass throw now reaches failGl
 * like any other chain failure; the failure export stays.
 */
internal const val OAM_AFFINE_PASS_ENABLED = true

private class GlProgram(val vertAsset: String, val fragAsset: String) {
    var id = 0
    var compiled = false
}

/**
 * Pure target-pool selection: the first available texture that is
 * neither an input of the current pass nor already handed out this
 * frame, or null when a new target must be created. Kept pure so
 * the pool rule is unit-testable without GL (see GlChainTest).
 */
internal fun selectReusableTarget(
    textures: List<Int>,
    exclude: Set<Int>,
    usedThisFrame: Set<Int>,
): Int? = textures.firstOrNull { it !in exclude && it !in usedThisFrame }

/**
 * Alpha.46: the filter-aware form of [selectReusableTarget].
 * [targets] pairs each texture with the min/mag filtering it was
 * created with; only a texture whose filter matches [wantLinear]
 * may be reused. Without this, the pool — keyed by size only —
 * would hand the hybrid stage's LINEAR guide request a NEAREST
 * texture left over from the bilateral's output (same
 * 1620x1080 size), silently turning the guide's bilinear sample
 * into a point sample (and, the other way, the LINEAR game
 * target could come back NEAREST, losing the 4K supersampling
 * filter). Pure so the rule is unit-testable without GL.
 */
internal fun selectReusableTargetFiltered(
    targets: List<Pair<Int, Boolean>>,
    wantLinear: Boolean,
    exclude: Set<Int>,
    usedThisFrame: Set<Int>,
): Int? = selectReusableTarget(
    targets.filter { it.second == wantLinear }.map { it.first },
    exclude,
    usedThisFrame,
)

/**
 * Pure per-frame bookkeeping for render-target reuse. The renderer
 * owns the GL objects; this class owns only the rule: a target is
 * never handed out twice in one frame, because the chain re-reads
 * some textures later in the same frame (ScaleFX pass 4 reads the
 * chain source; pass 2 reads the pass-0 output). [beginFrame]
 * resets the used set; the pools themselves persist across frames.
 */
internal class FrameTargetPool {
    private val usedThisFrame = mutableSetOf<Int>()

    fun beginFrame() {
        usedThisFrame.clear()
    }

    /** The first texture in [textures] that may be reused for a pass
     *  whose inputs are [exclude], or null when a new target must be
     *  created. A reused texture is marked handed out. */
    fun select(textures: List<Int>, exclude: Set<Int>): Int? {
        val tex = selectReusableTarget(textures, exclude, usedThisFrame)
        if (tex != null) usedThisFrame += tex
        return tex
    }

    /** The filter-aware form of [select]: [targets] pairs each
     *  texture with the filtering it was created with, and only a
     *  texture whose filter matches [wantLinear] may be reused
     *  (see selectReusableTargetFiltered). A reused texture is
     *  marked handed out. */
    fun selectFiltered(
        targets: List<Pair<Int, Boolean>>,
        wantLinear: Boolean,
        exclude: Set<Int>,
    ): Int? {
        val tex = selectReusableTargetFiltered(targets, wantLinear, exclude, usedThisFrame)
        if (tex != null) usedThisFrame += tex
        return tex
    }

    /** Record a freshly created texture as handed out this frame. */
    fun recordCreated(texture: Int) {
        usedThisFrame += texture
    }
}

/**
 * How many FBO passes the chain for [preset] runs before the final
 * screen pass. Every FBO pass toggles the image vertically (an FBO
 * texture's v=0 is the bottom row of what was rendered; a bitmap
 * texture's v=0 is the top row), so the parity of this count decides
 * whether the final pass must sample its input flipped.
 */
internal fun chainFboPassCount(preset: PresetStore.ResolvedPreset): Int {
    var count = 0
    if (preset.deDither) count++
    count += when (preset.upscaler) {
        PresetStore.UPSCALER_MMPX -> 1 // mmpx 2x
        else -> 7 // scalefx0-4 + raa0-1 (xBRZ falls back to ScaleFX)
    }
    count++ // jinc2; rcas renders to the screen, not an FBO
    return count
}

/** True when the final screen pass must sample its input flipped
 *  vertically, i.e. when the FBO-pass count is odd. */
internal fun chainNeedsFinalFlip(preset: PresetStore.ResolvedPreset): Boolean =
    chainFboPassCount(preset) % 2 == 1

/**
 * Alpha.44 (shape b): the layer chain's composite target — the
 * 2x grid (480x320), not the game area. The composite decides
 * priority per 2x texel there, and the hybrid final stage
 * (alpha.46) takes it to the game area. Pure so the size is
 * unit-testable.
 */
internal fun layerCompositeTargetSize(): Pair<Int, Int> =
    GAME_WIDTH * 2 to GAME_HEIGHT * 2

/**
 * The per-layer chain name for the given toggles, without a
 * renderer (see [AtomicGlRenderer.layerChainName]). Alpha.46
 * shape S2b: the composite runs at the 2x grid
 * (`composite2x`), then the jinc2×xBR hybrid final stage
 * (`hybrid-jinc2-xbr`) takes it to the game area, RCAS last.
 */
internal fun layerChainNameFor(ditherEnabled: Boolean, debandingEnabled: Boolean): String {
    val dither = if (ditherEnabled) "dither>" else ""
    val deband = if (debandingEnabled) "deband>" else ""
    return "gl:layers>$deband$dither" + "scalefx2x>composite2x>hybrid-jinc2-xbr>rcas"
}

/**
 * Alpha.46 (shape S2b): the hybrid final stage's six passes, in
 * order, for the given internal game-area size. The scales are
 * relative to each pass's input: xbr-lv2 pass0 runs 1x on the
 * 480x320 composite, pass1 upscales 3x to 1440x960, b-spline-x
 * stretches to the game-area width, b-spline-y to the game-area
 * height (the guide), the jinc2-bilateral resamples the composite
 * to the game area, and deblur-fast runs 1x into the game target
 * (sRGB-encoding there — the last linear-light pass). Pure so
 * the order and scales are unit-testable; the wiring (which
 * texture each pass reads — the bilateral and pass1 also read
 * the composite as their extra input) lives in runLayerChain
 * and is verified by inspection (see INSPECTION.md).
 */
internal fun hybridFinalStageSteps(
    internalWidth: Int,
    internalHeight: Int,
): List<PassSpec> {
    val xbr3xWidth = GAME_WIDTH * 2 * 3
    val xbr3xHeight = GAME_HEIGHT * 2 * 3
    return listOf(
        PassSpec("xbr-lv2-pass0", "xbr-lv2-pass0.vert", "xbr-lv2-pass0.frag", 1f, 1f),
        PassSpec("xbr-lv2-pass1", "xbr-lv2-pass1.vert", "xbr-lv2-pass1.frag", 3f, 3f),
        PassSpec(
            "b-spline-x", "b-spline-x.vert", "b-spline-x.frag",
            internalWidth.toFloat() / xbr3xWidth, 1f,
        ),
        PassSpec(
            "b-spline-y", "b-spline-y.vert", "b-spline-y.frag",
            1f, internalHeight.toFloat() / xbr3xHeight,
        ),
        PassSpec("jinc2-bilateral", "jinc2-bilateral.vert", "jinc2-bilateral.frag", 1f, 1f),
        PassSpec("deblur-fast", "deblur-fast.vert", "deblur-fast.frag", 1f, 1f),
    )
}

/**
 * The per-layer ScaleFX 2x sequence (alpha.23): ScaleFX 3x verbatim
 * (passes 0–4) + a bilinear downsample 3x→2x. Six FBO passes per
 * layer; only the LAST writes the layer's 2x target — the five
 * ScaleFX passes write pool targets, and the downsample writes the
 * given target, so the §5.3 per-texture invariant (each 2x target
 * written by exactly one FBO pass) still holds. The downsample is
 * drawn flipped (flipV): six passes is even, so without the flip
 * the 2x texture would be unflipped and the composite would read
 * it upside down. Passes 1–3 are the Phase 1 shaders verbatim;
 * pass 0 and pass 4 are layer variants (scalefx-layer-pass0/4):
 * pass 0 decodes its inputs to linear light (the layer chain is
 * linear), pass 4 decodes the selected colour to linear and
 * overrides alpha with the centre texel's flag byte. No RAA: it
 * blends colours and hardcodes alpha 1.0, which would wipe the
 * flags the composite reads. The affine (2.5) and bitmap (2.8)
 * producers are NOT in this list — they are not MMPX and stay.
 */
internal fun layerScalefxSteps(): List<PassSpec> = listOf(
    PassSpec("scalefx-layer0", "scalefx-pass0.vert", "scalefx-layer-pass0.frag", 1f, 1f),
    PassSpec("scalefx1", "scalefx-pass1.vert", "scalefx-pass1.frag", 1f, 1f),
    PassSpec("scalefx2", "scalefx-pass2.vert", "scalefx-pass2.frag", 1f, 1f, Extra.PASS0),
    PassSpec("scalefx3", "scalefx-pass3.vert", "scalefx-pass3.frag", 1f, 1f),
    PassSpec("scalefx-layer4", "scalefx-pass4.vert", "scalefx-layer-pass4.frag", 3f, 3f, Extra.SOURCE),
    PassSpec(
        "scalefx-downsample2x", "common.vert", "scalefx-downsample-2x.frag",
        2f / 3f, 2f / 3f, flipV = true,
    ),
)

/**
 * Fill UV rect for the atlas cell (cx, cy): the (u0, v0, u1, v1)
 * rect of the cell's 8x8 region in the 240x160 layer texture,
 * returned as a FloatArray in that order. Pure so the arithmetic
 * is unit-testable without GL (see TileGridGuardTest). The rect is
 * exactly the cell region — not inset, not clamped, not
 * tile-relative — so the 2x shader's ±2 halo reads the true
 * neighbours from the layer texture (Phase 2.3 guard,
 * PHASE-2-3-PLAN.md §4.1). Extracted verbatim from the
 * pre-alpha.59 [drawFillQuads]; behaviour-identical by
 * construction. The sheet pass-4 uv2 rect is this cell rect
 * (see [pass4Quads]).
 */
internal fun fillUvForCell(cx: Int, cy: Int): FloatArray {
    val u0 = cx * 8f / GAME_WIDTH
    val u1 = (cx * 8 + 8f) / GAME_WIDTH
    val v0 = cy * 8f / GAME_HEIGHT
    val v1 = (cy * 8 + 8f) / GAME_HEIGHT
    return floatArrayOf(u0, v0, u1, v1)
}

/**
 * The cell keys of one BG layer, in cell order (cy-major, 30×20).
 * Pure: the same key computation [stampLayer] used to do inline per
 * cell, extracted so the fill plan is testable without GL. `data` is
 * the frame's [TileFrameData]; `layer` is the BG layer (0..3).
 */
internal fun layerCellKeys(data: TileFrameData, layer: Int): LongArray {
    val keys = LongArray(TileKey.CELLS_X * TileKey.CELLS_Y)
    val flags = data.flags[layer]
    val hofs = data.bgHofs[layer]
    val vofs = data.bgVofs[layer]
    var ki = 0
    for (cy in 0 until TileKey.CELLS_Y) {
        for (cx in 0 until TileKey.CELLS_X) {
            keys[ki++] = TileKey.cellKey(
                data.grid, flags, data.palGen, data.vramGen, data.epoch,
                hofs, vofs, layer, cx, cy,
            )
        }
    }
    return keys
}

/**
 * One layer's fill decision: the atlas slots for every cell (for
 * [drawStampQuads]) plus the distinct fills to stamp (each as
 * (cx, cy, slot) — the caller assigns sheet grid indices when it
 * combines both layers' fills). Null when the layer does not fit
 * the remaining cap and must fall back to the full pass.
 *
 * Alpha.59 engagement fix: the cap counts DISTINCT missed keys, not
 * missed cells. The old check (`nMiss > FILL_CAP_PER_FRAME -
 * fillsUsed`) counted missed cells — up to 600 per layer — so a cold
 * atlas never warmed up (0 fills over 190 frames). Distinct keys are
 * what the atlas actually allocates, so counting them lets the atlas
 * warm progressively (steady state ~33 fills/frame; see
 * measurements/fill-cap-proof/REPORT.md).
 */
internal data class FillPlan(
    val fills: List<Triple<Int, Int, Int>>,
    val slots: IntArray,
) {
    // No body: the fields above are the whole plan. The braces
    // exist so the pure-test runner's brace-matching extractor can
    // find the end of this declaration (alpha.29 lesson: a brace-less
    // declaration swallows the following one).
}

internal fun planFills(atlas: TileAtlas, keys: LongArray): FillPlan? {
    val slots = IntArray(keys.size)
    val missIdx = IntArray(keys.size)
    var nMiss = 0
    for (i in keys.indices) {
        val slot = atlas.lookup(keys[i])
        if (slot >= 0) slots[i] = slot else missIdx[nMiss++] = i
    }
    // Distinct missed keys, not missed cells (see the class doc).
    var distinctMiss = 0
    val seen = HashSet<Long>(nMiss)
    for (j in 0 until nMiss) {
        if (seen.add(keys[missIdx[j]])) distinctMiss++
    }
    if (distinctMiss > TileAtlas.FILL_CAP_PER_FRAME - atlas.fillsUsed) return null
    val fills = ArrayList<Triple<Int, Int, Int>>(distinctMiss)
    for (j in 0 until nMiss) {
        val i = missIdx[j]
        val slot = atlas.allocate(keys[i])
        if (slot < 0) return null // cap reached (defensive — the check above should have prevented it)
        slots[i] = slot
        if (fills.none { it.third == slot }) {
            fills.add(Triple(i % TileKey.CELLS_X, i / TileKey.CELLS_X, slot))
        }
    }
    return FillPlan(fills, slots)
}

/**
 * The GLES chain. Constructed on the UI thread (it only holds the
 * asset manager); all GL work happens on the GLSurfaceView thread
 * inside [onSurfaceCreated]/[onDrawFrame].
 */
class AtomicGlRenderer(
    context: Context,
    private val host: DisplayRenderer,
) : GLSurfaceView.Renderer {

    private val assets = context.applicationContext.assets

    /** App-private filesDir, for the graphics-failure report (GlFailureReport). */
    private val filesDir = context.applicationContext.filesDir

    private val programs = mutableMapOf<String, GlProgram>()
    /** One pool per size: a pass must never render into a target whose
     *  texture it is also reading (an FBO feedback loop is undefined
     *  behaviour), so getTarget() hands out a different target than
     *  the pass's input and extra textures. */
    private val targets = mutableMapOf<Pair<Int, Int>, MutableList<GlTarget>>()

    /** Texture ids handed out as render targets in the current frame.
     *  A target is never handed out twice in one frame: the chain
     *  re-reads some textures later in the same frame (ScaleFX pass 4
     *  reads the chain source; pass 2 reads the pass-0 output), so
     *  reusing one as another pass's output would clobber data the
     *  chain still needs. Cleared at the top of runChain(). */
    private val framePool = FrameTargetPool()

    private var srcTexture = 0
    private var srcAllocated = false
    /** Per-layer source textures (Phase 2.1): one RGBA8 240x160
     *  texture per layer (colour in RGB, the core's flag byte in A),
     *  NEAREST so the ScaleFX upscale sees exact texel values. Created
     *  in onSurfaceCreated like srcTexture; storage is allocated on
     *  the first layer upload, then updated with texSubImage2D. */
    private val layerTextures = IntArray(LayerFrame.LAYER_COUNT)
    private var layerTexturesAllocated = false
    /** Metadata texture (Phase 2.1): RGBA8, 36 texels wide x 160
     *  rows = the 144-byte AtomicScanlineMeta per scanline. The row
     *  stride (144 bytes) is divisible by 4, so the default unpack
     *  alignment is correct. NEAREST; the composite reads it with
     *  texelFetch. */
    private var metaTexture = 0
    private var metaTextureAllocated = false
    /** Affine supersampling (Phase 2.5): the VRAM texture (R8UI,
     *  256x384 = the game's 96 KB VRAM, one byte per texel) and the
     *  per-scanline palette texture (RGBA8, 512x160 — one row per
     *  scanline). Created in onSurfaceCreated like the layer
     *  textures; storage is allocated on the first upload, then
     *  updated only when the versions say the data changed. NEAREST
     *  (the shader fetches exact bytes with texelFetch). The
     *  version state is reset in onSurfaceCreated with the textures
     *  (a fresh context means empty textures, whatever the versions
     *  say). The epoch tracks save-state loads / renderer resets:
     *  the content may have changed without the versions moving. */
    private var vramTexture = 0
    private var vramTextureAllocated = false
    private var vramVersion: Int? = null
    private var paletteTexture = 0
    private var paletteTextureAllocated = false
    private var paletteGens: IntArray? = null
    private var affineEpoch: Int? = null
    /** Affine sprites (alpha.63, item 17): the OAM snapshot texture
     *  (256x4 R8UI — the raw 1024-byte OAM, byte-addressed), the
     *  winning-sprite-index plane (240x160 R8UI), and the
     *  per-scanline OAM generations (160x1 R32UI). Created in
     *  onSurfaceCreated like the VRAM/palette textures; storage is
     *  allocated on the first upload, then updated with
     *  texSubImage2D. NEAREST + CLAMP_TO_EDGE (the shader fetches
     *  exact bytes with texelFetch). The OAM version for this frame
     *  (the generation at the last scanline — null when no OAM
     *  frame arrived) and whether the frame holds a renderable
     *  affine sprite (decided on the session thread from the
     *  decoded OAM); recorded by uploadOam, reset each frame in
     *  onDrawFrame. */
    private var oamTexture = 0
    private var oamTextureAllocated = false
    private var spriteIndexTexture = 0
    private var spriteIndexTextureAllocated = false
    private var oamGenTexture = 0
    private var oamGenTextureAllocated = false
    private var oamVersion: Int? = null
    private var oamHasAffineSprite = false
    /** Dither inversion (Phase 3, 5.2): one R8UI 240x160 palette
     *  plane per BG layer (the 2.3 SS2.1 derivation, computed on the
     *  GL thread from the tile frame's grid + flags + per-scanline
     *  HOFS). Created in onSurfaceCreated like the layer textures;
     *  storage is allocated on the first upload per layer, then
     *  updated with texSubImage2D. NEAREST + CLAMP_TO_EDGE (the
     *  shader fetches exact palette ids with texelFetch). The
     *  upload buffer is reused across frames (one direct buffer,
     *  not one allocation per layer per frame). */
    private val ditherPalTextures = IntArray(TileKey.LAYERS)
    private val ditherPalTexturesAllocated = BooleanArray(TileKey.LAYERS)
    private val ditherPalBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(160 * 240).order(ByteOrder.nativeOrder())
    /** Debanding (Phase 3, gated): one RGBA8 240x160 texture per BG
     *  layer holding the CPU-ramped plane (the linear-light
     *  endpoint lerp over the detected gradient regions). Created
     *  in onSurfaceCreated like the dither palette textures;
     *  storage is allocated on the first upload per layer, then
     *  updated with texSubImage2D. NEAREST (the ScaleFX pass reads
     *  exact texel values from it, exactly as from the layer
     *  texture). The upload buffer is reused across frames (one
     *  direct buffer, not one allocation per layer per frame). */
    private val debandTextures = IntArray(TileKey.LAYERS)
    private val debandTexturesAllocated = BooleanArray(TileKey.LAYERS)
    private val debandBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(160 * 240 * 4).order(ByteOrder.nativeOrder())
    /** P2 allocation cut: reusable per-frame scratch for the tile
     *  frame data (see [TileFrameScratch]), the affine palette
     *  history, and the deband plane. All three are refilled every
     *  layer frame and consumed synchronously inside onDrawFrame,
     *  so no consumer can observe a buffer after it is
     *  overwritten. The deband plane scratch is shared by
     *  detection and the ramp (rampPlaneInto is in-place safe — it
     *  only reads the alpha byte, which the ramp never modifies). */
    private val tileFrameScratch = TileFrameScratch()
    private val paletteScratch = ByteArray(AffineFrame.PALETTE_HISTORY_BYTES)
    private val debandPlaneScratch =
        IntArray(Debanding.PLANE_WIDTH * Debanding.PLANE_HEIGHT)
    /** Tile-dedup atlas (Phase 2.2): one shared 1024x1024 RGBA8
     *  texture + FBO, 16x16 slots -> 4,096 slots. Created in
     *  onSurfaceCreated like the layer textures; storage is
     *  allocated once (null data) and never re-allocated. NEAREST +
     *  CLAMP_TO_EDGE (the stamp copies texel-exact). The atlas is
     *  NOT part of the per-frame target pool: it persists across
     *  frames (that is the point), and only a fresh GL context
     *  (onSurfaceCreated) drops it. */
    private var atlasTexture = 0
    private var atlasFbo = 0
    private var atlasAllocated = false
    /** CPU-side atlas slot table (pure Kotlin; no GL state). */
    private val tileAtlas = TileAtlas()
    /** The epoch / colour-correction the atlas was filled under. A
     *  change drops the whole atlas (§3.4). Null = atlas empty. */
    private var atlasEpoch: Int? = null
    private var atlasCc: Float? = null
    /** Whether dedup ran on the previous layer frame. When dedup is
     *  newly enabled after being off, the atlas is dropped first
     *  (§3.4: never serve entries filled under a different toggle
     *  state). */
    private var atlasFresh = false
    /** Per-scanline motion field (Phase 3, 5.10): the tracker
     *  retains the previous layer frame's metadata (+ palette
     *  history, when an affine frame arrived) and diffs each new
     *  frame against it. [lastMotionField] is the field for the most
     *  recent layer frame, for the later temporal consumers (5.5 /
     *  5.2 / 5.4) to read; no consumer reads it yet — the field IS
     *  this phase's product. Computed once per layer frame on the GL
     *  thread, from bytes already delivered; no draw-path code reads
     *  it, so the picture is unchanged by construction. */
    private val motionTracker = MotionFieldTracker()
    var lastMotionField: MotionField? = null
        private set
    /** Temporal stabilisation (Phase 3, 5.5): the reuse gate's
     *  retained state, and the previous layer frame's per-layer
     *  plane hashes (FNV-1a-64 over the converted RGBA8888 planes,
     *  computed after uploadLayers). Null hashes mean "no hashes
     *  this frame" — the layer chain then renders everything fresh.
     *  The affine frame's VRAM version + epoch for this frame
     *  (null when no affine frame arrived); recorded by
     *  uploadAffine, reset each frame in onDrawFrame. */
    private val reuseTracker = TemporalReuseTracker()
    private var lastPlaneHashes: LongArray? = null
    /** Alpha.72 (A): whole-chain static-frame skip — the
     *  fingerprint of the last PRESENTED layer frame, and how many
     *  frames have been skipped since it was drawn. Null means "no
     *  presented layer frame yet" (first frame, layers were off,
     *  or the surface was recreated — alpha.75 resets it in
     *  onSurfaceCreated, where the persistent targets are rebuilt
     *  empty) — the next layer frame always draws. GL thread only. */
    private var lastPresentedFingerprint: StaticFrameFingerprint? = null
    private var framesSinceLastDraw = 0
    private var affineVramVersion: Int? = null
    private var affineFrameEpoch: Int? = null
    /** Persistent 2x targets (Phase 3, 5.5): one 480x320 target
     *  per layer, owned by the renderer, outside the per-frame
     *  pool — a reused layer's 2x output lives here between
     *  frames. Created in onSurfaceCreated with the pool's own
     *  format rule (RGBA16F if the FBO is complete, else RGBA8)
     *  and linear filtering; null entries mean creation failed on
     *  this device, and the layer chain falls back to the pool
     *  targets (the alpha.8 behaviour — the picture stays
     *  correct). [reuseValid] records which targets hold a real 2x
     *  output (false after context creation, after layers go off,
     *  after a toggle flip). The targets are resolution-independent
     *  (always 480x320), so a surface resize does not drop them. */
    private val persistentTargets = arrayOfNulls<GlTarget>(LayerFrame.LAYER_COUNT)
    private var persistent2xAvailable = false
    private val reuseValid = BooleanArray(LayerFrame.LAYER_COUNT)
    /** Last-seen temporal toggle, for the renderer's half of the
     *  flip reset (§3.2.7): a flip clears reuseValid, so the
     *  tracker baseline frame renders fresh targets. */
    private var lastTemporalEnabled: Boolean? = null
    /** Scratch vertex buffers for the sheet (batched fill) and stamp
     *  draws, allocated once at max size and reused across frames
     *  so the hot path allocates nothing. */
    private var sheetVertBuffer: FloatBuffer? = null
    private var stampVertBuffer: FloatBuffer? = null
    private var quadBuffer: FloatBuffer? = null
    /** Same quad with the texcoords swapped vertically: clip-space
     *  top samples v=1 instead of v=0. Used by the final screen pass
     *  when the FBO-pass count is odd (see chainNeedsFinalFlip). */
    private var flippedQuadBuffer: FloatBuffer? = null

    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var frameCount = 0

    /**
     * Alpha.67 (M1): the last draw's CPU-side block durations
     * inside onDrawFrame, in nanoseconds (-1 = the block did
     * not run on that draw). Written by drawFrame (uploads,
     * plane hashing, motion field) and runLayerChain (fill
     * planning) on the GL thread; read by onDrawFrame for
     * Benchmark.recordCpuBlocks. GL thread only — no volatile
     * needed, the record call happens on the same thread.
     */
    private var cpuUploadNanos: Long = -1L
    private var cpuHashNanos: Long = -1L
    private var cpuMotionNanos: Long = -1L
    private var cpuFillNanos: Long = -1L

    /**
     * The resolved internal target height the current render-target
     * pool was built for (0 = not yet resolved on this context).
     * Set in runChain(); a change there drops and rebuilds the pool
     * (see runChain). Read by the player to record the active
     * resolution in the benchmark output.
     */
    @Volatile
    var activeTargetHeight: Int = 0
        private set

    /** Last chain actually drawn (or "" before the first frame). */
    @Volatile
    var activeChain: String = ""
        private set

    /**
     * Alpha.30 (S6 + S7): the GL failure latch. [GlFailureLatch]
     * holds the state; this renderer owns one instance. The latch
     * is set by [failGl] on any throw in [onDrawFrame] and cleared
     * at the end of [onSurfaceCreated] once the rebuild has
     * succeeded — so a rebuilt context gets a fresh chance, and a
     * failure that repeats on the new context re-latches on the
     * next frame. Honest limit: clearing this latch does NOT clear
     * the player-level failure — DisplayRenderer.glFailed stays
     * latched for the session and the player keeps showing the error
     * (alpha.38: there is no fallback to re-engage), so a
     * same-session recovery would need the error cleared and the
     * session restarted (a separate feature, not this fix). The
     * latch matters where the view survives a failure (the failure
     * path before the player's onGlUnavailable callback is
     * registered, or a context loss on a still-mounted view): there
     * the next surface rebuild retries the chain instead of a
     * permanent black screen.
     */
    private val failureLatch = GlFailureLatch()

    /** The chain for the current preset, e.g. "gl:dedither>scalefx3x+raa>jinc2>rcas". */
    fun chainName(): String {
        val preset = host.preset
        val up = when (preset.upscaler) {
            PresetStore.UPSCALER_MMPX -> "mmpx2x"
            PresetStore.UPSCALER_XBRZ -> "scalefx3x+raa[xbrz->scalefx]"
            else -> "scalefx3x+raa"
        }
        val pre = if (preset.deDither) "dedither>" else ""
        return "gl:$pre$up>jinc2>rcas"
    }

    /** The per-layer chain (Phase 2.1, alpha.46 shape S2b):
     *  per-layer 2x upscale, one composite at the 2x grid with
     *  point priority, the jinc2×xBR hybrid final stage to the
     *  game area, RCAS last. The dither marker appears when dither inversion
     *  is on (Phase 3, 5.2): eligible layers take the dither pass
     *  at 1x before their ScaleFX pass. The deband marker appears
     *  when debanding is on (Phase 3, gated): eligible layers take
     *  the deband ramp at 1x before their ScaleFX pass (and before
     *  the dither pass when both run). */
    fun layerChainName(): String =
        layerChainNameFor(
            host.preset.ditherInversionEnabled,
            host.preset.debandingEnabled,
        )

    // ---- Pass lists -------------------------------------------------

    private fun buildPasses(preset: PresetStore.ResolvedPreset): List<PassSpec> {
        val passes = mutableListOf<PassSpec>()
        if (preset.deDither) {
            passes += PassSpec("dedither", "common.vert", "dedither.frag", 1f, 1f)
        }
        when (preset.upscaler) {
            PresetStore.UPSCALER_MMPX -> {
                passes += PassSpec("mmpx2x", "common.vert", "mmpx-2x.frag", 2f, 2f)
            }
            else -> {
                // ScaleFX 3x + rAA. xBRZ falls back here: no verified GPU
                // xBRZ exists in this pipeline (a CPU xBRZ would burn the
                // emulation thread), so it is left out rather than faked.
                passes += PassSpec("scalefx0", "scalefx-pass0.vert", "scalefx-pass0.frag", 1f, 1f)
                passes += PassSpec("scalefx1", "scalefx-pass1.vert", "scalefx-pass1.frag", 1f, 1f)
                passes += PassSpec("scalefx2", "scalefx-pass2.vert", "scalefx-pass2.frag", 1f, 1f, Extra.PASS0)
                passes += PassSpec("scalefx3", "scalefx-pass3.vert", "scalefx-pass3.frag", 1f, 1f)
                passes += PassSpec("scalefx4", "scalefx-pass4.vert", "scalefx-pass4.frag", 3f, 3f, Extra.SOURCE)
                passes += PassSpec("raa0", "raa-pass0.vert", "raa-pass0.frag", 1f, 1f)
                passes += PassSpec("raa1", "raa-pass1.vert", "raa-pass1.frag", 1f, 1f)
            }
        }
        // JINC2-sharper to the game area, then RCAS last, to the screen.
        // Their sizes are absolute (the game area), not a multiple of the
        // input, so they are appended by runChain(), not here.
        return passes
    }

    // ---- GLSurfaceView.Renderer -------------------------------------

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        // Alpha.65: capture the GPU renderer string on the GL
        // thread (glGetString is only valid here) for the
        // graphics-failure report — the device evidence that
        // names which GPU rejected the shader. A failure before
        // the first surface creation reports it as unknown.
        GlFailureReport.gpuRenderer = runCatching {
            GLES30.glGetString(GLES30.GL_RENDERER)
        }.getOrNull()
        // Alpha.67 (M1): record whether EXT_disjoint_timer_query
        // is available, for a later GPU-time split if wanted.
        // glGetStringi is the ES 3.0 way to list extensions —
        // glGetString(GL_EXTENSIONS) is invalid there — and the
        // count comes first so the loop reads exactly the
        // extensions the driver reports. Unknown (null) when
        // the query itself throws.
        Benchmark.timerQueryAvailable = runCatching {
            val count = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_NUM_EXTENSIONS, count, 0)
            val names = ArrayList<String>(count[0].coerceAtLeast(0))
            for (i in 0 until count[0]) {
                GLES30.glGetStringi(GLES30.GL_EXTENSIONS, i)?.let { names += it }
            }
            timerQueryExtensionAvailable(names)
        }.getOrNull()
        // A (re)created surface means a fresh GL context: every program
        // and target ID from a previous context is dead. Drop them so
        // they are rebuilt; do not try to delete the dead IDs. The
        // target height resets too, so runChain() rebuilds the pool
        // for the resolved height on the first frame.
        programs.clear()
        targets.clear()
        framePool.beginFrame()
        activeTargetHeight = 0
        srcTexture = createSourceTexture()
        srcAllocated = false
        for (i in layerTextures.indices) layerTextures[i] = createSourceTexture()
        layerTexturesAllocated = false
        metaTexture = createSourceTexture()
        metaTextureAllocated = false
        // Affine supersampling (Phase 2.5): a fresh context means
        // empty VRAM/palette textures, so the version state resets
        // with them — the next affine upload re-fills both.
        vramTexture = createSourceTexture()
        vramTextureAllocated = false
        vramVersion = null
        paletteTexture = createSourceTexture()
        paletteTextureAllocated = false
        paletteGens = null
        affineEpoch = null
        // Affine sprites (alpha.63): a fresh context means empty
        // OAM/index/generation textures, so the allocation state
        // resets with them — the next OAM upload re-fills all three.
        oamTexture = createSourceTexture()
        oamTextureAllocated = false
        spriteIndexTexture = createSourceTexture()
        spriteIndexTextureAllocated = false
        oamGenTexture = createSourceTexture()
        oamGenTextureAllocated = false
        oamVersion = null
        oamHasAffineSprite = false
        // Dither inversion (Phase 3, 5.2): a fresh context means
        // empty palette-plane textures, so the per-layer allocation
        // state resets with them — the next dither upload re-fills
        // each layer.
        for (i in ditherPalTextures.indices) ditherPalTextures[i] = createSourceTexture()
        ditherPalTexturesAllocated.fill(false)
        // Debanding (Phase 3, gated): a fresh context means empty
        // debanded-plane textures, so the per-layer allocation
        // state resets with them — the next deband upload re-fills
        // each layer.
        for (i in debandTextures.indices) debandTextures[i] = createSourceTexture()
        debandTexturesAllocated.fill(false)
        // Tile-dedup atlas (Phase 2.2): a fresh context means every
        // texture ID is dead, so the atlas texture + FBO are rebuilt
        // here and the slot table is dropped with them (§3.4:
        // context loss drops the atlas). If the FBO is incomplete
        // on this device, dedup stays off (the layer chain falls
        // back to the full-screen ScaleFX pass) — the picture stays
        // correct.
        atlasTexture = createSourceTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            TileAtlas.ATLAS_SIZE, TileAtlas.ATLAS_SIZE, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        val atlasFboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, atlasFboIds, 0)
        atlasFbo = atlasFboIds[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, atlasFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, atlasTexture, 0,
        )
        atlasAllocated =
            GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) ==
                GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        tileAtlas.dropAll()
        atlasEpoch = null
        atlasCc = null
        atlasFresh = false
        // Persistent 2x targets (Phase 3, 5.5): one 480x320 target
        // per layer, outside the per-frame pool. A fresh context
        // means every texture ID is dead, so they are rebuilt here
        // (like the atlas, not the pool — they are never handed out
        // by getTarget). If creation fails on this device the layer
        // chain falls back to the pool targets; the picture stays
        // correct, temporal reuse just never engages.
        persistent2xAvailable = createPersistentTargets()
        reuseValid.fill(false)
        reuseTracker.reset()
        // Alpha.75 (hardening): the persistent targets are
        // recreated EMPTY here, so the presented fingerprint
        // must not survive — a skip on the first frame after
        // the recreation would re-present the empty (black)
        // targets. Reset it (and the watchdog counter) so the
        // next frame always draws fresh and refills them; the
        // skip can only resume from a fingerprint the current
        // targets actually hold. This is hardening, not the
        // fix for the alpha.74 flashes (no recreation was
        // evidenced at those moments).
        lastPresentedFingerprint = null
        framesSinceLastDraw = 0
        lastTemporalEnabled = null
        quadBuffer = makeQuad()
        flippedQuadBuffer = makeQuad(flipped = true)
        // Alpha.30 (S7): the rebuild above succeeded — every
        // program, target, and texture is fresh on the new context —
        // so clear the failure latch. A latch from the old context
        // is stale; the next frame retries the chain, and a failure
        // that repeats re-latches there (see failGl). Placed last
        // deliberately: if anything above throws, the latch stays.
        failureLatch.clearOnSurfaceRebuilt()
    }

    /**
     * Creates the five persistent 2x targets (Phase 3, 5.5): one
     * 480x320 target per layer, with the pool's own format rule
     * (RGBA16F if the FBO is complete, else RGBA8) and linear
     * filtering (the composite samples them bilinearly). Returns
     * false (leaving the slots null) when creation fails on this
     * device — the layer chain then falls back to the pool.
     */
    private fun createPersistentTargets(): Boolean {
        for (i in persistentTargets.indices) {
            val target = GlTarget(GAME_WIDTH * 2, GAME_HEIGHT * 2)
            val fboIds = IntArray(1)
            GLES30.glGenFramebuffers(1, fboIds, 0)
            val texIds = IntArray(1)
            GLES30.glGenTextures(1, texIds, 0)
            target.fbo = fboIds[0]
            target.texture = texIds[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F,
                GAME_WIDTH * 2, GAME_HEIGHT * 2, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, target.texture, 0,
            )
            var status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                    GAME_WIDTH * 2, GAME_HEIGHT * 2, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
                )
                status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
                if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    // Clean up the targets created so far (same
                    // context, live IDs) before falling back.
                    for (j in persistentTargets.indices) {
                        persistentTargets[j]?.let {
                            GLES30.glDeleteFramebuffers(1, intArrayOf(it.fbo), 0)
                            GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0)
                            persistentTargets[j] = null
                        }
                    }
                    return false
                }
                target.floatFormat = false
            } else {
                target.floatFormat = true
            }
            persistentTargets[i] = target
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        // The game-area target depends on the surface size; drop all
        // intermediate targets so they are rebuilt at the new size.
        releaseTargets()
    }

    override fun onDrawFrame(gl: GL10?) {
        // Alpha.43: per-phase timing — the GL draw duration, from
        // entry to exit of this callback (the 35-pass chain in
        // drawFrame, or the charcoal clear on the failure path).
        // Clock reads only; the value goes to
        // Benchmark.recordGlDraw, which keeps the latest draw for
        // the next phase record — no allocation, no behaviour
        // change, no picture change.
        val drawStartNanos = System.nanoTime()
        // Alpha.67 (M1): reset the CPU-block timers — a block
        // that does not run on this draw must read -1 (did not
        // run), never the previous draw's value.
        cpuUploadNanos = -1L
        cpuHashNanos = -1L
        cpuMotionNanos = -1L
        cpuFillNanos = -1L
        if (failureLatch.failed) {
            clearCharcoal()
            Benchmark.recordGlDraw(System.nanoTime() - drawStartNanos)
            Benchmark.recordCpuBlocks(-1L, -1L, -1L, -1L)
            return
        }
        // Alpha.30 (S6): the whole frame body runs under one catch.
        // Before this build only the chain calls were wrapped, so a
        // throw from an upload (uploadLayers / uploadAffine /
        // uploadSource) escaped onDrawFrame on the GL thread: the
        // session kept running with audio and no picture, and the
        // error never showed. Now any throw routes to failGl —
        // latch + onGlFailed + charcoal — exactly like a chain
        // failure. The chain calls keep their own inner catches
        // (same failGl), which consume their exceptions before
        // this outer catch can see them.
        runCatching { drawFrame() }.onFailure { e -> failGl(e, "frame") }
        Benchmark.recordGlDraw(System.nanoTime() - drawStartNanos)
        // Alpha.67 (M1): the CPU-side blocks, separately from the
        // draw calls above — the fields hold what this draw's
        // blocks measured (-1 where a block did not run), even
        // when drawFrame threw part-way through.
        Benchmark.recordCpuBlocks(cpuUploadNanos, cpuHashNanos, cpuMotionNanos, cpuFillNanos)
    }

    /**
     * Alpha.30 (S6): the single failure path for the GL thread.
     * Latches the failure, tells the host (which shows the player
     * error and records gl_failed for the benchmark harness), and
     * clears the surface to charcoal so no half-drawn frame stays
     * on screen.
     */
    private fun failGl(e: Throwable, where: String) {
        Log.w(TAG, "$where failed, no picture — player shows the error", e)
        // Alpha.65: record the failure for export — even a caught
        // chain failure is evidence. The report carries the
        // exception (shader compiler log verbatim, when that is
        // what failed), the failGl `where` value, the app
        // version, the device/GPU, and the game running. The
        // program is unknown here — failGl sees the throw, not
        // the lookup that made it — so the report says so and
        // the exception message carries the shader name when
        // the failure is a compile/link failure. The write never
        // throws, so recording cannot fail the failure path.
        GlFailureReport.recordFailure(
            filesDir, e,
            program = "unknown",
            where = where,
            fallbackEngaged = false,
            appVersion = APP_VERSION,
            device = deviceString(),
        )
        failureLatch.markFailed()
        host.onGlFailed()
        clearCharcoal()
    }

    /** "Manufacturer Model (Android release)" for failure reports. */
    private fun deviceString(): String =
        "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

    /**
     * Alpha.30 (S6): the frame body, extracted from onDrawFrame so
     * the whole of it — uploads included — runs under the outer
     * runCatching there. Nothing else changed: the early returns,
     * the frame-gate re-arm, the pending-slot reads, and the two
     * inner chain catches behave exactly as before.
     */
    private fun drawFrame() {
        // Alpha.67 (M1): the CPU-block timer's scratch start —
        // one local for the whole frame body, so the layer and
        // Phase 1 branches time their blocks with the same clock.
        var blockStart = 0L
        // Per-layer path (Phase 2.1): when the preset wants layers
        // and the session delivered a layer frame, the layer chain
        // draws from it. Otherwise the Phase 1 chain draws from the
        // composited Bitmap (which the session always delivers, so a
        // missing layer frame degrades to the alpha.7 picture).
        // Tile dedup (Phase 2.2): the tile frame rides alongside
        // the layer frame, and only when the preset wants dedup.
        // Dither inversion (Phase 3, 5.2) needs the same tile
        // frame (grid + flags + HOFS for the palette plane), so
        // the fetch widens to dedup OR dither. Debanding (Phase 3,
        // gated) needs it too (the eligibility reads the metadata).
        // A missing tile frame is not an error — the layer chain just runs
        // without dedup / inversion / debanding for the frame.
        // Affine supersampling (Phase 2.5): the affine frame rides
        // alongside the layer frame too. A missing affine frame is
        // not an error — affine layers just take the ScaleFX pass for
        // the frame.
        val layers = if (host.preset.layersEnabled) host.pendingLayers else null
        val tiles = if (host.preset.layersEnabled &&
            (host.preset.tileDedupEnabled || host.preset.ditherInversionEnabled ||
                host.preset.debandingEnabled)
        ) {
            host.pendingTiles
        } else {
            null
        }
        val affine = if (host.preset.layersEnabled) host.pendingAffine else null
        val oam = if (host.preset.layersEnabled) host.pendingOam else null
        // Layers off: the atlas holds entries from before the toggle.
        // They would be unreachable anyway (the key carries the
        // palette/VRAM versions and the epoch), but §3.4 requires a
        // drop on re-enable, so mark the atlas stale here — the next
        // dedup frame drops it before stamping.
        // Temporal stabilisation (Phase 3, 5.5): same treatment —
        // the persistent targets hold 2x output from before the
        // toggle, so mark them invalid and drop the tracker's
        // retained state; the next layer frame re-renders fresh.
        if (layers == null) {
            atlasFresh = false
            reuseValid.fill(false)
            reuseTracker.reset()
            lastPlaneHashes = null
            lastPresentedFingerprint = null
        }
        val bitmap = host.pendingFrame
        if (layers == null && bitmap == null && frameCount == 0) {
            clearCharcoal()
            return
        }
        // Alpha.22 double-render fix: the pending slots have been
        // read into locals; re-arm the frame gate now, before the
        // chain runs, so a frame completing mid-render still gets
        // its own request (exactly one render per frame).
        host.frameGate.beginRender()
        if (layers != null) {
            // Alpha.72 (A): whole-chain static-frame skip —
            // fingerprint the frame from the raw pending buffers
            // BEFORE any upload, then decide. The plane hash runs
            // on rewound duplicates, so the buffers' positions are
            // untouched and the bytes hashed are exactly the ones
            // uploadLayers would hash after normalising — the
            // values are the same ones the temporal-stabilisation
            // hash below used to compute (the old block is gone;
            // lastPlaneHashes is set here instead). The fingerprint
            // covers everything the layer chain's output is a
            // function of: plane pixels, metadata (which carries
            // the BLDY fade), palette history, the VRAM the affine
            // / bitmap / OAM-affine passes read directly (content
            // hash + version + epoch), the palette generations as
            // an explicit field, OAM, tile data, the resolved
            // preset, and the surface size — and the skip requires
            // palette observability (tiles or affine present). A frame
            // identical to the last presented one is re-presented,
            // not redrawn: the skip path runs only the composite +
            // hybrid final stage + RCAS from the persistent 2x
            // targets, which still hold the last presented frame
            // (an early return would swap in a stale BufferQueue
            // buffer instead — the 72/73 flicker). The layer chain
            // still does not run on a skip. The
            // guards live outside the fingerprint: a fade inhibits
            // (its output animates even on static input), any input
            // since the last frame forces a draw, an active M1
            // ablation toggle forces a draw (the measurement needs
            // every frame), and a watchdog forces a full draw every
            // 30 frames regardless.
            blockStart = System.nanoTime()
            val planeHashes = LongArray(LayerFrame.LAYER_COUNT) { i ->
                hashLayerPlane(
                    layers.layers[i].duplicate().also {
                        it.position(0)
                        it.limit(it.capacity())
                    },
                )
            }
            lastPlaneHashes = planeHashes
            // Alpha.73: the fingerprint also covers the VRAM the
            // affine / bitmap / OAM-affine passes read directly
            // (content hash + version + epoch — the minification
            // hole) and the palette generations as an explicit
            // field, and the skip requires palette observability
            // (tiles or affine present).
            val (paletteGenHash, paletteGenPresent) = paletteGenerationsHash(
                tiles?.versions, affine?.versions,
            )
            val affineVersionEpoch = affine?.let { affineVersionEpoch(it.versions) }
            val fingerprint = StaticFrameFingerprint(
                planeHashes = planeHashes.toList(),
                metaHash = fnv1a64(layers.meta),
                paletteHash = if (affine != null) fnv1a64(affine.paletteHistory) else 0L,
                affinePresent = affine != null,
                oamHash = if (oam != null) fnv1a64(oam.oam, oam.spriteIndex, oam.generations) else 0L,
                oamPresent = oam != null,
                tileHash = if (tiles != null) fnv1a64(tiles.grid, tiles.versions) else 0L,
                tilePresent = tiles != null,
                vramHash = if (affine != null) fnv1a64(affine.vram) else 0L,
                vramPresent = affine != null,
                vramVersion = affineVersionEpoch?.first,
                epoch = affineVersionEpoch?.second,
                paletteGenHash = paletteGenHash,
                paletteGenPresent = paletteGenPresent,
                preset = host.preset,
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
            )
            val fadeActive = metaHasActiveFade(layers.meta)
            val inputDirty = host.takeInputDirty()
            cpuHashNanos = System.nanoTime() - blockStart
            if (shouldSkipStaticFrame(
                    lastPresentedFingerprint, fingerprint, framesSinceLastDraw,
                    fadeActive, inputDirty, M1Ablation.skipped.isNotEmpty(),
                )
            ) {
                // Skip: re-present the last presented frame
                // instead of returning early. GLSurfaceView swaps
                // after every onDrawFrame, including a skipped one,
                // so an early return presents a stale BufferQueue
                // buffer — during a fade hold the last few drawn
                // frames sit at different fade levels, which is
                // the 72/73 flicker. The persistent 2x targets
                // still hold the last drawn (= last presented)
                // frame, and the meta / 1x textures still hold
                // that frame's data (the skip uploads nothing),
                // so running only the composite + hybrid final
                // stage + RCAS from them presents that frame,
                // pixel-identical. The layer chain does not run
                // (no runLayerChain, no uploads, no fill planning,
                // no motion update) — that is the thermal win.
                // Clear every pending slot exactly as the draw
                // path would (the session reuses the buffer sets),
                // count the skipped frame for the watchdog, and
                // return. frameCount does not advance: no frame
                // was drawn (the FrameCount uniform is unused in
                // the shader bodies, and the tile atlas stamps
                // only on drawn frames). lastPresentedFingerprint
                // is not updated: we re-presented it, we did not
                // draw a new frame.
                //
                // Alpha.73 (H3): reset the reuse / motion trackers
                // on the skip. Their retained state is exact for
                // the presented frame, but their update() calls
                // cannot run faithfully here: the reuse update
                // needs the predicted producers, which are
                // computed in runLayerChain from eligibility the
                // skip path never builds — calling it with
                // fabricated producers would corrupt the retained
                // state, and the motion update on identical inputs
                // is a no-op that only costs a 327 KB palette
                // diff. Resetting instead makes the next drawn
                // frame re-render fresh (reuse baseline,
                // all-changed motion field), so it is provably
                // correct whatever the fingerprint missed. Cost:
                // one full re-render on the first drawn frame
                // after a skip run — the thermal win (the skipped
                // frames themselves) is untouched. The atlas needs
                // no reset: its keys carry the palette / VRAM
                // versions + epoch, so a content change can never
                // serve a stale tile, and the draw path already
                // drops it on an epoch change.
                motionTracker.reset()
                reuseTracker.reset()
                host.clearPendingLayers(layers)
                if (tiles != null) host.clearPendingTiles(tiles)
                if (affine != null) host.clearPendingAffine(affine)
                if (oam != null) host.clearPendingOam(oam)
                if (bitmap != null) host.clearPendingFrame(bitmap)
                // Alpha.74: re-present. Only when the persistent
                // 2x targets exist — without them the layer chain
                // rendered into pool targets, which do not retain
                // the last frame, so there is nothing faithful to
                // re-present and the old early return stands.
                if (persistent2xAvailable) {
                    val layer2x = IntArray(LayerFrame.LAYER_COUNT) { i ->
                        persistentTargets[i]!!.texture
                    }
                    val preset = host.preset
                    val resolvedHeight = resolveTargetHeight(
                        preset.renderResolution, surfaceWidth, surfaceHeight,
                    )
                    val screenArea = Framing.gameArea(
                        surfaceWidth, surfaceHeight, resolvedHeight,
                    )
                    val internalArea = Framing.targetGameArea(resolvedHeight)
                    if (screenArea.width <= 0 || screenArea.height <= 0 ||
                        internalArea.width <= 0 || internalArea.height <= 0
                    ) {
                        clearCharcoal()
                    } else {
                        if (resolvedHeight != activeTargetHeight) {
                            releaseTargets()
                            activeTargetHeight = resolvedHeight
                        }
                        clearCharcoal()
                        framePool.beginFrame()
                        // No M1 ablation toggle is active on a
                        // skip (the decision forbids it), so every
                        // stage flag is false here.
                        presentFromLayer2x(
                            layer2x, screenArea, internalArea,
                            skipComposite = false, skipXbrPass0 = false,
                            skipXbrPass1 = false, skipBsplineX = false,
                            skipBsplineY = false, skipBilateral = false,
                            skipDeblur = false, skipRcas = false,
                        )
                        checkGl("runLayerChain")
                    }
                }
                framesSinceLastDraw++
                return
            }
            lastPresentedFingerprint = fingerprint
            framesSinceLastDraw = 0
            // Alpha.67 (M1): time the CPU-side blocks separately
            // from the draw calls — the uploads accumulate across
            // the three upload sites below (layers, affine, OAM).
            var uploadNanos = 0L
            blockStart = System.nanoTime()
            uploadLayers(layers)
            uploadNanos += System.nanoTime() - blockStart
            host.clearPendingLayers(layers)
            // The affine frame's VRAM version + epoch are this
            // frame's only (null when no affine frame arrives —
            // reset here, set by uploadAffine below).
            affineVramVersion = null
            affineFrameEpoch = null
            // The OAM frame's version + affine flag are this
            // frame's only (null/false when no OAM frame arrives —
            // reset here, set by uploadOam below).
            oamVersion = null
            oamHasAffineSprite = false
            val tileData = tiles?.let {
                host.clearPendingTiles(it)
                runCatching { TileFrameData.from(it, layers, tileFrameScratch) }.getOrNull()
            }
            // The meta bytes feed both the eligibility reads below
            // and the per-scanline motion field (Phase 3, 5.10).
            // They are the copy TileFrameData already holds when a
            // tile frame arrived (same source buffer, same bytes);
            // only when no tile frame arrived is a fresh copy made.
            // The motion tracker retains its own copies, so sharing
            // this array is safe (P2). The palette history is
            // copied only when an affine frame arrived; a missing
            // affine frame means the motion field treats the palette
            // as changed (conservative — see MotionField.combine).
            val metaBytes = tileData?.metaBytes ?: ByteArray(LayerFrame.META_BYTES).also {
                layers.meta.duplicate().get(it)
            }
            var paletteBytes: ByteArray? = null
            // Affine supersampling (Phase 2.5): upload the VRAM +
            // palette history when the versions say they changed,
            // and resolve per-layer eligibility from the metadata.
            // runLayerChain just consumes the BooleanArray, like the
            // dedup one.
            var affineEligible = BooleanArray(4)
            var bitmapEligible = BooleanArray(4)
            if (affine != null) {
                host.clearPendingAffine(affine)
                blockStart = System.nanoTime()
                uploadAffine(affine)
                uploadNanos += System.nanoTime() - blockStart
                affineEligible = affineEligibleLayers(metaBytes)
                // Bitmap supersampling (Phase 2.8): same metadata,
                // same VRAM + palette upload — the bitmap pass
                // reuses the affine frame's textures, so it is
                // only eligible when an affine frame arrived.
                bitmapEligible = bitmapEligibleLayers(metaBytes)
            }
            // Affine sprites (alpha.63): upload the OAM snapshot +
            // sprite-index plane + generations. The sprite pass
            // reads the same VRAM + palette textures as the affine
            // BG pass, so it also needs those allocated — the
            // chain checks that itself (see runLayerChain).
            if (oam != null) {
                host.clearPendingOam(oam)
                blockStart = System.nanoTime()
                uploadOam(oam)
                uploadNanos += System.nanoTime() - blockStart
            }
            if (affine != null) {
                affine.paletteHistory.duplicate().get(paletteScratch)
                paletteBytes = paletteScratch
            }
            // Per-scanline motion field (Phase 3, 5.10): diff this
            // frame against the previous one. No draw-path code
            // reads the result yet — the later temporal consumers
            // (5.5 / 5.2 / 5.4) read GlRenderer.lastMotionField.
            // Alpha.67 (M1): the motion field is a CPU-side block
            // of its own — timed here, not folded into uploads.
            blockStart = System.nanoTime()
            lastMotionField = motionTracker.update(metaBytes, paletteBytes)
            cpuMotionNanos = System.nanoTime() - blockStart
            cpuUploadNanos = uploadNanos
            // The composited Bitmap arrived too, but the layer chain
            // does not use it; clear it so it does not linger.
            if (bitmap != null) host.clearPendingFrame(bitmap)
            frameCount++
            var fillNanos = -1L
            runCatching { fillNanos = runLayerChain(tileData, affineEligible, bitmapEligible, layers) }.onFailure { e ->
                failGl(e, "layer chain")
            }
            cpuFillNanos = fillNanos
            return
        }
        if (bitmap != null) {
            // Alpha.67 (M1): the Phase 1 upload is the same
            // uploads block — the hash, motion field and fill
            // planning do not run on this path, so they stay -1.
            blockStart = System.nanoTime()
            uploadSource(bitmap)
            cpuUploadNanos = System.nanoTime() - blockStart
            host.clearPendingFrame(bitmap)
            frameCount++
        }
        runCatching { runChain() }.onFailure { e ->
            failGl(e, "chain")
        }
    }

    // ---- Chain execution --------------------------------------------

    private fun runChain() {
        val preset = host.preset
        // Alpha.67 (M1): the RCAS ablation toggle — the same
        // group as the layer chain's final pass, so one toggle
        // names the final screen pass on either chain. The rest
        // of the M1 groups are layer-chain-only (the Phase 1
        // chain has no composite, hybrid stage, or dither /
        // deband passes to skip).
        val skipRcas = M1Ablation.isSkipped(M1Group.RCAS)
        // Resolve the internal target height from the Render
        // resolution setting and the surface size (Auto follows the
        // display; 1080p / 4K force their heights). The on-screen
        // rect is the display-limited game area at that height; the
        // internal area is the JINC2 output size at that height.
        // They are equal except when the display is smaller than the
        // target (4K forced on a 1080p display: 3240x2160 rendered,
        // 1620x1080 shown — supersampling).
        val resolvedHeight = resolveTargetHeight(
            preset.renderResolution, surfaceWidth, surfaceHeight,
        )
        val screenArea = Framing.gameArea(surfaceWidth, surfaceHeight, resolvedHeight)
        val internalArea = Framing.targetGameArea(resolvedHeight)
        if (screenArea.width <= 0 || screenArea.height <= 0 ||
            internalArea.width <= 0 || internalArea.height <= 0
        ) {
            clearCharcoal()
            return
        }
        // Resolution change: the render-target pool is keyed by
        // size, and the game target lives at the internal area size
        // — so drop every target and rebuild for the new size. A
        // stale pool across a change would hand the chain a target
        // of the old size (the alpha.6 pool corruption, per size).
        // This also covers rotation with Auto, where the surface
        // size (and so the resolved height) changes under a running
        // renderer. Settings changed mid-game apply on the next
        // launch (see GameScreen), so in practice this fires on
        // rotation and on the first frame.
        if (resolvedHeight != activeTargetHeight) {
            releaseTargets()
            activeTargetHeight = resolvedHeight
        }
        // Pillarbox first: the final pass only draws inside the game
        // area, so the sides must already be charcoal.
        clearCharcoal()

        // Fresh frame: no target handed out yet. (The pool itself
        // persists across frames; only the per-frame used set resets.)
        framePool.beginFrame()

        var curTex = srcTexture
        var curW = GAME_WIDTH
        var curH = GAME_HEIGHT
        // The chain source is the frame as ScaleFX pass 0 saw it: the
        // de-dithered frame when de-dither is on, else the raw upload.
        // ScaleFX pass 4 reads it as PassPrev5 (5 passes back).
        var chainSourceTex = srcTexture
        var pass0Tex = 0

        for (spec in buildPasses(preset)) {
            val outW = (curW * spec.outScaleX).toInt()
            val outH = (curH * spec.outScaleY).toInt()
            val extraTex = when (spec.extra) {
                Extra.NONE -> 0
                Extra.PASS0 -> pass0Tex
                Extra.SOURCE -> chainSourceTex
            }
            // Never the input texture, never the extra texture.
            val target = getTarget(outW, outH, curTex, extraTex)
            drawPass(spec, curTex, curW, curH, target, extraTex, GAME_WIDTH, GAME_HEIGHT)
            if (spec.name == "scalefx0") pass0Tex = target.texture
            if (spec.name == "dedither") chainSourceTex = target.texture
            curTex = target.texture
            curW = outW
            curH = outH
        }

        // JINC2-sharper: intermediate -> internal game area. The
        // game target uses linear filtering: the final pass samples
        // it, and when the internal area is larger than the screen
        // rect (4K forced on a 1080p display) that sample is a
        // downsample — linear filtering makes it a real filter
        // (supersampling), not a point sample. At 1:1 the RCAS taps
        // land on texel centres, so linear and nearest agree.
        val gameTarget = getTarget(
            internalArea.width, internalArea.height, curTex, linearFilter = true,
        )
        drawPass(
            PassSpec("jinc2", "jinc2-sharper.vert", "jinc2-sharper.frag", 1f, 1f),
            curTex, curW, curH, gameTarget,
        )
        // RCAS: internal game area -> screen, viewport = the
        // on-screen game-area rect. The final pass samples its input
        // flipped whenever the FBO-pass count is odd (see
        // chainNeedsFinalFlip): each FBO pass toggles the image
        // vertically, and an odd count leaves the game target upside
        // down.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(screenArea.offsetX, screenArea.offsetY, screenArea.width, screenArea.height)
        // Alpha.67 (M1): skipping RCAS leaves the charcoal
        // clear on screen for the frame — the ablation's
        // gl_draw delta is the final pass's cost.
        if (!skipRcas) {
            drawPassToScreen(
                PassSpec("rcas", "rcas.vert", "rcas.frag", 1f, 1f),
                gameTarget.texture, internalArea.width, internalArea.height,
                flipV = chainNeedsFinalFlip(preset),
            )
        }
        activeChain = chainName()
        host.markConsumed()
        checkGl("runChain")
    }

    // ---- Per-layer chain (Phase 2.1) ------------------------------

    /**
     * The per-layer chain: per-layer 2x upscale (ScaleFX for colour,
     * centre-texel flag for alpha) -> one composite at the 2x grid
     * with point priority (alpha.44 shape b) -> the jinc2×xBR
     * hybrid final stage (alpha.46 shape S2b) to the internal game
     * area -> RCAS last, to the screen. The resample used to drop
     * out of the layer path — the composite resampled to the game
     * area itself; now the composite decides priority per 2x texel
     * and the resample happens once, after the decision, so a
     * sprite-boundary edge is no longer pinned to the 2x staircase
     * by a per-output-pixel flag test (proof:
     * verify-jinc2/PROOF-RESULT-JINC2.md).
     * Orientation (Phase 3, 5.5 — the per-texture invariant). The
     * old "6 FBO passes, an even count" argument is WRONG once
     * passes are skipped by temporal reuse: the pass count now
     * varies per frame. What is true instead: each 2x texture
     * holds a once-flipped image (written by exactly one FBO pass
     * whenever it is produced, this frame or an earlier one); the
     * composite (one FBO pass) flips it back into the composite
     * target, and the hybrid final stage preserves that
     * orientation into the game target (six unflipped FBO passes
     * is an even toggle count — the same net orientation the
     * flipped single JINC2 pass gave); RCAS samples the game
     * target unflipped. A reused texture's orientation is
     * identical to a freshly-rendered one's — the composite
     * cannot tell them apart — so `flipV = false` is unchanged
     * (see composite.frag for the orientation bookkeeping).
     *
     * Tile dedup (Phase 2.2): when [tileData] is present and the
     * preset wants dedup, each eligible BG layer is stamped from
     * the atlas instead of ScaleFX-upscaled (see [planFills] and
     * [drawSheetFills]).
     * Ineligible layers (affine, bitmap, mosaic, mode-switch,
     * grid-overflow, fill-cap exhaustion) and OBJ keep their
     * full-screen ScaleFX pass. Atlas fills are separate FBO passes
     * into the atlas, never counted in the chain parity (§5.3) — a
     * fill writes the atlas, not a 2x target, and neither fill nor
     * stamp touches [chainNeedsFinalFlip] or the chain pass count.
     *
     * Temporal stabilisation (Phase 3, 5.5): when the preset
     * wants it and the persistent targets exist, a layer whose
     * 2x output is provably unchanged (motion field + plane hash
     * + producer stability + VRAM/epoch for affine/bitmap, see
     * TemporalReuseTracker) skips its upscale pass and the
     * composite reads the previous frame's 2x texture from the
     * persistent target. Skipping the sheet fills for a reused layer
     * does not corrupt the atlas: fills only ADD entries, each
     * layer stamps its own cells, and a later lookup miss just
     * refills from the current plane (correct, one extra fill).
     *
     * Alpha.67 (M1): returns the fill-planning CPU time in
     * nanoseconds (-1 when no fill planning ran this frame).
     * The M1 ablation toggles gate only their own group's draw
     * calls — the chain still runs end to end, and the picture
     * during an ablation capture is wrong by design.
     */
    private fun runLayerChain(
        tileData: TileFrameData?,
        affineEligible: BooleanArray,
        bitmapEligible: BooleanArray,
        layers: LayerFrame,
    ): Long {
        val preset = host.preset
        // Alpha.67 (M1): read the ablation toggles once per
        // frame — the GL thread must never re-read them
        // mid-chain, or one frame could half-skip a group.
        val skipLayerScalefx = M1Ablation.isSkipped(M1Group.LAYER_SCALEX)
        val skipComposite = M1Ablation.isSkipped(M1Group.COMPOSITE)
        val skipXbrPass0 = M1Ablation.isSkipped(M1Group.XBR_PASS0)
        val skipXbrPass1 = M1Ablation.isSkipped(M1Group.XBR_PASS1)
        val skipBsplineX = M1Ablation.isSkipped(M1Group.BSPLINE_X)
        val skipBsplineY = M1Ablation.isSkipped(M1Group.BSPLINE_Y)
        val skipBilateral = M1Ablation.isSkipped(M1Group.JINC2_BILATERAL)
        val skipDeblur = M1Ablation.isSkipped(M1Group.DEBLUR)
        val skipRcas = M1Ablation.isSkipped(M1Group.RCAS)
        val skipDither = M1Ablation.isSkipped(M1Group.DITHER)
        val skipDeband = M1Ablation.isSkipped(M1Group.DEBAND)
        val resolvedHeight = resolveTargetHeight(
            preset.renderResolution, surfaceWidth, surfaceHeight,
        )
        val screenArea = Framing.gameArea(surfaceWidth, surfaceHeight, resolvedHeight)
        val internalArea = Framing.targetGameArea(resolvedHeight)
        if (screenArea.width <= 0 || screenArea.height <= 0 ||
            internalArea.width <= 0 || internalArea.height <= 0
        ) {
            clearCharcoal()
            return -1L
        }
        if (resolvedHeight != activeTargetHeight) {
            releaseTargets()
            activeTargetHeight = resolvedHeight
        }
        clearCharcoal()
        framePool.beginFrame()

        // Tile dedup (Phase 2.2): resolve the atlas state for this
        // frame. A missing tile frame, a dead atlas FBO, or a grid
        // overflow all mean "no dedup this frame" — the layers below
        // just take the ScaleFX pass, exactly as in alpha.8.
        var dedupData: TileFrameData? = null
        var eligible = BooleanArray(TileKey.LAYERS)
        if (tileData != null && preset.tileDedupEnabled && atlasAllocated) {
            if (!atlasFresh) {
                // Newly enabled after being off: drop entries filled
                // under a different toggle state (§3.4).
                tileAtlas.dropAll()
                atlasEpoch = null
                atlasCc = null
                atlasFresh = true
            }
            if (atlasEpoch != null && atlasEpoch != tileData.epoch) {
                tileAtlas.dropAll() // save-state load / renderer reset
            }
            if (atlasCc != null && atlasCc != preset.colorCorrection) {
                tileAtlas.dropAll() // colour-correction toggle
            }
            atlasEpoch = tileData.epoch
            atlasCc = preset.colorCorrection
            tileAtlas.beginFrame(frameCount)
            dedupData = tileData
            if (!tileData.gridOverflow) {
                eligible = DedupEligibility.eligibleLayers(tileData.metaBytes)
            }
        } else {
            atlasFresh = false
        }

        // Per-layer 2x upscale. The 2x targets use linear filtering
        // (as created); the composite reads their colour point-wise
        // since alpha.44 and the flags via texelFetch, so the
        // filter is inert for the composite either way.
        //
        // Temporal reuse (Phase 3, 5.5): predict each layer's
        // producer for this frame — stamp iff dedup-eligible, else
        // affine iff affine-eligible, else bitmap iff
        // bitmap-eligible, else OAM-affine for the OBJ layer when
        // the sprite pass applies, else ScaleFX — then
        // ask the tracker which layers may reuse their previous
        // 2x output. A toggle flip clears reuseValid here (the
        // tracker clears its own retained state on the flip), so
        // the flip frame renders fresh targets. A reused layer is
        // ANDed with reuseValid: a persistent target only counts
        // once it has actually been rendered into.
        // Dither inversion (Phase 3, 5.2): the dither scope IS
        // the dedup scope (mode 0/1 text layers, mosaic-free,
        // enabled, constant mode) — the same eligibility function,
        // read from this frame's metadata. It is computed
        // independently of dedup: dedup may be off while dither is
        // on. A missing tile frame means no inversion this frame
        // (the palette plane needs the grid) — those layers just
        // take the plain ScaleFX pass.
        // Alpha.67 (M1): a skipped dither group reads as
        // ineligible everywhere — the layer takes the plain
        // ScaleFX pass, and the producer prediction below agrees
        // (it reads this same array), so the temporal gate never
        // sees a predicted-dither / actual-plain mismatch.
        val ditherEligible = if (skipDither) {
            BooleanArray(TileKey.LAYERS)
        } else if (tileData != null && preset.ditherInversionEnabled) {
            DitherInversion.ditherEligibleLayers(tileData.metaBytes)
        } else {
            BooleanArray(TileKey.LAYERS)
        }
        // Debanding (Phase 3, gated): the deband scope IS the
        // dither scope (mode 0/1 text layers, mosaic-free, enabled,
        // constant mode) — the same eligibility function, read from
        // this frame's metadata. Detection runs up front, once per
        // eligible layer per frame, on the raw RGBA8 plane — the
        // producer prediction below needs to know whether the layer
        // will be debanded. A layer with no region takes the plain
        // ScaleFX path — debanding changes nothing for it. A missing
        // tile frame means no debanding this frame (the eligibility
        // needs the metadata). Stamped layers are skipped: debanding
        // is not applied to them in v1 (same limitation as 5.2 §3.2).
        // Alpha.67 (M1): same rule as dither above — a skipped
        // deband group reads as ineligible everywhere, so the
        // layer takes the plain ScaleFX pass and the prediction
        // agrees.
        val debandEligible = if (skipDeband) {
            BooleanArray(TileKey.LAYERS)
        } else if (tileData != null && preset.debandingEnabled) {
            Debanding.debandEligibleLayers(tileData.metaBytes)
        } else {
            BooleanArray(TileKey.LAYERS)
        }
        val debandRegions = arrayOfNulls<List<Debanding.GradientRegion>>(TileKey.LAYERS)
        for (i in 0 until TileKey.LAYERS) {
            if (!debandEligible[i]) continue
            if (eligible[i] && dedupData != null) continue
            layers.layers[i].duplicate().order(ByteOrder.nativeOrder())
                .asIntBuffer().get(debandPlaneScratch)
            val regions = Debanding.detectRegions(debandPlaneScratch)
            if (regions.isNotEmpty()) debandRegions[i] = regions
        }
        if (preset.temporalStabilisationEnabled != lastTemporalEnabled) {
            reuseValid.fill(false)
            lastTemporalEnabled = preset.temporalStabilisationEnabled
        }
        // Affine sprites (alpha.63): the OBJ layer takes the sprite
        // pass after its ScaleFX pass when this frame holds a
        // renderable affine sprite and the VRAM + palette textures
        // the pass reads are allocated. Decided here, before the
        // producer prediction, so the temporal gate sees the same
        // producer the layer actually renders with.
        // Alpha.71 — no fallback: the pass applies whenever the
        // frame holds a renderable affine sprite and the VRAM +
        // palette textures are allocated. A drawOamAffinePass
        // throw reaches failGl like any other chain failure.
        val oamApplies = OAM_AFFINE_PASS_ENABLED && oamHasAffineSprite && vramTextureAllocated &&
            paletteTextureAllocated
        val predictedProducers = IntArray(LayerFrame.LAYER_COUNT) { i ->
            when {
                i < TileKey.LAYERS && eligible[i] && dedupData != null -> PRODUCER_STAMP
                i < TileKey.LAYERS && affineEligible[i] -> PRODUCER_AFFINE
                i < TileKey.LAYERS && bitmapEligible[i] -> PRODUCER_BITMAP
                // Affine sprites (alpha.63): the OBJ layer (index 4)
                // renders through the sprite pass after ScaleFX when
                // this frame holds a renderable affine sprite.
                i == LayerFrame.LAYER_COUNT - 1 && oamApplies -> PRODUCER_OAM_AFFINE
                // Dither inversion (Phase 3, 5.2): an eligible text
                // BG layer is inverted at 1x before its ScaleFX pass.
                // Inversion state is part of the producer identity,
                // so a toggle flip or eligibility flip changes the
                // producer and 5.5 can never serve a texture
                // rendered under the other inversion state.
                // Debanding (Phase 3, gated): same argument — a
                // layer with a detected region is debanded at 1x
                // before its ScaleFX pass (and before the dither pass
                // when both run), so the deband state is part of
                // the producer identity too.
                i < TileKey.LAYERS && ditherEligible[i] && tileData != null &&
                    debandRegions[i] != null -> PRODUCER_SCALEFX_DITHER_DEBAND
                i < TileKey.LAYERS && ditherEligible[i] && tileData != null -> PRODUCER_SCALEFX_DITHER
                i < TileKey.LAYERS && debandRegions[i] != null -> PRODUCER_SCALEFX_DEBAND
                else -> PRODUCER_SCALEFX
            }
        }
        val hashes = lastPlaneHashes
        val decided = if (hashes != null) {
            reuseTracker.update(
                lastMotionField, hashes, predictedProducers,
                affineVramVersion, affineFrameEpoch,
                preset.temporalStabilisationEnabled,
                oamVersion = oamVersion,
            )
        } else {
            // No hashes this frame (cannot happen on the layer path
            // — onDrawFrame hashes right after uploadLayers): drop
            // the tracker's state and render everything fresh.
            reuseTracker.reset()
            BooleanArray(LayerFrame.LAYER_COUNT)
        }
        val reusable = BooleanArray(LayerFrame.LAYER_COUNT) { i ->
            persistent2xAvailable && decided[i] && reuseValid[i]
        }

        // Alpha.59: compute the fill plans for all stampable layers
        // FIRST (CPU-side only: key lookup + slot allocation, no GL),
        // so the sheet sequence runs once per frame for both layers'
        // fills. A layer whose distinct missed keys exceed the
        // remaining cap gets no plan and falls back, as before. The
        // plans are computed in layer order, so the cap accounting
        // matches the old per-layer stampLayer calls exactly.
        // Alpha.67 (M1): the fill-planning CPU time is the
        // function's return value. A skipped layer-ScaleFX group
        // plans nothing — the plans would reserve atlas slots
        // whose fills never draw, and a later lookup could serve
        // a slot that was never filled — so the whole stamp
        // machinery (planning and fills) is skipped with it, and
        // the timer reads -1 (did not run) for the frame.
        var fillPlanNanos = -1L
        val fillPlans = arrayOfNulls<FillPlan>(TileKey.LAYERS)
        if (dedupData != null && !skipLayerScalefx) {
            val fillStart = System.nanoTime()
            val sheetFills = ArrayList<SheetFill>()
            for (i in 0 until TileKey.LAYERS) {
                if (reusable[i] || !eligible[i]) continue
                val plan = planFills(tileAtlas, layerCellKeys(dedupData, i)) ?: continue
                fillPlans[i] = plan
                for ((cx, cy, slot) in plan.fills) {
                    sheetFills.add(SheetFill(cx, cy, slot, i, sheetFills.size))
                }
            }
            fillPlanNanos = System.nanoTime() - fillStart
            if (sheetFills.isNotEmpty()) {
                drawSheetFills(sheetFills)
            }
        }

        val layer2x = IntArray(LayerFrame.LAYER_COUNT)
        for (i in 0 until LayerFrame.LAYER_COUNT) {
            if (reusable[i]) {
                // The persistent target already holds this layer's
                // 2x output from a previous frame, and the gate
                // proved its inputs unchanged. No pass runs.
                layer2x[i] = persistentTargets[i]!!.texture
                continue
            }
            // Dynamic layer: render into the persistent target
            // (or the pool target when persistent targets are
            // unavailable on this device — the alpha.8 behaviour).
            val target = if (persistent2xAvailable) {
                persistentTargets[i]!!
            } else {
                getTarget(
                    GAME_WIDTH * 2, GAME_HEIGHT * 2, layerTextures[i], linearFilter = true,
                )
            }
            // Alpha.67 (M1): a skipped layer-ScaleFX group runs
            // no upscale pass for this layer — no ScaleFX, no
            // affine / bitmap producer, no stamp. The composite
            // reads the target's previous contents (the last
            // frame's 2x output, or a stale pool target), which
            // is wrong by design. The target is NOT this frame's
            // output, so reuse must not serve it next frame, and
            // the tracker records no producer for it.
            if (skipLayerScalefx) {
                layer2x[i] = target.texture
                if (persistent2xAvailable) {
                    reuseValid[i] = false
                }
                continue
            }
            // Alpha.59: the fill plan for this layer was computed
            // before the loop (see above). A plan means the layer
            // stamps from the atlas — already filled by the sheet
            // sequence — and a null plan means the full pass below.
            val plan = if (i < TileKey.LAYERS) fillPlans[i] else null
            val actualProducer: Int
            if (plan == null) {
                // Affine supersampling (Phase 2.5): an eligible
                // affine BG layer takes the affine pass, which
                // replaces the ScaleFX pass 1-for-1 for this layer.
                // Bitmap supersampling (Phase 2.8): an eligible
                // bitmap BG2 takes the bitmap pass on the same
                // terms — affine and bitmap are mutually exclusive
                // by mode, so at most one of the two fires.
                if (i < TileKey.LAYERS && affineEligible[i]) {
                    drawAffinePass(i, target)
                    actualProducer = PRODUCER_AFFINE
                } else if (i < TileKey.LAYERS && bitmapEligible[i]) {
                    drawBitmapPass(i, target)
                    actualProducer = PRODUCER_BITMAP
                } else if (i < TileKey.LAYERS && ditherEligible[i] && tileData != null) {
                    // Dither inversion (Phase 3, 5.2): invert the
                    // layer at 1x, then ScaleFX-upscale from the
                    // inverted texture instead of the layer texture.
                    // Stamped layers never reach this branch (they
                    // took the stamp path above) — inversion is
                    // skipped for them in v1. Affine / bitmap layers
                    // never reach it either (mutually exclusive by
                    // mode). The dither pass renders into a pool 1x
                    // target; the FrameTargetPool guarantees it is
                    // not handed out twice in one frame.
                    // Debanding (Phase 3, gated): when the layer
                    // also has a detected region, the ramp runs
                    // FIRST on the raw plane (CPU, uploaded into
                    // the deband texture) and the dither pass reads
                    // the debanded texture instead of the layer
                    // texture. The two are disjoint by construction
                    // (E5a), so the sequential composition is safe.
                    val sourceTex = if (debandRegions[i] != null) {
                        drawDebandPass(i, layers, debandRegions[i]!!)
                    } else {
                        layerTextures[i]
                    }
                    val ditherTex = drawDitherPass(i, tileData, sourceTex)
                    drawScalefx2xLayer(ditherTex, target)
                    actualProducer = if (debandRegions[i] != null) {
                        PRODUCER_SCALEFX_DITHER_DEBAND
                    } else {
                        PRODUCER_SCALEFX_DITHER
                    }
                } else if (i < TileKey.LAYERS && debandRegions[i] != null) {
                    // Debanding only: ramp the raw plane at 1x,
                    // then ScaleFX-upscale from the debanded texture
                    // instead of the layer texture.
                    val debandTex = drawDebandPass(i, layers, debandRegions[i]!!)
                    drawScalefx2xLayer(debandTex, target)
                    actualProducer = PRODUCER_SCALEFX_DEBAND
                } else if (i == LayerFrame.LAYER_COUNT - 1 && oamApplies) {
                    // Affine sprites (alpha.63): the OBJ layer takes
                    // the ScaleFX pass first, into a pool
                    // intermediate, then the sprite pass
                    // re-evaluates the affine winners from the
                    // ScaleFX output into the layer's target. The
                    // intermediate must be a different target from
                    // `target` — a pass cannot read and write the
                    // same FBO attachment — and the FrameTargetPool
                    // guarantees it is not handed out twice in one
                    // frame. Non-affine sprites pass through the
                    // sprite pass untouched (same pixels as today).
                    val intermediate = getTarget(
                        GAME_WIDTH * 2, GAME_HEIGHT * 2,
                        layerTextures[i], linearFilter = true,
                    )
                    drawScalefx2xLayer(layerTextures[i], intermediate)
                    // Alpha.71 — no fallback: a drawOamAffinePass
                    // throw (the shader failing to compile or link
                    // on the device) is NOT caught here. It
                    // propagates through runLayerChain to failGl
                    // like any other chain failure — the error
                    // screen + the failure export, never a silent
                    // ScaleFX-only OBJ layer. Robert's standing
                    // rule (2026-11-21 11:30): no fallbacks in the
                    // final product. The throw comes from
                    // getProgram before any GL state changes, and
                    // failGl clears to charcoal, so no half-drawn
                    // target stays on screen. The program name is
                    // in the exception message ("link failed for
                    // common.vert|oam-affine-upscale-2x.frag"), so
                    // the recorded failure still names the shader.
                    // There is deliberately no catch-site record
                    // here: failGl records the same throw, and the
                    // report file holds the latest failure only —
                    // a second write would clobber the record.
                    drawOamAffinePass(i, intermediate.texture, target)
                    actualProducer = PRODUCER_OAM_AFFINE
                } else {
                    drawScalefx2xLayer(layerTextures[i], target)
                    actualProducer = PRODUCER_SCALEFX
                }
            } else {
                drawStampQuads(layerTextures[i], target, plan.slots)
                actualProducer = PRODUCER_STAMP
            }
            // Record the ACTUAL producer (a predicted stamp that
            // fell back to ScaleFX on the fill cap is ScaleFX, not stamp)
            // so the next frame compares against the stored
            // texture's real producer. Marks the persistent target
            // valid — it now holds this frame's 2x output.
            reuseTracker.noteActualProducer(i, actualProducer)
            if (persistent2xAvailable) {
                reuseValid[i] = true
            }
            layer2x[i] = target.texture
        }

        presentFromLayer2x(
            layer2x, screenArea, internalArea,
            skipComposite, skipXbrPass0, skipXbrPass1,
            skipBsplineX, skipBsplineY, skipBilateral, skipDeblur, skipRcas,
        )
        activeChain = layerChainName()
        host.markConsumed()
        checkGl("runLayerChain")
        return fillPlanNanos
    }

    /**
     * Alpha.74: the composite + hybrid final stage + RCAS tail of
     * the layer chain, shared by the drawn path and the skip path.
     * The drawn path calls it after the layer loop, with the M1
     * ablation flags it read at the top of runLayerChain; the skip
     * path calls it with all flags false (no ablation toggle is
     * active on a skip — the skip decision forbids it). The inputs
     * are the five 2x layer textures: on the drawn path they are
     * this frame's freshly rendered targets, on the skip path the
     * persistent 2x targets, which still hold the last drawn (=
     * last presented) frame. Either way the composite reads the
     * same meta texture and 1x sources, so the output is the last
     * presented frame's output, pixel-identical. No layer pass
     * runs here — the layer chain is the caller's job, and the
     * skip path never calls it.
     */
    private fun presentFromLayer2x(
        layer2x: IntArray,
        screenArea: Framing.Area,
        internalArea: Framing.Area,
        skipComposite: Boolean,
        skipXbrPass0: Boolean,
        skipXbrPass1: Boolean,
        skipBsplineX: Boolean,
        skipBsplineY: Boolean,
        skipBilateral: Boolean,
        skipDeblur: Boolean,
        skipRcas: Boolean,
    ) {
        // Alpha.46 (shape S2b): composite the five 2x layers AT the
        // 2x grid (480x320, point priority — drawComposite sets
        // uPointSample/uLinearOutput), then the hybrid final stage
        // takes it to the internal game area. The composite target
        // is NEAREST: the xBR and bilateral shaders read texel
        // centres, so their taps are exact texels (the proof's
        // filter-independent sampling); linear filtering here
        // would only blur them. The game target keeps linear
        // filtering (same supersampling reason as the Phase 1
        // game target).
        val compositeTarget = getTarget(
            GAME_WIDTH * 2, GAME_HEIGHT * 2, *layer2x, linearFilter = false,
        )
        // Alpha.67 (M1): a skipped composite group runs no
        // composite pass — the hybrid stage reads the target's
        // previous contents. The target is still allocated
        // above, so the stage's wiring is unchanged.
        if (!skipComposite) {
            drawComposite(layer2x, metaTexture, compositeTarget)
        }
        val compW = GAME_WIDTH * 2
        val compH = GAME_HEIGHT * 2
        val xbr3xW = compW * 3
        val xbr3xH = compH * 3
        // The six hybrid passes, in order (see
        // hybridFinalStageSteps — the specs below come from it,
        // so the order and scales have one source of truth).
        val steps = hybridFinalStageSteps(internalArea.width, internalArea.height)
        // 1. xbr-lv2 pass0: 1x on the composite — the packed edge
        // info for pass1. The pool's RGBA16F rule carries it:
        // the info packs five flags per channel, up to 79.
        // Alpha.67 (M1): each hybrid pass is gated on its own
        // toggle below — the targets are still allocated, only
        // the draw call is skipped, so a skipped pass's
        // downstream reads the target's previous contents.
        val xbrInfoTarget = getTarget(
            compW, compH, compositeTarget.texture, linearFilter = false,
        )
        if (!skipXbrPass0) {
            drawPass(
                steps[0],
                compositeTarget.texture, compW, compH, xbrInfoTarget,
            )
        }
        // 2. xbr-lv2 pass1: 3x to 1440x960. Main input is the
        // pass-0 info; the extra input is the composite itself
        // (the colours pass1 interpolates).
        val xbr3xTarget = getTarget(
            xbr3xW, xbr3xH, xbrInfoTarget.texture, compositeTarget.texture,
            linearFilter = false,
        )
        if (!skipXbrPass1) {
            drawPass(
                steps[1],
                xbrInfoTarget.texture, compW, compH, xbr3xTarget,
                extraTex = compositeTarget.texture, extraW = compW, extraH = compH,
            )
        }
        // 3. b-spline-x: 1440x960 -> game-area width x 960.
        val guideXTarget = getTarget(
            internalArea.width, xbr3xH, xbr3xTarget.texture, linearFilter = false,
        )
        if (!skipBsplineX) {
            drawPass(
                steps[2],
                xbr3xTarget.texture, xbr3xW, xbr3xH, guideXTarget,
            )
        }
        // 4. b-spline-y: -> the game area (the guide). LINEAR
        // filtering: the bilateral samples this texture
        // bilinearly (preset filter_linear5), and the pool's
        // filter-aware reuse keeps it LINEAR (see getTarget).
        val guideTarget = getTarget(
            internalArea.width, internalArea.height, guideXTarget.texture,
            linearFilter = true,
        )
        if (!skipBsplineY) {
            drawPass(
                steps[3],
                guideXTarget.texture, internalArea.width, xbr3xH, guideTarget,
            )
        }
        // 5. jinc2-bilateral: resample the composite to the game
        // area, range-weighted by the guide. Main input is the
        // guide (LINEAR); the extra input is the composite
        // (NEAREST taps, kernel in composite-texel units).
        val bilateralTarget = getTarget(
            internalArea.width, internalArea.height,
            guideTarget.texture, compositeTarget.texture,
            linearFilter = false,
        )
        if (!skipBilateral) {
            drawPass(
                steps[4],
                guideTarget.texture, internalArea.width, internalArea.height, bilateralTarget,
                extraTex = compositeTarget.texture, extraW = compW, extraH = compH,
            )
        }
        // 6. deblur-fast: 1x into the game target, sRGB-encoding
        // there (the last linear-light pass — the encode the
        // retired jinc2-resample pass used to do).
        // Orientation: all six passes draw unflipped — six FBO
        // toggles is even, so the game target keeps the
        // composite's orientation and RCAS still samples it
        // unflipped below, the same net orientation the flipped
        // single JINC2 pass gave. Every pass in the stage is
        // symmetric under a vertical mirror (xBR's four rotations,
        // the radial bilateral kernel with its central 2x2 clamp,
        // the symmetric deblur window), so the intermediate flips
        // resample the same picture, not a different one.
        // Cost: +5 passes over the single resample (see the
        // proof's cost note); the composite shrank from the game
        // area to 480x320 in alpha.44.
        val gameTarget = getTarget(
            internalArea.width, internalArea.height, bilateralTarget.texture,
            linearFilter = true,
        )
        if (!skipDeblur) {
            drawPass(
                steps[5],
                bilateralTarget.texture, internalArea.width, internalArea.height, gameTarget,
            )
        }
        // RCAS: internal game area -> screen, viewport = the
        // on-screen game-area rect. No flip: each 2x texture holds
        // a once-flipped image and the composite flipped it back
        // into the composite target (the per-texture orientation
        // invariant, §3.2.6), and the hybrid final stage preserved
        // that orientation into the game target — the FBO-pass
        // count varies under temporal reuse, so parity no longer
        // decides this.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(screenArea.offsetX, screenArea.offsetY, screenArea.width, screenArea.height)
        // Alpha.67 (M1): skipping RCAS leaves the charcoal
        // clear on screen for the frame — the ablation's
        // gl_draw delta is the final pass's cost.
        if (!skipRcas) {
            drawPassToScreen(
                PassSpec("rcas", "rcas.vert", "rcas.frag", 1f, 1f),
                gameTarget.texture, internalArea.width, internalArea.height,
                flipV = false,
            )
        }
    }

    /**
     * Uploads one LayerFrame into the layer source textures and the
     * metadata texture. Storage is allocated on the first upload,
     * then updated in place. The bridge writes the buffers via raw
     * addresses, so the position/limit are reset here before each
     * upload (glTexImage2D reads from the buffer's position).
     */
    private fun uploadLayers(layers: LayerFrame) {
        for (i in 0 until LayerFrame.LAYER_COUNT) {
            val buf = layers.layers[i]
            buf.position(0)
            buf.limit(buf.capacity())
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTextures[i])
            if (!layerTexturesAllocated) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                    GAME_WIDTH, GAME_HEIGHT, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            } else {
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    GAME_WIDTH, GAME_HEIGHT,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            }
        }
        layerTexturesAllocated = true
        val meta = layers.meta
        meta.position(0)
        meta.limit(meta.capacity())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metaTexture)
        if (!metaTextureAllocated) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                36, ScanlineMeta.SCANLINES, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, meta,
            )
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                36, ScanlineMeta.SCANLINES,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, meta,
            )
        }
        metaTextureAllocated = true
    }

    // ---- Affine supersampling (Phase 2.5) --------------------------

    /**
     * Uploads one AffineFrame's VRAM + palette history. Storage is
     * allocated on the first upload, then updated in place — but
     * only when the versions say the data changed (the VRAM version
     * bumps on every VRAM write; the palette generations bump per
     * 16-entry palette group). The epoch also forces a re-upload:
     *  on a save-state load / renderer reset the content may have
     *  changed without the versions moving (the atlas tracks the
     *  same epoch for the same reason). The bridge writes the
     *  buffers via raw addresses, so the position/limit are reset
     *  here before each upload (glTexImage2D reads from the
     *  buffer's position).
     */
    private fun uploadAffine(affine: AffineFrame) {
        val versions = IntArray(AffineFrame.VERSIONS_U32)
        affine.versions.duplicate().order(ByteOrder.nativeOrder())
            .asIntBuffer().get(versions)
        val vramVersion = versions[AffineFrame.VRAM_VERSION_INDEX]
        val epoch = versions[AffineFrame.EPOCH_INDEX]
        // Temporal stabilisation (Phase 3, 5.5): the reuse gate
        // reads this frame's VRAM version + epoch for affine/bitmap
        // producers (the minification hole). Recorded on every
        // affine upload, reset each frame in onDrawFrame — null
        // means "no affine frame arrived", not "unchanged".
        affineVramVersion = vramVersion
        affineFrameEpoch = epoch
        val epochChanged = affineEpoch != epoch
        if (vramVersion != this.vramVersion || epochChanged ||
            !vramTextureAllocated
        ) {
            val buf = affine.vram
            buf.position(0)
            buf.limit(buf.capacity())
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vramTexture)
            if (!vramTextureAllocated) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8UI,
                    256, 384, 0,
                    GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            } else {
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    256, 384,
                    GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            }
            vramTextureAllocated = true
            this.vramVersion = vramVersion
        }
        val palGen = versions.copyOfRange(
            AffineFrame.PALETTE_GENS_INDEX,
            AffineFrame.PALETTE_GENS_INDEX + AffineFrame.PALETTE_GENS,
        )
        if (paletteGens == null || !paletteGens.contentEquals(palGen) ||
            epochChanged || !paletteTextureAllocated
        ) {
            val buf = affine.paletteHistory
            buf.position(0)
            buf.limit(buf.capacity())
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
            if (!paletteTextureAllocated) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                    AffineFrame.PALETTE_COLS, AffineFrame.PALETTE_ROWS, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            } else {
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    AffineFrame.PALETTE_COLS, AffineFrame.PALETTE_ROWS,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf,
                )
            }
            paletteTextureAllocated = true
            paletteGens = palGen
        }
        affineEpoch = epoch
    }

    /**
     * Uploads one OAM frame (alpha.63): the raw OAM snapshot (256x4
     * R8UI), the winning-sprite-index plane (240x160 R8UI) and the
     * per-scanline OAM generations (160x1 R32UI). Mirrors
     * [uploadAffine]: storage is allocated once, then updated with
     * texSubImage2D. The snapshot and generations change only when
     * OAM is written; the index plane is re-uploaded every frame
     * (sprites move every frame, and 38 KB is trivial next to the
     * five 153 KB layer planes). Also records this frame's OAM
     * version (the generation at the last scanline — it changes
     * whenever OAM was written at any point up to the end of the
     * frame) and whether the frame holds a renderable affine sprite,
     * for the temporal gate and the chain's producer prediction.
     */
    private fun uploadOam(oam: OamFrame) {
        val generations = IntArray(OamFrame.GENERATIONS_U32)
        oam.generations.duplicate().order(ByteOrder.nativeOrder())
            .asIntBuffer().get(generations)
        oamVersion = generations[OamFrame.GENERATIONS_U32 - 1]
        oamHasAffineSprite = oam.hasAffineSprite
        val snapshot = oam.oam
        snapshot.position(0)
        snapshot.limit(snapshot.capacity())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, oamTexture)
        if (!oamTextureAllocated) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8UI,
                256, 4, 0,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, snapshot,
            )
            oamTextureAllocated = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                256, 4,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, snapshot,
            )
        }
        val index = oam.spriteIndex
        index.position(0)
        index.limit(index.capacity())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, spriteIndexTexture)
        if (!spriteIndexTextureAllocated) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8UI,
                GAME_WIDTH, GAME_HEIGHT, 0,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, index,
            )
            spriteIndexTextureAllocated = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                GAME_WIDTH, GAME_HEIGHT,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, index,
            )
        }
        val gens = oam.generations
        gens.position(0)
        gens.limit(gens.capacity())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, oamGenTexture)
        if (!oamGenTextureAllocated) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R32UI,
                OamFrame.GENERATIONS_U32, 1, 0,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_INT, gens,
            )
            oamGenTextureAllocated = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                OamFrame.GENERATIONS_U32, 1,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_INT, gens,
            )
        }
    }

    /**
     * Draws one layer's ScaleFX 2x upscale into [target] (alpha.23),
     * replacing the MMPX 2x pass 1-for-1 for this layer. Runs
     * [layerScalefxSteps]: ScaleFX 3x verbatim (passes 0–4) + a
     * bilinear downsample 3x→2x. Six FBO passes; only the downsample
     * (the last step) writes [target] — the five ScaleFX passes
     * write pool targets — so the §5.3 per-texture invariant (each
     * 2x target written by exactly one FBO pass) still holds, and
     * the layer chain is still 5 layer passes + 1 composite = 6
     * FBO passes. The pass-0 metric output and the chain source are
     * tracked exactly as runChain() does for the Phase 1 chain.
     */
    private fun drawScalefx2xLayer(sourceTex: Int, target: GlTarget) {
        val steps = layerScalefxSteps()
        var curTex = sourceTex
        var curW = GAME_WIDTH
        var curH = GAME_HEIGHT
        var pass0Tex = 0
        for ((index, spec) in steps.withIndex()) {
            val outW = (curW * spec.outScaleX).toInt()
            val outH = (curH * spec.outScaleY).toInt()
            val extraTex = when (spec.extra) {
                Extra.NONE -> 0
                Extra.PASS0 -> pass0Tex
                Extra.SOURCE -> sourceTex
            }
            // Only the last step (the downsample) writes the
            // layer's 2x target; the rest write pool targets,
            // never the input or the extra texture.
            val outTarget = if (index == steps.lastIndex) {
                target
            } else {
                getTarget(outW, outH, curTex, extraTex)
            }
            drawPass(spec, curTex, curW, curH, outTarget, extraTex, GAME_WIDTH, GAME_HEIGHT)
            if (spec.name == "scalefx-layer0") pass0Tex = outTarget.texture
            curTex = outTarget.texture
            curW = outW
            curH = outH
        }
    }

    /**
     * Draws one affine BG layer's 2x upscale into [target]
     * (Phase 2.5). Binds the 1x layer texture (the parent pixel's
     * flag byte), the metadata, the VRAM and the palette-history
     * textures, plus the layer index. One FBO pass, replacing the
     * ScaleFX pass 1-for-1 for this layer. bindAndDraw only handles
     * two samplers, so this pass has its own binder, following
     * drawComposite's structure (same quad, same attribs).
     */
    private fun drawAffinePass(layer: Int, target: GlTarget) {
        val program = getProgram("common.vert", "affine-upscale-2x.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTextures[layer])
        setSampler(program.id, "uLayer", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metaTexture)
        setSampler(program.id, "uMeta", 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vramTexture)
        setSampler(program.id, "uVram", 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
        setSampler(program.id, "uPalette", 3)
        setInt(program.id, "uLayerIndex", layer)
        setVec2(
            program.id, "uLayerSize",
            (GAME_WIDTH * 2).toFloat(), (GAME_HEIGHT * 2).toFloat(),
        )
        setMat4Identity(program.id, "MVPMatrix")
        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = quadBuffer ?: return
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Draws the OBJ layer's affine-sprite 2x upscale into [target]
     * (alpha.63, item 17). Runs AFTER the layer's ScaleFX pass,
     * reading the ScaleFX 2x output from [sourceTex] (a pool
     * intermediate — never [target] itself) and the 1x OBJ layer
     * texture (the parent pixel's flag byte), the OAM snapshot, the
     * winning-sprite-index plane, the per-scanline OAM generations,
     * the metadata, the VRAM and the palette-history textures.
     * One FBO pass, writing [target] 1-for-1. The pass is skipped
     * entirely on frames with no renderable affine sprite (see
     * runLayerChain's oamApplies) — then the layer keeps the
     * ScaleFX output, exactly as in alpha.62.
     */
    private fun drawOamAffinePass(layer: Int, sourceTex: Int, target: GlTarget) {
        val program = getProgram("common.vert", "oam-affine-upscale-2x.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTex)
        setSampler(program.id, "uScalefx", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTextures[layer])
        setSampler(program.id, "uLayer", 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, spriteIndexTexture)
        setSampler(program.id, "uSpriteIndex", 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, oamTexture)
        setSampler(program.id, "uOam", 3)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, oamGenTexture)
        setSampler(program.id, "uOamGen", 4)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metaTexture)
        setSampler(program.id, "uMeta", 5)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vramTexture)
        setSampler(program.id, "uVram", 6)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
        setSampler(program.id, "uPalette", 7)
        setVec2(
            program.id, "uLayerSize",
            (GAME_WIDTH * 2).toFloat(), (GAME_HEIGHT * 2).toFloat(),
        )
        setMat4Identity(program.id, "MVPMatrix")
        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = quadBuffer ?: return
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Draws the bitmap BG2 layer's 2x upscale into [target]
     * (Phase 2.8). Mirrors [drawAffinePass]: binds the 1x layer
     * texture (the parent pixel's flag byte), the metadata, the
     * VRAM and the palette-history textures. One FBO pass,
     * replacing the ScaleFX pass 1-for-1 for this layer. No layer
     * index uniform — the bitmap pass is BG2-only by construction
     * (see bitmapEligibleLayers), so the shader reads the BG2
     * metadata offsets directly.
     */
    private fun drawBitmapPass(layer: Int, target: GlTarget) {
        val program = getProgram("common.vert", "bitmap-upscale-2x.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTextures[layer])
        setSampler(program.id, "uLayer", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metaTexture)
        setSampler(program.id, "uMeta", 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vramTexture)
        setSampler(program.id, "uVram", 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
        setSampler(program.id, "uPalette", 3)
        setVec2(
            program.id, "uLayerSize",
            (GAME_WIDTH * 2).toFloat(), (GAME_HEIGHT * 2).toFloat(),
        )
        setMat4Identity(program.id, "MVPMatrix")
        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = quadBuffer ?: return
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    // ---- Dither inversion (Phase 3, 5.2) ---------------------------

    /**
     * Inverts one eligible BG layer's checkerboard dither at 1x and
     * returns the pool target's texture holding the inverted layer
     * (240x160, NEAREST — the ScaleFX passes downstream still
     * see exact texels). Own binder following [drawAffinePass]:
     * bindAndDraw only binds the PassPrev* names on unit 1, and
     * this pass needs its own second sampler (the R8UI palette
     * plane). The palette plane is computed from [tileData] (grid +
     * flags + per-scanline HOFS) and uploaded per frame per layer
     * that actually inverts — reused layers never reach this pass,
     * so no upload is wasted on them. No flipV (§4 of the 5.2 plan:
     * the pass draws the same unflipped quad as the layer chain, so
     * ScaleFX receives the inverted image in the native orientation).
     * The pool target is excluded from being the layer texture
     * itself; the FrameTargetPool guarantees it is not handed out
     * twice in one frame.
     */
    /**
     * Debanding (Phase 3, gated): ramp one layer's raw RGBA8 plane
     * over its detected gradient regions (linear-light endpoint
     * lerp, the 2.4 rule) and upload the debanded plane into the
     * layer's deband texture. Returns the deband texture, which the
     * ScaleFX pass (or the dither pass, when both run) reads instead of
     * layerTextures[i]. Only called for layers with a detected
     * region — a layer with no region takes the plain ScaleFX path
     * — debanding changes nothing for it. The plane is read from a duplicate,
     * so no position/limit is disturbed (the hashLayerPlane idiom).
     */
    private fun drawDebandPass(
        layer: Int,
        layers: LayerFrame,
        regions: List<Debanding.GradientRegion>,
    ): Int {
        layers.layers[layer].duplicate().order(ByteOrder.nativeOrder())
            .asIntBuffer().get(debandPlaneScratch)
        val debanded = Debanding.rampPlaneInto(debandPlaneScratch, regions, debandPlaneScratch)
        debandBuffer.clear()
        debandBuffer.asIntBuffer().put(debanded)
        debandBuffer.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, debandTextures[layer])
        if (!debandTexturesAllocated[layer]) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                GAME_WIDTH, GAME_HEIGHT, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, debandBuffer,
            )
            debandTexturesAllocated[layer] = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                GAME_WIDTH, GAME_HEIGHT,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, debandBuffer,
            )
        }
        return debandTextures[layer]
    }

    private fun drawDitherPass(
        layer: Int,
        tileData: TileFrameData,
        sourceTexture: Int = layerTextures[layer],
    ): Int {
        val plane = DitherInversion.palettePlane(
            tileData.grid, tileData.flags[layer], tileData.bgHofs[layer], layer,
        )
        ditherPalBuffer.clear()
        ditherPalBuffer.put(plane)
        ditherPalBuffer.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ditherPalTextures[layer])
        if (!ditherPalTexturesAllocated[layer]) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8UI,
                GAME_WIDTH, GAME_HEIGHT, 0,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, ditherPalBuffer,
            )
            ditherPalTexturesAllocated[layer] = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                GAME_WIDTH, GAME_HEIGHT,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_BYTE, ditherPalBuffer,
            )
        }
        val target = getTarget(
            GAME_WIDTH, GAME_HEIGHT, sourceTexture, linearFilter = false,
        )
        val program = getProgram("common.vert", "dither-invert.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTexture)
        setSampler(program.id, "uTexture", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ditherPalTextures[layer])
        setSampler(program.id, "uPalette", 1)
        setMat4Identity(program.id, "MVPMatrix")
        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = quadBuffer ?: return target.texture
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return target.texture
    }

    // ---- Tile dedup (Phase 2.2) ------------------------------------

    /**
     * Stamps one eligible BG layer from the atlas into its 2x
     * [target], returning true when the target is fully stamped.
     * Returns false when the layer must fall back to its
     * full-screen ScaleFX pass — that happens only when the fill cap
     * is exhausted (the misses exceed the remaining fills this
     * frame). The cap check runs BEFORE any fill, so a fallback
     * layer is never half-stamped: the target is written by exactly
     * one FBO pass either way (stamp or ScaleFX), preserving the
     * chain parity (§5.3).
     *
     * Per frame and layer: compute the 600 cell keys (TileKey),
     * look each up in the atlas, fill the misses (one batched draw
     * into the atlas FBO, reusing layer-upscale-2x.frag unchanged),
     * then stamp all 600 cells (one draw into the target).
     */
    /**
     * Fills the atlas slots for [fills] — both layers' distinct
     * missing keys, grid indices assigned row-major over the
     * combined list — with ONE ScaleFX pass sequence over patch
     * sheets (alpha.59, see fill-cap/ALPHA59-BRIEF.md §3). Ten
     * draws total: pass 0 per layer (2), pass 1 (1), pass 2 (1),
     * pass 3 (1), pass 4 per layer (2), downsample (1), plus the
     * per-layer stamp draws in runLayerChain. The sheet targets
     * are pool targets (NEAREST, RGBA16F, input/extra excluded,
     * never handed out twice in one frame); the downsample writes
     * the atlas FBO directly. The atlas, fill list, cap, and stamp
     * path are otherwise unchanged — the fills are the same distinct
     * keys [planFills] allocated, and the slot contents must match
     * the full chain's ScaleFX output (guard-ring shape: the proof's
     * picture gates, max ≤ 1.0 LSB, 0 px > 1 LSB).
     *
     * Cross-tile sampling guard (Phase 2.3, PHASE-2-3-PLAN.md
     * §4.1): "Every 2x producer samples the layer texture — never
     * an isolated tile texture, never a clamped tile patch." The
     * sheet quads' UVs come from [SheetQuads] — the cell's exact
     * region in the layer texture (pass 0) and the sheet blocks
     * that carry the neighbours (passes 1–4) — so the shader's
     * halo reads the neighbour tile's texels. Any future change
     * that fills a slot from anything other than the layer texture
     * reintroduces the naive per-tile failure (35,504 mismatching
     * pixels, verify-alpha12/tilegrid_proof.py §2.4) and is a bug
     * by definition. Host proof: ~/workspace/atomic/verify-alpha12/
     * tilegrid_proof.py (exit 0, OVERALL: PASS).
     */
    private fun drawSheetFills(fills: List<SheetFill>) {
        val g = sheetGridSize(fills.size)
        if (g == 0) return
        val s0 = g * SHEET_P0_BLOCK
        val s1 = g * SHEET_P1_BLOCK
        val s2 = g * SHEET_P2_BLOCK
        val s3 = g * SHEET_P3_BLOCK
        val s4 = g * SHEET_TEX3_BLOCK
        // Sheet pool targets. Each pass's output excludes its
        // input(s) — a pass must never render into a target whose
        // texture it is also reading (an FBO feedback loop is
        // undefined behaviour). The p0 / tex3 targets exclude all
        // four BG layer textures: any of them may hold fills.
        val bgTex = layerTextures.sliceArray(0 until TileKey.LAYERS)
        val p0Target = getTarget(s0, s0, *bgTex)
        val p1Target = getTarget(s1, s1, p0Target.texture)
        val p2Target = getTarget(s2, s2, p1Target.texture, p0Target.texture)
        val p3Target = getTarget(s3, s3, p2Target.texture)
        val tex3Target = getTarget(s4, s4, p3Target.texture, *bgTex)
        // Pass 0 (per layer): layer texture -> p0 sheet. Both
        // layers' blocks share the one p0 target (same FBO, no
        // clear between draws — the quads only cover their own
        // blocks).
        for (layer in 0 until TileKey.LAYERS) {
            val quads = pass0Quads(fills, g, layer)
            if (quads.isEmpty()) continue
            drawSheetPass(
                "scalefx-pass0.vert", "scalefx-layer-pass0.frag",
                layerTextures[layer], GAME_WIDTH, GAME_HEIGHT,
                p0Target.fbo, s0, s0, quads,
            )
        }
        // Pass 1: p0 sheet -> p1 sheet.
        drawSheetPass(
            "scalefx-pass1.vert", "scalefx-pass1.frag",
            p0Target.texture, s0, s0, p1Target.fbo, s1, s1,
            pass1Quads(fills, g),
        )
        // Pass 2: p1 sheet (+ p0 sheet metric) -> p2 sheet.
        drawSheetPass(
            "scalefx-sheet-pass2.vert", "scalefx-pass2.frag",
            p1Target.texture, s1, s1, p2Target.fbo, s2, s2,
            pass2Quads(fills, g),
            extraTex = p0Target.texture, extraW = s0, extraH = s0,
        )
        // Pass 3: p2 sheet -> p3 sheet.
        drawSheetPass(
            "scalefx-pass3.vert", "scalefx-pass3.frag",
            p2Target.texture, s2, s2, p3Target.fbo, s3, s3,
            pass3Quads(fills, g),
        )
        // Pass 4 (per layer): p3 sheet (+ layer texture) -> tex3
        // sheet. Both layers' blocks share the one tex3 target.
        for (layer in 0 until TileKey.LAYERS) {
            val quads = pass4Quads(fills, g, layer)
            if (quads.isEmpty()) continue
            drawSheetPass(
                "scalefx-sheet-pass4.vert", "scalefx-sheet-layer-pass4.frag",
                p3Target.texture, s3, s3, tex3Target.fbo, s4, s4, quads,
                extraTex = layerTextures[layer],
                extraW = GAME_WIDTH, extraH = GAME_HEIGHT,
            )
        }
        // Downsample: tex3 sheet -> atlas slots, direct (no 32x32
        // intermediate, no crop — the quad UVs are the tex3 block,
        // the output rect is the atlas slot).
        drawSheetPass(
            "common.vert", "scalefx-downsample-2x.frag",
            tex3Target.texture, s4, s4,
            atlasFbo, TileAtlas.ATLAS_SIZE, TileAtlas.ATLAS_SIZE,
            downsampleQuads(fills, g),
        )
    }

    /**
     * One sheet pass: binds [inTex] on unit 0 (+ [extraTex] on unit
     * 1 when set) and draws [quads] into the FBO [outFbo] at
     * [outW]×[outH]. The uniforms are the same libretro set
     * [bindAndDraw] sets (see [bindPassInputs], including the
     * alpha.59 PassPrev5TextureSize fix); the vertex buffer is the
     * quads' own layout (8 floats/vertex: pos xyzw + uv + uv2),
     * built by [sheetQuadBuffer]. An empty quad list draws nothing
     * (a layer with no fills in this frame).
     */
    private fun drawSheetPass(
        vertAsset: String,
        fragAsset: String,
        inTex: Int,
        inW: Int,
        inH: Int,
        outFbo: Int,
        outW: Int,
        outH: Int,
        quads: List<SheetQuad>,
        extraTex: Int = 0,
        extraW: Int = 0,
        extraH: Int = 0,
    ) {
        if (quads.isEmpty()) return
        val program = getProgram(vertAsset, fragAsset)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo)
        GLES30.glViewport(0, 0, outW, outH)
        bindPassInputs(program, inTex, inW, inH, outW, outH, extraTex, extraW, extraH)
        val verts = sheetQuadBuffer(quads, outW, outH)
        val hasUv2 = quads.any { it.hasUv2 }
        bindQuadAttribs(
            program.id, verts, strideFloats = 8, uvOffset = 4,
            uv2Offset = if (hasUv2) 6 else -1,
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, quads.size * 6)
        unbindQuadAttribs(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Converts [quads] (output rects in output-sheet texels, UV
     * rects normalized) to a triangle buffer: 6 vertices per quad,
     * 8 floats each (pos xyzw + uv + uv2), two triangles (BL, BR,
     * TL), (TL, BR, TR) — the same order [putQuad8] uses. Clip
     * coordinates come from the output size, exactly as
     * [drawStampQuads] converts its rects. A putQuad6-style quad
     * samples its low-v edge at clip-top and its high-v edge at
     * clip-bottom; a y-flipped quad swaps the two (and likewise
     * for the second UV set when [SheetQuad.uv2Flipped] is set).
     * The buffer is allocated once at max size ([SHEET_MAX_QUADS])
     * and reused across frames so the hot path allocates nothing.
     */
    private fun sheetQuadBuffer(quads: List<SheetQuad>, outW: Int, outH: Int): FloatBuffer {
        val verts = sheetVertBuffer ?: ByteBuffer
            .allocateDirect(SHEET_MAX_QUADS * 6 * 8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .also { sheetVertBuffer = it }
        require(quads.size <= SHEET_MAX_QUADS) {
            "sheetQuadBuffer: ${quads.size} quads exceed $SHEET_MAX_QUADS"
        }
        verts.clear()
        for (q in quads) {
            val x0 = 2f * q.x0 / outW - 1f
            val x1 = 2f * q.x1 / outW - 1f
            val y0 = 2f * q.y0 / outH - 1f
            val y1 = 2f * q.y1 / outH - 1f
            val vTop = if (q.flipped) q.v1 else q.v0
            val vBot = if (q.flipped) q.v0 else q.v1
            val v2Top = if (q.uv2Flipped) q.v21 else q.v20
            val v2Bot = if (q.uv2Flipped) q.v20 else q.v21
            putQuad8(
                verts,
                x0, y0, q.u0, vBot, q.u20, v2Bot,
                x1, y0, q.u1, vBot, q.u21, v2Bot,
                x0, y1, q.u0, vTop, q.u20, v2Top,
                x1, y1, q.u1, vTop, q.u21, v2Top,
            )
        }
        verts.flip()
        return verts
    }

    /**
     * Stamps all 600 cells of one layer from the atlas into
     * [target] with one draw. Each quad covers one 16x16 cell of
     * the 2x target; its atlas UVs are the cell's slot rect
     * (vertically flipped — the fill's FBO pass flipped the slot
     * once, and the stamp must agree with it, §5.3) and its layer
     * UVs are the MMPX pass's own vTexCoord at the cell's edges,
     * so each output pixel reads its centre texel's flag from the
     * 1x flag plane (the 2x2 replication). One FBO pass into the
     * target — the same single write the MMPX pass would make.
     */
    private fun drawStampQuads(layerTex: Int, target: GlTarget, slots: IntArray) {
        val verts = stampVertBuffer ?: ByteBuffer
            .allocateDirect(TileKey.CELLS_X * TileKey.CELLS_Y * 6 * 8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .also { stampVertBuffer = it }
        verts.clear()
        for (cy in 0 until TileKey.CELLS_Y) {
            for (cx in 0 until TileKey.CELLS_X) {
                val slot = slots[cy * TileKey.CELLS_X + cx]
                val (sx, sy) = tileAtlas.slotOrigin(slot)
                val x0 = 2f * (cx * 16) / (GAME_WIDTH * 2) - 1f
                val x1 = 2f * (cx * 16 + 16) / (GAME_WIDTH * 2) - 1f
                // The cell's memory rows in the 2x target (the FBO
                // pass flips once: logical row oy lives at memory
                // row 319-oy, so cell row cy occupies memory rows
                // [304-16*cy, 320-16*cy)).
                val y0 = 2f * (304 - cy * 16) / (GAME_HEIGHT * 2) - 1f
                val y1 = 2f * (320 - cy * 16) / (GAME_HEIGHT * 2) - 1f
                // Atlas UVs (flipped: clip-top samples the slot's
                // bottom memory row, which holds logical row 0).
                val au0 = sx / TileAtlas.ATLAS_SIZE.toFloat()
                val au1 = (sx + TileAtlas.SLOT_PX) / TileAtlas.ATLAS_SIZE.toFloat()
                val av0 = sy / TileAtlas.ATLAS_SIZE.toFloat()
                val av1 = (sy + TileAtlas.SLOT_PX) / TileAtlas.ATLAS_SIZE.toFloat()
                // Layer UVs (standard: the MMPX pass's vTexCoord at
                // the cell's edges — clip-top is the cell's top row).
                val lu0 = (cx * 16) / (GAME_WIDTH * 2).toFloat()
                val lu1 = (cx * 16 + 16) / (GAME_WIDTH * 2).toFloat()
                val lv0 = (cy * 16) / (GAME_HEIGHT * 2).toFloat()
                val lv1 = (cy * 16 + 16) / (GAME_HEIGHT * 2).toFloat()
                putQuad8(
                    verts,
                    x0, y0, au0, av0, lu0, lv1,
                    x1, y0, au1, av0, lu1, lv1,
                    x0, y1, au0, av1, lu0, lv0,
                    x1, y1, au1, av1, lu1, lv0,
                )
            }
        }
        verts.flip()
        val program = getProgram("stamp.vert", "stamp.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        setSampler(program.id, "uAtlas", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTex)
        setSampler(program.id, "uLayer", 1)
        bindQuadAttribs(program.id, verts, strideFloats = 8, uvOffset = 4, uv2Offset = 6)
        GLES30.glDrawArrays(
            GLES30.GL_TRIANGLES, 0,
            TileKey.CELLS_X * TileKey.CELLS_Y * 6,
        )
        unbindQuadAttribs(program.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** Appends one quad (two triangles) to an 8-floats-per-vertex
     *  buffer (pos xyzw + atlas uv + layer uv). Corners: BL, BR,
     *  TL, TR. Each corner's six values are (x, y, atlasU,
     *  atlasV, layerU, layerV). */
    private fun putQuad8(
        buf: FloatBuffer,
        x0: Float, y0: Float, au0: Float, av0: Float, lu0: Float, lv0: Float,
        x1: Float, y1: Float, au1: Float, av1: Float, lu1: Float, lv1: Float,
        x2: Float, y2: Float, au2: Float, av2: Float, lu2: Float, lv2: Float,
        x3: Float, y3: Float, au3: Float, av3: Float, lu3: Float, lv3: Float,
    ) {
        buf.put(x0).put(y0).put(0f).put(1f).put(au0).put(av0).put(lu0).put(lv0)
        buf.put(x1).put(y1).put(0f).put(1f).put(au1).put(av1).put(lu1).put(lv1)
        buf.put(x2).put(y2).put(0f).put(1f).put(au2).put(av2).put(lu2).put(lv2)
        buf.put(x2).put(y2).put(0f).put(1f).put(au2).put(av2).put(lu2).put(lv2)
        buf.put(x1).put(y1).put(0f).put(1f).put(au1).put(av1).put(lu1).put(lv1)
        buf.put(x3).put(y3).put(0f).put(1f).put(au3).put(av3).put(lu3).put(lv3)
    }

    /** Binds the vertex attributes for a custom quad buffer:
     *  VertexCoord (vec4) at offset 0, TexCoord (vec2) at
     *  [uvOffset], TexCoord2 (vec2) at [uv2Offset] (-1 = absent).
     *  Stride is [strideFloats] floats. */
    private fun bindQuadAttribs(
        programId: Int,
        verts: FloatBuffer,
        strideFloats: Int,
        uvOffset: Int,
        uv2Offset: Int,
    ) {
        val posLoc = GLES30.glGetAttribLocation(programId, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(programId, "TexCoord")
        val tex2Loc = GLES30.glGetAttribLocation(programId, "TexCoord2")
        if (posLoc >= 0) {
            verts.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(
                posLoc, 4, GLES30.GL_FLOAT, false, strideFloats * 4, verts,
            )
        }
        if (texLoc >= 0) {
            verts.position(uvOffset)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(
                texLoc, 2, GLES30.GL_FLOAT, false, strideFloats * 4, verts,
            )
        }
        if (uv2Offset >= 0 && tex2Loc >= 0) {
            verts.position(uv2Offset)
            GLES30.glEnableVertexAttribArray(tex2Loc)
            GLES30.glVertexAttribPointer(
                tex2Loc, 2, GLES30.GL_FLOAT, false, strideFloats * 4, verts,
            )
        }
    }

    private fun unbindQuadAttribs(programId: Int) {
        val posLoc = GLES30.glGetAttribLocation(programId, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(programId, "TexCoord")
        val tex2Loc = GLES30.glGetAttribLocation(programId, "TexCoord2")
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        if (tex2Loc >= 0) GLES30.glDisableVertexAttribArray(tex2Loc)
    }

    /**
     * The composite pass: five 2x layer textures (units 0-4) plus
     * the metadata texture (unit 5) into [target]. A dedicated
     * binder — bindAndDraw only handles two samplers, and this pass
     * needs six.
     */
    private fun drawComposite(layerTexs: IntArray, metaTex: Int, target: GlTarget) {
        val program = getProgram("common.vert", "composite.frag")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUseProgram(program.id)
        for (i in layerTexs.indices) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTexs[i])
            setSampler(program.id, "uLayer$i", i)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metaTex)
        setSampler(program.id, "uMeta", 5)
        // Phase 2.6: the 1x layer textures (the core's baked layers)
        // for the composite's mosaic branch, on units 6-10. They
        // are uploaded every layer frame before runLayerChain and
        // are never a render target in the same frame, so there is
        // no feedback loop.
        for (i in layerTextures.indices) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE6 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTextures[i])
            setSampler(program.id, "uSrc$i", 6 + i)
        }
        setVec2(
            program.id, "uLayerSize",
            (GAME_WIDTH * 2).toFloat(), (GAME_HEIGHT * 2).toFloat(),
        )
        // Alpha.44 (shape b): the composite runs at the 2x grid
        // with point priority and outputs linear light — the JINC2
        // resample pass (drawn right after this one in
        // runLayerChain) does the only resample and encodes to
        // sRGB for RCAS. Both default to 0 (the shipped bilinear
        // sample, encoded here) when unset.
        setInt(program.id, "uPointSample", 1)
        setInt(program.id, "uLinearOutput", 1)
        // Phase 2.7: the composite derives its resample scale from
        // the target size (uTargetSize / uLayerSize); the shader
        // cannot derive it — vTexCoord is normalised and no other
        // input carries the target size.
        setVec2(
            program.id, "uTargetSize",
            target.width.toFloat(), target.height.toFloat(),
        )
        setMat4Identity(program.id, "MVPMatrix")
        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = quadBuffer ?: return
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Draws one pass into [target]. The final pass uses
     * [drawPassToScreen] instead, so its viewport is the game area.
     */
    private fun drawPass(
        spec: PassSpec,
        inTex: Int,
        inW: Int,
        inH: Int,
        target: GlTarget,
        extraTex: Int = 0,
        extraW: Int = 0,
        extraH: Int = 0,
    ) {
        val program = getProgram(spec.vertAsset, spec.fragAsset)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, target.width, target.height)
        // The flip comes from the spec (only the layer ScaleFX
        // downsample sets it); every other pass draws unflipped.
        bindAndDraw(program, spec, inTex, inW, inH, target.width, target.height, extraTex, extraW, extraH, flipV = spec.flipV)
    }

    private fun drawPassToScreen(
        spec: PassSpec,
        inTex: Int,
        inW: Int,
        inH: Int,
        flipV: Boolean = false,
    ) {
        val program = getProgram(spec.vertAsset, spec.fragAsset)
        // Viewport (the game area) was set by the caller.
        bindAndDraw(program, spec, inTex, inW, inH, inW, inH, flipV = flipV)
    }

    private fun bindAndDraw(
        program: GlProgram,
        spec: PassSpec,
        inTex: Int,
        inW: Int,
        inH: Int,
        outW: Int,
        outH: Int,
        extraTex: Int = 0,
        extraW: Int = 0,
        extraH: Int = 0,
        /** Sample the input vertically flipped (clip-space top reads
         *  v=1). Only the final screen pass uses this, to undo an
         *  odd FBO-pass count. */
        flipV: Boolean = false,
    ) {
        bindPassInputs(program, inTex, inW, inH, outW, outH, extraTex, extraW, extraH)

        val posLoc = GLES30.glGetAttribLocation(program.id, "VertexCoord")
        val texLoc = GLES30.glGetAttribLocation(program.id, "TexCoord")
        val quad = (if (flipV) flippedQuadBuffer else quadBuffer) ?: return
        if (posLoc >= 0) {
            quad.position(0)
            GLES30.glEnableVertexAttribArray(posLoc)
            GLES30.glVertexAttribPointer(posLoc, 4, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        if (texLoc >= 0) {
            quad.position(4)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 6 * 4, quad)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /**
     * Binds a pass's inputs and uniforms: main input on unit 0
     * (samplers Texture / s_p / uTexture), extra input on unit 1
     * when set (PassPrev2Texture / PassPrev5Texture), plus the
     * libretro-style uniforms. Shared by [bindAndDraw] (fullscreen
     * passes) and [drawSheetPass] (sheet passes).
     *
     * Alpha.59 fix: PassPrev5TextureSize is the EXTRA texture's
     * size when one is bound, else the input's size. The old code
     * always set it from the input — harmless in the full chain
     * (pass 4's extra IS the chain source, 240x160, the same size
     * as its input), but the sheet pass 4 binds the layer texture
     * (240x160) as extra against a p3-sheet input (g*8), and its
     * fragment scales the ±2 neighbour offsets by
     * PassPrev5TextureSize — the input size would step the wrong
     * distance. The shipped layer pass-4 fragment does not declare
     * the uniform, so the old value was never read there; the
     * sheet fragment declares it, so the fix is load-bearing.
     */
    private fun bindPassInputs(
        program: GlProgram,
        inTex: Int,
        inW: Int,
        inH: Int,
        outW: Int,
        outH: Int,
        extraTex: Int = 0,
        extraW: Int = 0,
        extraH: Int = 0,
    ) {
        GLES30.glUseProgram(program.id)
        // Main input on unit 0.
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inTex)
        setSampler(program.id, "Texture", 0)
        setSampler(program.id, "s_p", 0) // jinc2's sampler name
        setSampler(program.id, "uTexture", 0) // Atomic's own passes
        // Extra input (ScaleFX pass 2 / pass 4) on unit 1.
        if (extraTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, extraTex)
            setSampler(program.id, "PassPrev2Texture", 1)
            setSampler(program.id, "PassPrev5Texture", 1)
        }
        // Libretro-style uniforms.
        setVec2(program.id, "TextureSize", inW.toFloat(), inH.toFloat())
        setVec2(program.id, "InputSize", inW.toFloat(), inH.toFloat())
        setVec2(program.id, "OutputSize", outW.toFloat(), outH.toFloat())
        if (extraTex != 0) {
            setVec2(program.id, "PassPrev5TextureSize", extraW.toFloat(), extraH.toFloat())
        } else {
            setVec2(program.id, "PassPrev5TextureSize", inW.toFloat(), inH.toFloat())
        }
        setVec2(program.id, "PassPrev5InputSize", inW.toFloat(), inH.toFloat())
        if (extraTex != 0) {
            setVec2(program.id, "PassPrev2TextureSize", extraW.toFloat(), extraH.toFloat())
        }
        setInt(program.id, "FrameCount", frameCount)
        setInt(program.id, "FrameDirection", 1)
        setMat4Identity(program.id, "MVPMatrix")
        // Atomic's own passes use a texel-size uniform instead.
        setVec2(program.id, "uTexel", 1f / inW, 1f / inH)
    }

    // ---- Program / target management ---------------------------------

    private fun getProgram(vertAsset: String, fragAsset: String): GlProgram {
        val key = "$vertAsset|$fragAsset"
        programs[key]?.let { if (it.compiled) return it }
        val program = GlProgram(vertAsset, fragAsset)
        val vertSrc = assets.open("shaders/$vertAsset").bufferedReader().readText()
        val fragSrc = assets.open("shaders/$fragAsset").bufferedReader().readText()
        val vert = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc, vertAsset)
        val frag = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc, fragAsset)
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, vert)
        GLES30.glAttachShader(id, frag)
        GLES30.glLinkProgram(id)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(id)
            GLES30.glDeleteProgram(id)
            throw IllegalStateException("link failed for $key: $log")
        }
        GLES30.glDeleteShader(vert)
        GLES30.glDeleteShader(frag)
        program.id = id
        program.compiled = true
        programs[key] = program
        return program
    }

    private fun compileShader(type: Int, source: String, name: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, source)
        GLES30.glCompileShader(id)
        val status = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(id)
            GLES30.glDeleteShader(id)
            throw IllegalStateException("compile failed for $name: $log")
        }
        return id
    }

    private fun getTarget(
        width: Int,
        height: Int,
        vararg excludeTex: Int,
        /**
         * Linear min/mag filtering instead of nearest. Only the
         * JINC2 game target uses this: it is a colour image sampled
         * by the final pass, and when it is larger than the screen
         * rect (4K forced on a 1080p display) the final pass
         * downsamples it — linear filtering makes that a real
         * filter. Intermediate targets stay nearest: they carry
         * tag/metric data and shaders that sample texel-exact.
         * Alpha.46: the hybrid stage's b-spline guide is the
         * second LINEAR target — the bilateral samples it
         * bilinearly (preset filter_linear5) — so reuse must
         * match the filter (see selectReusableTargetFiltered).
         */
        linearFilter: Boolean = false,
    ): GlTarget {
        val pool = targets.getOrPut(Pair(width, height)) { mutableListOf() }
        val exclude = excludeTex.toSet()
        // Never the input texture, never the extra texture — and
        // never a texture already handed out this frame (see the
        // per-frame used set above). And never a texture whose
        // filtering differs from the request: the pool is keyed
        // by size only, and a LINEAR request reusing a NEAREST
        // texture (or the reverse) would silently change what
        // the sampler does (see selectReusableTargetFiltered).
        framePool.selectFiltered(
            pool.map { it.texture to it.linearFilter }, linearFilter, exclude,
        )?.let { tex ->
            return pool.first { it.texture == tex }
        }
        val target = GlTarget(width, height)
        target.linearFilter = linearFilter
        val fboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        target.fbo = fboIds[0]
        target.texture = texIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.texture)
        val filter = if (linearFilter) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        // Metric/tag intermediates (ScaleFX passes 0-3) carry packed
        // values that need more than 8 bits; try 16F first, fall back
        // to 8-bit if the FBO is not complete on this device.
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, target.texture, 0,
        )
        var status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                throw IllegalStateException("FBO incomplete at ${width}x$height: $status")
            }
            target.floatFormat = false
        } else {
            target.floatFormat = true
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        pool += target
        framePool.recordCreated(target.texture)
        return target
    }

    private fun releaseTargets() {
        for (pool in targets.values) {
            for (target in pool) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0)
                GLES30.glDeleteTextures(1, intArrayOf(target.texture), 0)
            }
        }
        targets.clear()
        framePool.beginFrame()
    }

    private fun createSourceTexture(): Int {
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        val tex = texIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex
    }

    private fun uploadSource(bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexture)
        if (!srcAllocated) {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            srcAllocated = true
        } else {
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
    }

    // ---- Small GL helpers --------------------------------------------

    private fun makeQuad(flipped: Boolean = false): FloatBuffer {
        // Triangle strip: BL, BR, TL, TR. Position (x, y, 0, 1) +
        // texcoord. Bitmaps upload top-row-first, so clip-space top
        // (y=+1) samples v=0: the texcoords are flipped vertically.
        // When [flipped] is true the texcoords are swapped instead,
        // so clip-space top samples v=1: used by the final screen
        // pass when the FBO-pass count is odd (see
        // chainNeedsFinalFlip).
        val verts = if (!flipped) floatArrayOf(
            -1f, -1f, 0f, 1f, 0f, 1f,
            1f, -1f, 0f, 1f, 1f, 1f,
            -1f, 1f, 0f, 1f, 0f, 0f,
            1f, 1f, 0f, 1f, 1f, 0f,
        ) else floatArrayOf(
            -1f, -1f, 0f, 1f, 0f, 0f,
            1f, -1f, 0f, 1f, 1f, 0f,
            -1f, 1f, 0f, 1f, 0f, 1f,
            1f, 1f, 0f, 1f, 1f, 1f,
        )
        return ByteBuffer.allocateDirect(verts.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(verts); position(0) }
    }

    private fun clearCharcoal() {
        // AtomicColors.charcoal = 0xFF1A191E.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(0x1A / 255f, 0x19 / 255f, 0x1E / 255f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun setSampler(programId: Int, name: String, unit: Int) {
        val loc = GLES30.glGetUniformLocation(programId, name)
        if (loc >= 0) GLES30.glUniform1i(loc, unit)
    }

    private fun setVec2(programId: Int, name: String, x: Float, y: Float) {
        val loc = GLES30.glGetUniformLocation(programId, name)
        if (loc >= 0) GLES30.glUniform2f(loc, x, y)
    }

    private fun setInt(programId: Int, name: String, value: Int) {
        val loc = GLES30.glGetUniformLocation(programId, name)
        if (loc >= 0) GLES30.glUniform1i(loc, value)
    }

    private fun setMat4Identity(programId: Int, name: String) {
        val loc = GLES30.glGetUniformLocation(programId, name)
        if (loc >= 0) {
            GLES30.glUniformMatrix4fv(loc, 1, false, floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f,
            ), 0)
        }
    }

    private fun checkGl(where: String) {
        val err = GLES30.glGetError()
        if (err != GLES30.GL_NO_ERROR) {
            Log.w(TAG, "GL error after $where: $err")
        }
    }
}
