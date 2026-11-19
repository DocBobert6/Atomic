package app.atomic

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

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
 * host-testable.
 */
internal fun saveStateMessage(saved: Boolean): String = if (saved) "State saved" else "Could not save state"

/**
 * Load-state message (alpha.33, audit F7): a failed load with a
 * state file present means the file is corrupt; a failed load
 * with no file means there is nothing to load. The session's
 * loadState returns only a Boolean, so the caller passes
 * hasState(0) — checked on the main thread in the async callback
 * — to separate the two. Pure, so all three branches are
 * host-testable.
 */
internal fun loadStateMessage(loaded: Boolean, hasStateFile: Boolean): String = if (loaded) "State loaded" else if (hasStateFile) "Saved state is corrupt" else "No saved state yet"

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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    // Alpha.28 (S3): the activity, for the backgrounding observer.
    // LocalContext is the activity here (MainActivity sets the
    // content); the safe cast keeps previews and tests working.
    val activity = LocalContext.current as? ComponentActivity
    val repository = remember(store) { LibraryRepository(store) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    // Alpha.27 (P5): the per-frame picture lives in the view-level
    // holder, not in this scope — GameScreen itself no longer
    // recomposes per frame. Only GameGlView reads it (see FrameHost).
    val frameHost = remember { FrameHost<Bitmap>() }
    var sessionState by remember { mutableStateOf<SessionState>(SessionState.Idle) }
    var booted by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var inputMask by remember { mutableIntStateOf(0) }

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
            // Alpha.22 double-render fix: the session reports when
            // a frame is fully delivered; the renderer requests
            // exactly one render per frame (see FrameRenderGate).
            onFrameComplete = { renderer.commitFrame() },
        )
    }

    DisposableEffect(session) {
        Benchmark.setCurrentGame(entry.title)
        // Alpha.28 (S3): pause when the activity backgrounds — Home,
        // lock, incoming call, recents. No auto-resume: the user
        // resumes deliberately with the Resume button. The observer
        // is removed here so a disposed player never pauses a later
        // session. pause() itself is safe to call any time: it
        // no-ops when the session is not running, and its save write
        // no-ops when the core never became ready.
        val observer = LifecycleEventObserver { _, event ->
            if (lifecyclePauseAction(event) == LifecyclePauseAction.PAUSE) {
                session.pause()
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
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

    fun hold(bit: Int, held: Boolean) {
        val next = if (held) inputMask or bit else inputMask and bit.inv()
        inputMask = next
        session.setInput(next)
    }

    // Alpha.27 (P5): the overlay and D-pad take fresh lambdas every
    // recomposition, which defeats Compose skipping — so they re-ran
    // per frame along with GameScreen. These callbacks are remembered
    // once, so the overlay and pad skip when their inputs are
    // unchanged. Safe to remember: hold only reads and writes
    // remembered state objects (inputMask, sessionState, message) at
    // call time, and the session is remember(entry)-stable — no
    // captured value can go stale. onExit is passed through: it is a
    // parent parameter whose identity does not change across this
    // screen's own recompositions.
    val onHold = remember { { bit: Int, held: Boolean -> hold(bit, held) } }
    val onHoldL = remember { { held: Boolean -> hold(GbaInput.L, held) } }
    val onHoldR = remember { { held: Boolean -> hold(GbaInput.R, held) } }
    val onPauseToggle = remember {
        {
            // Alpha.36: the overlay's Pause/Resume button and the
            // system Back gesture share one decision (see
            // playerBackAction).
            when (playerBackAction(sessionState is SessionState.Paused)) {
                PlayerBackAction.PAUSE -> session.pause()
                PlayerBackAction.RESUME -> session.resume()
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
    // Alpha.36 (back-gesture rule): system Back in the player
    // toggles the app's pause — the same toggle as the overlay's
    // Pause/Resume button. Back pauses the session and shows the
    // Paused screen; from the Paused screen it resumes the game.
    // It never leaves the app from a game: this supersedes
    // alpha.33's F18 Back → library. The overlay's Back button
    // and the error screen still call onExit → library, and
    // pause() no-ops while the game is not running, so Back
    // during the logo sweep does nothing.
    BackHandler { onPauseToggle() }
    val onSaveState = remember {
        {
            // S10 (alpha.33): save runs on the session's state-op
            // thread; the message is set from the callback's Boolean.
            session.saveStateAsync(0) { ok -> message = saveStateMessage(ok) }
        }
    }
    val onLoadState = remember {
        {
            // S10 (alpha.33): load runs on the session's state-op
            // thread; the corrupt-vs-nothing distinction comes from
            // hasState(0), checked on the main thread in the
            // callback (the session's Boolean alone cannot tell).
            session.loadStateAsync(0) { ok ->
                message = loadStateMessage(ok, session.hasState(0))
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

    Box(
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
            PlayerOverlay(
                title = entry.title,
                paused = sessionState is SessionState.Paused,
                onExit = onExit,
                onPauseToggle = onPauseToggle,
                onSaveState = onSaveState,
                onLoadState = onLoadState,
                onHoldL = onHoldL,
                onHoldR = onHoldR,
            )
            ControlPad(
                onHold = onHold,
                modifier = Modifier.align(Alignment.BottomCenter),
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
                    Spacer(Modifier.height(16.dp))
                    PauseBenchmarkPanel(
                        chain = benchmarkChain,
                        onNotice = { message = it },
                    )
                }
            }
            if (sessionState is SessionState.Error) {
                PlayerError(
                    message = (sessionState as SessionState.Error).message,
                    onExit = onExit,
                )
            }
            message?.let { text ->
                Text(
                    text,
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
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
            ) {
                Text(ui.startLabel, color = Color.White)
            }
            Button(
                onClick = { onNotice(exportBenchmark(context, chain).noticeText()) },
                enabled = ui.exportEnabled,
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

/**
 * Minimal overlay: back, pause, save/load, and the L/R shoulder
 * tabs at the top corners. Always on screen (alpha.32) — it never
 * fades, and the game area has no tap handler.
 */
@Composable
private fun PlayerOverlay(
    title: String,
    paused: Boolean,
    onExit: () -> Unit,
    onPauseToggle: () -> Unit,
    onSaveState: () -> Unit,
    onLoadState: () -> Unit,
    onHoldL: (Boolean) -> Unit,
    onHoldR: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShoulderTab(label = "L", onHold = onHoldL)
            Spacer(Modifier.width(12.dp))
            TextButton(onClick = onExit) {
                Text("Back", color = AtomicColors.onBackground)
            }
            Spacer(Modifier.weight(1f))
            Text(
                title,
                color = AtomicColors.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onSaveState) {
                Text("Save state", color = AtomicColors.onBackground)
            }
            TextButton(onClick = onLoadState) {
                Text("Load state", color = AtomicColors.onBackground)
            }
            TextButton(onClick = onPauseToggle) {
                Text(if (paused) "Resume" else "Pause", color = AtomicColors.onBackground)
            }
            Spacer(Modifier.width(12.dp))
            ShoulderTab(label = "R", onHold = onHoldR)
        }
    }
}

@Composable
private fun ShoulderTab(label: String, onHold: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(width = 56.dp, height = 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(AtomicColors.surfaceHigh)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        onHold(true)
                        tryAwaitRelease()
                        onHold(false)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AtomicColors.onBackground, fontWeight = FontWeight.Bold)
    }
}

/** Touch controls: D-pad on the left, A/B on the right, Start/Select
 *  in the middle. Buttons report press-and-hold to the session. */
@Composable
private fun ControlPad(
    onHold: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        DPad(onHold = onHold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallPill("Select") { held -> onHold(GbaInput.SELECT, held) }
            Spacer(Modifier.width(8.dp))
            SmallPill("Start") { held -> onHold(GbaInput.START, held) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HoldButton(label = "B", size = 56, onHold = { held -> onHold(GbaInput.B, held) })
            Spacer(Modifier.width(12.dp))
            HoldButton(label = "A", size = 64, onHold = { held -> onHold(GbaInput.A, held) })
        }
    }
}

@Composable
private fun DPad(onHold: (Int, Boolean) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HoldButton(label = "▲", size = 52, onHold = { held -> onHold(GbaInput.UP, held) })
        Row {
            HoldButton(label = "◀", size = 52, onHold = { held -> onHold(GbaInput.LEFT, held) })
            Spacer(Modifier.width(52.dp))
            HoldButton(label = "▶", size = 52, onHold = { held -> onHold(GbaInput.RIGHT, held) })
        }
        HoldButton(label = "▼", size = 52, onHold = { held -> onHold(GbaInput.DOWN, held) })
    }
}

@Composable
private fun HoldButton(label: String, size: Int, onHold: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(AtomicColors.surfaceHigh)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        onHold(true)
                        tryAwaitRelease()
                        onHold(false)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AtomicColors.onBackground, fontSize = 18.sp)
    }
}

@Composable
private fun SmallPill(label: String, onHold: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(AtomicColors.surfaceHigh)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        onHold(true)
                        tryAwaitRelease()
                        onHold(false)
                    },
                )
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AtomicColors.onBackground, fontSize = 13.sp)
    }
}

@Composable
private fun PlayerError(message: String, onExit: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal.copy(alpha = 0.92f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = AtomicColors.onBackground, fontSize = 16.sp)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onExit,
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
            ) {
                Text("Back", color = Color.White)
            }
        }
    }
}
