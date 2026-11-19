package app.atomic

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// Atomic — settings, licences, about, developer.
//
// Display choices (upscaler, render resolution, colour correction,
// de-dither) are stored here as global defaults and applied by the
// renderer later; a per-game preset overrides them (see Store.kt) —
// except render resolution, which is global only in this build.
// SPDX-License-Identifier: GPL-3.0-or-later

const val CORE_PIN = "f705b5d69e88116326124ead0fa6bd2ecbd2aa41"
const val CORE_VERSION = "mGBA 0.11.0"
const val CORE_FORK_URL = "https://github.com/DocBobert6/mgba"
const val APP_VERSION = "0.1.0-alpha.37"

/** Global settings, backed by SharedPreferences. */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("atomic-settings", Context.MODE_PRIVATE)

    var upscaler: String
        get() = prefs.getString(KEY_UPSCALER, PresetStore.UPSCALER_SCALFX)
            ?: PresetStore.UPSCALER_SCALFX
        set(value) = prefs.edit().putString(KEY_UPSCALER, value).apply()

    /** Colour correction strength, 0..100 percent. */
    var colorCorrectionPercent: Int
        get() = prefs.getInt(KEY_COLOR_CORRECTION, 50).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_COLOR_CORRECTION, value.coerceIn(0, 100)).apply()

    var deDither: Boolean
        get() = prefs.getBoolean(KEY_DE_DITHER, true)
        set(value) = prefs.edit().putBoolean(KEY_DE_DITHER, value).apply()

    /**
     * Render resolution (alpha.7): "auto" (follows the display),
     * "1080p" (locks the 6.75x internal path) or "4k" (forces the
     * 13.5x internal render, downsampled to the panel on a 1080p
     * display). Default Auto. Applies on the next game launch, like
     * the other display settings.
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
     * composited frame. Default ON (alpha.35): the layer chain is the
     * default picture. Applies on the next game launch, like the
     * other display settings. A per-game preset may override it.
     */
    var layersEnabled: Boolean
        get() = prefs.getBoolean(KEY_LAYERS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_LAYERS_ENABLED, value).apply()

    /**
     * Tile dedup (Phase 2.2): upscale each unique 8x8 tile once and
     * reuse it everywhere, instead of MMPX-upscaling whole layers.
     * Pure performance win — the picture is pixel-identical to the
     * layer path. Default OFF. Inert when layers are off. Applies
     * on the next game launch, like the other display settings. A
     * per-game preset may override it.
     */
    var tileDedupEnabled: Boolean
        get() = prefs.getBoolean(KEY_TILE_DEDUP_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TILE_DEDUP_ENABLED, value).apply()

    /**
     * Temporal stabilisation (Phase 3, 5.5): reuse the previous
     * frame's upscaled layer when nothing on it changed, instead
     * of re-upscaling it every frame. Same picture — less GPU
     * work. Default ON. Inert when layers are off. Applies on the
     * next game launch, like the other display settings. A per-game
     * preset may override it.
     */
    var temporalStabilisationEnabled: Boolean
        get() = prefs.getBoolean(KEY_TEMPORAL_STABILISATION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TEMPORAL_STABILISATION_ENABLED, value).apply()

    /**
     * Dither inversion (Phase 3, 5.2): replace checkerboard dither
     * on background layers with the exact intended colour — smoother
     * gradients on dithered games. Default ON. Inert when layers are
     * off. Applies on the next game launch, like the other display
     * settings. A per-game preset may override it.
     */
    var ditherInversionEnabled: Boolean
        get() = prefs.getBoolean(KEY_DITHER_INVERSION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_DITHER_INVERSION_ENABLED, value).apply()

    /**
     * Debanding (Phase 3, gated): smooth the visible steps in large
     * gradients (skies, fades) that come from only 32 levels per
     * channel — detected in palette space, applied only to true
     * gradients, never blindly. Default ON. Inert when layers are
     * off. Applies on the next game launch, like the other display
     * settings. A per-game preset may override it.
     */
    var debandingEnabled: Boolean
        get() = prefs.getBoolean(KEY_DEBANDING_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_DEBANDING_ENABLED, value).apply()

    /** Audio volume, 0..100 percent. Wired in alpha.33 (F17): the
     *  session reads this when it builds its AudioTrack and calls
     *  setVolume. Applies on the next game launch, like the other
     *  settings. */
    var volumePercent: Int
        get() = prefs.getInt(KEY_VOLUME, 80).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_VOLUME, value.coerceIn(0, 100)).apply()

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
        const val KEY_UPSCALER = "upscaler"
        const val KEY_COLOR_CORRECTION = "color_correction"
        const val KEY_DE_DITHER = "de_dither"
        const val KEY_RENDER_RESOLUTION = "render_resolution"
        const val KEY_LAYERS_ENABLED = "layers_enabled"
        const val KEY_TILE_DEDUP_ENABLED = "tile_dedup_enabled"
        const val KEY_TEMPORAL_STABILISATION_ENABLED = "temporal_stabilisation_enabled"
        const val KEY_DITHER_INVERSION_ENABLED = "dither_inversion_enabled"
        const val KEY_DEBANDING_ENABLED = "debanding_enabled"
        const val KEY_VOLUME = "volume"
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
) {
    val context = LocalContext.current
    val settings = remember { SettingsStore(context.applicationContext) }
    var upscaler by remember { mutableStateOf(settings.upscaler) }
    var renderResolution by remember { mutableStateOf(settings.renderResolution) }
    var colorCorrection by remember { mutableFloatStateOf(settings.colorCorrectionPercent.toFloat()) }
    var deDither by remember { mutableStateOf(settings.deDither) }
    var layersEnabled by remember { mutableStateOf(settings.layersEnabled) }
    var tileDedupEnabled by remember { mutableStateOf(settings.tileDedupEnabled) }
    var temporalStabilisationEnabled by remember { mutableStateOf(settings.temporalStabilisationEnabled) }
    var ditherInversionEnabled by remember { mutableStateOf(settings.ditherInversionEnabled) }
    var debandingEnabled by remember { mutableStateOf(settings.debandingEnabled) }
    var volume by remember { mutableFloatStateOf(settings.volumePercent.toFloat()) }
    var notice by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        SettingsTopBar(title = "Settings", onBack = onBack)
        Spacer(Modifier.height(16.dp))

        SectionTitle("Display")
        ChainSelector(
            selected = upscaler,
            onSelect = { choice ->
                upscaler = choice
                settings.upscaler = choice
            },
        )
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
        SliderRow(
            label = "Colour correction",
            value = colorCorrection,
            valueText = "${colorCorrection.toInt()}%",
            onChange = { colorCorrection = it },
            onDone = { settings.colorCorrectionPercent = colorCorrection.toInt() },
        )
        ToggleRow(
            label = "De-dither",
            checked = deDither,
            onChange = {
                deDither = it
                settings.deDither = it
            },
        )
        ToggleRow(
            label = "Per-layer framebuffers",
            checked = layersEnabled,
            onChange = {
                layersEnabled = it
                settings.layersEnabled = it
            },
        )
        Text(
            "Composites the BG and sprite layers on the GPU at display " +
                "resolution, instead of upscaling the finished frame. " +
                "Experimental — on by default. Applies on the next launch.",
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
                "Needs per-layer framebuffers on. Experimental — off by " +
                "default. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Temporal stabilisation",
            checked = temporalStabilisationEnabled,
            onChange = {
                temporalStabilisationEnabled = it
                settings.temporalStabilisationEnabled = it
            },
        )
        Text(
            "Reuses the previous frame's upscaled layer when nothing " +
                "on it changed — same picture, less GPU work. Needs " +
                "per-layer framebuffers on. Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Dither inversion",
            checked = ditherInversionEnabled,
            onChange = {
                ditherInversionEnabled = it
                settings.ditherInversionEnabled = it
            },
        )
        Text(
            "Replaces checkerboard dither on background layers with " +
                "the exact intended colour — smoother gradients on " +
                "dithered games. Needs per-layer framebuffers on. " +
                "Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        ToggleRow(
            label = "Debanding",
            checked = debandingEnabled,
            onChange = {
                debandingEnabled = it
                settings.debandingEnabled = it
            },
        )
        Text(
            "Smooths visible steps in large gradients (skies, fades) " +
                "— only where the picture is a true gradient, never " +
                "on flat art. Needs per-layer framebuffers on. " +
                "Applies on the next launch.",
            color = AtomicColors.muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        SectionTitle("Audio")
        SliderRow(
            label = "Volume",
            value = volume,
            valueText = "${volume.toInt()}%",
            onChange = { volume = it },
            onDone = { settings.volumePercent = volume.toInt() },
        )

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
            Text(
                Benchmark.gateFailReason(capture)?.let { "Gate: FAIL — $it" }
                    ?: "Gate: PASS — holds 60 fps on this device",
                color = AtomicColors.onBackground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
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
    if (capture.glFailed) lines += "GL failed — fallback picture (gate cannot pass)"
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

@Composable
private fun ChainSelector(selected: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChainOption(label = "ScaleFX", value = PresetStore.UPSCALER_SCALFX, selected = selected, onSelect = onSelect)
        ChainOption(label = "MMPX", value = PresetStore.UPSCALER_MMPX, selected = selected, onSelect = onSelect)
        ChainOption(label = "xBRZ", value = PresetStore.UPSCALER_XBRZ, selected = selected, onSelect = onSelect)
    }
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
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
                thumbColor = AtomicColors.indigo,
                activeTrackColor = AtomicColors.indigo,
            ),
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AtomicColors.onBackground, fontSize = 15.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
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
