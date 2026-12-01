package app.atomic

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — player screen.
//
// The frame path is the GL chain (AtomicGlRenderer) drawing into a
// GLSurfaceView. There is no fallback picture (alpha.38): if the
// layer chain cannot run, the player shows an honest error instead
// of the old picture. The first frames before the layer path
// engages land in the renderer's pending bitmap slot, so the chain
// draws them from there — boot shows the logo sweep, then the
// charcoal surface until the first GL draw, a frame or two later.
//
// The logo-sweep boot runs once when a game launches — a short
// 600 ms Atomic-mark sweep — not at app launch.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Alpha.27 (P5): the per-frame picture, owned by the player view.
 *
 * The frame state used to live in [GameScreen], so every frame write
 * re-executed the whole player body — overlay, D-pad, benchmark line —
 * about fifteen composables per frame while the overlay was up. The
 * state now lives here, and only [GameGlView] reads it, so only the
 * view subtree recomposes per frame; the rest of the player only
 * recomposes when its own state (pause, message) changes. Generic over the frame type so the holder's contract is
 * unit-testable without an Android Bitmap (see FrameHostTest); the
 * player uses [FrameHost]<Bitmap>.
 *
 * The session posts each frame from its onFrame callback (main
 * thread); the view drives the frame into the renderer from its
 * LaunchedEffect (see GameGlView).
 */
class FrameHost<T> {
    /** The latest frame posted by the session, or null before the first. */
    var frame by mutableStateOf<T?>(null)
        private set

    /** Publish a frame. Called on the main thread, once per emulated frame. */
    fun postFrame(value: T) {
        frame = value
    }
}

/**
 * Lifecycle pause decision (alpha.28, audit S3): what the player
 * does for an activity lifecycle event. Pause on ON_PAUSE only —
 * Home, lock, incoming call, recents. Never resume: the user
 * resumes deliberately with the Resume button. Every other event
 * (including ON_STOP, which always follows ON_PAUSE) does nothing.
 * Extracted so the decision table is host-testable; the observer
 * wiring itself is verified by inspection (see INSPECTION.md).
 */
internal enum class LifecyclePauseAction { PAUSE, NONE }

internal fun lifecyclePauseAction(event: Lifecycle.Event): LifecyclePauseAction =
    if (event == Lifecycle.Event.ON_PAUSE) LifecyclePauseAction.PAUSE else LifecyclePauseAction.NONE

/**
 * Pause-screen benchmark controls (alpha.29): the two buttons' state
 * for a given harness state. Start is enabled only when no capture is
 * running; Export is enabled only once a completed capture exists AND
 * no capture is running — exporting while one runs would hand Robert
 * the previous capture while the new one is still recording, and the
 * brief wants the export to mean the capture just taken. The hint
 * explains a disabled Export button instead of leaving it silent.
 * Extracted so the state machine is host-testable; the button wiring
 * itself is verified by inspection (see INSPECTION.md).
 */
internal data class PauseCaptureUiState(
    val startEnabled: Boolean,
    val startLabel: String,
    val exportEnabled: Boolean,
    val exportHint: String?,
) {
    // No body: a plain value holder for the pause-screen buttons.
    // (The braces matter — the pure-test runner's brace-matching
    // extractor would otherwise swallow the declaration that
    // follows this one.)
}

internal fun pauseCaptureUiState(
    isCapturing: Boolean,
    captureProgress: Int,
    captureTargetFrames: Int,
    hasResult: Boolean,
): PauseCaptureUiState {
    if (isCapturing) {
        return PauseCaptureUiState(
            startEnabled = false,
            startLabel = "Capturing… $captureProgress/$captureTargetFrames",
            exportEnabled = false,
            exportHint = "Capture running — export when it finishes",
        )
    }
    return PauseCaptureUiState(
        startEnabled = true,
        startLabel = "Start capture",
        exportEnabled = hasResult,
        exportHint = if (hasResult) null else "No capture yet",
    )
}

/**
 * Overlay visibility (alpha.32): the controls are always on screen.
 * There is no auto-hide timer and no tap-to-show, so this decision
 * has no inputs and no expiry. It exists so the removal is pinned
 * by a test: any future re-introduction of a fade must go through
 * this function and its test, not slip back into GameScreen
 * unnoticed. The player composes the overlay unconditionally, and
 * the game area has no tap handler at all.
 */
internal fun overlayAlwaysVisible(): Boolean = true

/**
 * Back-gesture decision in the player (alpha.36): system Back
 * toggles the app's pause — it never leaves the app from a game.
 * Paused → back resumes; running (or anything else) → back
 * pauses. The overlay's Pause/Resume button and the BackHandler
 * share this decision (see onPauseToggle). Pure, so both branches
 * are host-testable; the BackHandler wiring itself is verified by
 * inspection (see INSPECTION.md).
 */
internal enum class PlayerBackAction { PAUSE, RESUME }

internal fun playerBackAction(paused: Boolean): PlayerBackAction =
    if (paused) PlayerBackAction.RESUME else PlayerBackAction.PAUSE

/**
 * GL failure kinds (alpha.38): the two ways the layer chain can
 * fail, each with its own honest message. A view-creation failure
 * means this device cannot start the graphics layer at all (no
 * GLES 3.0, or the view itself failed); a chain failure means the
 * chain was running and broke mid-game. Pure, so the wording is
 * host-testable (see GlFailureTest); the wiring — GameGlView
 * calling onGlError, GameScreen turning it into
 * SessionState.Error and stopping the session — is verified by
 * inspection (see INSPECTION.md) and CI is the gate.
 */
internal enum class GlFailureKind { VIEW_CREATION, CHAIN }

internal fun glFailureMessage(kind: GlFailureKind): String = when (kind) {
    GlFailureKind.VIEW_CREATION -> "Could not start the graphics layer on this device."
    GlFailureKind.CHAIN -> "The graphics layer stopped working."
}

/**
 * Save-state message (alpha.33, audit F7): save failures used to
 * show "No saved state yet" — wrong, a failed save is not a
 * missing file. Distinct strings, pure so both branches are
 * host-testable. Kept for the F7 tests; the player UI uses the
 * slot overload below since alpha.51.
 */
internal fun saveStateMessage(saved: Boolean): String = if (saved) "State saved" else "Could not save state"

/**
 * Save-state message naming the slot (alpha.51): the picker
 * saves to a chosen slot, so the message says which one.
 */
internal fun saveStateMessage(slot: Int, saved: Boolean): String {
    val n = slotDisplayNumber(slot)
    return if (saved) "State saved to slot $n" else "Could not save state to slot $n"
}

/**
 * Load-state message (alpha.33, audit F7): a failed load with a
 * state file present means the file is corrupt; a failed load
 * with no file means there is nothing to load. The session's
 * loadState returns only a Boolean, so the caller passes
 * hasState(slot) — checked on the main thread in the async
 * callback — to separate the two. Pure, so all three branches are
 * host-testable. Kept for the F7 tests; the player UI uses the
 * slot overload below since alpha.51.
 */
internal fun loadStateMessage(loaded: Boolean, hasStateFile: Boolean): String = if (loaded) "State loaded" else if (hasStateFile) "Saved state is corrupt" else "No saved state yet"

/**
 * Load-state message naming the slot (alpha.51): the picker
 * loads from a chosen slot, so the message says which one.
 */
internal fun loadStateMessage(slot: Int, loaded: Boolean, hasStateFile: Boolean): String {
    val n = slotDisplayNumber(slot)
    return if (loaded) "State loaded from slot $n" else if (hasStateFile) "Saved state in slot $n is corrupt" else "No saved state in slot $n yet"
}

/**
 * Auto-state load message (alpha.51): the Load picker's Auto
 * entry loads the exit-point state, so the message names Auto
 * rather than a numbered slot.
 */
internal fun loadAutoStateMessage(loaded: Boolean, hasAutoFile: Boolean): String {
    return if (loaded) "State loaded from Auto" else if (hasAutoFile) "Auto state is corrupt" else "No auto state yet"
}

/**
 * Formats a state's last-modified time for the picker ("19 Nov
 * 10:32"). The time is the file's own, so the four slots are
 * distinguishable by when each was saved.
 */
internal fun formatSavedTime(lastModifiedMs: Long): String {
    return SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(lastModifiedMs))
}

/**
 * The player view. The GL chain (AtomicGlRenderer) draws the frame
 * into the GLSurfaceView below. There is no fallback picture
 * (alpha.38): if the view cannot be created, or the chain reports
 * failure, [onGlError] fires with the honest message and the player
 * shows the error instead of the old picture.
 */
@Composable
fun GameGlView(
    frameHost: FrameHost<Bitmap>,
    renderer: DisplayRenderer,
    onGlError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The chain reports failure asynchronously from the GL thread.
    DisposableEffect(renderer) {
        renderer.onGlUnavailable = {
            // Called on the GL thread; report the failure on the main one.
            Handler(Looper.getMainLooper()).post { onGlError(glFailureMessage(GlFailureKind.CHAIN)) }
        }
        onDispose { renderer.onGlUnavailable = null }
    }

    // Alpha.27 (P4 + P5): the frame effect lives here, in the view
    // subtree, so only the view recomposes per frame. On the layer
    // path the per-frame bitmap copy is skipped (the GL thread never
    // reads the bitmap when a layer frame is pending — see
    // shouldSkipBitmapCopy); the gate alone runs, exactly as setFrame
    // runs it. Every other state takes the copy path, so the chain
    // still draws from the composited Bitmap exactly as before.
    LaunchedEffect(frameHost.frame) {
        frameHost.frame?.let { bitmap ->
            if (shouldSkipBitmapCopy(
                    layersEnabled = renderer.preset.layersEnabled,
                    glReady = renderer.glRenderer != null,
                    glFailed = renderer.glFailed,
                    layerFramePending = renderer.pendingLayers != null,
                )
            ) {
                renderer.noteFrameLanded()
            } else {
                renderer.setFrame(bitmap)
            }
            // Keep the harness's draw-path label current (the chain
            // name only changes when the preset does, so this writes
            // only on change; the per-frame cost is one short string
            // next to the bitmap copy). The active target height rides
            // along the same way, so a capture's JSON is unambiguous
            // about which resolution it was measured at (0 = the
            // renderer has not drawn yet).
            val path = renderer.drawPath()
            if (path != Benchmark.drawPath) Benchmark.drawPath = path
            val height = renderer.glRenderer?.activeTargetHeight ?: 0
            if (height > 0) Benchmark.outputTargetHeightPx = height
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                runCatching {
                    val glRenderer = AtomicGlRenderer(ctx.applicationContext, renderer)
                    renderer.glRenderer = glRenderer
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                        preserveEGLContextOnPause = true
                        setRenderer(glRenderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        renderer.attachGlView(this)
                    }
                }.getOrElse {
                    // No GLES 3.0 on this device (or view creation
                    // failed): no fallback picture (alpha.38) — the
                    // player shows the error instead.
                    Handler(Looper.getMainLooper()).post { onGlError(glFailureMessage(GlFailureKind.VIEW_CREATION)) }
                    android.view.View(ctx)
                }
            },
            onRelease = { view -> if (view is GLSurfaceView) view.onPause() },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
fun GameScreen(
    entry: GameEntry,
    store: AtomicStore,
    onExit: () -> Unit,
    // Alpha.60 — launch with the layout editor open (the library
    // long-press menu's "Move controls"). Transient: a restored
    // stack reopens the game without the editor.
    startInEditor: Boolean = false,
    // Alpha.64 — the cover repository, for the pause-menu header's
    // full name (the cover-art title is priority 2 in
    // resolveDisplayName). MainActivity always passes its own.
    coverRepository: CoverRepository,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    // Alpha.28 (S3): the activity, for the backgrounding observer.
    // LocalContext is the activity here (MainActivity sets the
    // content); the safe cast keeps previews and tests working.
    val activity = LocalContext.current as? ComponentActivity
    val repository = remember(store) { LibraryRepository(store) }
    // Alpha.64 — the pause-menu header shows the same full name
    // the tile shows (rename > cover-art title > stem > header
    // title), not the 12-character header title alone. The titles
    // flow is collected here, at the top level, so the Paused
    // branch below never calls a composable conditionally.
    val indexTitles by coverRepository.indexTitles.collectAsState()
    val (pauseStem, pauseInnerStem) = coverStems(entry)
    val pauseDisplayName = resolveDisplayName(
        entry.customName, indexTitles[entry.sha], pauseStem, pauseInnerStem, entry.title,
    )
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    // Alpha.27 (P5): the per-frame picture lives in the view-level
    // holder, not in this scope — GameScreen itself no longer
    // recomposes per frame. Only GameGlView reads it (see FrameHost).
    val frameHost = remember { FrameHost<Bitmap>() }
    var sessionState by remember { mutableStateOf<SessionState>(SessionState.Idle) }
    var booted by remember { mutableStateOf(false) }
    // Alpha.40: transient messages (save/load, benchmark notice)
    // auto-hide after 3 s. The slot holds the message plus the moment
    // it was set, so the hide is a pure time decision (see
    // TransientMessage.kt). The effect is keyed on the slot: a newer
    // message cancels the old effect and starts a fresh 3 s delay, so
    // it gets its own full window; the identity check after the delay
    // means a stale hide can never clear a newer message. The error
    // screen (SessionState.Error / PlayerError) is a different path
    // with its own message and lifetime and is untouched by this.
    var transientMessage by remember { mutableStateOf<TransientMessage?>(null) }
    // Alpha.67 — the picture-problem capture runs async
    // (PixelCopy + PNG encode off the main thread); while one
    // is running the button is disabled, so a second tap cannot
    // start a second capture over the first.
    var pictureCapturing by remember { mutableStateOf(false) }
    LaunchedEffect(transientMessage) {
        val shown = transientMessage ?: return@LaunchedEffect
        delay(TRANSIENT_MESSAGE_HIDE_MS)
        if (shouldHideTransientMessage(transientMessage, shown, SystemClock.uptimeMillis())) {
            transientMessage = null
        }
    }

    // Alpha.39 — the overlay's settings, resolved once per game
    // and keyed on the entry (audit bug 23: a keyless remember
    // would go stale if this composable ever survived a game
    // change). The layout resolves per-game → default → factory;
    // the left control, dead zone and steering resolve per-game
    // override → global. The editor's Done rewrites these states,
    // so the overlay reflects a committed edit immediately.
    val settingsStore = remember { SettingsStore(context) }
    val layoutStore = remember { ControlLayoutStore(File(context.filesDir, "control-layouts")) }
    // Alpha.60 — the default-layout key is the constant "factory"
    // now: the stored SHA-pointer mechanism is gone, and
    // loadEffectiveDefault("factory") means the customised default
    // file when one exists, else the factory layout.
    val defaultLayoutKey = ControlSettings.DEFAULT_LAYOUT_FACTORY
    var layout by remember(entry) { mutableStateOf(layoutStore.loadForGame(entry.sha, defaultLayoutKey)) }
    var leftControl by remember(entry) {
        mutableStateOf(layoutStore.resolvedLeftControl(entry.sha, settingsStore.leftControl))
    }
    var deadZonePct by remember(entry) {
        mutableStateOf(layoutStore.resolvedStickDeadZonePct(entry.sha, settingsStore.stickDeadZonePct))
    }
    var steeringEnabled by remember(entry) {
        mutableStateOf(layoutStore.resolvedProportionalSteering(entry.sha, settingsStore.proportionalSteering))
    }
    val ffVisible = remember(entry) { settingsStore.ffVisible }
    val slowVisible = remember(entry) { settingsStore.slowVisible }
    val rewindVisible = remember(entry) { settingsStore.rewindVisible }
    val ffSpeed = remember(entry) { PlaySpeed.fromMultiplier(settingsStore.ffSpeed) }

    // Alpha.39 — the held-input mask, shared by the touch
    // controls and the session, and the haptics engine, built once
    // per game from the snapshot above. Atomic has no cartridge
    // rumble, so the haptics lambdas need no rumble gate (audit
    // bug 11 is not applicable here).
    val held = remember(entry) { HeldInput() }
    val haptics = remember(entry) {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        Haptics(vibrator, settingsStore.hapticsEnabled, settingsStore.hapticStrength)
    }

    // Alpha.39 — FF / slow-motion / rewind / editor state. The
    // game is the only thing these belong to, so they live in this
    // composition (a new game is a fresh composition).
    var ffHeld by remember { mutableStateOf(false) }
    var slowOn by remember { mutableStateOf(false) }
    var rewinding by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(startInEditor) }

    // Alpha.51 — the save/load slot picker, shown in place of the
    // pause menu's action buttons. Null means the menu itself.
    // A slot picker BackHandler (below, next to the main one)
    // closes it, so Back from the picker returns to the menu
    // instead of resuming the game.
    var slotPicker by remember { mutableStateOf<SlotPickerMode?>(null) }

    // Alpha.68 — the pause menu's page: MAIN holds the five
    // actions plus More options; MORE holds the colour profile,
    // the cleaner-music switch (detected games only) and the
    // report button, plus the benchmark panel. Back from MORE
    // returns to MAIN; reopening the menu always lands on MAIN
    // (onPauseToggle resets it on both branches below).
    var pauseMenuPage by remember { mutableStateOf(PauseMenuPage.MAIN) }

    // Alpha.55 — the MP2K HLE switch: only for a game whose ROM
    // matched the MP2K engine at import (the preset carries the
    // detected hook address); null here means no switch at all.
    // The switch is off unless the preset says on.
    val mp2kHookAddress = remember(entry) { store.loadPreset(entry.sha).mp2kHookAddress }
    var mp2kHleEnabled by remember(entry) {
        mutableStateOf(store.loadPreset(entry.sha).mp2kHleEnabled ?: false)
    }
    // Alpha.61 — the colour profile, live from the pause menu:
    // Off keeps today's picture, 2019 is the original GBA colour
    // correction, 2026 is the April 2026 re-measured colours.
    // Saved globally (not per-game) and applied instantly.
    var colourProfile by remember(entry) {
        mutableStateOf(settingsStore.colourProfile)
    }

    // The GL display chain: one renderer per game, preset resolved from
    // the per-game override (filesDir/presets/<sha>.json) over the
    // global Settings defaults. Settings changed mid-game apply on the
    // next launch, not live. The renderer is created before the
    // session so the session's layer callbacks can hand frames to it.
    val renderer = remember(entry) { DisplayRenderer() }
    LaunchedEffect(entry) {
        val settings = SettingsStore(context)
        renderer.preset = PresetStore.resolve(
            store.loadPreset(entry.sha),
            settings.globalDefaults(),
        )
    }

    val session = remember(entry) {
        PlayerSession(
            context = context,
            gameFile = repository.gameFile(entry),
            sha = entry.sha,
            onFrame = { bitmap ->
                mainHandler.post {
                    frameHost.postFrame(bitmap)
                    // Presented clock (diagnosis only — see Benchmark):
                    // the frame reaching the player on the main thread.
                    Benchmark.recordPresented(System.nanoTime())
                }
            },
            onState = { state ->
                mainHandler.post {
                    // Alpha.38: a shown GL error is never overwritten
                    // by the session's later Idle — stop() (called
                    // from the error path) reports Idle when its
                    // background teardown finishes, and that post
                    // must not clear the error screen. No legitimate
                    // transition leaves Error: the only way out is
                    // Back to the library.
                    if (sessionState !is SessionState.Error) sessionState = state
                }
            },
            // Per-layer framebuffers (Phase 2.1): the session reads
            // the resolved preset each frame, so a preset resolved
            // after construction still applies. Layers are handed
            // straight to the renderer (no main-thread hop: setLayers
            // only sets a volatile slot; the render request comes
            // from the frame gate, exactly once per frame — alpha.22).
            layersEnabled = { renderer.preset.layersEnabled },
            onLayers = { layers -> renderer.setLayers(layers) },
            // Tile dedup (Phase 2.2): the session reads the
            // resolved preset each frame, like layers. Dedup is
            // inert when layers are off (the session never fetches
            // tiles then), and the tiles ride straight to the
            // renderer alongside the layers.
            tileDedupEnabled = { renderer.preset.tileDedupEnabled },
            // Dither inversion (Phase 3, 5.2): same tile frame,
            // same ride — either toggle wanting tiles is enough
            // to fetch them (see PlayerSession.deliverTiles).
            ditherInversionEnabled = { renderer.preset.ditherInversionEnabled },
            // Debanding (Phase 3, gated): same tile frame, same
            // ride — any of the three toggles wanting tiles is
            // enough to fetch them.
            debandingEnabled = { renderer.preset.debandingEnabled },
            onTiles = { tiles -> renderer.setTiles(tiles) },
            // Affine supersampling (Phase 2.5): no separate toggle
            // — affine data rides with layers, and the renderer
            // decides per layer from the metadata whether the
            // affine pass applies. The affine frame rides straight
            // to the renderer alongside the layers.
            onAffine = { affine -> renderer.setAffine(affine) },
            // Affine sprites (alpha.63): no separate toggle — OAM
            // data rides with layers, and the renderer decides from
            // the decoded OAM whether the sprite pass applies at
            // all. The OAM frame rides straight to the renderer
            // alongside the layers.
            onOam = { oam -> renderer.setOam(oam) },
            // Alpha.22 double-render fix: the session reports when
            // a frame is fully delivered; the renderer requests
            // exactly one render per frame (see FrameRenderGate).
            onFrameComplete = { renderer.commitFrame() },
            // Alpha.39 — rewind only captures when the control is
            // visible; steering starts from the resolved value
            // above (the editor's Done pushes later changes
            // through setProportionalSteering).
            rewindControlVisible = rewindVisible,
            proportionalSteering = steeringEnabled,
        )
    }

    // Alpha.39 — the overlay's callbacks, remembered once per
    // game (keyed on the entry, so a game change never leaves a
    // stale session behind — audit bug 23). Safe to remember: they
    // read and write remembered state objects at call time, and
    // the session and held mask are remember(entry)-stable.
    val onInputChanged = remember(entry) {
        {
            session.setInput(held.mask or GamepadInput.state.mask)
            // Alpha.72 (A): any input forces a fresh GL draw, so
            // the static-frame skip can never go stale on it.
            renderer.noteInput()
        }
    }
    // Alpha.41: the haptics methods return the fire outcome
    // (played / rejected / threw) for the probe screen. The game
    // ignores it — these callbacks are declared () -> Unit, which
    // is what tells the compiler to discard the outcome; without
    // the declared type the lambda infers () -> HapticsFireOutcome
    // and will not pass where () -> Unit is expected.
    val onControlDown: () -> Unit = remember(entry) { { haptics.click() } }
    val onControlUp: () -> Unit = remember(entry) { { haptics.releaseTick() } }
    val onDirectionTick: () -> Unit = remember(entry) { { haptics.directionTick() } }
    val onDpadDirectionChange: ((Int, Int) -> Unit)? = remember(entry) {
        { previousMask: Int, newMask: Int -> haptics.directionTick(previousMask, newMask) }
    }
    val onLightDown: () -> Unit = remember(entry) { { haptics.lightClick() } }
    val onShoulderDown: () -> Unit = remember(entry) { { haptics.shoulderClick() } }
    val onStickStateChanged = remember(entry) {
        { mask: Int, deflection: Float ->
            session.setStickState(mask, deflection)
            // Alpha.72 (A): stick movement is input too — the
            // static-frame skip must not go stale on it.
            renderer.noteInput()
        }
    }
    // Alpha.39 — clear every held input (Poing!'s doPause rule):
    // the held mask, the stick state, the stored session mask, and
    // any pending shoulder thud. Run on every pause path, so a
    // button held when the game pauses can never stay stuck.
    val clearHeldInputs = remember(entry) {
        {
            held.clear()
            // Alpha.57 — a held pad button clears here too, so the
            // pause paths below can never leave it stuck.
            GamepadInput.state.clear()
            session.setStickState(0, 0f)
            session.setInput(0)
            haptics.cancelPendingThud()
        }
    }

    // Alpha.57 — physical gamepad: while the player is showing,
    // the pad is enabled and its mask changes re-push the merged
    // (touch OR pad) mask to the session; on dispose the pad is
    // disabled, its callback cleared, and any held pad button
    // released, so a game change never leaves a stale pad behind
    // (audit bug 23). The emu loop stays the single pusher of the
    // mask to the core — this only re-stores the merged mask.
    DisposableEffect(entry) {
        GamepadInput.onMaskChanged = {
            session.setInput(held.mask or GamepadInput.state.mask)
            // Alpha.72 (A): a pad press is input too — the
            // static-frame skip must not go stale on it.
            renderer.noteInput()
        }
        GamepadInput.enabled = true
        onDispose {
            GamepadInput.onMaskChanged = null
            GamepadInput.enabled = false
            GamepadInput.state.clear()
        }
    }

    DisposableEffect(session) {
        Benchmark.setCurrentGame(entry.title)
        // Alpha.65: the graphics-failure report records the game
        // running, set alongside the benchmark's game (same
        // lifetime — the session's game, not the boot sweep).
        GlFailureReport.setCurrentGame(entry.title)
        // Alpha.28 (S3): pause when the activity backgrounds — Home,
        // lock, incoming call, recents. No auto-resume: the user
        // resumes deliberately with the Resume button. The observer
        // is removed here so a disposed player never pauses a later
        // session. pause() itself is safe to call any time: it
        // no-ops when the session is not running, and its save write
        // no-ops when the core never became ready. Alpha.39: a
        // backgrounding pause also clears the held inputs and drops
        // any rewind hold, so nothing stays stuck behind the lock
        // screen.
        val observer = LifecycleEventObserver { _, event ->
            if (lifecyclePauseAction(event) == LifecyclePauseAction.PAUSE) {
                clearHeldInputs()
                session.cancelRewind()
                rewinding = false
                session.pause()
                // Alpha.51: backgrounding writes the auto state —
                // Home, lock, call, recents. The write runs on the
                // state-op thread (S10 shape), so it never blocks
                // the UI on the core mutex, and it is silent: no
                // transient message, the Load picker shows the
                // entry when the game is next opened. This is the
                // ONLY pause that writes it — the pause toggle
                // (onPauseToggle, below) does not: the pause menu
                // opens and closes constantly, and serializing on
                // every back press is waste. The exit write (the
                // teardown step) is the guarantee; this one covers
                // a backgrounded app the system later kills.
                session.saveAutoStateAsync { }
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            haptics.cancelPendingThud()
            session.stop()
        }
    }

    // F19 (alpha.33): the game must not start during the 600 ms logo
    // sweep — start() lives here, gated on booted, not in the
    // DisposableEffect above. Benchmark.setCurrentGame and the
    // lifecycle observer stay in DisposableEffect; session.stop()
    // stays in onDispose. A start error therefore lands while the
    // player (not the boot sweep) is showing, so PlayerError is
    // visible. Edge case preserved: if the user backgrounds the app
    // during the sweep, ON_PAUSE fires session.pause() while not
    // running (no-op, as before); when booted fires start(), the
    // loop already reports Paused instead of Running when paused.
    LaunchedEffect(booted) {
        // Alpha.38: never start after a GL view-creation failure —
        // the error is already showing (the view factory runs during
        // composition, before this effect), and starting would play
        // audio behind it with no picture.
        if (booted && sessionState !is SessionState.Error) session.start()
    }

    // Alpha.32: the controls are always on screen — the 3 s auto-hide
    // (and the tap-to-show that went with it) is gone, so there is no
    // fade timer and no touch() to reset it. A missed button paints
    // no ripple and pops nothing in; the overlay just stays put.

    // Alpha.39 — the play speed follows the FF hold / slow-motion
    // toggle (see effectivePlaySpeed: FF wins over slow motion).
    // The session paces on it from the next frame.
    val effectiveSpeed = effectivePlaySpeed(ffHeld, ffSpeed, slowOn)
    LaunchedEffect(effectiveSpeed) { session.setPlaySpeed(effectiveSpeed) }

    // Alpha.39 — while the RW button is held, step one snapshot
    // back every 150ms: 30 seconds of game in ~4.5 seconds of
    // holding. The loop ends when the ring is empty (stepRewind
    // returns false) or when the hold ends; a pause cancels it
    // too (see onPauseToggle and the backgrounding observer).
    LaunchedEffect(rewinding) {
        if (!rewinding) return@LaunchedEffect
        while (true) {
            delay(150)
            if (!session.stepRewind()) break
        }
    }

    val onFfDown = remember(entry) { { ffHeld = true } }
    val onFfUp = remember(entry) { { ffHeld = false } }
    val onSlowToggle = remember(entry) { { slowOn = !slowOn } }
    val onRwDown = remember(entry) {
        {
            if (session.startRewind()) {
                rewinding = true
                session.stepRewind()
            }
        }
    }
    val onRwUp = remember(entry) {
        {
            if (rewinding) {
                rewinding = false
                session.endRewind()
            }
        }
    }
    val onPauseToggle = remember(entry) {
        {
            // Alpha.36: the overlay's Pause/Resume button and the
            // system Back gesture share one decision (see
            // playerBackAction). Alpha.39: pausing clears the held
            // inputs and drops any rewind hold, so nothing stays
            // stuck behind the pause screen.
            when (playerBackAction(sessionState is SessionState.Paused)) {
                PlayerBackAction.PAUSE -> {
                    // Alpha.68: reopening the menu always lands
                    // on page 1 — a More page left open by an
                    // earlier pause must not greet the next one.
                    pauseMenuPage = PauseMenuPage.MAIN
                    clearHeldInputs()
                    session.cancelRewind()
                    rewinding = false
                    session.pause()
                }
                PlayerBackAction.RESUME -> {
                    // Alpha.68: same reset on resume, so the
                    // page can never be MORE while playing.
                    pauseMenuPage = PauseMenuPage.MAIN
                    session.resume()
                }
            }
        }
    }
    // Alpha.38: the GL chain failed — show the honest error and
    // stop the session, so there is no sound without a picture.
    // Remembered once, like onPauseToggle: GameGlView's effect and
    // view factory capture it, and a fresh lambda per recomposition
    // could go stale there.
    val onGlError = remember {
        { message: String ->
            sessionState = SessionState.Error(message)
            session.stop()
        }
    }
    // Alpha.39 — the layout editor's Done: commit the draft
    // layout and the three draft overrides, then close. The layout
    // commit rule (see layoutCommitFor): a draft that lands exactly
    // on the default layout clears the per-game override instead of
    // saving a stale copy, so a later edit of the default flows
    // through. clearOverride also wipes the sidecars (audit bug 9),
    // so the sidecar writes below run AFTER it — the drafted
    // overrides survive either branch. The resolved states update
    // here, so the overlay reflects the commit immediately, and the
    // session picks the new steering value up on resume.
    val onEditorDone = remember(entry) {
        { newLayout: ControlLayout, newLeft: LeftControl?, newDeadZone: Int?, newSteering: Boolean? ->
            // Alpha.57 — the draft is compared against the EFFECTIVE
            // default (the chosen default layout), not the legacy
            // default file, so a draft that lands exactly on it
            // clears the per-game override and a later edit of the
            // default flows through.
            val defaultLayout = layoutStore.loadEffectiveDefault(defaultLayoutKey)
            if (layoutCommitFor(newLayout, defaultLayout) == LayoutCommit.CLEAR) {
                layoutStore.clearOverride(entry.sha)
            } else {
                layoutStore.save(entry.sha, newLayout)
            }
            layoutStore.setLeftControlOverride(entry.sha, newLeft)
            layoutStore.setStickDeadZoneOverridePct(entry.sha, newDeadZone)
            layoutStore.setProportionalSteeringOverride(entry.sha, newSteering)
            layout = newLayout
            leftControl = newLeft ?: settingsStore.leftControl
            deadZonePct = newDeadZone ?: settingsStore.stickDeadZonePct
            steeringEnabled = newSteering ?: settingsStore.proportionalSteering
            session.setProportionalSteering(steeringEnabled)
            showEditor = false
        }
    }
    // Alpha.36 (back-gesture rule): system Back in the player
    // toggles the app's pause — the same toggle as the overlay's
    // Pause/Resume button. Back pauses the session and shows the
    // Paused screen; from the Paused screen it resumes the game.
    // It never leaves the app from a game: this supersedes
    // alpha.33's F18 Back → library. The overlay's Back button
    // and the error screen still call onExit → library, and
    // pause() no-ops while the game is not running, so Back
    // during the logo sweep does nothing. Alpha.39: while the
    // layout editor is open its own BackHandler wins and discards
    // the draft; closing it leaves the pause screen showing, so a
    // second Back resumes the game through this handler.
    BackHandler { onPauseToggle() }
    // Alpha.51: while the slot picker is open, Back closes it and
    // returns to the pause menu instead of resuming the game — the
    // same shape as the layout editor's own BackHandler. This
    // handler is composed after the main one, so it wins while
    // enabled; closing the picker leaves the pause screen showing,
    // so a second Back resumes through the main handler.
    BackHandler(enabled = slotPicker != null) { slotPicker = null }
    // Alpha.68: while the More page is open, Back returns to the
    // main page instead of resuming the game — composed after the
    // slot-picker handler, so it wins while enabled (the picker
    // is never open on the More page, so the two never compete);
    // a second Back resumes through the main handler.
    BackHandler(enabled = pauseMenuPage == PauseMenuPage.MORE) { pauseMenuPage = PauseMenuPage.MAIN }
    val onSaveState = remember {
        { slot: Int ->
            // S10 (alpha.33): save runs on the session's state-op
            // thread; the message is set from the callback's
            // Boolean, and names the slot since alpha.51.
            session.saveStateAsync(slot) { ok ->
                transientMessage = TransientMessage(saveStateMessage(slot, ok), SystemClock.uptimeMillis())
            }
        }
    }
    val onLoadState = remember {
        { slot: Int ->
            // S10 (alpha.33): load runs on the session's state-op
            // thread; the corrupt-vs-nothing distinction comes from
            // hasState(slot), checked on the main thread in the
            // callback (the session's Boolean alone cannot tell).
            // The message names the slot since alpha.51.
            session.loadStateAsync(slot) { ok ->
                transientMessage = TransientMessage(
                    loadStateMessage(slot, ok, session.hasState(slot)),
                    SystemClock.uptimeMillis(),
                )
            }
        }
    }
    // Alpha.51: the auto state loads through the same S10 shape,
    // from the dedicated auto file — never a manual slot.
    val onLoadAutoState = remember {
        {
            session.loadAutoStateAsync { ok ->
                transientMessage = TransientMessage(
                    loadAutoStateMessage(ok, session.hasAutoState()),
                    SystemClock.uptimeMillis(),
                )
            }
        }
    }

    // Alpha.29: the chain label for benchmark captures started from
    // the pause screen — same shape as the Developer screen's, but
    // from the resolved preset (a per-game override is reflected).
    // Only a label fallback: the draw path at finish is snapshotted
    // live (see Benchmark.finishCaptureLocked). Read at composition,
    // so it is fresh whenever the player recomposes (pause included).
    val benchmarkChain = "upscaler=${renderer.preset.upscaler}, " +
        "colour=${(renderer.preset.colorCorrection * 100).toInt()}%, " +
        "de-dither=${if (renderer.preset.deDither) "on" else "off"}, " +
        "resolution=${renderer.preset.renderResolution}, " +
        "target=${Benchmark.outputTargetHeightPx}p, draw=${Benchmark.drawPath}"

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal),
    ) {
        if (!booted) {
            LogoSweepBoot(onDone = { booted = true })
        } else {
            GameGlView(frameHost = frameHost, renderer = renderer, onGlError = onGlError)
            // Alpha.32: the overlay is always on screen — no auto-hide,
            // no tap-to-show. The game area has no tap handler at all,
            // so a missed button paints no ripple and pops nothing in.
            // Alpha.39: the overlay is Poing!'s port — D-pad or stick
            // in the left slot, A/B, L/R, Start/Select, and the FF /
            // 0.5x / RW trio (hidden by default), all placed from the
            // resolved per-game layout at the canvas size.
            val canvasWidthDp = maxWidth.value
            val canvasHeightDp = maxHeight.value
            // Alpha.50: no top row. The old top row (Back /
            // title / Save state / Load state / Pause) sat on top
            // of the picture; the pause menu below holds those
            // actions instead, and it opens only on the device back
            // gesture (alpha.36 rule, unchanged). Nothing sits on
            // the picture while playing. The game area is unchanged
            // by this removal: GameGlView fills the whole box and
            // the top row was a sibling overlay that reserved no
            // space, so the game view keeps exactly its old size.
            AtomicControlOverlay(
                layout = layout,
                canvasWidthDp = canvasWidthDp,
                canvasHeightDp = canvasHeightDp,
                held = held,
                paused = sessionState is SessionState.Paused,
                onInputChanged = onInputChanged,
                onControlDown = onControlDown,
                leftControl = leftControl,
                onControlUp = onControlUp,
                onDirectionTick = onDirectionTick,
                onLightDown = onLightDown,
                onShoulderDown = onShoulderDown,
                deadZone = StickInput.deadZoneFraction(deadZonePct),
                onStickStateChanged = onStickStateChanged,
                ffVisible = ffVisible,
                slowVisible = slowVisible,
                rewindVisible = rewindVisible,
                slowOn = slowOn,
                onFfDown = onFfDown,
                onFfUp = onFfUp,
                onSlowToggle = onSlowToggle,
                onRwDown = onRwDown,
                onRwUp = onRwUp,
                onDpadDirectionChange = onDpadDirectionChange,
            )
            if (sessionState is SessionState.Paused) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Paused",
                        color = AtomicColors.onBackground,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    // Alpha.50: the game name heads the pause menu —
                    // the top bar that used to carry it is gone.
                    // Alpha.64: the full name, same as the tile —
                    // a rename shows here too.
                    Text(
                        pauseDisplayName,
                        color = AtomicColors.onBackground,
                        fontSize = 15.sp,
                    )
                    Spacer(Modifier.height(16.dp))
                    // Alpha.50: the pause menu, in the order
                    // pauseMenuPageActions() pins (alpha.68: two
                    // pages, Main and More — no scroll, no cut-off).
                    // The layout editor opens from the pause screen — the game is
                    // paused there, so the editor's draft-until-Done
                    // is safe. Back from the editor discards the
                    // draft; Done commits it. Exit to library is
                    // the old Back button's destination. The menu
                    // opens only on the device back gesture; there
                    // is no on-screen button for it. Alpha.51:
                    // Save/Load open the slot picker below instead
                    // of saving straight to slot 0 — the slot
                    // callbacks are the same async save/load the
                    // top bar used, now with the chosen slot, so
                    // the alpha.40 transient messages behave
                    // exactly as before.
                    if (slotPicker == null) {
                        // Alpha.68 — two pages, no scroll: page 1
                        // holds the five actions plus More options.
                        // The rows are 40.dp with 8.dp spacers, so
                        // the page fits a ~411dp landscape height
                        // with margin (see the fit note in the
                        // alpha.68 report). The slot picker below
                        // keeps its two-line buttons as-is.
                        if (pauseMenuPage == PauseMenuPage.MAIN) {
                            for (action in pauseMenuPageActions(PauseMenuPage.MAIN, mp2kHookAddress != null)) {
                                val onClick = when (action) {
                                    PauseMenuAction.RESUME -> onPauseToggle
                                    PauseMenuAction.SAVE_STATE -> ({ slotPicker = SlotPickerMode.SAVE })
                                    PauseMenuAction.LOAD_STATE -> ({ slotPicker = SlotPickerMode.LOAD })
                                    PauseMenuAction.MOVE_CONTROLS -> ({ showEditor = true })
                                    PauseMenuAction.EXIT_TO_LIBRARY -> onExit
                                    // Alpha.68: More options opens
                                    // page 2. The other actions never
                                    // appear on this page.
                                    PauseMenuAction.MORE_OPTIONS -> ({ pauseMenuPage = PauseMenuPage.MORE })
                                    else -> ({})
                                }
                                Button(
                                    onClick = onClick,
                                    modifier = Modifier.height(40.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                                ) {
                                    Text(pauseMenuLabel(action, mp2kHleEnabled), color = Color.White)
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        } else {
                            // Alpha.68 — page 2: back to the menu,
                            // then one row per More-page action, in
                            // the order pauseMenuPageActions pins.
                            // The colour profile is a section, not
                            // a button; the MP2K row is the same
                            // toggle as before, only for detected
                            // games; the report button is the same
                            // PixelCopy capture, moved verbatim.
                            Button(
                                onClick = { pauseMenuPage = PauseMenuPage.MAIN },
                                modifier = Modifier.height(40.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                            ) {
                                Text("Back to menu", color = Color.White)
                            }
                            Spacer(Modifier.height(8.dp))
                            for (action in pauseMenuPageActions(PauseMenuPage.MORE, mp2kHookAddress != null)) {
                                when (action) {
                                    PauseMenuAction.COLOUR_PROFILE -> {
                                        // Alpha.61 — the colour profile,
                                        // live: three choices, applied
                                        // instantly through the session
                                        // and saved globally. Always shown
                                        // (unlike the MP2K switch, which is
                                        // per-game): every game has a picture.
                                        Text(
                                            pauseMenuLabel(PauseMenuAction.COLOUR_PROFILE),
                                            color = AtomicColors.onBackground,
                                            fontSize = 15.sp,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ColourProfile.entries.forEach { profile ->
                                                Button(
                                                    onClick = {
                                                        colourProfile = profile
                                                        settingsStore.colourProfile = profile
                                                        session.setColourProfile(profile)
                                                    },
                                                    modifier = Modifier.height(40.dp),
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = if (profile == colourProfile) AtomicColors.indigo else AtomicColors.surfaceHigh,
                                                    ),
                                                ) {
                                                    Text(profile.label, color = Color.White)
                                                }
                                            }
                                        }
                                    }
                                    // Alpha.63: the cleaner-music row is
                                    // a proper menu row now — tapping it
                                    // toggles the per-game switch, same
                                    // state and behaviour as the old
                                    // detached toggle had. On page 2
                                    // only, for detected games only.
                                    PauseMenuAction.MP2K_MIX -> {
                                        Button(
                                            onClick = {
                                                mp2kHleEnabled = !mp2kHleEnabled
                                                session.setMp2kHleEnabled(mp2kHleEnabled)
                                            },
                                            modifier = Modifier.height(40.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                                        ) {
                                            Text(pauseMenuLabel(action, mp2kHleEnabled), color = Color.White)
                                        }
                                    }
                                    PauseMenuAction.REPORT_PICTURE -> {
                                        // Alpha.67 — report the picture
                                        // problem: one tap captures the
                                        // frame exactly as shown, plus
                                        // the 1x frame before the upscale,
                                        // and exports the bundle to
                                        // Downloads. The capture is async
                                        // (PixelCopy, then PNG encode off
                                        // the main thread); the notice
                                        // arrives through the player's
                                        // message line, like save/load. The
                                        // 1x frame is copied here, on the
                                        // main thread at tap time, so the
                                        // session cannot overwrite its
                                        // buffer while the capture encodes
                                        // it. On page 2 since alpha.68.
                                        Button(
                                            onClick = {
                                                val surface = renderer.glSurface()
                                                val size = renderer.glViewSize()
                                                val oneXCopy = frameHost.frame?.let {
                                                    runCatching { Bitmap.createBitmap(it) }.getOrNull()
                                                }
                                                if (surface == null || size == null) {
                                                    oneXCopy?.recycle()
                                                    transientMessage = TransientMessage(
                                                        "No picture to capture yet",
                                                        SystemClock.uptimeMillis(),
                                                    )
                                                } else {
                                                    pictureCapturing = true
                                                    requestPictureReport(
                                                        context,
                                                        surface,
                                                        size.first,
                                                        size.second,
                                                        oneXCopy,
                                                        PictureReportMetadata(
                                                            gameTitle = pauseDisplayName,
                                                            gameSha = entry.sha,
                                                            chainLabel = benchmarkChain,
                                                            colourProfile = colourProfile.label,
                                                            dedup = renderer.preset.tileDedupEnabled,
                                                            resolution = renderer.preset.renderResolution,
                                                        ),
                                                    ) { notice ->
                                                        pictureCapturing = false
                                                        transientMessage = TransientMessage(
                                                            notice,
                                                            SystemClock.uptimeMillis(),
                                                        )
                                                    }
                                                }
                                            },
                                            enabled = !pictureCapturing,
                                            modifier = Modifier.height(40.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                                        ) {
                                            Text(
                                                if (pictureCapturing) "Capturing picture…" else pauseMenuLabel(PauseMenuAction.REPORT_PICTURE),
                                                color = Color.White,
                                            )
                                        }
                                    }
                                    else -> {}
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            // Alpha.68 — the benchmark panel lives on
                            // page 2, not page 1: the brief's page
                            // lists do not mention it, it cannot stay
                            // on page 1 ("nothing else on page 1")
                            // without overflowing again, and removing
                            // it would delete the benchmark-capture
                            // workflow. Page 2 carrying it is the one
                            // place the brief's letter bends; the
                            // goal (no scroll, no cut-off, every
                            // option reachable) holds.
                            PauseBenchmarkPanel(
                                chain = benchmarkChain,
                                onNotice = { transientMessage = TransientMessage(it, SystemClock.uptimeMillis()) },
                            )
                        }
                    } else {
                        // Alpha.51: the slot picker, in place of
                        // the menu actions. Save offers the four
                        // manual slots; Load offers them plus the
                        // Auto entry when an auto file exists.
                        // An empty slot is shown but disabled on
                        // Load — there is nothing to load from it.
                        // A tap saves/loads and returns to the
                        // menu; the transient message names the
                        // slot and auto-hides after 3 s as before.
                        Text(
                            if (slotPicker == SlotPickerMode.SAVE) "Save to slot" else "Load from slot",
                            color = AtomicColors.onBackground,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(12.dp))
                        if (slotPicker == SlotPickerMode.LOAD && session.hasAutoState()) {
                            val autoAt = store.autoStateLastModifiedMs(entry.sha)
                                ?.let { formatSavedTime(it) }
                            Button(
                                onClick = {
                                    onLoadAutoState()
                                    slotPicker = null
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                            ) {
                                Text(autoPickerLabel(autoAt), color = Color.White)
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        for (slot in 0 until MANUAL_SLOT_COUNT) {
                            val filled = session.hasState(slot)
                            val savedAt = store.stateLastModifiedMs(entry.sha, slot)
                                ?.let { formatSavedTime(it) }
                            Button(
                                onClick = {
                                    if (slotPicker == SlotPickerMode.SAVE) onSaveState(slot) else onLoadState(slot)
                                    slotPicker = null
                                },
                                enabled = slotPicker == SlotPickerMode.SAVE || isSlotLoadable(filled),
                                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(slotLabel(slot), color = Color.White)
                                    Text(
                                        slotDetail(filled, savedAt),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        Button(
                            onClick = { slotPicker = null },
                            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                        ) {
                            Text("Back to menu", color = Color.White)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
            // Alpha.39: the layout editor, over the paused game.
            // Draft-until-Done: nothing reaches the play overlay
            // until Done commits it; Back discards the draft.
            if (showEditor) {
                LayoutEditor(
                    initial = layout,
                    held = held,
                    onInputChanged = onInputChanged,
                    onControlDown = onControlDown,
                    onControlUp = onControlUp,
                    onDirectionTick = onDirectionTick,
                    onLightDown = onLightDown,
                    onShoulderDown = onShoulderDown,
                    leftControlDefault = settingsStore.leftControl,
                    leftControlOverride = layoutStore.leftControlOverride(entry.sha),
                    deadZoneDefaultPct = settingsStore.stickDeadZonePct,
                    deadZoneOverridePct = layoutStore.stickDeadZoneOverridePct(entry.sha),
                    steeringDefault = settingsStore.proportionalSteering,
                    steeringOverride = layoutStore.proportionalSteeringOverride(entry.sha),
                    ffVisible = ffVisible,
                    slowVisible = slowVisible,
                    rewindVisible = rewindVisible,
                    snapOnInitial = settingsStore.editorSnap,
                    togetherInitial = settingsStore.editorTogether,
                    onSnapChanged = { settingsStore.editorSnap = it },
                    onTogetherChanged = { settingsStore.editorTogether = it },
                    onDone = onEditorDone,
                    onBack = { showEditor = false },
                    resetLayout = layoutStore.loadEffectiveDefault(defaultLayoutKey),
                    onDpadDirectionChange = onDpadDirectionChange,
                )
            }
            // Alpha.65: the error screen offers the recorded
            // graphics failure for export — but only when one is
            // actually recorded. A VIEW_CREATION failure shows
            // this screen too and may have no GL failure on file
            // (the view never started), so the button is hidden
            // then, never a dead button. The report is re-read
            // when the error state changes, so a failure recorded
            // on the GL thread just before the error posted is
            // already on file when this composes.
            val glFailureReport = remember(sessionState) {
                if (sessionState is SessionState.Error) {
                    GlFailureReport.load(context.filesDir)
                } else {
                    null
                }
            }
            if (sessionState is SessionState.Error) {
                PlayerError(
                    message = (sessionState as SessionState.Error).message,
                    onExit = onExit,
                    showExportButton = glFailureReport != null,
                    onExportFailureReport = {
                        glFailureReport?.let { report ->
                            transientMessage = TransientMessage(
                                GlFailureReport.glFailureExportNoticeText(
                                    exportGlFailureReport(
                                        context,
                                        GlFailureReport.formatReport(report),
                                    ),
                                ),
                                SystemClock.uptimeMillis(),
                            )
                        }
                    },
                )
            }
            transientMessage?.let { shown ->
                Text(
                    shown.text,
                    color = AtomicColors.onBackground,
                    fontSize = 14.sp,
                    style = AtomicMono,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 64.dp),
                )
            }
            BenchmarkLiveLine(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp),
            )
            FpsCounterLine(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp),
            )
        }
    }
}

/**
 * Live benchmark readout, shown only while a capture is running
 * (armed from the Developer screen). Polls twice a second; the
 * numbers come from the rolling ~2 s window, so this costs nothing
 * per frame. Hidden the rest of the time — normal play is untouched.
 */
@Composable
private fun BenchmarkLiveLine(modifier: Modifier = Modifier) {
    var summary by remember { mutableStateOf<FrameSummary?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            summary = if (Benchmark.isCapturing) Benchmark.liveSummary() else null
        }
    }
    val live = summary ?: return
    Text(
        "BENCH ${Benchmark.captureProgress}/${Benchmark.captureTargetFrames} · " +
            "${formatFps(live.avgFps)} fps · p95 ${formatMs(live.p95Ms)} · " +
            "${live.dropped} drops",
        color = AtomicColors.onBackground,
        fontSize = 13.sp,
        style = AtomicMono,
        modifier = modifier,
    )
}

/**
 * Live fps counter (alpha.54): a small delivered-fps readout at
 * the top of the screen while playing, when the Settings toggle is
 * on. Polls twice a second, like the benchmark live line, and
 * re-reads the setting each tick, so it applies live. Hidden while
 * a benchmark capture is running — the benchmark live line shows
 * instead, so the two never show together.
 */
@Composable
private fun FpsCounterLine(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings = remember { SettingsStore(context.applicationContext) }
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            text = fpsCounterText(
                enabled = settings.fpsCounterEnabled,
                capturing = Benchmark.isCapturing,
                avgFps = Benchmark.liveSummary().avgFps,
            )
        }
    }
    val shown = text ?: return
    Text(
        shown,
        color = AtomicColors.onBackground,
        fontSize = 13.sp,
        style = AtomicMono,
        modifier = modifier,
    )
}

/**
 * Benchmark capture from the pause screen (alpha.29).
 *
 * Captures used to start only from the Developer screen, before
 * booting a game — so the first frames ran before the layer path
 * engaged, and the capture straddled two draw paths (no GL chain at
 * Start, layer chain at finish, with a 106 ms presented stall where
 * the picture path switched). Starting mid-game, with the layer path
 * already up, gives a clean 600-frame capture on one picture. The capture records once play
 * resumes (frames are only delivered while the game is running);
 * it finishes by itself after 600 frames, and the result can be
 * exported here without leaving the game. No auto-start, no
 * auto-export, no change to the capture itself. The export notice
 * goes through the player's message line, like save/load.
 */
@Composable
private fun PauseBenchmarkPanel(
    chain: String,
    onNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    var capturing by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var hasResult by remember { mutableStateOf(false) }
    // Poll twice a second, like the live benchmark line — the
    // harness state lives outside composition.
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            capturing = Benchmark.isCapturing
            progress = Benchmark.captureProgress
            hasResult = Benchmark.lastResult != null
        }
    }
    val ui = pauseCaptureUiState(
        isCapturing = capturing,
        captureProgress = progress,
        captureTargetFrames = Benchmark.captureTargetFrames,
        hasResult = hasResult,
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { Benchmark.startCapture(chain = chain) },
                enabled = ui.startEnabled,
                modifier = Modifier.height(40.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
            ) {
                Text(ui.startLabel, color = Color.White)
            }
            Button(
                onClick = { onNotice(exportBenchmark(context, chain).noticeText()) },
                enabled = ui.exportEnabled,
                modifier = Modifier.height(40.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
            ) {
                Text("Export capture", color = Color.White)
            }
        }
        ui.exportHint?.let { hint ->
            Spacer(Modifier.height(8.dp))
            Text(hint, color = AtomicColors.muted, fontSize = 13.sp, style = AtomicMono)
        }
    }
}

private fun formatFps(value: Double?): String =
    value?.let { "%.1f".format(it) } ?: "—"

private fun formatMs(value: Double?): String =
    value?.let { "%.1f ms".format(it) } ?: "—"

/** Short 600 ms Atomic-mark sweep shown when a game launches. */
@Composable
private fun LogoSweepBoot(onDone: () -> Unit) {
    var started by remember { mutableStateOf(false) }
    val sweep by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = tween(durationMillis = 600),
        label = "logo-sweep",
    )
    LaunchedEffect(Unit) {
        started = true
        delay(600)
        onDone()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "ATOMIC",
                color = AtomicColors.onBackground,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 8.sp,
                modifier = Modifier.alpha(sweep),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(sweep.coerceAtLeast(0.05f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(AtomicColors.indigo),
            )
        }
    }
}

@Composable
private fun PlayerError(
    message: String,
    onExit: () -> Unit,
    // Alpha.65: the recorded graphics failure can be exported
    // from the error screen itself — but only when one is
    // actually recorded (showExportButton false hides the button
    // entirely, never a dead button: a view-creation failure
    // shows this screen with no GL failure on file).
    showExportButton: Boolean = false,
    onExportFailureReport: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal.copy(alpha = 0.92f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = AtomicColors.onBackground, fontSize = 16.sp)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onExit,
                    colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
                ) {
                    Text("Back", color = Color.White)
                }
                if (showExportButton) {
                    Button(
                        onClick = onExportFailureReport,
                        colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                    ) {
                        Text("Export failure report", color = Color.White)
                    }
                }
            }
        }
    }
}
