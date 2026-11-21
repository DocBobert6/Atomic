package app.atomic

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// Atomic — emulation session.
//
// Two threads, one job each:
//   * the emulation thread runs one core frame per tick, copies the
//     frame into a double-buffered ARGB_8888 Bitmap, and paces itself
//     to the core's frame rate;
//   * the audio thread drains the core's audio into an AudioTrack.
//
// Every native call is guarded by the core-loaded flag: if the core
// failed to load, the session reports an error and never touches
// native code, so a missing library can never crash the app.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Input mask bits, in libretro joypad-id order
 * (RETRO_DEVICE_ID_JOYPAD): bit 0 = B, 1 = Y, 2 = Select, 3 = Start,
 * 4 = Up, 5 = Down, 6 = Left, 7 = Right, 8 = A, 9 = X, 10 = L, 11 = R.
 * The bridge interprets the mask in exactly this order.
 */
object GbaInput {
    const val B = 1 shl 0
    const val SELECT = 1 shl 2
    const val START = 1 shl 3
    const val UP = 1 shl 4
    const val DOWN = 1 shl 5
    const val LEFT = 1 shl 6
    const val RIGHT = 1 shl 7
    const val A = 1 shl 8
    const val L = 1 shl 10
    const val R = 1 shl 11
}

/** Whether the core may be unloaded on stop: only once the
 *  emulation thread has actually exited. Unloading underneath a
 *  thread still inside a native frame is a native crash — the
 *  "keeps stopping" on leaving the player. When the thread is
 *  still alive after the join, the core is left loaded instead:
 *  a leak, not a crash, and the next start re-inits. */
internal fun shouldUnloadCore(coreReady: Boolean, emuThreadAlive: Boolean): Boolean =
    coreReady && !emuThreadAlive

/**
 * Volume gain (alpha.33, audit F17): the Settings volume slider
 * (0..100 percent) as an AudioTrack gain. Clamped, so a stale or
 * out-of-range stored value can never push the gain above 1 or
 * below 0. Pure, so the mapping is host-testable.
 */
internal fun volumeGain(percent: Int): Float = percent.coerceIn(0, 100) / 100f

/**
 * Whether teardown() resets coreReady at the end (alpha.33, audit
 * F16). Always true, by design, even when a thread is still alive
 * after its join: fail-closed — the guards then refuse while the
 * core is in an indeterminate state, instead of letting a later
 * start() believe a half-torn-down core is ready. The parameter
 * is the thread-liveness teardown observed; the decision ignores
 * it, and the test pins that.
 */
internal fun shouldResetCoreReady(emuThreadAlive: Boolean): Boolean = true

/**
 * State-op dispatch (alpha.33, audit S10): runs [work] on the
 * background runner and delivers its Boolean to [onResult] via the
 * main-thread poster. The session passes its single state-op
 * executor and a main Handler; the shape — work off the calling
 * thread, result back on the main thread — is extracted so it is
 * host-testable (see StateOpDispatchTest). The real wiring (which
 * executor, which Handler) is verified by inspection.
 */
internal fun dispatchStateOp(
    runOnBackground: ((() -> Unit) -> Unit),
    postOnMain: ((() -> Unit) -> Unit),
    work: () -> Boolean,
    onResult: (Boolean) -> Unit,
) {
    runOnBackground {
        val result = work()
        postOnMain { onResult(result) }
    }
}

/**
 * Whether stop() may release the audio track: only once the audio
 * thread has actually exited AND the track has not already been
 * released by its owner. The audio thread owns the track and
 * releases it in its finally block (alpha.11 crash fix); stop()
 * must never call stop() on a track that thread may already have
 * released — AudioTrack.release() resets the track to
 * UNINITIALIZED, and a second stop() throws
 * IllegalStateException ("stop() called on uninitialized
 * AudioTrack"), which is exactly the crash in Robert's 2026-11-17
 * bug report (three times in one day, all at stop():213). The
 * release-once gate ([AudioTrackReleaseGate]) enforces the
 * exactly-once rule even if this predicate and the thread race;
 * the predicate is the decision, the gate is the enforcement.
 */
internal fun shouldStopReleaseTrack(audioThreadAlive: Boolean, trackReleased: Boolean): Boolean =
    !audioThreadAlive && !trackReleased

/**
 * Release-once gate for the audio track (alpha.11 crash fix).
 * Exactly one caller ever runs stop()+release(): the first caller
 * to claim the gate. The audio thread claims it in its finally
 * block on exit; stop() may claim it only when the audio thread
 * has already exited without releasing (defensive — with the
 * finally block that cannot happen, but a thread that dies by an
 * uncaught exception must never leave a second stop possible).
 * The AtomicBoolean getAndSet makes a second stop structurally
 * impossible, not merely caught.
 */
internal class AudioTrackReleaseGate {
    private val claimed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True only for the first caller; every later caller gets false. */
    fun tryClaim(): Boolean = !claimed.getAndSet(true)

    /** True once any caller has claimed the gate. */
    val isClaimed: Boolean get() = claimed.get()

    /** Arms the gate for a new track (called when audio restarts). */
    fun reset() {
        claimed.set(false)
    }
}

/**
 * Session generation guard (alpha.24, audit S1). A monotonically
 * increasing counter, bumped synchronously in stop(). Each loop
 * captures the generation at entry and exits when it no longer
 * matches, so a thread wedged in a native frame after a timed-out
 * stop cannot keep delivering frames once a new session starts —
 * the old loop sees `running` true again but a stale generation
 * and exits instead of running alongside the new loop (dual
 * emulation loops, corrupted benchmark data). Written only in
 * stop() (UI thread); read in the loops — @Volatile is enough.
 */
internal class SessionGeneration {
    @Volatile
    var current: Int = 0
        private set

    /** Captures the generation for a loop's entry. */
    fun capture(): Int = current

    /** True while the captured generation is still the current one. */
    fun isCurrent(captured: Int): Boolean = captured == current

    /** Starts a new generation; called synchronously in stop(). */
    fun beginNew() {
        current += 1
    }
}

/**
 * Whether start() must refuse: a previous session's thread is still
 * alive after a timed-out stop (alpha.24, audit S1). Starting a new
 * loop on top of it would run two emulation loops at once.
 */
internal fun shouldRefuseStart(emuThreadAlive: Boolean, audioThreadAlive: Boolean): Boolean =
    emuThreadAlive || audioThreadAlive

/**
 * Core ownership (alpha.28, audit S4). The core is a single global
 * native object, but sessions are per-game objects — and stop() now
 * tears down on a background thread, so an old session's unload can
 * interleave with a new session's start if the user re-enters a game
 * within milliseconds of leaving it. Each start() claims a fresh
 * token; the teardown unloads only while its token is still the
 * latest. A skipped unload is safe: the new session's nativeInit is
 * a clean restart (it unloads and deinits any loaded game first).
 * Without this, the old teardown could unload the core under the
 * new session's just-loaded game — every native call is serialised
 * by g_coreMutex, so that would be a frozen picture, not a crash,
 * but it would still be a broken launch.
 */
internal object CoreOwnership {
    private val latest = AtomicLong(0)

    /** Claims the core for a new session; returns the claim token. */
    fun claim(): Long = latest.incrementAndGet()

    /** True while [token] is still the latest claim. */
    fun isCurrent(token: Long): Boolean = latest.get() == token
}

/**
 * Teardown steps for stop() (alpha.28, audit S4/S5), in execution
 * order. The battery save is written only after both joins, so the
 * final in-flight frame's save is never lost; the core unload is
 * last, after the audio release.
 */
internal enum class TeardownStep {
    JOIN_EMU,
    JOIN_AUDIO,
    WRITE_SAVE,
    // Alpha.51: the auto state is written after both joins (the
    // emu thread has exited, so the serialize reflects the final
    // frame — same reasoning as WRITE_SAVE) and before the unload
    // (the core must still be loaded for the serialize to read
    // anything). The write is synchronous on the teardown thread,
    // so it completes before the core is torn down.
    WRITE_AUTO_STATE,
    RELEASE_AUDIO,
    UNLOAD_CORE,
}

/** The pinned teardown order. */
internal fun teardownStepOrder(): List<TeardownStep> = listOf(
    TeardownStep.JOIN_EMU,
    TeardownStep.JOIN_AUDIO,
    TeardownStep.WRITE_SAVE,
    TeardownStep.WRITE_AUTO_STATE,
    TeardownStep.RELEASE_AUDIO,
    TeardownStep.UNLOAD_CORE,
)

/**
 * Runs the teardown steps in the pinned order, calling [execute]
 * once per step. Extracted so the ordering contract is
 * host-testable; the session executes its real teardown through
 * this function.
 */
internal fun runTeardownSteps(
    steps: List<TeardownStep>,
    execute: (TeardownStep) -> Unit,
) {
    for (step in steps) execute(step)
}

/**
 * Battery-save write (alpha.28, audit S5): reads save RAM and RTC
 * from the core and writes them to disk. Any failure — a read that
 * returns false, or a write that throws — is logged, never swallowed
 * silently (the pre-alpha.28 code swallowed both). The logging is a
 * parameter, defaulting to the real Log, so the failure-logging
 * contract is host-testable without touching android.util.Log: the
 * test passes a recording lambda. PlayerSession supplies the real
 * Bridge/Store operations.
 */
internal fun writeBatterySaveData(
    saveRamSize: Int,
    readSaveRam: (ByteArray) -> Boolean,
    writeSaveRam: (ByteArray) -> Unit,
    rtcSize: Int,
    readRtc: (ByteArray) -> Boolean,
    writeRtc: (ByteArray) -> Unit,
    logWarning: (String, Throwable?) -> Unit = { msg, tr ->
        if (tr == null) {
            Log.w("AtomicSession", msg)
        } else {
            Log.w("AtomicSession", msg, tr)
        }
    },
) {
    if (saveRamSize > 0) {
        val data = ByteArray(saveRamSize)
        if (readSaveRam(data)) {
            runCatching { writeSaveRam(data) }
                .onFailure { logWarning("battery save (save RAM) write failed", it) }
        } else {
            logWarning("battery save (save RAM) read failed", null)
        }
    }
    if (rtcSize > 0) {
        val data = ByteArray(rtcSize)
        if (readRtc(data)) {
            runCatching { writeRtc(data) }
                .onFailure { logWarning("battery save (RTC) write failed", it) }
        } else {
            logWarning("battery save (RTC) read failed", null)
        }
    }
}

sealed interface SessionState {
    data object Idle : SessionState
    data object Loading : SessionState
    data object Running : SessionState
    data object Paused : SessionState
    data class Error(val message: String) : SessionState
}

/**
 * Runs one game. Construct on the UI thread; [start] loads the core
 * and the game on the emulation thread. [stop] unloads the game,
 * writes the battery save, and joins both threads.
 *
 * @param context app context, for the system/save directories.
 * @param gameFile the imported ROM copy in filesDir/games/.
 * @param sha the ROM's SHA-256, the key for presets, states, saves.
 * @param onFrame called on the emulation thread with each new frame.
 * @param onState called whenever the session state changes.
 * @param layersEnabled whether the per-layer path is wanted (Phase
 *  2.1); read once per frame, so a preset resolved after construction
 *  still applies. Defaults to false: the Phase 1 chain.
 * @param onLayers called on the emulation thread with each delivered
 *  layer frame, when layer mode is on and the core supports it.
 * @param tileDedupEnabled whether tile dedup is wanted (Phase 2.2);
 *  read once per frame, like [layersEnabled]. Only read when layers
 *  are on — dedup is inert when layers are off. Defaults to false.
 * @param ditherInversionEnabled whether dither inversion is wanted
 *  (Phase 3, 5.2); read once per frame, like [tileDedupEnabled].
 *  The tile frame serves dedup AND dither inversion — either one
 *  wanting it is enough to fetch it. Defaults to false.
 * @param debandingEnabled whether debanding is wanted (Phase 3,
 *  gated); read once per frame, like [ditherInversionEnabled].
 *  The tile frame serves debanding too (the eligibility reads the
 *  metadata) — any of the three wanting it is enough to fetch it.
 *  Defaults to false.
 * @param onTiles called on the emulation thread with each delivered
 *  tile frame, when dedup is on and the core supports it. Any fetch
 *  failure skips tiles for that frame (the renderer falls back to
 *  the full-screen MMPX pass for the frame).
 * @param onAffine called on the emulation thread with each delivered
 *  affine frame (Phase 2.5), when layers are on and the core
 *  supports it. Any fetch failure skips affine data for that frame
 *  (the renderer falls back to the full-screen MMPX pass for
 *  affine layers). There is no separate toggle: affine data rides
 *  with layers, and the renderer decides per layer from the
 *  metadata whether the affine pass applies.
 * @param onOam called on the emulation thread with each delivered
 *  OAM frame (alpha.63), when layers are on and the core supports
 *  it. Any fetch failure skips OAM data for that frame (the
 *  renderer falls back to the ScaleFX pass — affine sprites just
 *  take the 1x plane). There is no separate toggle: OAM data rides
 *  with layers, and the renderer decides from the decoded OAM
 *  whether the sprite pass applies at all.
 * @param onFrameComplete called on the emulation thread after a
 *  frame has been fully delivered (after deliverOam, the last
 *  delivery). The renderer uses it to request exactly one render
 *  per frame (alpha.22 double-render fix). Defaults to no-op.
 */
class PlayerSession(
    context: Context,
    private val gameFile: File,
    private val sha: String,
    private val onFrame: (Bitmap) -> Unit,
    private val onState: (SessionState) -> Unit,
    private val layersEnabled: () -> Boolean = { false },
    private val onLayers: (LayerFrame) -> Unit = {},
    private val tileDedupEnabled: () -> Boolean = { false },
    private val ditherInversionEnabled: () -> Boolean = { false },
    private val debandingEnabled: () -> Boolean = { false },
    private val onTiles: (TileFrame) -> Unit = {},
    private val onAffine: (AffineFrame) -> Unit = {},
    private val onOam: (OamFrame) -> Unit = {},
    private val onFrameComplete: () -> Unit = {},
    // Alpha.39 — whether the rewind control is visible for this
    // game (snapshotted at construction, like the overlay's own
    // copy). The rewind ring is only captured when it is true:
    // with the control hidden (the default) the snapshots could
    // never be used, so capturing one every second was pure waste.
    private val rewindControlVisible: Boolean = false,
    // Alpha.39 — proportional steering for this game at start:
    // the per-game override when it has one, otherwise the global
    // switch. The editor's Done pushes a later change through
    // [setProportionalSteering]. Volatile: written by the UI
    // thread, read by the emu loop once per step.
    proportionalSteering: Boolean = false,
) {
    private val store = AtomicStore(context.filesDir)
    private val systemDir = File(context.filesDir, "system").apply { mkdirs() }
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        /**
         * Single background thread for state ops (alpha.33, audit
         * S10): save/load and the pause-time battery save all run
         * here, never on the UI thread, so a hung emu frame can
         * never block the UI on the core mutex. One thread for the
         * whole app (not one per session): state ops serialise, and
         * no thread is leaked per game launch. App-lifetime: it is
         * never shut down, it just idles between games.
         */
        private val stateOpExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "atomic-state")
        }
    }

    @Volatile
    var state: SessionState = SessionState.Idle
        private set

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val inputMask = AtomicInteger(0)
    private val coreReady = AtomicBoolean(false)

    // Alpha.39 — proportional steering state, written by the UI
    // thread (the stick control), read by the emu loop once per
    // frame. @Volatile throughout: a stale deflection would pulse
    // the wrong duty, and a stale mask would gate the wrong bits.
    // The pulse state machine itself lives on the emu thread
    // only, next to the step counter it advances.
    @Volatile
    private var stickMask: Int = 0
    @Volatile
    private var stickDeflection: Float = 0f
    @Volatile
    private var steeringEnabled: Boolean = proportionalSteering
    private val steeringPulse = SteeringPulse()

    // Alpha.39 — the play speed (FF / slow motion), written by
    // the UI thread, read by the emu loop once per frame for its
    // pacing. The audio-discard flag follows it: the loop applies
    // a speed change to the core exactly once (see
    // lastAppliedSpeed), never per frame.
    @Volatile
    private var playSpeed: PlaySpeed = PlaySpeed.NORMAL
    private var lastAppliedSpeed: PlaySpeed = PlaySpeed.NORMAL

    // Alpha.39 — the last mask actually pushed to the core. The
    // emu loop is the single pusher of the (possibly pulsed) mask
    // (audit bug 1): a push happens only when the mask changed,
    // so a steady hold costs no JNI call per frame.
    private var lastPushedMask: Int = -1

    // Alpha.39 — the rewind ring: one serialized state a second
    // while the game runs and the control is visible (30 snapshots
    // = 30 seconds). Captured on the emu thread, between frames —
    // no frame in flight there, so the serialize is safe. The ring
    // is in-memory only: quitting never writes it, and a state
    // load clears it — the future diverges there.
    private val rewindBuffer = RewindBuffer()
    private var framesSinceRewindCapture = 0
    @Volatile
    private var rewinding = false

    /**
     * The serialized-state size for the loaded game, cached once
     * after load. The size is stable per game, and measuring it
     * costs a full throwaway serialize — so calling it per
     * snapshot would double the work. 0 when unknown.
     */
    private var rewindSerializeSize = 0
    private var rewindScratch = ByteArray(0)

    // F15 (alpha.33): cross-thread fields. audioThread is assigned
    // on the emu thread, audioTrack on the audio thread, both read
    // on the main thread in stop()/teardown — a stale read could
    // skip a join and release the track while the audio thread is
    // still writing. emuThread is written on the main thread and
    // read on the teardown thread. @Volatile closes all three.
    @Volatile
    private var emuThread: Thread? = null
    @Volatile
    private var audioThread: Thread? = null
    @Volatile
    private var audioTrack: AudioTrack? = null

    /**
     * Session generation guard (alpha.24, audit S1): bumped
     * synchronously in stop(), captured by the loops at entry.
     */
    private val sessionGeneration = SessionGeneration()

    /**
     * Release-once gate for the current audio track (alpha.11 crash
     * fix, per-track since alpha.24, audit S1). Created synchronously
     * in startAudio and captured by the audio thread, so a stale
     * thread's finally can never claim the new track's gate. The
     * single shared gate is gone: it let a stale thread claim the
     * new track's release.
     */
    @Volatile
    private var audioGate: AudioTrackReleaseGate = AudioTrackReleaseGate()

    /**
     * Core-ownership claim for this session (alpha.28, audit S4):
     * claimed in start(), checked by the background teardown before
     * unloading. Written on the UI thread, read on the teardown
     * thread — @Volatile is enough. Zero means "never claimed";
     * claims start at 1, so an unclaimed session never unloads.
     */
    @Volatile
    private var coreToken: Long = 0

    private val pixels = IntArray(GAME_WIDTH * GAME_HEIGHT)
    private val dims = IntArray(2)
    // F10 (alpha.33): triple-buffered. The session writes one slot
    // while the GL thread uploads another; with two slots a slow
    // upload could still meet the writer. ~150 KiB extra, one-time.
    // Fallback path only — the layer path never uploads the bitmap —
    // so the picture is unchanged.
    private val frameBitmaps = arrayOf(
        Bitmap.createBitmap(GAME_WIDTH, GAME_HEIGHT, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(GAME_WIDTH, GAME_HEIGHT, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(GAME_WIDTH, GAME_HEIGHT, Bitmap.Config.ARGB_8888),
    )
    private var backBuffer = 0

    /**
     * Per-layer buffers (Phase 2.1), allocated lazily on the first
     * layer frame so the default (layers off) path allocates nothing.
     * Two sets, double-buffered like the frame Bitmaps: the session
     * writes one set while the GL thread uploads the other. Each set
     * is 5 layer buffers (240*160 RGBA8888) + 1 metadata buffer
     * (160 * 144 bytes).
     */
    private var layerSets: Array<Array<ByteBuffer>>? = null
    private var layerMetas: Array<ByteBuffer>? = null
    private var layerBackBuffer = 0
    private var layersActive = false

    private fun layerBuffers(): Pair<Array<ByteBuffer>, ByteBuffer> {
        val sets = layerSets ?: Array(2) {
            Array(LayerFrame.LAYER_COUNT) {
                ByteBuffer.allocateDirect(LayerFrame.LAYER_BYTES)
                    .order(ByteOrder.nativeOrder())
            }
        }.also { layerSets = it }
        val metas = layerMetas ?: Array(2) {
            ByteBuffer.allocateDirect(LayerFrame.META_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { layerMetas = it }
        return Pair(sets[layerBackBuffer], metas[layerBackBuffer])
    }

    /**
     * Tile-dedup buffers (Phase 2.2), allocated lazily on the first
     * tile frame so the default (dedup off) path allocates nothing.
     * Two sets, double-buffered like the layer sets: the session
     * writes one set while the GL thread reads the other. Each set
     * is one grid buffer (81920 bytes) + one versions buffer
     * (12424 bytes).
     */
    private var tileSets: Array<ByteBuffer>? = null
    private var tileVersions: Array<ByteBuffer>? = null
    private var tileBackBuffer = 0

    private fun tileBuffers(): Pair<ByteBuffer, ByteBuffer> {
        val grids = tileSets ?: Array(2) {
            ByteBuffer.allocateDirect(TileFrame.GRID_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { tileSets = it }
        val versions = tileVersions ?: Array(2) {
            ByteBuffer.allocateDirect(TileFrame.VERSIONS_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { tileVersions = it }
        return Pair(grids[tileBackBuffer], versions[tileBackBuffer])
    }

    /**
     * Affine-supersampling buffers (Phase 2.5), allocated lazily on
     * the first affine frame so the default (layers off) path
     * allocates nothing. Two sets, double-buffered like the layer
     * sets: the session writes one set while the GL thread uploads
     * the other. Each set is one VRAM buffer (98304 bytes) + one
     * palette-history buffer (327680 bytes) + one versions buffer
     * (136 bytes).
     */
    private var affineVrams: Array<ByteBuffer>? = null
    private var affinePalettes: Array<ByteBuffer>? = null
    private var affineVersions: Array<ByteBuffer>? = null
    private var affineBackBuffer = 0

    private fun affineBuffers(): Triple<ByteBuffer, ByteBuffer, ByteBuffer> {
        val vrams = affineVrams ?: Array(2) {
            ByteBuffer.allocateDirect(AffineFrame.VRAM_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { affineVrams = it }
        val palettes = affinePalettes ?: Array(2) {
            ByteBuffer.allocateDirect(AffineFrame.PALETTE_HISTORY_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { affinePalettes = it }
        val versions = affineVersions ?: Array(2) {
            ByteBuffer.allocateDirect(AffineFrame.VERSIONS_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { affineVersions = it }
        return Triple(
            vrams[affineBackBuffer],
            palettes[affineBackBuffer],
            versions[affineBackBuffer],
        )
    }

    /**
     * Alpha.63: lazy allocation of the OAM buffer sets. Like
     * [affineBuffers] — nothing is allocated until the first OAM
     * frame so the default (layers off) path allocates nothing.
     * Two sets, double-buffered like the layer sets: the session
     * writes one set while the GL thread uploads the other. Each
     * set is one OAM snapshot buffer (1024 bytes) + one
     * sprite-index plane buffer (38400 bytes) + one generations
     * buffer (640 bytes).
     */
    private var oamSnapshots: Array<ByteBuffer>? = null
    private var oamIndexes: Array<ByteBuffer>? = null
    private var oamGenerations: Array<ByteBuffer>? = null
    private var oamBackBuffer = 0

    private fun oamBuffers(): Triple<ByteBuffer, ByteBuffer, ByteBuffer> {
        val snapshots = oamSnapshots ?: Array(2) {
            ByteBuffer.allocateDirect(OamFrame.OAM_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { oamSnapshots = it }
        val indexes = oamIndexes ?: Array(2) {
            ByteBuffer.allocateDirect(OamFrame.SPRITE_INDEX_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { oamIndexes = it }
        val generations = oamGenerations ?: Array(2) {
            ByteBuffer.allocateDirect(OamFrame.GENERATIONS_BYTES)
                .order(ByteOrder.nativeOrder())
        }.also { oamGenerations = it }
        return Triple(
            snapshots[oamBackBuffer],
            indexes[oamBackBuffer],
            generations[oamBackBuffer],
        )
    }

    private fun setState(next: SessionState) {
        state = next
        onState(next)
    }

    fun start() {
        // S1 (alpha.24): refuse while a previous session's threads
        // are still alive after a timed-out stop — the old emu loop
        // would otherwise see `running` true again and keep
        // delivering frames alongside the new one. stop() keeps
        // references to still-alive threads exactly so this check
        // can see them. The refusal is transient: the old loops exit
        // on the generation mismatch as soon as they return from
        // their current frame/write.
        if (shouldRefuseStart(emuThread?.isAlive == true, audioThread?.isAlive == true)) {
            setState(SessionState.Error("The previous game is still stopping — try again in a moment."))
            return
        }
        if (running.getAndSet(true)) return
        // S4 (alpha.28): claim the core for this session, so the
        // background teardown of a previous session can tell its
        // unload is stale and skip it.
        coreToken = CoreOwnership.claim()
        setState(SessionState.Loading)
        emuThread = Thread(::emulationLoop, "atomic-emu").apply { start() }
    }

    fun pause() {
        if (!running.get()) return
        paused.set(true)
        // Audio pause (alpha.33): pause + flush the track so no
        // stale buffered audio can play on resume. Null-guarded
        // (no track yet when paused while loading) and caught: a
        // track error here must never break the pause itself. The
        // audio thread already checks paused at the top of each
        // loop iteration before writing, so once paused is set no
        // new writes start; a write already in flight when pause()
        // runs is at most one buffer of current audio.
        audioTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
        }
        // S10 (alpha.33): the battery save moves onto the state-op
        // thread — pause() must still set paused + state
        // synchronously (truthfulness), but the save itself takes
        // the core mutex and must never block the UI thread. The
        // teardown path still writes it directly (it already runs
        // on the teardown thread — no double dispatch).
        stateOpExecutor.execute { writeBatterySave() }
        setState(SessionState.Paused)
    }

    fun resume() {
        if (!running.get()) return
        paused.set(false)
        // Alpha.39 — the steering pulse restarts on resume, so a
        // stale step never gates the first frame back.
        steeringPulse.reset()
        // Audio resume (alpha.33): restart the paused track, same
        // guards as pause() — a track error here must never break
        // the resume itself.
        audioTrack?.let { track ->
            runCatching { track.play() }
        }
        setState(SessionState.Running)
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        paused.set(false)
        // S1 (alpha.24): bump the generation synchronously, before
        // the joins — any loop wedged in a frame/write exits on the
        // mismatch as soon as it returns, even if a later start
        // sets running true again.
        sessionGeneration.beginNew()
        // A running benchmark capture ends with the game: leaving it
        // armed would keep a stale partial capture (and a stale game
        // title) for the next launch. This is a lifecycle fix, not
        // the crash cause.
        Benchmark.cancelCapture()
        // S4 (alpha.28): the teardown runs on a background thread so
        // stop() — called from onDispose on the main thread — returns
        // immediately instead of blocking up to ~4 s on the joins.
        // Only the synchronous decisions stay here: running is
        // already false, the generation is bumped, the capture is
        // cancelled. Everything else (joins, save, audio release,
        // unload, Idle) happens in teardown().
        //
        // The audit's S4 proposal kept the battery save on the main
        // thread; that cannot stand with S5 in the same build — a
        // save written here would again precede the joins and lose
        // the final in-flight frame's save. The save therefore moves
        // with the joins onto the teardown thread, after them.
        Thread(::teardown, "atomic-teardown").apply { start() }
    }

    /**
     * Background teardown for stop() (alpha.28, audit S4/S5). Runs
     * the pinned step order: join both threads, write the battery
     * save, release the audio track, unload the core. The steps are
     * individually guarded, so a failure in one cannot skip the
     * rest; the session reports Idle at the end either way.
     */
    private fun teardown() {
        var emuAlive = false
        var audioAlive = false
        runCatching {
            runTeardownSteps(teardownStepOrder()) { step ->
                when (step) {
                    TeardownStep.JOIN_EMU -> {
                        runCatching { emuThread?.join(2000) }
                            .onFailure {
                                Log.w("AtomicSession", "emu join interrupted", it)
                            }
                        emuAlive = emuThread?.isAlive == true
                        // S1 (alpha.24): keep references to
                        // still-alive threads so a later start()
                        // can see them and refuse. Nulling them
                        // would make the refusal check blind.
                        if (!emuAlive) emuThread = null
                    }
                    TeardownStep.JOIN_AUDIO -> {
                        runCatching { audioThread?.join(2000) }
                            .onFailure {
                                Log.w("AtomicSession", "audio join interrupted", it)
                            }
                        audioAlive = audioThread?.isAlive == true
                        if (!audioAlive) audioThread = null
                    }
                    // S5 (alpha.28): the save is written AFTER the
                    // joins, so the final in-flight frame's save is
                    // in the file. The emu thread has exited, so the
                    // native save-RAM reads run after its last
                    // frame; if it is still alive after the bounded
                    // join, the reads serialise on g_coreMutex after
                    // the in-flight frame.
                    TeardownStep.WRITE_SAVE -> writeBatterySave()
                    // Alpha.51: the auto state, same step shape as
                    // the battery save — synchronous here, on the
                    // teardown thread, after the joins and before
                    // the unload, so the write completes before the
                    // core is torn down. It runs on every stop()
                    // (clean exit to the library, and the GL-error
                    // stop too — the core still holds the last
                    // playable moment then). A stop before start
                    // never reaches teardown, so no auto state is
                    // written for a game that never ran.
                    TeardownStep.WRITE_AUTO_STATE -> saveAutoState()
                    TeardownStep.RELEASE_AUDIO -> {
                        // Audio teardown (alpha.11 crash fix): the
                        // audio thread owns the track and releases
                        // it in its finally block. stop() releases
                        // only when the audio thread has exited AND
                        // the track has not already been released —
                        // and the release-once gate makes a second
                        // stop() structurally impossible. If the
                        // audio thread is still alive after the
                        // bounded join, do not touch the track: it
                        // will release it on exit, exactly as the
                        // core is left loaded when the emulation
                        // thread is still alive.
                        val track = audioTrack
                        audioTrack = null
                        if (shouldStopReleaseTrack(audioAlive, audioGate.isClaimed)) {
                            releaseAudioTrackOnce(track, audioGate)
                        }
                    }
                    TeardownStep.UNLOAD_CORE -> {
                        runCatching {
                            if (shouldUnloadCore(coreReady.get(), emuAlive)) {
                                // S4 (alpha.28): unload only while
                                // this session still owns the core.
                                // A newer session's start() claims a
                                // fresh token; its nativeInit is a
                                // clean restart, so skipping the
                                // unload here is safe.
                                if (CoreOwnership.isCurrent(coreToken)) {
                                    Bridge.nativeUnloadGame()
                                    Bridge.nativeDeinit()
                                } else {
                                    Log.w(
                                        "AtomicSession",
                                        "core reclaimed by a newer session; skipping unload",
                                    )
                                }
                            } else if (emuAlive) {
                                Log.w(
                                    "AtomicSession",
                                    "emu thread still alive after join; core left loaded",
                                )
                            }
                        }
                    }
                }
            }
        }.onFailure { Log.w("AtomicSession", "teardown failed partway", it) }
        // F16 (alpha.33): reset coreReady at the end of teardown,
        // AFTER the WRITE_SAVE step above (the battery save must
        // still be written — resetting before it would make
        // writeBatterySave() no-op) and before Idle. Unconditional
        // (see shouldResetCoreReady): even if a thread is still
        // alive after its join, the guards then refuse while the
        // core is in an indeterminate state. The loop itself never
        // reads coreReady, so a live thread is unaffected.
        if (shouldResetCoreReady(emuAlive)) coreReady.set(false)
        setState(SessionState.Idle)
    }

    /**
     * Stops and releases the audio track exactly once, for whichever
     * owner calls it first (the audio thread's finally block, or
     * stop() as a defensive fallback). The gate — not a catch —
     * makes a second stop impossible. Never throws. The gate is the
     * track's own (alpha.24, audit S1): a stale thread claims only
     * its own gate, never the new track's.
     */
    private fun releaseAudioTrackOnce(track: AudioTrack?, gate: AudioTrackReleaseGate) {
        if (track == null) return
        if (gate.tryClaim()) {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /**
     * Sets the held-buttons mask from the touch overlay. Store-only
     * (alpha.39, audit bug 1): the emu loop is the single pusher of
     * the (possibly pulsed) mask to the core, once per frame. The
     * old direct push let a UI-thread setInput interleave between
     * the loop's pulsed push and nativeRunFrame, so with steering
     * on a slight push's full-strength direction could be the value
     * a frame saw — a 1-frame full-steer blip per input change.
     * The mask is stored first and the loop pushes it after a
     * successful load, so nothing is lost by waiting; at most one
     * frame (~17 ms) of latency is added, and a steady hold costs
     * no JNI call at all (see pushInputForFrame).
     */
    fun setInput(mask: Int) {
        inputMask.set(mask)
    }

    /**
     * The stick's live state (alpha.39, proportional steering):
     * the direction mask the stick reports plus its normalised
     * deflection t. Written by the UI thread on every knob move
     * and on release; read by the emu loop once per frame.
     */
    fun setStickState(mask: Int, deflection: Float) {
        stickMask = mask
        stickDeflection = deflection
    }

    /**
     * Proportional steering in effect for this game, after the
     * constructor snapshot. Called from the layout editor's Done
     * when the per-game override changes mid-session; the game is
     * paused there, so the loop picks the new value up on resume
     * with the pulse counter restarted.
     */
    fun setProportionalSteering(enabled: Boolean) {
        steeringEnabled = enabled
        steeringPulse.reset()
    }

    /**
     * The play speed in effect (alpha.39): fast-forward while the
     * FF button is held, slow motion while the 0.5x toggle is on,
     * else normal. The emu loop paces on it and applies the audio
     * discard once per change. Note for the benchmark: a capture
     * taken while the speed is not normal measures the speed, not
     * the device — delivery runs at 2x/3x/4x or 0.5x by design, so
     * the gate numbers from such a capture are meaningless.
     */
    fun setPlaySpeed(speed: PlaySpeed) {
        playSpeed = speed
    }

    /**
     * Push the (possibly pulsed) mask to the core, once per frame
     * and only when it changed (alpha.39, audit bug 1). Called by
     * the emu loop before nativeRunFrame — never by the UI thread.
     * The audio-discard flag follows the play speed here too,
     * applied exactly once per change.
     */
    private fun pushInputForFrame() {
        if (!coreReady.get()) return
        if (playSpeed != lastAppliedSpeed) {
            runCatching { Bridge.nativeSetAudioDiscard(playSpeed != PlaySpeed.NORMAL) }
            lastAppliedSpeed = playSpeed
        }
        val mask = steeringPulse.maskForFrame(inputMask.get(), stickMask, stickDeflection, steeringEnabled)
        if (mask != lastPushedMask) {
            lastPushedMask = mask
            runCatching { Bridge.nativeSetInput(mask) }
        }
    }

    /** Snapshots held for rewind (0 when the game just started, or the control is hidden). */
    fun rewindSize(): Int = rewindBuffer.size

    /**
     * Serialize the core state exactly once into the reusable
     * scratch and return an owned copy, or null. Only on the emu
     * thread between frames, or while paused — never racing a
     * frame. The size comes from the cache, and the bridge writes
     * straight into the array. If the state outgrew the cached
     * size, the cache is re-measured once and the serialize
     * retried.
     */
    private fun serializeForRewind(): ByteArray? {
        if (rewindSerializeSize <= 0) {
            rewindSerializeSize = runCatching { Bridge.nativeSerializeSize() }.getOrDefault(0)
            if (rewindSerializeSize <= 0) return null
        }
        if (rewindScratch.size != rewindSerializeSize) rewindScratch = ByteArray(rewindSerializeSize)
        if (runCatching { Bridge.nativeSerialize(rewindScratch) }.getOrDefault(false)) {
            return rewindScratch.copyOf()
        }
        // The state outgrew the cached size: re-measure once and retry.
        rewindSerializeSize = runCatching { Bridge.nativeSerializeSize() }.getOrDefault(0)
        if (rewindSerializeSize <= 0) return null
        if (rewindScratch.size != rewindSerializeSize) rewindScratch = ByteArray(rewindSerializeSize)
        if (!runCatching { Bridge.nativeSerialize(rewindScratch) }.getOrDefault(false)) return null
        return rewindScratch.copyOf()
    }

    /**
     * Capture one rewind snapshot. Only on the emu thread,
     * between frames — never call it from the UI thread. Only
     * when the control is visible: with it hidden the snapshots
     * could never be used.
     */
    private fun captureRewindSnapshot() {
        if (!rewindControlVisible) return
        val state = serializeForRewind() ?: return
        rewindBuffer.push(state)
    }

    /**
     * Start rewinding: pause the loop and hold the game still for
     * [stepRewind]. False when there is nothing to rewind to, or
     * the game is already paused — the rewind control only runs
     * while playing.
     */
    fun startRewind(): Boolean {
        if (!coreReady.get() || !running.get() || paused.get()) return false
        if (rewindBuffer.isEmpty) return false
        pause()
        rewinding = true
        return true
    }

    /**
     * Step one snapshot back: unserialize the newest snapshot.
     * Only while rewinding — the loop is paused, so no frame races
     * the unserialize. A failed unserialize leaves the snapshot in
     * place for a retry. False when the ring is empty or the game
     * is not rewinding.
     */
    fun stepRewind(): Boolean {
        if (!coreReady.get() || !paused.get() || !rewinding) return false
        val snapshot = rewindBuffer.peek() ?: return false
        if (!runCatching { Bridge.nativeUnserialize(snapshot.state) }.getOrDefault(false)) return false
        rewindBuffer.pop()
        return true
    }

    /** Stop rewinding and resume from the rewound state. A no-op when not rewinding. */
    fun endRewind() {
        if (!rewinding) return
        rewinding = false
        resume()
    }

    /**
     * Drop out of rewinding WITHOUT resuming (a pause from the
     * pause menu or the backgrounding observer while a rewind
     * hold is active): the stepping loop stops, and the game stays
     * paused. A later RW press starts a fresh rewind.
     */
    fun cancelRewind() {
        rewinding = false
    }

    /** Saves a state into slot [slot] (0..3). False on any failure. */
    fun saveState(slot: Int): Boolean {
        if (!coreReady.get()) return false
        return runCatching {
            val size = Bridge.nativeSerializeSize()
            if (size <= 0) return false
            val data = ByteArray(size)
            if (!Bridge.nativeSerialize(data)) return false
            store.saveStateFile(sha, slot, data)
        }.getOrDefault(false)
    }

    /** Loads a state from slot [slot]. False on any failure. A successful load clears the rewind ring — the future diverges there (alpha.39). */
    fun loadState(slot: Int): Boolean {
        if (!coreReady.get()) return false
        return runCatching {
            val data = store.loadStateFile(sha, slot) ?: return false
            val ok = Bridge.nativeUnserialize(data)
            if (ok) rewindBuffer.clear()
            ok
        }.getOrDefault(false)
    }

    /**
     * Async save (alpha.33, audit S10): runs the synchronous
     * [saveState] on the state-op thread and delivers the Boolean
     * to [onResult] on the main thread, so a hung emu frame can
     * never block the UI on the core mutex (nativeSerialize takes
     * g_coreMutex, as does nativeRunFrame). The synchronous
     * saveState keeps its semantics as the worker implementation.
     */
    fun saveStateAsync(slot: Int, onResult: (Boolean) -> Unit) {
        dispatchStateOp(
            runOnBackground = { block -> stateOpExecutor.execute(block) },
            postOnMain = { block -> mainHandler.post(block) },
            work = { saveState(slot) },
            onResult = onResult,
        )
    }

    /**
     * Async load (alpha.33, audit S10): same shape as
     * [saveStateAsync], over [loadState] (nativeUnserialize takes
     * g_coreMutex too). The caller checks hasState(0) on the main
     * thread in the callback to separate "corrupt" from
     * "nothing to load" — the session's Boolean alone cannot.
     */
    fun loadStateAsync(slot: Int, onResult: (Boolean) -> Unit) {
        dispatchStateOp(
            runOnBackground = { block -> stateOpExecutor.execute(block) },
            postOnMain = { block -> mainHandler.post(block) },
            work = { loadState(slot) },
            onResult = onResult,
        )
    }

    fun hasState(slot: Int): Boolean = store.hasState(sha, slot)

    /**
     * Saves the auto state (alpha.51): the same serialize as a
     * manual slot, into the dedicated auto file — never a manual
     * slot, so it can neither overwrite one nor be overwritten by
     * one. False when the core never became ready (a game that
     * never ran writes no auto state) or on any failure. The
     * caller decides when: teardown writes it synchronously on
     * exit, the backgrounding observer writes it async.
     */
    fun saveAutoState(): Boolean {
        if (!coreReady.get()) return false
        return runCatching {
            val size = Bridge.nativeSerializeSize()
            if (size <= 0) return false
            val data = ByteArray(size)
            if (!Bridge.nativeSerialize(data)) return false
            store.saveAutoStateFile(sha, data)
        }.getOrDefault(false)
    }

    /**
     * Loads the auto state. False on any failure; a successful
     * load clears the rewind ring — the future diverges there
     * (alpha.39), exactly as a manual load does.
     */
    fun loadAutoState(): Boolean {
        if (!coreReady.get()) return false
        return runCatching {
            val data = store.loadAutoStateFile(sha) ?: return false
            val ok = Bridge.nativeUnserialize(data)
            if (ok) rewindBuffer.clear()
            ok
        }.getOrDefault(false)
    }

    /**
     * Async auto-state save (alpha.51): the S10 shape — the
     * synchronous [saveAutoState] on the state-op thread, result
     * back on the main thread. The backgrounding observer uses
     * this; it must never block the UI thread on the core mutex.
     */
    fun saveAutoStateAsync(onResult: (Boolean) -> Unit) {
        dispatchStateOp(
            runOnBackground = { block -> stateOpExecutor.execute(block) },
            postOnMain = { block -> mainHandler.post(block) },
            work = { saveAutoState() },
            onResult = onResult,
        )
    }

    /** Async auto-state load (alpha.51): same S10 shape as the save. */
    fun loadAutoStateAsync(onResult: (Boolean) -> Unit) {
        dispatchStateOp(
            runOnBackground = { block -> stateOpExecutor.execute(block) },
            postOnMain = { block -> mainHandler.post(block) },
            work = { loadAutoState() },
            onResult = onResult,
        )
    }

    fun hasAutoState(): Boolean = store.hasAutoState(sha)

    private fun emulationLoop() {
        // S1 (alpha.24): capture the session generation at entry;
        // the loop exits when stop() bumps it, even if a restart
        // sets running true again before this thread notices.
        val gen = sessionGeneration.capture()
        if (!Bridge.ensureLoaded()) {
            running.set(false)
            setState(SessionState.Error("The emulator core could not be loaded."))
            return
        }
        coreReady.set(true)
        val ready = runCatching {
            Bridge.nativeInit(systemDir.absolutePath, store.savesDir.absolutePath) &&
                Bridge.nativeLoadGame(gameFile.absolutePath)
        }.getOrDefault(false)
        if (!ready) {
            running.set(false)
            // F16 (alpha.33): coreReady was already set true above,
            // and the core never became usable — reset it here, so
            // the guards refuse instead of believing a failed core
            // is ready. (The ensureLoaded-failure path above never
            // set it, so no reset is needed there.)
            coreReady.set(false)
            val detail = runCatching { Bridge.nativeLastError() }.getOrDefault("")
            setState(
                SessionState.Error(
                    if (detail.isBlank()) "Could not start that game." else detail,
                ),
            )
            return
        }
        // Alpha.52 — wire the mGBA low-pass filter, once per game
        // launch: the core is initialised and the game loaded, and
        // no frame has run yet, so the core picks the option up on
        // its first frame (it reads its options inside retro_run).
        applyLowPassFilter()
        // Alpha.61 — colour correction, wired on for real at last:
        // same spot, after the core is initialised and the game
        // loaded, before the first frame runs.
        applyColorCorrection()
        // Alpha.55 — the MP2K HLE per-game switch, same spot:
        // hook then switch, after the load and before the first
        // frame (the fork clears both on load).
        applyMp2kHle()
        restoreBatterySave()
        val avInfo = runCatching { Bridge.nativeGetAvInfo() }.getOrDefault(IntArray(0))
        val frameNanos = frameIntervalNanos(avInfo)
        startAudio(avInfo, gen)
        // S3 (alpha.28): the session may have been paused while it
        // was still loading (backgrounded during the logo sweep) —
        // report the true state instead of overwriting Paused with
        // Running. The loop itself already honours `paused`, so the
        // picture stays still either way; this keeps the overlay
        // button truthful.
        setState(if (paused.get()) SessionState.Paused else SessionState.Running)
        while (running.get() && sessionGeneration.isCurrent(gen)) {
            val frameStart = System.nanoTime()
            // Alpha.43: per-phase timing — set inside the block
            // below when a frame is actually delivered, read after
            // the pacing sleep. Clock reads only; no allocation.
            var deliveredThisFrame = false
            var emuWorkNanos = 0L
            var sleepRequestedNanos = 0L
            var sleepOvershootNanos = 0L
            if (!paused.get()) {
                runCatching {
                    // Alpha.39 (audit bug 1): the emu loop is the
                    // single pusher of the input mask — the
                    // (possibly pulsed) mask reaches the core here,
                    // once per frame, before the frame runs.
                    pushInputForFrame()
                    Bridge.nativeRunFrame()
                    if (Bridge.nativeGetFrame(pixels, dims)) {
                        val bitmap = frameBitmaps[backBuffer]
                        bitmap.setPixels(
                            pixels, 0, GAME_WIDTH, 0, 0, GAME_WIDTH, GAME_HEIGHT,
                        )
                        backBuffer = (backBuffer + 1) % 3
                        onFrame(bitmap)
                        // Benchmark hook (the frame-delivery point):
                        // one timestamp per delivered frame, no
                        // allocation. The gate clock lives here, not
                        // in any one renderer — the stub and the real
                        // GLES renderer share this path.
                        Benchmark.recordDelivered(System.nanoTime())
                        deliveredThisFrame = true
                        // Per-layer framebuffers (Phase 2.1): when
                        // the preset wants layers and the core
                        // supports them, fetch the layer planes for
                        // this frame and hand them to the renderer.
                        // The composited Bitmap above is still
                        // delivered either way, so a failed layer
                        // fetch degrades to the Phase 1 picture.
                        deliverLayers()
                        // Tile dedup (Phase 2.2): after the layers,
                        // when the preset wants dedup and the core
                        // supports it, fetch the tile grids for this
                        // frame. A failed tile fetch just skips
                        // tiles for the frame — the layer path is
                        // untouched and the renderer falls back to
                        // the full-screen MMPX pass for the frame.
                        deliverTiles()
                        // Affine supersampling (Phase 2.5): after
                        // the tiles, when layers are on and the core
                        // supports it, fetch the VRAM + palette
                        // history for this frame. A failed affine
                        // fetch just skips affine data for the frame
                        // — the renderer falls back to the MMPX pass
                        // for affine layers.
                        deliverAffine()
                        // Affine sprites (alpha.63): after the
                        // affine data, when layers are on and the
                        // core supports it, fetch the OAM snapshot
                        // + sprite-index plane + generations for
                        // this frame. A failed OAM fetch just skips
                        // OAM data for the frame — the renderer
                        // falls back to the ScaleFX pass for affine
                        // sprites.
                        deliverOam()
                        // Alpha.43: emu work ends here — nativeRunFrame
                        // + the composited fetch + all four layer
                        // fetches. The render request below and the
                        // rewind snapshot are not emu work.
                        emuWorkNanos = System.nanoTime() - frameStart
                        // Alpha.22: the frame is fully delivered
                        // now (layers/tiles/affine/OAM all landed,
                        // or skipped when their toggles are off).
                        // Tell the renderer — the gate requests
                        // exactly one render for this frame, when
                        // the Bitmap has also landed.
                        onFrameComplete()
                        // Alpha.39 — rewind: one snapshot a second
                        // while the game runs and the control is
                        // visible (30 snapshots = 30 seconds). The
                        // capture happens here, between frames — no
                        // frame in flight, so the serialize is safe.
                        if (rewindControlVisible) {
                            framesSinceRewindCapture++
                            if (framesSinceRewindCapture >= RewindBuffer.CAPTURE_EVERY_FRAMES) {
                                framesSinceRewindCapture = 0
                                captureRewindSnapshot()
                            }
                        }
                    }
                }
            }
            val spent = System.nanoTime() - frameStart
            // Alpha.39 — the pace follows the play speed: FF
            // divides the interval (2x runs two frames in the time
            // of one), slow motion doubles it. The interval is
            // recomputed every frame, so a speed change takes
            // effect on the next frame, not the next game.
            val remaining = PlaySpeed.speedAdjustedIntervalNs(frameNanos, playSpeed) - spent
            if (remaining > 0) {
                // Alpha.43: the sleep the loop asked for, and how
                // much longer it actually slept. Two clock reads;
                // the overshoot is clamped at zero (an early wake
                // is not negative overshoot).
                sleepRequestedNanos = remaining
                val sleepStart = System.nanoTime()
                try {
                    Thread.sleep(remaining / 1_000_000, (remaining % 1_000_000).toInt())
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                sleepOvershootNanos =
                    (System.nanoTime() - sleepStart - remaining).coerceAtLeast(0L)
            }
            // Alpha.43: one phase record per delivered frame, after
            // its sleep — by now the GL draw for this frame has
            // normally completed (it runs during the sleep), so the
            // attached draw is normally this frame's. Paused frames
            // and frames the core did not deliver record nothing.
            if (deliveredThisFrame) {
                Benchmark.recordPhase(emuWorkNanos, sleepRequestedNanos, sleepOvershootNanos)
            }
        }
    }

    /**
     * Per-layer delivery for one frame (Phase 2.1). Turns core capture
     * on/off to match the preset, and when on and the core reports
     * layers available, fills the current layer buffer set and hands
     * it to [onLayers]. Never throws and never blocks the frame: any
     * failure just skips layers for this frame (the composited Bitmap
     * still carries the picture).
     */
    private fun deliverLayers() {
        val want = runCatching { layersEnabled() }.getOrDefault(false)
        if (want != layersActive) {
            runCatching { Bridge.nativeSetLayersEnabled(want) }
            layersActive = want
        }
        if (!want) return
        if (!runCatching { Bridge.nativeLayersAvailable() }.getOrDefault(false)) return
        val (buffers, meta) = layerBuffers()
        val ok = runCatching {
            Bridge.nativeGetLayers(
                buffers[0], buffers[1], buffers[2], buffers[3], buffers[4], meta,
            )
        }.getOrDefault(false)
        if (!ok) return
        onLayers(LayerFrame(buffers, meta))
        layerBackBuffer = 1 - layerBackBuffer
    }

    /**
     * Tile-dedup delivery for one frame (Phase 2.2). Runs after
     * [deliverLayers], only when layers are on and the preset wants
     * dedup — or dither inversion (Phase 3, 5.2), which needs the
     * same tile frame (grid + flags + HOFS for the palette plane).
     * When on and the core reports tiles available, fills the
     * current tile buffer set and hands it to [onTiles]. Never throws
     * and never blocks the frame: any failure just skips tiles for
     * this frame (the layer path is untouched — the renderer falls
     * back to the full-screen MMPX pass for the frame).
     */
    private fun deliverTiles() {
        if (!layersActive) return
        val wantDedup = runCatching { tileDedupEnabled() }.getOrDefault(false)
        val wantDither = runCatching { ditherInversionEnabled() }.getOrDefault(false)
        val wantDeband = runCatching { debandingEnabled() }.getOrDefault(false)
        if (!wantDedup && !wantDither && !wantDeband) return
        if (!runCatching { Bridge.nativeTilesAvailable() }.getOrDefault(false)) return
        val (grid, versions) = tileBuffers()
        val ok = runCatching {
            Bridge.nativeGetTiles(grid, versions)
        }.getOrDefault(false)
        if (!ok) return
        onTiles(TileFrame(grid, versions))
        tileBackBuffer = 1 - tileBackBuffer
    }

    /**
     * Affine-supersampling delivery for one frame (Phase 2.5). Runs
     * after [deliverTiles], only when layers are on. When the core
     * reports affine data available, fills the current affine buffer
     * set and hands it to [onAffine]. Never throws and never blocks
     * the frame: any failure just skips affine data for this frame
     * (the renderer falls back to the full-screen MMPX pass for
     * affine layers).
     */
    private fun deliverAffine() {
        if (!layersActive) return
        if (!runCatching { Bridge.nativeAffineAvailable() }.getOrDefault(false)) return
        val (vram, paletteHistory, versions) = affineBuffers()
        val ok = runCatching {
            Bridge.nativeGetAffine(vram, paletteHistory, versions)
        }.getOrDefault(false)
        if (!ok) return
        onAffine(AffineFrame(vram, paletteHistory, versions))
        affineBackBuffer = 1 - affineBackBuffer
    }

    /**
     * Affine-sprite delivery for one frame (alpha.63). Runs after
     * [deliverAffine], only when layers are on. When the core
     * reports OAM data available, fills the current OAM buffer set
     * and hands it to [onOam]. Never throws and never blocks the
     * frame: any failure just skips OAM data for this frame (the
     * renderer falls back to the ScaleFX pass — affine sprites
     * just take the 1x plane).
     *
     * The session also decides, from the decoded OAM, whether the
     * frame holds a renderable affine sprite at all
     * (OamDecode.hasRenderableAffineSprite): the GL thread skips
     * the sprite pass entirely when it does not. The decode reads
     * a duplicate of the snapshot buffer, so the GL thread's
     * upload position is untouched.
     */
    private fun deliverOam() {
        if (!layersActive) return
        if (!runCatching { Bridge.nativeOamAvailable() }.getOrDefault(false)) return
        val (oam, spriteIndex, generations) = oamBuffers()
        val ok = runCatching {
            Bridge.nativeGetOam(oam, spriteIndex, generations)
        }.getOrDefault(false)
        if (!ok) return
        val bytes = ByteArray(OamFrame.OAM_BYTES)
        val dup = oam.duplicate()
        dup.position(0)
        dup.get(bytes)
        val hasAffine = runCatching {
            hasRenderableAffineSprite(decodeOam(bytes))
        }.getOrDefault(false)
        onOam(OamFrame(oam, spriteIndex, generations, hasAffine))
        oamBackBuffer = 1 - oamBackBuffer
    }

    private fun frameIntervalNanos(avInfo: IntArray): Long {
        val fpsMilli = if (avInfo.size > 2) avInfo[2] else 0
        if (fpsMilli <= 0) return 16_741_000L // ~59.73 fps, the GBA rate.
        return 1_000_000_000_000L / fpsMilli
    }

    // Alpha.52 — the low-pass filter (bridge.cpp seeds it
    // "disabled", and nativeSetOption had zero callers): write the
    // core options. Alpha.58 — sound lock-in: the filter is always
    // ON (no toggle anymore), and the strength comes from the
    // stored slider value (5–95 in 5% steps, the core's own
    // declared values, default 60 — the seeded value, so the
    // sound is identical to alpha.57 with the filter on).
    // runCatching, like the other Bridge calls — a failed option
    // write must never stop a game from starting. The filter is
    // written first, then the range, once per game launch, after
    // the core is initialised and before the first frame runs.
    private fun applyLowPassFilter() {
        val settings = SettingsStore(appContext)
        runCatching {
            Bridge.nativeSetOption(
                LOW_PASS_FILTER_OPTION_KEY,
                lowPassFilterOptionValue(true),
            )
        }
        runCatching {
            Bridge.nativeSetOption(
                LOW_PASS_RANGE_OPTION_KEY,
                lowPassRangeOptionValue(settings.lowPassRangePercent),
            )
        }
    }

    // Alpha.61 — colour correction, wired on for real at last:
    // the bridge seeds mgba_color_correction OFF and nothing ever
    // called nativeSetOption for it, so the picture was raw
    // uncorrected GBA colour in every build before this one. The
    // profile is the stored ColourProfile (default Off — today's
    // picture, unchanged on update). Written once per game launch,
    // after the core is initialised and before the first frame,
    // next to applyLowPassFilter; setColourProfile is the live
    // flip the pause menu calls while a game runs. runCatching,
    // like the other Bridge calls — a failed option write must
    // never stop a game from starting.
    private fun applyColorCorrection() {
        setColourProfile(SettingsStore(appContext).colourProfile)
    }

    /** Apply a colour profile live: Off writes "OFF"; 2019 / 2026
     *  write "GBA" plus the profile key. The fork rebuilds its LUT
     *  when the type or the profile changes (it re-reads the
     *  options on GET_VARIABLE_UPDATE), so a flip takes effect on
     *  the next frame. Also persists the choice, so the next launch
     *  opens on it. */
    fun setColourProfile(profile: ColourProfile) {
        SettingsStore(appContext).colourProfile = profile
        runCatching {
            Bridge.nativeSetOption(
                COLOUR_CORRECTION_OPTION_KEY,
                colourCorrectionOptionValue(profile),
            )
        }
        if (profile != ColourProfile.OFF) {
            runCatching {
                Bridge.nativeSetOption(
                    COLOUR_PROFILE_OPTION_KEY,
                    colourProfileOptionValue(profile),
                )
            }
        }
    }

    // Alpha.55 — the MP2K HLE per-game switch: after the game is
    // loaded (the fork clears the hook and the enabled flag on
    // every load, so a pre-load call would be wiped) and before
    // the first frame, install the stored hook address — or
    // 0xFFFFFFFF for a game with no MP2K engine — then the
    // stored switch, hook first. runCatching, like
    // applyLowPassFilter: a failed call must never stop a game
    // from starting. The switch is OFF unless the game's preset
    // says on; a core without the API (an old pin) is skipped.
    private fun applyMp2kHle() {
        val preset = store.loadPreset(sha)
        runCatching {
            if (!Bridge.nativeMp2kAvailable()) return@runCatching
            Bridge.nativeSetMp2kHook(mp2kHookAddressOrDisabled(preset.mp2kHookAddress))
            Bridge.nativeSetMp2kEnabled(mp2kHleEnabled(preset.mp2kHleEnabled))
        }
    }

    /**
     * Alpha.55 — the pause-menu switch, live: the hook is
     * already installed, and the fork engages the HLE on the
     * next SoundMainRAM call when enabled, so flipping the
     * switch mid-game takes effect at once — no relaunch. The
     * choice is saved with the game's preset first, so a later
     * launch re-applies it; a failed native call never throws
     * and never loses the saved choice.
     */
    fun setMp2kHleEnabled(enabled: Boolean) {
        val preset = store.loadPreset(sha)
        store.savePreset(sha, preset.copy(mp2kHleEnabled = enabled))
        runCatching { Bridge.nativeSetMp2kEnabled(enabled) }
    }

    private fun startAudio(avInfo: IntArray, gen: Int) {
        val sampleRate = if (avInfo.size > 3 && avInfo[3] > 0) avInfo[3] else 48_000
        // S1 (alpha.24): a fresh gate for this track, created
        // synchronously here (on the emu thread, before the audio
        // thread exists) and captured by the thread below. The
        // thread's finally claims only this gate; a stale thread
        // from a previous session holds its own gate and can never
        // claim this one — the old shared gate let it do exactly
        // that, leaking the new track forever.
        val gate = AudioTrackReleaseGate()
        audioGate = gate
        audioThread = Thread({
            // S2 (alpha.24): Builder + play() run inside runCatching
            // — an exception here (bad sample rate, no audio device)
            // must post an error and exit the thread cleanly, never
            // kill the process through the uncaught-exception
            // handler.
            val track = runCatching {
                val minBuffer = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(4096)
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build(),
                    )
                    .setBufferSizeInBytes(minBuffer * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                    .also { it.play() }
            }.onFailure { e ->
                Log.w("AtomicSession", "audio track failed to start", e)
                setState(SessionState.Error("Audio could not be started."))
            }.getOrNull()
            if (track != null) {
                audioTrack = track
                // F17 (alpha.33): the Settings volume slider now
                // drives the track. Read once, at track creation;
                // a slider change applies on the next game launch,
                // like every other setting in this app. Caught: a
                // settings-read failure must never break audio.
                runCatching {
                    track.setVolume(volumeGain(SettingsStore(appContext).volumePercent))
                }
                val samples = ShortArray(2048)
                try {
                    while (running.get() && sessionGeneration.isCurrent(gen)) {
                        if (paused.get()) {
                            try {
                                Thread.sleep(10)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                            continue
                        }
                        val frames = runCatching {
                            Bridge.nativeReadAudio(samples, samples.size / 2)
                        }.getOrDefault(0)
                        if (frames > 0) {
                            // S2 (alpha.24): a failed write ends
                            // audio cleanly (log + break) instead of
                            // escaping to the uncaught-exception
                            // handler and killing the process. The
                            // game keeps running; only the audio
                            // stops.
                            val written = runCatching {
                                track.write(samples, 0, frames * 2)
                            }.getOrDefault(AudioTrack.ERROR_INVALID_OPERATION)
                            if (written < 0) {
                                Log.w("AtomicSession", "audio write failed ($written); stopping audio")
                                break
                            }
                        } else {
                            try {
                                Thread.sleep(2)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                        }
                    }
                } finally {
                    // Single owner (alpha.11 crash fix): this thread
                    // releases its own track on exit, exactly once.
                    // stop() never calls stop() on a track this thread
                    // may already have released.
                    releaseAudioTrackOnce(track, gate)
                }
            }
            // If no track was created, there is nothing to own and
            // no gate claim to make; the gate stays unclaimed and
            // the next start arms a fresh one.
        }, "atomic-audio").apply { start() }
    }

    private fun writeBatterySave() {
        if (!coreReady.get()) return
        val saveRamSize = runCatching { Bridge.nativeSaveRamSize() }
            .onFailure {
                Log.w("AtomicSession", "battery save (save RAM) size read failed", it)
            }
            .getOrDefault(0)
        val rtcSize = runCatching { Bridge.nativeRtcSize() }
            .onFailure {
                Log.w("AtomicSession", "battery save (RTC) size read failed", it)
            }
            .getOrDefault(0)
        writeBatterySaveData(
            saveRamSize = saveRamSize,
            readSaveRam = { Bridge.nativeReadSaveRam(it) },
            writeSaveRam = {
                store.savesDir.mkdirs()
                // Atomic write (audit S8/F9): a crash mid-write
                // leaves the previous save intact. A failed write
                // throws so writeBatterySaveData logs it instead of
                // treating a silent false as success.
                if (!writeFileAtomically(store.saveRamFile(sha), it)) {
                    throw java.io.IOException("atomic battery-save write failed")
                }
            },
            rtcSize = rtcSize,
            readRtc = { Bridge.nativeReadRtc(it) },
            writeRtc = {
                store.savesDir.mkdirs()
                if (!writeFileAtomically(store.rtcFile(sha), it)) {
                    throw java.io.IOException("atomic RTC write failed")
                }
            },
        )
    }

    private fun restoreBatterySave() {
        runCatching {
            val save = store.saveRamFile(sha)
            if (save.exists()) Bridge.nativeWriteSaveRam(save.readBytes())
            val rtc = store.rtcFile(sha)
            if (rtc.exists()) Bridge.nativeWriteRtc(rtc.readBytes())
        }
    }
}
