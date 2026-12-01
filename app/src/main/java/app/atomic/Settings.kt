package app.atomic

import android.content.Context
import android.content.SharedPreferences
import android.os.Vibrator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Atomic — settings, licences, about, developer.
//
// Display choices are locked in alpha.58 (Robert 2026-11-19
// 12:15: "all the graphics toggles will be on by default and the
// toggles removed. The only choice is Auto, 1080, or 4k. This is
// because the remastered look is the app."): the remastered
// picture — ScaleFX, colour correction 50%, de-dither, per-layer
// framebuffers, temporal stabilisation, dither inversion,
// debanding, all on — is the app, and the only remaining picture
// choice is the render resolution. The locked values live in
// LockedDisplay (Store.kt), the single source of truth; the
// getters below return those constants, and stored non-default
// values are left in SharedPreferences, ignored. The low-pass
// filter is likewise always on (Robert 12:17), with only a
// strength slider. A per-game preset overrides nothing locked
// (see Store.kt) — except render resolution, which is global
// only in this build.
// SPDX-License-Identifier: GPL-3.0-or-later

const val CORE_PIN = "6ce6b0bc9c9c33fc024cbdbfbcbb9db139c028e8"
const val CORE_VERSION = "mGBA 0.11.0"
const val CORE_FORK_URL = "https://github.com/DocBobert6/mgba"
const val APP_VERSION = "0.1.0-alpha.70"

/**
 * Overlay control settings (alpha.39): every control key and its
 * factory default, in one place. Pure Kotlin, no Android APIs, so
 * the reset coverage pins in the tests: [RESET_VALUES] is the
 * single source of truth for [SettingsStore.resetControlsToDefaults]
 * — the reset iterates this map, so it cannot silently omit a
 * field the way Poing!'s "Reset player settings" omitted five
 * (audit bug 8). A new control setting must be added here to be
 * resettable; the test asserts the map holds every documented
 * control key.
 */
object ControlSettings {
    const val KEY_HAPTICS_ENABLED = "haptics_enabled"
    const val KEY_HAPTIC_STRENGTH = "haptic_strength"
    const val KEY_LEFT_CONTROL = "left_control"
    const val KEY_STICK_DEAD_ZONE_PCT = "stick_dead_zone_pct"
    const val KEY_PROPORTIONAL_STEERING = "proportional_steering"
    const val KEY_FF_VISIBLE = "ff_visible"
    const val KEY_FF_SPEED = "ff_speed"
    const val KEY_SLOW_VISIBLE = "slow_visible"
    const val KEY_REWIND_VISIBLE = "rewind_visible"
    const val KEY_RACING_GLOBAL = "racing_global"
    const val KEY_EDITOR_SNAP = "editor_snap"
    const val KEY_EDITOR_TOGETHER = "editor_together"

    const val DEFAULT_HAPTICS_ENABLED = true
    const val DEFAULT_HAPTIC_STRENGTH = 100
    const val DEFAULT_LEFT_CONTROL = "dpad"
    const val DEFAULT_STICK_DEAD_ZONE_PCT = 22
    const val DEFAULT_PROPORTIONAL_STEERING = false
    const val DEFAULT_FF_VISIBLE = false
    const val DEFAULT_FF_SPEED = 2
    const val DEFAULT_SLOW_VISIBLE = false
    const val DEFAULT_REWIND_VISIBLE = false
    const val DEFAULT_RACING_GLOBAL = false
    const val DEFAULT_EDITOR_SNAP = true
    const val DEFAULT_EDITOR_TOGETHER = true
    /** The factory layout, as a default-layout key (alpha.57). */
    const val DEFAULT_LAYOUT_FACTORY = "factory"

    /** Every control key, mapped to its factory default. The reset iterates this map. */
    val RESET_VALUES: Map<String, Any> = mapOf(
        KEY_HAPTICS_ENABLED to DEFAULT_HAPTICS_ENABLED,
        KEY_HAPTIC_STRENGTH to DEFAULT_HAPTIC_STRENGTH,
        KEY_LEFT_CONTROL to DEFAULT_LEFT_CONTROL,
        KEY_STICK_DEAD_ZONE_PCT to DEFAULT_STICK_DEAD_ZONE_PCT,
        KEY_PROPORTIONAL_STEERING to DEFAULT_PROPORTIONAL_STEERING,
        KEY_FF_VISIBLE to DEFAULT_FF_VISIBLE,
        KEY_FF_SPEED to DEFAULT_FF_SPEED,
        KEY_SLOW_VISIBLE to DEFAULT_SLOW_VISIBLE,
        KEY_REWIND_VISIBLE to DEFAULT_REWIND_VISIBLE,
        KEY_RACING_GLOBAL to DEFAULT_RACING_GLOBAL,
        KEY_EDITOR_SNAP to DEFAULT_EDITOR_SNAP,
        KEY_EDITOR_TOGETHER to DEFAULT_EDITOR_TOGETHER,
    )

    /** A stored FF speed (2, 3 or 4) as a PlaySpeed; anything else is normal speed. */
    fun ffSpeedFromStored(stored: Int): PlaySpeed = PlaySpeed.fromMultiplier(stored)
}

/** Global settings, backed by SharedPreferences.
 *
 *  Alpha.58 lock-in: the locked display properties below are
 *  read-only `val`s returning [LockedDisplay] — no code path can
 *  set a locked value to anything else. A stored non-default value
 *  under the old keys is left in SharedPreferences, ignored. */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)

    /** Upscaler — LOCKED (alpha.58): ScaleFX. The picture he
     *  praised was ScaleFX; the choice is gone, the value stays. */
    val upscaler: String
        get() = LockedDisplay.UPSCALER

    /** Colour correction strength — LOCKED (alpha.58): 50%.
     *  The slider was binary (anything above 0 is the full
     *  correction), so 50 keeps the full correction on. */
    val colorCorrectionPercent: Int
        get() = (LockedDisplay.COLOR_CORRECTION * 100).toInt()

    /** De-dither — LOCKED ON (alpha.58). */
    val deDither: Boolean
        get() = LockedDisplay.DE_DITHER

    /**
     * Render resolution (alpha.7): "auto" (follows the display),
     * "1080p" (locks the 6.75x internal path) or "4k" (forces the
     * 13.5x internal render, downsampled to the panel on a 1080p
     * display). Default Auto. Applies on the next game launch, like
     * the other display settings. KEPT (alpha.58): the only
     * remaining picture choice.
     */
    var renderResolution: String
        get() = prefs.getString(KEY_RENDER_RESOLUTION, PresetStore.RESOLUTION_AUTO)
            ?.takeIf { it in PresetStore.RESOLUTIONS } ?: PresetStore.RESOLUTION_AUTO
        set(value) = prefs.edit().putString(
            KEY_RENDER_RESOLUTION,
            value.takeIf { it in PresetStore.RESOLUTIONS } ?: PresetStore.RESOLUTION_AUTO,
        ).apply()

    /**
     * Per-layer framebuffers (Phase 2.1): composite the BG/OBJ layers
     * on the GPU at display resolution instead of upscaling the
     * composited frame. LOCKED ON (alpha.58): the layer chain is
     * the default picture.
     */
    val layersEnabled: Boolean
        get() = LockedDisplay.LAYERS_ENABLED

    /**
     * Tile dedup (Phase 2.2): upscale each unique 8x8 tile once and
     * reuse it everywhere, instead of MMPX-upscaling whole layers.
     * Pure performance win — the picture is pixel-identical to the
     * layer path. Default ON (alpha.61: the fill-cap fix proved it
     * safe, and Robert approved the flip after passing the
     * alpha.59 device gate with dedup on). Inert when layers are
     * off. Applies on the next game launch, like the other display
     * settings. A per-game preset may override it. KEPT
     * (alpha.58): the toggle stays.
     */
    var tileDedupEnabled: Boolean
        get() = prefs.getBoolean(KEY_TILE_DEDUP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TILE_DEDUP_ENABLED, value).apply()

    /**
     * Colour profile (alpha.61): Off / 2019 / 2026 re-scan. The
     * core's colour correction, wired on for real — Off keeps
     * today's picture (the correction was never enabled before
     * this build), 2019 is the original GBA curve, 2026 is the
     * April 2026 re-measured colours. Default Off. A stored
     * unknown value reads as Off. Applies on the next game
     * launch; the pause menu flips it live.
     */
    var colourProfile: ColourProfile
        get() = ColourProfile.fromStored(prefs.getString(KEY_COLOUR_PROFILE, ColourProfile.OFF.stored))
        set(value) = prefs.edit().putString(KEY_COLOUR_PROFILE, value.stored).apply()

    /**
     * Temporal stabilisation (Phase 3, 5.5): reuse the previous
     * frame's upscaled layer when nothing on it changed, instead
     * of re-upscaling it every frame. Same picture — less GPU
     * work. LOCKED ON (alpha.58).
     */
    val temporalStabilisationEnabled: Boolean
        get() = LockedDisplay.TEMPORAL_STABILISATION_ENABLED

    /**
     * Dither inversion (Phase 3, 5.2): replace checkerboard dither
     * on background layers with the exact intended colour — smoother
     * gradients on dithered games. LOCKED ON (alpha.58).
     */
    val ditherInversionEnabled: Boolean
        get() = LockedDisplay.DITHER_INVERSION_ENABLED

    /**
     * Debanding (Phase 3, gated): smooth the visible steps in large
     * gradients (skies, fades) that come from only 32 levels per
     * channel — detected in palette space, applied only to true
     * gradients, never blindly. LOCKED ON (alpha.58).
     */
    val debandingEnabled: Boolean
        get() = LockedDisplay.DEBANDING_ENABLED

    /** Audio volume, 0..100 percent. Wired in alpha.33 (F17): the
     *  session reads this when it builds its AudioTrack and calls
     *  setVolume. Applies on the next game launch, like the other
     *  settings. */
    var volumePercent: Int
        get() = prefs.getInt(KEY_VOLUME, 80).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_VOLUME, value.coerceIn(0, 100)).apply()

    /** Low-pass audio filter strength (alpha.58 — sound lock-in):
     *  the filter itself is always on (Robert 2026-11-19 12:17:
     *  "Low pass will be on and no toggle to turn off with only
     *  the strength slider"), and this slider — 5–95 in 5% steps,
     *  the core's own declared values — sets how strongly it
     *  softens the harsh top end. Default 60, the core's seeded
     *  value, so the sound is identical to alpha.57 with the
     *  filter on. The session applies it once per game launch,
     *  after the core is initialised and before the first frame
     *  runs. A stored value outside the range, or off the 5%
     *  steps, is coerced on read. The old on/off toggle's stored
     *  value (KEY_LOW_PASS_ENABLED) is left in SharedPreferences,
     *  ignored. */
    var lowPassRangePercent: Int
        get() = coerceLowPassRange(prefs.getInt(KEY_LOW_PASS_RANGE, DEFAULT_LOW_PASS_RANGE))
        set(value) = prefs.edit().putInt(KEY_LOW_PASS_RANGE, coerceLowPassRange(value)).apply()

    /** Live fps counter in the player overlay (alpha.54): a small
     *  delivered-fps readout at the top of the screen while playing.
     *  Default OFF — normal play stays clean. The benchmark live
     *  line takes precedence during a capture. The counter polls
     *  twice a second and re-reads this setting, so it applies
     *  live, not only on the next launch. */
    var fpsCounterEnabled: Boolean
        get() = prefs.getBoolean(KEY_FPS_COUNTER, FPS_COUNTER_DEFAULT_ENABLED)
        set(value) = prefs.edit().putBoolean(KEY_FPS_COUNTER, value).apply()

    /**
     * Cover art (alpha.56): fetch real box art for the library
     * tiles. Default ON — with the bundled index and the Wi-Fi
     * gate the cost is ~0 on first open. Off stops all fetching;
     * tiles keep whatever art is already on disk.
     */
    var coverArtEnabled: Boolean
        get() = prefs.getBoolean(KEY_COVER_ART_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_COVER_ART_ENABLED, value).apply()

    /**
     * Cover art (alpha.56): download box art over mobile data.
     * Default OFF — unmetered Wi-Fi only. Robert's weekly data
     * budget is the reason; the toggle is the opt-in.
     */
    var coverArtMobileData: Boolean
        get() = prefs.getBoolean(KEY_COVER_ART_MOBILE_DATA, false)
        set(value) = prefs.edit().putBoolean(KEY_COVER_ART_MOBILE_DATA, value).apply()

    // ---- Overlay controls (alpha.39) ----
    //
    // The touch overlay's global settings. Per-game overrides live
    // in the control-layout store (sidecar files), not here. Every
    // setting applies on the next game launch, like the display
    // settings — the player snapshots them when a game starts.
    // Defaults are the audit's recommended ones (audit §5):
    // D-pad; haptics ON, strength 100; stick dead zone 22%;
    // steering OFF; FF / slow motion / rewind hidden; FF speed 2x.

    /** Haptics on/off (global). Default ON. */
    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_HAPTICS_ENABLED, ControlSettings.DEFAULT_HAPTICS_ENABLED)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_HAPTICS_ENABLED, value).apply()

    /** Haptic strength, 0..100. Default 100; 0 is silent, like the toggle off. */
    var hapticStrength: Int
        get() = prefs.getInt(ControlSettings.KEY_HAPTIC_STRENGTH, ControlSettings.DEFAULT_HAPTIC_STRENGTH).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(ControlSettings.KEY_HAPTIC_STRENGTH, value.coerceIn(0, 100)).apply()

    /** The control in the left-hand slot, globally. Default D-pad. */
    var leftControl: LeftControl
        get() = leftControlFromName(prefs.getString(ControlSettings.KEY_LEFT_CONTROL, ControlSettings.DEFAULT_LEFT_CONTROL))
        set(value) = prefs.edit().putString(ControlSettings.KEY_LEFT_CONTROL, value.name.lowercase()).apply()

    /** Joystick dead zone, 0..50 percent. Default 22. The D-pad keeps its own fixed 0.22. */
    var stickDeadZonePct: Int
        get() = prefs.getInt(ControlSettings.KEY_STICK_DEAD_ZONE_PCT, ControlSettings.DEFAULT_STICK_DEAD_ZONE_PCT)
            .coerceIn(StickInput.DEAD_ZONE_MIN_PCT, StickInput.DEAD_ZONE_MAX_PCT)
        set(value) = prefs.edit().putInt(
            ControlSettings.KEY_STICK_DEAD_ZONE_PCT,
            value.coerceIn(StickInput.DEAD_ZONE_MIN_PCT, StickInput.DEAD_ZONE_MAX_PCT),
        ).apply()

    /** Proportional steering (stick-only), globally. Default OFF — opt-in per racing game. */
    var proportionalSteering: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_PROPORTIONAL_STEERING, ControlSettings.DEFAULT_PROPORTIONAL_STEERING)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_PROPORTIONAL_STEERING, value).apply()

    /** Fast-forward button visible in the overlay. Default OFF (hidden). */
    var ffVisible: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_FF_VISIBLE, ControlSettings.DEFAULT_FF_VISIBLE)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_FF_VISIBLE, value).apply()

    /** Fast-forward speed multiplier (2, 3 or 4). Default 2. */
    var ffSpeed: Int
        get() = prefs.getInt(ControlSettings.KEY_FF_SPEED, ControlSettings.DEFAULT_FF_SPEED)
            .takeIf { it in 2..4 } ?: ControlSettings.DEFAULT_FF_SPEED
        set(value) = prefs.edit().putInt(
            ControlSettings.KEY_FF_SPEED,
            value.takeIf { it in 2..4 } ?: ControlSettings.DEFAULT_FF_SPEED,
        ).apply()

    /**
     * Slow-motion (0.5x) button visible in the overlay. Default OFF
     * (hidden). A SEPARATE flag from FF (audit bug 7) — Poing!
     * gated both on one toggle, so there was no way to show slow
     * motion without fast-forward.
     */
    var slowVisible: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_SLOW_VISIBLE, ControlSettings.DEFAULT_SLOW_VISIBLE)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_SLOW_VISIBLE, value).apply()

    /** Rewind button visible in the overlay. Default OFF (hidden). */
    var rewindVisible: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_REWIND_VISIBLE, ControlSettings.DEFAULT_REWIND_VISIBLE)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_REWIND_VISIBLE, value).apply()

    /**
     * Racing mode, globally (audit §6, secondary): when ON, the
     * three global defaults are the racing set (stick, 30% dead
     * zone, steering on). When OFF, they are the factory defaults.
     * Per-game opt-in lives in the layout editor and overrides
     * this per game. Default OFF.
     */
    var racingGlobal: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_RACING_GLOBAL, ControlSettings.DEFAULT_RACING_GLOBAL)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_RACING_GLOBAL, value).apply()

    /** Layout editor: snap to the 8dp grid. Default ON. Persisted (audit bug 17). */
    var editorSnap: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_EDITOR_SNAP, ControlSettings.DEFAULT_EDITOR_SNAP)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_EDITOR_SNAP, value).apply()

    /** Layout editor: move clusters together. Default ON. Persisted (audit bug 17). */
    var editorTogether: Boolean
        get() = prefs.getBoolean(ControlSettings.KEY_EDITOR_TOGETHER, ControlSettings.DEFAULT_EDITOR_TOGETHER)
        set(value) = prefs.edit().putBoolean(ControlSettings.KEY_EDITOR_TOGETHER, value).apply()

    /**
     * Reset every overlay control setting to its factory default
     * (audit bug 8). Iterates [ControlSettings.RESET_VALUES], so
     * no field can be silently omitted — the map is the reset.
     */
    fun resetControlsToDefaults() {
        val edit = prefs.edit()
        for ((key, default) in ControlSettings.RESET_VALUES) {
            when (default) {
                is Boolean -> edit.putBoolean(key, default)
                is Int -> edit.putInt(key, default)
                is String -> edit.putString(key, default)
            }
        }
        edit.apply()
    }

    fun globalDefaults(): GlobalDisplayDefaults = GlobalDisplayDefaults(
        upscaler = upscaler,
        colorCorrection = colorCorrectionPercent / 100f,
        deDither = deDither,
        renderResolution = renderResolution,
        layersEnabled = layersEnabled,
        tileDedupEnabled = tileDedupEnabled,
        temporalStabilisationEnabled = temporalStabilisationEnabled,
        ditherInversionEnabled = ditherInversionEnabled,
        debandingEnabled = debandingEnabled,
    )

    companion object {
        // Alpha.58 lock-in: the stored values under the locked
        // keys below are IGNORED — the getters return LockedDisplay
        // instead. The keys stay so the stored values are named,
        // not silently forgotten.
        const val KEY_UPSCALER = "upscaler"
        const val KEY_COLOR_CORRECTION = "color_correction"
        const val KEY_COLOUR_PROFILE = "colour_profile"
        const val KEY_DE_DITHER = "de_dither"
        const val KEY_RENDER_RESOLUTION = "render_resolution"
        const val KEY_LAYERS_ENABLED = "layers_enabled"
        const val KEY_TILE_DEDUP_ENABLED = "tile_dedup_enabled"
        const val KEY_TEMPORAL_STABILISATION_ENABLED = "temporal_stabilisation_enabled"
        const val KEY_DITHER_INVERSION_ENABLED = "dither_inversion_enabled"
        const val KEY_DEBANDING_ENABLED = "debanding_enabled"
        const val KEY_VOLUME = "volume"
        // Alpha.52 on/off toggle, superseded alpha.58 by the
        // strength slider: the stored value is ignored, the filter
        // is always on.
        const val KEY_LOW_PASS_ENABLED = "low_pass_filter"
        const val KEY_LOW_PASS_RANGE = "low_pass_range"
        const val KEY_FPS_COUNTER = "fps_counter"
        const val KEY_COVER_ART_ENABLED = "cover_art_enabled"
        const val KEY_COVER_ART_MOBILE_DATA = "cover_art_mobile_data"
    }
}

/**
 * Clear-saved-states notice (alpha.33, audit F17): the Settings
 * screen shows the honest outcome of store.clearStates() instead of
 * always claiming success. Pure, so both branches are host-testable.
 */
internal fun clearStatesNotice(cleared: Boolean): String = if (cleared) "Saved states cleared" else "Could not clear saved states"

@Composable
fun SettingsScreen(
    store: AtomicStore,
    onOpenLicences: () -> Unit,
    onOpenDev: () -> Unit,
    onOpenTrace: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    // Alpha.56 — the app-scoped cover repository, for the Cover
    // art section's index state and manual refresh.
    coverRepository: CoverRepository,
) {
    val context = LocalContext.current
    val settings = remember { SettingsStore(context.applicationContext) }
    // Alpha.58 lock-in: the only remaining picture choice is the
    // render resolution. The locked display values (upscaler,
    // colour correction, de-dither, layers, temporal, dither
    // inversion, debanding) have no state here — the store returns
    // the locked constants, and the rows are gone.
    var renderResolution by remember { mutableStateOf(settings.renderResolution) }
    var tileDedupEnabled by remember { mutableStateOf(settings.tileDedupEnabled) }
    var colourProfile by remember { mutableStateOf(settings.colourProfile) }
    var volume by remember { mutableFloatStateOf(settings.volumePercent.toFloat()) }
    var lowPassRange by remember { mutableFloatStateOf(settings.lowPassRangePercent.toFloat()) }
    var fpsCounterEnabled by remember { mutableStateOf(settings.fpsCounterEnabled) }
    // Alpha.56 — cover art toggles, snapshot at screen open like
    // the display settings above. A change writes through to the
    // store immediately; the library re-reads them on entry.
    var coverArtEnabled by remember { mutableStateOf(settings.coverArtEnabled) }
    var coverArtMobileData by remember { mutableStateOf(settings.coverArtMobileData) }
    val coverScope = rememberCoroutineScope()
    val coverIndexInfo by coverRepository.indexInfo.collectAsState()
    val coverGateReading = readCoverArtGate(context.applicationContext, coverArtMobileData)
    var notice by remember { mutableStateOf<String?>(null) }
    // Overlay controls (alpha.39): snapshot at screen open, like
    // the display settings above. A change writes through to the
    // store immediately and applies on the next game launch.
    var hapticsEnabled by remember { mutableStateOf(settings.hapticsEnabled) }
    var hapticStrength by remember { mutableFloatStateOf(settings.hapticStrength.toFloat()) }
    // Alpha.41 haptics probe: the same construction the game uses
    // (GameScreen.kt) — the same vibrator from context, the same
    // enabled + strength read from the store — so a probe fire is
    // the game's fire, reported. Rebuilt when the toggle or the
    // slider moves, so the probe always uses the current settings;
    // the facts are re-read with it.
    val probeVibrator = remember { context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator }
    val probeHaptics = remember(hapticsEnabled, hapticStrength) {
        Haptics(probeVibrator, hapticsEnabled, hapticStrength.toInt())
    }
    val probeFacts = remember(probeHaptics) { probeHaptics.probeFacts() }
    var probeOutcomes by remember { mutableStateOf<Map<String, HapticsFireOutcome>>(emptyMap()) }
    var leftControl by remember { mutableStateOf(settings.leftControl) }
    var stickDeadZone by remember { mutableFloatStateOf(settings.stickDeadZonePct.toFloat()) }
    var steering by remember { mutableStateOf(settings.proportionalSteering) }
    var ffVisible by remember { mutableStateOf(settings.ffVisible) }
    var ffSpeed by remember { mutableStateOf(settings.ffSpeed) }
    var slowVisible by remember { mutableStateOf(settings.slowVisible) }
    var rewindVisible by remember { mutableStateOf(settings.rewindVisible) }
    var racingGlobal by remember { mutableStateOf(settings.racingGlobal) }
    // Alpha.60 — the default overlay layout lives in its own
    // file now (ControlLayoutStore's "default" base), edited
    // directly from this screen. No stored key, no picker.
    var editingDefaultLayout by remember { mutableStateOf(false) }
    val layoutStore = remember { ControlLayoutStore(File(context.applicationContext.filesDir, "control-layouts")) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        SettingsTopBar(title = "Settings", onBack = onBack)
        Spacer(Modifier.height(16.dp))

        SectionTitle("Display")
        // Alpha.58 lock-in: the remastered look is the app — the
        // upscaler choice, colour slider, de-dither, per-layer
        // framebuffers, temporal stabilisation, dither inversion
        // and debanding rows are gone. The only picture choice
        // left is the render resolution.
        Text(
            "Render resolution",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        ResolutionSelector(
            selected = renderResolution,
            onSelect = { choice ->
                renderResolution = choice
                settings.renderResolution = choice
            },
        )
        Text(
            "Auto follows the display. 4K renders at 3240x2160 and " +
                "downsamples to the panel — sharper on a 1080p screen, " +
                "heavier on the GPU. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Tile dedup",
            checked = tileDedupEnabled,
            onChange = {
                tileDedupEnabled = it
                settings.tileDedupEnabled = it
            },
        )
        Text(
            "Upscales each unique 8x8 tile once and reuses it everywhere, " +
                "instead of upscaling whole layers. Same picture — faster. " +
                "Needs per-layer framebuffers on. On by default since " +
                "alpha.61. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        // Alpha.61 — colour profile: the core's colour correction,
        // wired on for real. Off keeps today's picture; 2019 is the
        // original GBA correction; 2026 is the April 2026 re-measured
        // colours. Applies on the next launch from here — or live
        // from the pause menu while you play.
        Text(
            "Colour profile",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ColourProfile.entries.forEach { profile ->
                ChainOption(
                    label = profile.label,
                    value = profile.stored,
                    selected = colourProfile.stored,
                    onSelect = {
                        colourProfile = ColourProfile.fromStored(it)
                        settings.colourProfile = colourProfile
                    },
                )
            }
        }
        Text(
            "Off keeps today's picture. 2019 is the original GBA colour " +
                "correction; 2026 is the April 2026 re-measured colours. " +
                "Applies on the next launch — or live from the pause menu " +
                "while you play.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "FPS counter",
            checked = fpsCounterEnabled,
            onChange = {
                fpsCounterEnabled = it
                settings.fpsCounterEnabled = it
            },
        )
        Text(
            "Shows a live frame-rate counter on screen while you " +
                "play. Off by default. The benchmark line shows " +
                "instead during a capture.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Cover art")
        ToggleRow(
            label = "Fetch cover art",
            checked = coverArtEnabled,
            onChange = {
                coverArtEnabled = it
                settings.coverArtEnabled = it
            },
        )
        Text(
            "Shows each game's real box art on its library tile, " +
                "fetched from the libretro-thumbnails collection. " +
                "Off stops fetching; tiles keep the art already on disk.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Download over mobile data",
            checked = coverArtMobileData,
            onChange = {
                coverArtMobileData = it
                settings.coverArtMobileData = it
            },
        )
        Text(
            "Off by default: box art downloads on unmetered Wi-Fi " +
                "only. The art comes from raw.githubusercontent.com; " +
                "the index is a snapshot bundled with the app.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        val coverInfo = coverIndexInfo
        Text(
            if (coverInfo != null) {
                "Index: ${coverInfo.entries} box arts, snapshot " +
                    coverInfo.snapshotDate +
                    if (coverInfo.fromCache) " (refreshed copy)" else " (bundled)"
            } else {
                "Index: not loaded yet"
            },
            color = AtomicColors.muted,
            fontSize = 13.sp,
            style = AtomicMono,
            modifier = Modifier.padding(top = 8.dp),
        )
        coverInfo?.lastRefreshDetail?.let { detail ->
            Text(
                "Last refresh: $detail",
                color = AtomicColors.muted,
                fontSize = 13.sp,
                style = AtomicMono,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Text(
            if (coverGateReading.gate == CoverArtGate.OPEN) {
                "Fetching over " +
                    if (coverGateReading.onMobileData) "mobile data" else "Wi-Fi"
            } else {
                "Fetching paused: " +
                    coverGateLabel(coverGateReading.gate, coverGateReading.onMobileData)
            },
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        Button(
            onClick = { coverScope.launch { coverRepository.refreshIndex(manual = true) } },
            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Text("Refresh index", color = AtomicColors.onBackground)
        }

        SectionTitle("Audio")
        SliderRow(
            label = "Volume",
            value = volume,
            valueText = "${volume.toInt()}%",
            onChange = { volume = it },
            onDone = { settings.volumePercent = volume.toInt() },
        )
        SliderRow(
            label = "Low-pass strength",
            value = lowPassRange,
            valueText = "${lowPassRange.toInt()}%",
            valueRange = LOW_PASS_RANGE_MIN.toFloat()..LOW_PASS_RANGE_MAX.toFloat(),
            onChange = { lowPassRange = it },
            onDone = {
                val stepped = coerceLowPassRange(lowPassRange.toInt())
                lowPassRange = stepped.toFloat()
                settings.lowPassRangePercent = stepped
            },
        )
        Text(
            "The low-pass filter is always on — it softens the " +
                "harsh top end the sound core's own authors " +
                "identified. This slider sets how strongly: a higher " +
                "value softens more. 60% is the core's own default. " +
                "Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Controls")
        ToggleRow(
            label = "Haptics",
            checked = hapticsEnabled,
            onChange = {
                hapticsEnabled = it
                settings.hapticsEnabled = it
            },
        )
        SliderRow(
            label = "Haptic strength",
            value = hapticStrength,
            valueText = "${hapticStrength.toInt()}%",
            onChange = { hapticStrength = it },
            onDone = {
                val stepped = ((hapticStrength / 5).roundToInt() * 5).coerceIn(0, 100)
                hapticStrength = stepped.toFloat()
                settings.hapticStrength = stepped
            },
        )
        Text(
            "A short click for every button — A/B full, Start/Select lighter, D-pad and stick tick on direction change, L/R click plus a low thud. 0 is silent, like the toggle off. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        // Alpha.41 haptics probe (diagnostic, not a fix): one
        // button per effect, each firing that exact Haptics method
        // on the real vibrator through the probe engine above.
        // The word next to each button is what happened the last
        // time it fired. The game itself stays silent — only this
        // screen reports.
        Text(
            "Test haptics",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        Text(
            "Tap a button to fire that effect on the real vibrator, through the haptics settings above. The word next to each button is what happened the last time it fired: Played, Rejected (haptics off, strength 0, or no vibrator), or Threw (the phone refused the effect). The lines below are what the phone itself reports.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        HapticsProbeRow(
            label = "Press click (A/B)",
            outcome = probeOutcomes["click"],
            onFire = { probeOutcomes = probeOutcomes + ("click" to probeHaptics.click()) },
        )
        HapticsProbeRow(
            label = "Light click (Start/Select)",
            outcome = probeOutcomes["light"],
            onFire = { probeOutcomes = probeOutcomes + ("light" to probeHaptics.lightClick()) },
        )
        HapticsProbeRow(
            label = "Roll tick (D-pad / stick)",
            outcome = probeOutcomes["tick"],
            onFire = { probeOutcomes = probeOutcomes + ("tick" to probeHaptics.directionTick()) },
        )
        HapticsProbeRow(
            label = "Release tick",
            outcome = probeOutcomes["release"],
            onFire = { probeOutcomes = probeOutcomes + ("release" to probeHaptics.releaseTick()) },
        )
        HapticsProbeRow(
            label = "Shoulder click + thud (L/R)",
            outcome = probeOutcomes["shoulder"],
            onFire = { probeOutcomes = probeOutcomes + ("shoulder" to probeHaptics.shoulderClick()) },
        )
        HapticsProbeRow(
            label = "Envelope click",
            outcome = probeOutcomes["envelope"],
            onFire = { probeOutcomes = probeOutcomes + ("envelope" to probeHaptics.envelopeClick()) },
        )
        Spacer(Modifier.height(8.dp))
        for (line in hapticsProbeFactsText(probeFacts)) {
            Text(line, color = AtomicColors.muted, fontSize = 13.sp, style = AtomicMono)
        }
        Text(
            "Left control",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChainOption(
                label = "D-pad",
                value = "dpad",
                selected = if (leftControl == LeftControl.DPAD) "dpad" else "stick",
                onSelect = {
                    leftControl = LeftControl.DPAD
                    settings.leftControl = LeftControl.DPAD
                },
            )
            ChainOption(
                label = "Joystick",
                value = "stick",
                selected = if (leftControl == LeftControl.DPAD) "dpad" else "stick",
                onSelect = {
                    leftControl = LeftControl.STICK
                    settings.leftControl = LeftControl.STICK
                },
            )
        }
        SliderRow(
            label = "Joystick dead zone",
            value = stickDeadZone,
            valueText = "${stickDeadZone.toInt()}%",
            valueRange = 0f..50f,
            onChange = { stickDeadZone = it },
            onDone = {
                val stepped = ((stickDeadZone / 5).roundToInt() * 5)
                    .coerceIn(StickInput.DEAD_ZONE_MIN_PCT, StickInput.DEAD_ZONE_MAX_PCT)
                stickDeadZone = stepped.toFloat()
                settings.stickDeadZonePct = stepped
            },
        )
        Text(
            "How far the stick must move from centre before a direction counts. A bigger zone means a wider neutral area in the middle of the stick. The D-pad keeps its own fixed dead zone. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Proportional steering",
            checked = steering,
            enabled = leftControl == LeftControl.STICK,
            onChange = {
                steering = it
                settings.proportionalSteering = it
            },
        )
        Text(
            "Only applies with the joystick: how far you push the stick controls how much steering the game gets — a slight push pulses the direction gently, full deflection holds it. Off by default; opt in per racing game in the layout editor. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Fast-forward button",
            checked = ffVisible,
            onChange = {
                ffVisible = it
                settings.ffVisible = it
            },
        )
        Text(
            "Fast-forward speed",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (speed in listOf(2, 3, 4)) {
                ChainOption(
                    label = "${speed}x",
                    value = "$speed",
                    selected = "$ffSpeed",
                    onSelect = {
                        ffSpeed = speed
                        settings.ffSpeed = speed
                    },
                )
            }
        }
        Text(
            "Hold the FF button to run at the chosen speed; audio is muted while it runs. Hidden by default. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Slow-motion button",
            checked = slowVisible,
            onChange = {
                slowVisible = it
                settings.slowVisible = it
            },
        )
        Text(
            "A separate toggle from fast-forward: the 0.5x button runs the game at half speed. Hidden by default. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Rewind button",
            checked = rewindVisible,
            onChange = {
                rewindVisible = it
                settings.rewindVisible = it
            },
        )
        Text(
            "Hold the RW button to step back through the last 30 seconds, one second at a time. Hidden by default. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Racing mode (all games)",
            checked = racingGlobal,
            onChange = {
                racingGlobal = it
                settings.racingGlobal = it
                if (it) {
                    leftControl = LeftControl.STICK
                    settings.leftControl = LeftControl.STICK
                    stickDeadZone = ControlLayout.RACING_DEAD_ZONE_PCT.toFloat()
                    settings.stickDeadZonePct = ControlLayout.RACING_DEAD_ZONE_PCT
                    steering = true
                    settings.proportionalSteering = true
                } else {
                    leftControl = LeftControl.DPAD
                    settings.leftControl = LeftControl.DPAD
                    stickDeadZone = StickInput.DEAD_ZONE_DEFAULT_PCT.toFloat()
                    settings.stickDeadZonePct = StickInput.DEAD_ZONE_DEFAULT_PCT
                    steering = false
                    settings.proportionalSteering = false
                }
            },
        )
        Text(
            "Sets the global defaults to the racing set: joystick, 30% dead zone, steering on. Per-game opt-in lives in the layout editor (Move controls, on the pause screen) and overrides this per game. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            "Default layout",
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
        )
        Text(
            "The layout for games with no saved layout of their own. Arrange it however you like; per-game adjustments stay in the pause menu's Move controls.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Text(
            if (layoutStore.hasDefault()) "In effect: your custom default layout."
            else "In effect: the factory layout.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { editingDefaultLayout = true },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
                modifier = Modifier.weight(1f),
            ) {
                Text("Edit default layout", color = Color.White)
            }
            Button(
                onClick = {
                    // Factory default is the baseline/reset: the
                    // whole customised default goes (the layout
                    // file AND its sidecar overrides), so the
                    // factory layout applies again.
                    layoutStore.clearOverride(layoutStore.defaultBase())
                    notice = "Factory layout restored — games with no saved layout will use it."
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                modifier = Modifier.weight(1f),
            ) {
                Text("Factory default", color = Color.White)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Controls", color = AtomicColors.onBackground, fontSize = 15.sp)
            TextButton(onClick = {
                // Audit bug 8: the reset re-reads EVERY control
                // field from the store afterwards — the store's
                // reset iterates the full defaults map, so no
                // field can stay stale here either.
                settings.resetControlsToDefaults()
                hapticsEnabled = settings.hapticsEnabled
                hapticStrength = settings.hapticStrength.toFloat()
                leftControl = settings.leftControl
                stickDeadZone = settings.stickDeadZonePct.toFloat()
                steering = settings.proportionalSteering
                ffVisible = settings.ffVisible
                ffSpeed = settings.ffSpeed
                slowVisible = settings.slowVisible
                rewindVisible = settings.rewindVisible
                racingGlobal = settings.racingGlobal
                notice = "Controls reset to defaults"
            }) {
                Text("Reset controls", color = AtomicColors.indigo)
            }
        }

        SectionTitle("Storage")
        InfoRow(
            label = "Games folder",
            value = formatBytes(store.gamesDirSizeBytes()),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Saved states", color = AtomicColors.onBackground, fontSize = 15.sp)
            TextButton(onClick = {
                notice = clearStatesNotice(store.clearStates())
            }) {
                Text("Clear saved states", color = AtomicColors.indigo)
            }
        }

        SectionTitle("Crash report")
        // Alpha.37: the latest uncaught-exception report, if one
        // was written on a previous run. Reading it can never
        // crash this screen — CrashReport.load returns null for a
        // missing, corrupt, or unreadable file, and the page then
        // says "No crash recorded", never "no crash happened".
        var crashReport by remember { mutableStateOf(CrashReport.load(context.filesDir)) }
        val report = crashReport
        if (report == null) {
            Text("No crash recorded", color = AtomicColors.onBackground, fontSize = 15.sp)
            Text(
                "A force-stop or swipe-away kill leaves no report.",
                color = AtomicColors.muted,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Last crash: ${report.time}",
                    color = AtomicColors.onBackground,
                    fontSize = 15.sp,
                )
                TextButton(onClick = {
                    CrashReport.clear(context.filesDir)
                    crashReport = null
                    notice = "Crash report cleared"
                }) {
                    Text("Clear", color = AtomicColors.indigo)
                }
            }
            Text(
                report.text,
                color = AtomicColors.onBackground,
                fontSize = 13.sp,
                style = AtomicMono,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Text(
            "Only uncaught app crashes are recorded — a native " +
                "crash in the game core leaves no report.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Graphics failure report")
        // Alpha.65: the latest *caught* graphics-layer failure,
        // if one was recorded — the failure the crash report
        // correctly shows nothing for. Reading it can never
        // crash this screen — GlFailureReport.load returns null
        // for a missing, corrupt, or unreadable file, and the
        // page then says "No graphics failure recorded".
        var glFailureReport by remember { mutableStateOf(GlFailureReport.load(context.filesDir)) }
        val glReport = glFailureReport
        if (glReport == null) {
            Text("No graphics failure recorded", color = AtomicColors.onBackground, fontSize = 15.sp)
            Text(
                "A failure is recorded the moment the graphics layer " +
                    "fails — including one the temporary fallback caught.",
                color = AtomicColors.muted,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Last failure: ${glReport.time}",
                    color = AtomicColors.onBackground,
                    fontSize = 15.sp,
                )
                TextButton(onClick = {
                    GlFailureReport.clear(context.filesDir)
                    glFailureReport = null
                    notice = "Graphics failure report cleared"
                }) {
                    Text("Clear", color = AtomicColors.indigo)
                }
            }
            Text(
                GlFailureReport.formatReport(glReport),
                color = AtomicColors.onBackground,
                fontSize = 13.sp,
                style = AtomicMono,
                modifier = Modifier.padding(top = 8.dp),
            )
            Button(
                onClick = {
                    notice = GlFailureReport.glFailureExportNoticeText(
                        exportGlFailureReport(
                            context,
                            GlFailureReport.formatReport(glReport),
                        ),
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text("Export failure report", color = Color.White)
            }
        }
        Text(
            "Covers caught graphics-layer failures — including " +
                "ones the temporary fallback caught, so the game " +
                "kept playing. NOT the same as the crash report " +
                "above: a caught GL exception never reaches the " +
                "crash handler, so the crash report correctly " +
                "shows nothing for it.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Picture problem report")
        // Alpha.67: the latest picture-problem bundle, recorded
        // from the pause menu's "Report picture problem" — the
        // frame exactly as shown, the 1x frame before the
        // upscale, the game, the chain and the settings.
        // Reading it can never crash this screen —
        // PictureReport.load returns null for a missing,
        // corrupt, or unreadable bundle, and the page then says
        // "No picture problem recorded".
        var pictureReport by remember { mutableStateOf(PictureReport.load(context.filesDir)) }
        val picReport = pictureReport
        if (picReport == null) {
            Text("No picture problem recorded", color = AtomicColors.onBackground, fontSize = 15.sp)
            Text(
                "A picture problem is recorded from the pause " +
                    "menu's \"Report picture problem\" button — the " +
                    "frame exactly as shown, plus the 1x frame " +
                    "before the upscale.",
                color = AtomicColors.muted,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Last report: ${picReport.time}",
                    color = AtomicColors.onBackground,
                    fontSize = 15.sp,
                )
                TextButton(onClick = {
                    PictureReport.clear(context.filesDir)
                    pictureReport = null
                    notice = "Picture problem report cleared"
                }) {
                    Text("Clear", color = AtomicColors.indigo)
                }
            }
            Text(
                PictureReport.formatReport(picReport),
                color = AtomicColors.onBackground,
                fontSize = 13.sp,
                style = AtomicMono,
                modifier = Modifier.padding(top = 8.dp),
            )
            Button(
                onClick = {
                    val bundle = PictureReport.loadBundle(context.filesDir)
                    notice = if (bundle == null) {
                        "Picture report files are missing"
                    } else {
                        PictureReport.pictureExportNoticeText(
                            exportPictureReport(context, bundle),
                            if (bundle.oneXPng != null) 2 else 1,
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text("Export picture report", color = Color.White)
            }
        }
        Text(
            "Covers a wrong picture with no error — the failure " +
                "report above only records things that throw. The " +
                "picture report is captured from the pause menu, " +
                "where the problem is visible; this section " +
                "re-exports the last one recorded.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Developer")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Benchmark", color = AtomicColors.onBackground, fontSize = 15.sp)
            TextButton(onClick = onOpenDev) {
                Text("Open", color = AtomicColors.indigo)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Import trace", color = AtomicColors.onBackground, fontSize = 15.sp)
            TextButton(onClick = onOpenTrace) {
                Text("Open", color = AtomicColors.indigo)
            }
        }

        SectionTitle("About")
        Text("Atomic — a standalone Game Boy Advance emulator.", color = AtomicColors.onBackground, fontSize = 15.sp)
        Text("GBA only — built on the mGBA core (MPL-2.0).", color = AtomicColors.muted, fontSize = 14.sp)
        Text("Not affiliated with or endorsed by Nintendo.", color = AtomicColors.muted, fontSize = 14.sp)
        Text("Version $APP_VERSION", color = AtomicColors.muted, fontSize = 14.sp, style = AtomicMono)

        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onOpenLicences) {
            Text("Licences", color = AtomicColors.indigo)
        }
        notice?.let { text ->
            Spacer(Modifier.height(8.dp))
            Text(text, color = AtomicColors.muted, fontSize = 14.sp)
        }
    }
    // Alpha.60 — the default-layout editor, overlaid on the
    // Settings screen like the in-game Move-controls editor.
    // It edits the "default" base file directly: the layout
    // editor's own (single-game) machinery is reused, with the
    // default base as the base — sidecar drafts land on the
    // default sidecar files, and Done commits the default file.
    // Draft-until-Done: nothing is written until Done commits
    // it; Back discards the draft. The editor's BackHandler
    // (composed after MainActivity's) wins while it is open,
    // so the device back button closes it instead of leaving
    // Settings.
    if (editingDefaultLayout) {
        LayoutEditor(
            initial = layoutStore.loadDefault(),
            held = HeldInput(),
            onInputChanged = {},
            onControlDown = {},
            leftControlDefault = settings.leftControl,
            leftControlOverride = layoutStore.leftControlOverride(layoutStore.defaultBase()),
            deadZoneDefaultPct = settings.stickDeadZonePct,
            deadZoneOverridePct = layoutStore.stickDeadZoneOverridePct(layoutStore.defaultBase()),
            steeringDefault = settings.proportionalSteering,
            steeringOverride = layoutStore.proportionalSteeringOverride(layoutStore.defaultBase()),
            ffVisible = settings.ffVisible,
            slowVisible = settings.slowVisible,
            rewindVisible = settings.rewindVisible,
            snapOnInitial = settings.editorSnap,
            togetherInitial = settings.editorTogether,
            onSnapChanged = { settings.editorSnap = it },
            onTogetherChanged = { settings.editorTogether = it },
            onDone = { newLayout, newLeft, newDeadZone, newSteering ->
                // The draft is compared against the factory
                // layout: a draft that lands exactly on it clears
                // the customised default instead of saving a stale
                // copy. clearOverride also wipes the sidecars, so
                // the sidecar writes below run AFTER it — the
                // drafted overrides survive either branch.
                if (layoutCommitFor(newLayout, ControlLayout.DEFAULT) == LayoutCommit.CLEAR) {
                    layoutStore.clearOverride(layoutStore.defaultBase())
                } else {
                    layoutStore.saveDefault(newLayout)
                }
                layoutStore.setLeftControlOverride(layoutStore.defaultBase(), newLeft)
                layoutStore.setStickDeadZoneOverridePct(layoutStore.defaultBase(), newDeadZone)
                layoutStore.setProportionalSteeringOverride(layoutStore.defaultBase(), newSteering)
                editingDefaultLayout = false
                notice = "Default layout saved — games with no saved layout will use it."
            },
            onBack = { editingDefaultLayout = false },
            resetLayout = ControlLayout.DEFAULT,
        )
    }
}

@Composable
fun LicencesScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val noticeText = remember {
        runCatching {
            context.resources.openRawResource(R.raw.notice).bufferedReader().readText()
        }.getOrDefault("Licences could not be loaded.")
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        SettingsTopBar(title = "Licences", onBack = onBack)
        Spacer(Modifier.height(16.dp))
        Text(
            noticeText,
            color = AtomicColors.onBackground,
            fontSize = 13.sp,
            style = AtomicMono,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        )
    }
}

/**
 * Developer screen: the benchmark harness plus build info.
 *
 * The harness measures frame delivery from the emu loop (see
 * Benchmark): the live readout is a rolling ~2 s window, and a
 * capture is 600 delivered frames (~10 s at the GBA's 59.73 fps).
 * Start a capture here, then open a game and play the checkpoint
 * scene — the capture finishes by itself and the result waits here.
 * The 60 fps gate is avg ≥ 59.5 fps, p95 ≤ 18.0 ms, drops ≤ 1%.
 */
@Composable
fun DevScreen(onBack: () -> Unit, onOpenTrace: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings = remember { SettingsStore(context.applicationContext) }
    var live by remember { mutableStateOf<FrameSummary?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<CaptureResult?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            live = Benchmark.liveSummary()
            capturing = Benchmark.isCapturing
            progress = Benchmark.captureProgress
            result = Benchmark.lastResult
        }
    }

    val chain = "upscaler=${settings.upscaler}, colour=${settings.colorCorrectionPercent}%, " +
        "de-dither=${if (settings.deDither) "on" else "off"}, " +
        "resolution=${settings.renderResolution}, " +
        "target=${Benchmark.outputTargetHeightPx}p, draw=${Benchmark.drawPath}"

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        SettingsTopBar(title = "Developer", onBack = onBack)
        Spacer(Modifier.height(16.dp))

        Text("Benchmark", color = AtomicColors.onBackground, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            "Two clocks: delivery from the emu loop and presentation " +
                "on the main thread. The gate needs both to hold " +
                "60 fps. Start a capture, then play the checkpoint " +
                "scene — it stops by itself after " +
                "${Benchmark.CAPTURE_FRAMES} frames (about 10 seconds).",
            color = AtomicColors.muted,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(12.dp))

        Text("Live (last ~2 s)", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        BenchmarkLiveLines(live)
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    if (Benchmark.startCapture(chain = chain)) notice = null
                },
                enabled = !capturing,
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.indigo),
            ) {
                Text("Start capture", color = Color.White)
            }
            Button(
                onClick = {
                    notice = when (Benchmark.stopCapture()) {
                        CaptureStopOutcome.FINISHED -> null
                        CaptureStopOutcome.DISCARDED ->
                            "Capture discarded — under 60 frames"
                        CaptureStopOutcome.NOT_RUNNING -> null
                    }
                },
                enabled = capturing,
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
            ) {
                Text("Stop", color = Color.White)
            }
        }
        if (capturing) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Capturing… $progress/${Benchmark.captureTargetFrames} frames",
                color = AtomicColors.onBackground,
                fontSize = 14.sp,
                style = AtomicMono,
            )
        }

        result?.let { capture ->
            Spacer(Modifier.height(16.dp))
            Text("Last capture", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            BenchmarkResultLines(capture)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    notice = exportBenchmark(context, chain).noticeText()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
            ) {
                Text("Export result (JSON)", color = Color.White)
            }
        }
        notice?.let { text ->
            Spacer(Modifier.height(8.dp))
            Text(text, color = AtomicColors.muted, fontSize = 14.sp)
        }

        Spacer(Modifier.height(16.dp))
        Text("Import trace", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "Every step of Add game / Add folder, timestamped — for " +
                "screenshotting after a failed import.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onOpenTrace,
            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
        ) {
            Text("Open import trace", color = Color.White)
        }

        Spacer(Modifier.height(16.dp))
        Text("Chain under test", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        InfoRow(label = "Draw path", value = Benchmark.drawPath)
        InfoRow(label = "Upscaler", value = settings.upscaler)
        InfoRow(label = "Colour correction", value = "${settings.colorCorrectionPercent}%")
        InfoRow(label = "De-dither", value = if (settings.deDither) "on" else "off")
        InfoRow(label = "Render resolution", value = settings.renderResolution)
        InfoRow(label = "Output target", value = "${Benchmark.outputTargetHeightPx}p")

        Spacer(Modifier.height(16.dp))
        Text("Pass cost (M1)", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "Dev-menu-only measurement: each toggle skips its " +
                "pass group for the next capture, so the capture's " +
                "gl_draw delta is that group's cost. The picture " +
                "WILL be wrong while a toggle is on — that is the " +
                "measurement, not a bug. All toggles off is normal " +
                "play; nothing here is a setting and nothing is " +
                "saved — the toggles reset when the app restarts.",
            color = AtomicColors.muted,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(8.dp))
        var skipped by remember { mutableStateOf(M1Ablation.skipped) }
        for (group in M1Group.entries) {
            ToggleRow(
                label = group.label,
                checked = group in skipped,
                onChange = { on ->
                    M1Ablation.setSkipped(group, on)
                    skipped = M1Ablation.skipped
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        InfoRow(
            label = "Timer queries",
            value = when (Benchmark.timerQueryAvailable) {
                true -> "EXT_disjoint_timer_query available"
                false -> "not available"
                null -> "unknown yet"
            },
        )

        Spacer(Modifier.height(16.dp))
        Text("Build info", color = AtomicColors.indigo, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        InfoRow(label = "Version", value = APP_VERSION)
        InfoRow(label = "Core", value = CORE_VERSION)
        InfoRow(label = "Core pin", value = CORE_PIN)
        InfoRow(label = "Core source", value = CORE_FORK_URL)
    }
}

/** Rolling live readout, or a hint when no game has delivered frames yet. */
@Composable
private fun BenchmarkLiveLines(live: FrameSummary?) {
    if (live == null || live.count == 0) {
        Text("No frames yet — start a game first.", color = AtomicColors.muted, fontSize = 14.sp)
        return
    }
    Text(
        "${formatBenchFps(live.avgFps)} fps avg · p95 ${formatBenchMs(live.p95Ms)} · " +
            "worst ${formatBenchMs(live.worstMs)} · ${live.dropped} drops",
        color = AtomicColors.onBackground,
        fontSize = 14.sp,
        style = AtomicMono,
    )
}

/** One line per number of the last finished capture. */
@Composable
private fun BenchmarkResultLines(capture: CaptureResult) {
    val lines = mutableListOf(
        "Frames: ${capture.frames}${if (capture.completed) "" else " (stopped early — partial)"}",
        "Duration: ${"%.1f".format(capture.durationMs)} ms",
        "Avg: ${formatBenchFps(capture.avgFps)} fps",
        "1% low: ${formatBenchFps(capture.onePercentLowFps)} fps",
        "p95: ${formatBenchMs(capture.p95Ms)}",
        "p99: ${formatBenchMs(capture.p99Ms)}",
        "Worst: ${formatBenchMs(capture.worstMs)}",
        "Dropped: ${capture.dropped} (${"%.1f".format(capture.dropPercent ?: 0.0)}%)",
        "Presented avg: ${formatBenchFps(capture.presentedAvgFps)} fps",
        "Presented p95: ${formatBenchMs(capture.presentedP95Ms)}",
        "Presented dropped: ${capture.presentedDropped} (${"%.1f".format(capture.presentedDropPercent ?: 0.0)}%)",
        "Presented frames: ${capture.presentedFrames}",
        "Draw path: ${capture.drawPath}",
    )
    if (capture.glFailed) lines += "GL chain failed (gate cannot pass)"
    // Alpha.67 (M1): the ablation in force for this capture and
    // the CPU-side block means, so the pass cost reads off this
    // screen without exporting — the export carries the same
    // numbers plus the per-frame series.
    if (capture.ablationSkipped.isNotEmpty()) {
        lines += "Skipped groups: ${capture.ablationSkipped.joinToString(", ")}"
    }
    val phaseSummary = summarizePhases(capture.phaseFrames)
    phaseSummary.cpuUploadMeanMs?.let { lines += "CPU upload: ${formatBenchMs(it)}" }
    phaseSummary.cpuHashMeanMs?.let { lines += "CPU plane hash: ${formatBenchMs(it)}" }
    phaseSummary.cpuMotionMeanMs?.let { lines += "CPU motion field: ${formatBenchMs(it)}" }
    phaseSummary.cpuFillMeanMs?.let { lines += "CPU fill planning: ${formatBenchMs(it)}" }
    Column {
        for (line in lines) {
            Text(line, color = AtomicColors.onBackground, fontSize = 14.sp, style = AtomicMono)
        }
    }
}

private fun formatBenchFps(value: Double?): String =
    value?.let { "%.1f".format(it) } ?: "—"

private fun formatBenchMs(value: Double?): String =
    value?.let { "%.1f ms".format(it) } ?: "—"

@Composable
private fun SettingsTopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) {
            Text("Back", color = AtomicColors.onBackground)
        }
        Text(
            title,
            color = AtomicColors.onBackground,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = AtomicColors.indigo,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

/** Render resolution choice: Auto / 1080p / 4K (alpha.7). */
@Composable
private fun ResolutionSelector(selected: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChainOption(label = "Auto", value = PresetStore.RESOLUTION_AUTO, selected = selected, onSelect = onSelect)
        ChainOption(label = "1080p", value = PresetStore.RESOLUTION_1080P, selected = selected, onSelect = onSelect)
        ChainOption(label = "4K", value = PresetStore.RESOLUTION_4K, selected = selected, onSelect = onSelect)
    }
}

@Composable
private fun ChainOption(label: String, value: String, selected: String, onSelect: (String) -> Unit) {
    Button(
        onClick = { onSelect(value) },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (value == selected) AtomicColors.indigo else AtomicColors.surfaceHigh,
        ),
    ) {
        Text(label, color = Color.White)
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    valueText: String,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = AtomicColors.onBackground, fontSize = 15.sp)
            Text(valueText, color = AtomicColors.muted, fontSize = 14.sp, style = AtomicMono)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = AtomicColors.indigo,
                activeTrackColor = AtomicColors.indigo,
            ),
        )
    }
}

/**
 * One probe button (alpha.41): the button fires the effect, and
 * the word beside it is the outcome of the last fire — or "Not
 * fired yet" before the first tap. The shoulder thud follows its
 * click 20ms later, so the word reports the click's fire.
 */
@Composable
private fun HapticsProbeRow(label: String, outcome: HapticsFireOutcome?, onFire: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = onFire,
            colors = ButtonDefaults.buttonColors(containerColor = AtomicColors.surfaceHigh),
        ) {
            Text(label, color = Color.White)
        }
        Text(
            outcome?.let { hapticsFireOutcomeLabel(it) } ?: "Not fired yet",
            color = AtomicColors.muted,
            fontSize = 14.sp,
            style = AtomicMono,
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AtomicColors.onBackground, fontSize = 15.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = AtomicColors.indigo),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = AtomicColors.onBackground, fontSize = 15.sp)
        Text(value, color = AtomicColors.muted, fontSize = 14.sp, style = AtomicMono)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / (1024 * 1024)} MB"
}
