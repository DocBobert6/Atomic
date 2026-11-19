package app.atomic

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Atomic — the control layout editor (alpha.39, ported from
// Poing!, restyled to Atomic's one theme: indigo on charcoal).
//
// A full-screen editor over the paused game — the game shows
// dimly behind it, so a layout is judged against the real picture
// while it is edited. The controls drag anywhere on screen,
// including over the game; clusters move together by default,
// with a Together switch to move buttons separately. A selected
// control shows its exact size in dp inside itself, and the
// stepper changes it 4dp at a time. Snap is an 8dp grid (on by
// default); opacity is a stepper over the whole layout. Back
// discards the draft, Done commits it.
//
// Audit fixes in this file:
// - Bug 6: the editor shows only the FF / 0.5x / RW buttons that
//   are visible in play — a user can no longer carefully position
//   buttons that never appear in-game. A note names the hidden
//   ones and where to turn them on.
// - Bug 10: Reset resets the whole per-game control setup —
//   positions AND the left-control / dead-zone / steering drafts
//   — not positions only, silently.
// - Bug 16: the size stepper is ±4 dp, not ±1 dp over 36–220 dp.
// - Bug 17: Snap and Together are persisted (Settings), not
//   reset every open.
// - Bug 14: the drag clamp honours the display cutout and the
//   navigation/status bars, so a dragged control cannot land
//   under a cutout or gesture bar.
// - Racing mode (audit §6): a single row beside the existing
//   left-control / dead-zone / steering rows. One tap sets all
//   three draft overrides (stick, 30% dead zone, steering on)
//   and grows the stick to 160 dp; turning it off clears them
//   back to Global and restores the factory stick size. The 30%
//   dead zone and 160 dp size are PROPOSALS, not measured values.
//
// The editor holds its own draft: nothing reaches the play
// overlay until Done. Its BackHandler discards the draft — it is
// composed after GameScreen's own BackHandler, so it wins while
// the editor is open; after it closes (discard or Done) the
// pause screen is still showing, so a second Back resumes the
// game through the player's own handler (alpha.36 rule intact).
// SPDX-License-Identifier: GPL-3.0-or-later

@Composable
fun LayoutEditor(
    initial: ControlLayout,
    held: HeldInput,
    onInputChanged: () -> Unit,
    onControlDown: () -> Unit,
    // Per-button character (see ControlButton): the release tick,
    // the roll tick, the light click, the shoulder click. Defaults
    // keep the editor preview on the single press click.
    onControlUp: () -> Unit = {},
    onDirectionTick: () -> Unit = onControlDown,
    onLightDown: () -> Unit = onControlDown,
    onShoulderDown: () -> Unit = onControlDown,
    // The left-control choice for the game being edited.
    // [leftControlDefault] is the global default (what "Global"
    // previews to); [leftControlOverride] is this game's stored
    // override, null when it follows the global default.
    leftControlDefault: LeftControl = LeftControl.DPAD,
    leftControlOverride: LeftControl? = null,
    // The joystick dead zone for the game being edited, in
    // percent. [deadZoneDefaultPct] is the global slider value
    // (what "Global" previews to); [deadZoneOverridePct] is this
    // game's stored override, null when it follows the global
    // default.
    deadZoneDefaultPct: Int = StickInput.DEAD_ZONE_DEFAULT_PCT,
    deadZoneOverridePct: Int? = null,
    // Proportional steering for the game being edited.
    // [steeringDefault] is the global switch (what "Global"
    // previews to); [steeringOverride] is this game's stored
    // override, null when it follows the global switch.
    steeringDefault: Boolean = false,
    steeringOverride: Boolean? = null,
    // Which utility buttons are visible in play (audit bug 6):
    // hidden ones do not appear in the editor either.
    ffVisible: Boolean = false,
    slowVisible: Boolean = false,
    rewindVisible: Boolean = false,
    // Snap / Together, persisted (audit bug 17): the initial
    // values come from Settings, and every change is reported
    // back so the next open keeps the user's preference.
    snapOnInitial: Boolean = true,
    togetherInitial: Boolean = true,
    onSnapChanged: (Boolean) -> Unit = {},
    onTogetherChanged: (Boolean) -> Unit = {},
    onDone: (ControlLayout, LeftControl?, Int?, Boolean?) -> Unit,
    onBack: () -> Unit,
    // What Reset restores: the game's default layout, so Reset
    // in the player restores that.
    resetLayout: ControlLayout = ControlLayout.DEFAULT,
    // The D-pad envelope split (see ControlOverlay): the routed
    // direction callback, threaded to the editor preview so the
    // D-pad feels the same there as in play. Null falls back to
    // the plain roll tick.
    onDpadDirectionChange: ((Int, Int) -> Unit)? = null,
) {
    var draft by remember { mutableStateOf(initial) }
    // The left-control draft: the override until Done, like the
    // layout draft. Null means this game follows the global
    // default. Reset clears this draft too (audit bug 10).
    var leftControlDraft by remember { mutableStateOf(leftControlOverride) }
    // The control the editor previews: the draft override, or
    // the global default while the game follows it.
    val leftControlPreview = leftControlDraft ?: leftControlDefault
    // The dead-zone draft: the override until Done. Null means
    // this game follows the global slider. Reset clears it too.
    var deadZoneDraftPct by remember { mutableStateOf(deadZoneOverridePct) }
    // The dead zone the editor previews: the draft override, or
    // the global slider value while the game follows it.
    val deadZonePreviewPct = deadZoneDraftPct ?: deadZoneDefaultPct
    // The steering draft: the override until Done. Null means
    // this game follows the global switch. Reset clears it too.
    var steeringDraft by remember { mutableStateOf(steeringOverride) }
    // The steering the editor previews: the draft override, or
    // the global switch while the game follows it.
    val steeringPreview = steeringDraft ?: steeringDefault
    // Racing mode (audit §6): on when the three drafts are
    // exactly the racing set — stick, 30%, steering on. One tap
    // sets all three (and grows the stick); turning it off
    // clears all three back to Global (and restores the stick
    // size, when it is still the racing size).
    var racingOn by remember {
        mutableStateOf(
            leftControlOverride == LeftControl.STICK &&
                deadZoneOverridePct == ControlLayout.RACING_DEAD_ZONE_PCT &&
                steeringOverride == true,
        )
    }
    // The settings panel collapses to a slim bar (the panel
    // covers the whole screen while editing). Session-only by
    // construction: a plain remember, never persisted — the
    // editor always opens expanded.
    var settingsCollapsed by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<ControlId?>(null) }
    var snapOn by remember { mutableStateOf(snapOnInitial) }
    var grouped by remember { mutableStateOf(togetherInitial) }
    val alpha = draft.opacity / 100f
    val selected = draft.controls.firstOrNull { it.id == selectedId }

    // Back discards the draft, like Mariner's Back pill. This
    // handler is composed after the player's own, so it wins
    // while the editor is open; closing it leaves the pause
    // screen showing, and a second Back resumes the game.
    BackHandler { onBack() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AtomicColors.charcoal.copy(alpha = 0.92f))
            .testTag("layout-editor"),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val canvasWDp = maxWidth.value
            val canvasHDp = maxHeight.value
            // Audit bug 14: the drag clamp honours the cutout and
            // the system bars. The insets are read here, once per
            // composition, and turned into fraction bounds for the
            // drag (see ControlLayout.safeFractionBounds).
            val layoutDirection = LocalLayoutDirection.current
            val density = LocalDensity.current
            val cutout = WindowInsets.displayCutout.asPaddingValues()
            val navBars = WindowInsets.navigationBars.asPaddingValues()
            val statusBars = WindowInsets.statusBars.asPaddingValues()
            fun insetLeftDp(): Float = with(density) {
                maxOf(
                    cutout.calculateLeftPadding(layoutDirection),
                    navBars.calculateLeftPadding(layoutDirection),
                    statusBars.calculateLeftPadding(layoutDirection),
                ).value
            }
            fun insetRightDp(): Float = with(density) {
                maxOf(
                    cutout.calculateRightPadding(layoutDirection),
                    navBars.calculateRightPadding(layoutDirection),
                    statusBars.calculateRightPadding(layoutDirection),
                ).value
            }
            fun insetTopDp(): Float = with(density) {
                maxOf(
                    cutout.calculateTopPadding(),
                    navBars.calculateTopPadding(),
                    statusBars.calculateTopPadding(),
                ).value
            }
            fun insetBottomDp(): Float = with(density) {
                maxOf(
                    cutout.calculateBottomPadding(),
                    navBars.calculateBottomPadding(),
                    statusBars.calculateBottomPadding(),
                ).value
            }
            val (minCx, maxCx) = run {
                val (lo, _) = ControlLayout.safeFractionBounds(insetLeftDp(), canvasWDp)
                val (_, hi) = ControlLayout.safeFractionBounds(insetRightDp(), canvasWDp)
                lo to hi
            }
            val (minCy, maxCy) = run {
                val (lo, _) = ControlLayout.safeFractionBounds(insetTopDp(), canvasHDp)
                val (_, hi) = ControlLayout.safeFractionBounds(insetBottomDp(), canvasHDp)
                lo to hi
            }
            for (spec in draft.visibleControls(ffVisible, slowVisible, rewindVisible)) {
                EditorControl(
                    spec = spec,
                    selected = spec.id == selectedId,
                    canvasWDp = canvasWDp,
                    canvasHDp = canvasHDp,
                    snapOn = snapOn,
                    alpha = alpha,
                    held = held,
                    onInputChanged = onInputChanged,
                    onControlDown = onControlDown,
                    onControlUp = onControlUp,
                    onDirectionTick = onDirectionTick,
                    onDpadDirectionChange = onDpadDirectionChange,
                    onLightDown = onLightDown,
                    onShoulderDown = onShoulderDown,
                    // The editor previews the draft choice, so
                    // switching D-pad / Joystick shows the live
                    // control in its slot.
                    leftControl = leftControlPreview,
                    // The editor previews the draft dead zone, so
                    // stepping it shows the live stick with that
                    // zone in its slot.
                    deadZone = deadZonePreviewPct / 100f,
                    minCx = minCx,
                    maxCx = maxCx,
                    minCy = minCy,
                    maxCy = maxCy,
                    onSelect = { selectedId = spec.id },
                    onMove = { cx, cy ->
                        draft = draft.moved(spec.id, cx, cy, grouped, minCx, maxCx, minCy, maxCy)
                    },
                )
            }
        }
        // Floating pills at the top: only the small pills block
        // touches, and the stepper rows appear only while they
        // apply.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditorPill("Back", "editor-back") { onBack() }
                EditorPill("Done", "editor-done") { onDone(draft, leftControlDraft, deadZoneDraftPct, steeringDraft) }
                EditorPill("Reset", "editor-reset") {
                    // Audit bug 10: Reset resets the whole
                    // per-game control setup — positions AND the
                    // three drafts — not positions only.
                    draft = resetLayout
                    leftControlDraft = null
                    deadZoneDraftPct = null
                    steeringDraft = null
                    racingOn = false
                    selectedId = null
                }
                EditorTogglePill("Snap", snapOn, "editor-snap") {
                    snapOn = it
                    onSnapChanged(it)
                }
                EditorTogglePill("Together", grouped, "editor-together") {
                    grouped = it
                    onTogetherChanged(it)
                }
            }
            // The collapse toggle: a slim bar under the action
            // row. Collapsed, the settings rows below hide and
            // only this bar stays, so the panel stops covering
            // the screen while the controls stay draggable; the
            // action row above never hides.
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditorPill(
                    if (settingsCollapsed) "Show settings" else "Hide settings",
                    "editor-settings-collapse",
                ) { settingsCollapsed = !settingsCollapsed }
            }
            if (!settingsCollapsed) {
                // Racing mode (audit §6): one tap sets the
                // stick, the 30% dead zone, and steering on;
                // turning it off clears all three back to
                // Global. The 30% dead zone and 160 dp stick
                // size are proposals, not measured values.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorPillLabel("Racing mode", "editor-racing-label")
                    EditorChoicePill("Off", !racingOn, "editor-racing-off") {
                        racingOn = false
                        leftControlDraft = null
                        deadZoneDraftPct = null
                        steeringDraft = null
                        draft = draft.withoutRacingSize()
                    }
                    EditorChoicePill("On", racingOn, "editor-racing-on") {
                        racingOn = true
                        leftControlDraft = LeftControl.STICK
                        deadZoneDraftPct = ControlLayout.RACING_DEAD_ZONE_PCT
                        steeringDraft = true
                        draft = draft.withRacingSize()
                    }
                }
                // The left-control choice for this game: the
                // D-pad cross, the joystick, or Global (follow
                // the Settings default). The preview below
                // switches with the draft, so the choice is
                // judged live.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorPillLabel("Left control", "editor-left-control-label")
                    EditorChoicePill("Global", leftControlDraft == null, "editor-left-control-global") {
                        leftControlDraft = null
                    }
                    EditorChoicePill("D-pad", leftControlDraft == LeftControl.DPAD, "editor-left-control-dpad") {
                        leftControlDraft = LeftControl.DPAD
                    }
                    EditorChoicePill("Joystick", leftControlDraft == LeftControl.STICK, "editor-left-control-stick") {
                        leftControlDraft = LeftControl.STICK
                    }
                }
                // The joystick dead zone for this game, only
                // while the stick is the control in the slot:
                // the D-pad has no dead zone to set. A stepper
                // in 5% steps, plus a Global pill that clears
                // the override. Stepping while the game follows
                // the global slider starts an override from that
                // value; the label shows the value in effect and
                // "(Global)" while it follows the slider.
                if (leftControlPreview == LeftControl.STICK) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorPill("−", "editor-dead-zone-minus") {
                            val base = deadZoneDraftPct ?: deadZoneDefaultPct
                            deadZoneDraftPct = (base - StickInput.DEAD_ZONE_STEP_PCT)
                                .coerceIn(StickInput.DEAD_ZONE_MIN_PCT, StickInput.DEAD_ZONE_MAX_PCT)
                        }
                        EditorPillLabel(
                            "Dead zone $deadZonePreviewPct%" +
                                if (deadZoneDraftPct == null) " (Global)" else "",
                            "editor-dead-zone-value",
                        )
                        EditorPill("+", "editor-dead-zone-plus") {
                            val base = deadZoneDraftPct ?: deadZoneDefaultPct
                            deadZoneDraftPct = (base + StickInput.DEAD_ZONE_STEP_PCT)
                                .coerceIn(StickInput.DEAD_ZONE_MIN_PCT, StickInput.DEAD_ZONE_MAX_PCT)
                        }
                        EditorChoicePill("Global", deadZoneDraftPct == null, "editor-dead-zone-global") {
                            deadZoneDraftPct = null
                        }
                    }
                }
                // Proportional steering for this game, only while
                // the stick is the control in the slot: the D-pad
                // has no deflection to measure. Global (follow
                // the Settings switch), On, or Off — the same
                // three-way pattern as the left-control row. The
                // label shows the value in effect and "(Global)"
                // while it follows the switch.
                if (leftControlPreview == LeftControl.STICK) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorPillLabel(
                            "Steering " + (if (steeringPreview) "on" else "off") +
                                (if (steeringDraft == null) " (Global)" else ""),
                            "editor-steering-value",
                        )
                        EditorChoicePill("Global", steeringDraft == null, "editor-steering-global") {
                            steeringDraft = null
                        }
                        EditorChoicePill("On", steeringDraft == true, "editor-steering-on") {
                            steeringDraft = true
                        }
                        EditorChoicePill("Off", steeringDraft == false, "editor-steering-off") {
                            steeringDraft = false
                        }
                    }
                }
                // Opacity, over the whole layout: 0–100% in steps
                // of 5. At 0% the controls are invisible AND
                // untouchable (audit bug 5).
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorPill("−", "editor-opacity-minus") {
                        draft = draft.withOpacity(draft.opacity - 5)
                    }
                    EditorPillLabel("Opacity ${draft.opacity}%", "editor-opacity-value")
                    EditorPill("+", "editor-opacity-plus") {
                        draft = draft.withOpacity(draft.opacity + 5)
                    }
                }
                // Size stepper, only while a control is selected:
                // ±4 dp (audit bug 16), the 36–220dp range,
                // grouped resize when Together is on.
                if (selected != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorPill("−", "editor-size-minus") {
                            draft = draft.resized(selected.id, selected.sizeDp - ControlLayout.SIZE_STEP_DP, grouped)
                        }
                        EditorPillLabel("${selected.sizeDp}dp", "editor-size-value")
                        EditorPill("+", "editor-size-plus") {
                            draft = draft.resized(selected.id, selected.sizeDp + ControlLayout.SIZE_STEP_DP, grouped)
                        }
                    }
                }
                // Audit bug 6: the hidden utility buttons are
                // not on the canvas — this names them, and where
                // to turn them on.
                if (!ffVisible || !slowVisible || !rewindVisible) {
                    Text(
                        "FF / 0.5x / RW are hidden in play — turn them on in Settings → Controls to move them.",
                        color = AtomicColors.muted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorPill(label: String, testTag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .background(AtomicColors.surfaceHigh, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White)
    }
}

@Composable
private fun EditorPillLabel(label: String, testTag: String) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .background(AtomicColors.surfaceHigh, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White)
    }
}

@Composable
private fun EditorTogglePill(
    label: String,
    checked: Boolean,
    testTag: String,
    onToggle: (Boolean) -> Unit,
) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .background(if (checked) AtomicColors.indigo else AtomicColors.surfaceHigh, RoundedCornerShape(50))
            .clickable { onToggle(!checked) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White)
    }
}

/** One choice in a small set: indigo while selected, charcoal otherwise. */
@Composable
private fun EditorChoicePill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .background(if (selected) AtomicColors.indigo else AtomicColors.surfaceHigh, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White)
    }
}

/**
 * One control in the editor: the real button (see ControlButton
 * — the editor shows what the player shows), draggable anywhere
 * on the canvas. A drag selects the control first, so the size
 * stepper appears; the drag then moves the control — and its
 * whole cluster, when Together is on — snapping the centre to
 * the 8dp grid when Snap is on, clamped to the screen (and to
 * the safe-area bounds the caller passes).
 *
 * The drag detector sits on the wrapper while the button inside
 * keeps its own press handling: while editing the game is
 * paused, so a press that also lands on a button is inert — it
 * sets a held bit the paused session never reads, and the button
 * clears it on lift. The button never consumes the down, so the
 * wrapper's drag detector sees the same gesture.
 */
@Composable
private fun EditorControl(
    spec: OverlayControl,
    selected: Boolean,
    canvasWDp: Float,
    canvasHDp: Float,
    snapOn: Boolean,
    alpha: Float,
    held: HeldInput,
    onInputChanged: () -> Unit,
    onControlDown: () -> Unit,
    // Per-button character (see ControlButton).
    onControlUp: () -> Unit = {},
    onDirectionTick: () -> Unit = onControlDown,
    onLightDown: () -> Unit = onControlDown,
    onShoulderDown: () -> Unit = onControlDown,
    // Which control the editor previews in the left-hand slot
    // (the draft choice, or the global default while the game
    // follows it).
    leftControl: LeftControl = LeftControl.DPAD,
    // The dead zone the editor previews in the stick (the draft
    // override, or the global slider value while the game
    // follows it).
    deadZone: Float = StickInput.DEAD_ZONE,
    minCx: Float = ControlLayout.MIN_FRACTION,
    maxCx: Float = ControlLayout.MAX_FRACTION,
    minCy: Float = ControlLayout.MIN_FRACTION,
    maxCy: Float = ControlLayout.MAX_FRACTION,
    onSelect: () -> Unit,
    onMove: (Float, Float) -> Unit,
    // The D-pad envelope split (see ControlOverlay).
    onDpadDirectionChange: ((Int, Int) -> Unit)? = null,
) {
    val currentSpec by rememberUpdatedState(spec)
    val density = LocalDensity.current.density
    val size = spec.sizeDp.toFloat()
    val height = if (spec.id == ControlId.L || spec.id == ControlId.R ||
        spec.id == ControlId.START || spec.id == ControlId.SELECT
    ) {
        size / 2f
    } else {
        size
    }
    Box(
        modifier = Modifier
            .offset(
                x = (spec.cx * canvasWDp - size / 2f).dp,
                y = (spec.cy * canvasHDp - height / 2f).dp,
            )
            .size(size.dp, height.dp)
            .then(
                if (selected) {
                    Modifier.border(2.dp, AtomicColors.indigo, if (height < size) RoundedCornerShape(50) else CircleShape)
                } else {
                    Modifier
                },
            )
            .alpha(alpha)
            .testTag("editor-${spec.id.key}")
            .pointerInput(spec.id, snapOn, canvasWDp, canvasHDp) {
                var baseCxDp = 0f
                var baseCyDp = 0f
                var accX = 0f
                var accY = 0f
                detectDragGestures(
                    onDragStart = {
                        onSelect()
                        baseCxDp = currentSpec.cx * canvasWDp
                        baseCyDp = currentSpec.cy * canvasHDp
                        accX = 0f
                        accY = 0f
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        accX += drag.x / density
                        accY += drag.y / density
                        val cxDp = ControlLayout.snap(baseCxDp + accX, snapOn)
                        val cyDp = ControlLayout.snap(baseCyDp + accY, snapOn)
                        onMove(
                            (cxDp / canvasWDp).coerceIn(minCx, maxCx),
                            (cyDp / canvasHDp).coerceIn(minCy, maxCy),
                        )
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        ControlButton(
            spec, held, true, onInputChanged, onControlDown, leftControl,
            onControlUp = onControlUp,
            onDirectionTick = onDirectionTick,
            onLightDown = onLightDown,
            onShoulderDown = onShoulderDown,
            deadZone = deadZone,
            onDpadDirectionChange = onDpadDirectionChange,
            // The editor preview is inert while paused, and the
            // draft opacity still applies visually — but a 0%
            // draft would leave live buttons under the drag
            // detector, so the preview follows the same
            // opacity-0 rule as play (audit bug 5).
            inputEnabled = alpha > 0f,
        )
        // A selected control shows its exact size in dp inside
        // itself — a small indigo label at its bottom edge,
        // inside the control. Numbers are mono, per Atomic's
        // typography rule.
        if (selected) {
            Text(
                "${spec.sizeDp}dp",
                color = AtomicColors.onBackground,
                fontSize = 10.sp,
                style = AtomicMono,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .testTag("editor-selected-size"),
            )
        }
    }
}
