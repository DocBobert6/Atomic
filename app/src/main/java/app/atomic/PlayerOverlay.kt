package app.atomic

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Atomic — the play overlay (alpha.39).
//
// Every control sits by its centre as a fraction of the FULL
// screen (see ControlLayout) at its own size — anywhere on
// screen, including over the game. The overlay lives in the root
// Box and takes the canvas size from it. All dragging, resizing
// and grouping live in the editor (LayoutEditor) — play mode has
// no drag wiring at all. The overlay is always on screen
// (alpha.32): it never fades, and the game area has no tap
// handler.
//
// The L/R shoulder pills are layout controls now (top corners,
// Poing!'s factory spots), not top-bar tabs — the top row holds
// only Back, the title, Save state, Load state, and Pause/Resume.
//
// Haptics: the five remembered lambdas are gated by the caller
// (GameScreen) on nothing — Atomic has no cartridge rumble, so
// there is no rumble-gate to race (audit bug 11 is not
// applicable here: no native rumble callback exists to write a
// field from another thread).
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * A BoxScope extension, so the controls align inside the root
 * Box. One placed control per spec: the centre fraction and the
 * size come from the layout, so a resized or moved control
 * renders exactly where the editor put it.
 */
@Composable
fun BoxScope.AtomicControlOverlay(
    layout: ControlLayout,
    canvasWidthDp: Float,
    canvasHeightDp: Float,
    held: HeldInput,
    paused: Boolean,
    onInputChanged: () -> Unit,
    // Haptics click for every overlay button.
    onControlDown: () -> Unit,
    // Which control lives in the left-hand slot: the D-pad
    // cross, or a joystick. One slot holds EITHER, never both;
    // the caller resolves the global default + per-game override.
    leftControl: LeftControl = LeftControl.DPAD,
    // Per-button character: the release tick, the D-pad / stick
    // roll tick, the Start/Select light click, the L/R shoulder
    // click. Defaults keep the editor preview on the single
    // press click.
    onControlUp: () -> Unit = {},
    onDirectionTick: () -> Unit = onControlDown,
    onLightDown: () -> Unit = onControlDown,
    onShoulderDown: () -> Unit = onControlDown,
    // The joystick dead zone in effect for this game, in units
    // of full travel. The D-pad never reads it.
    deadZone: Float = StickInput.DEAD_ZONE,
    // Proportional steering: the stick's live state (mask +
    // deflection), handed to the session by the caller. Null
    // keeps the editor preview on the old behaviour.
    onStickStateChanged: ((mask: Int, deflection: Float) -> Unit)? = null,
    // The FF / 0.5x / RW buttons render from the layout like
    // every other control, and only when their Settings toggle
    // is on (all off by default). FF and slow motion have
    // SEPARATE flags (audit bug 7) — Poing! gated both on one
    // toggle, so there was no way to show slow motion without
    // fast-forward. FF is hold-to-run at the chosen speed, 0.5x
    // is a toggle, RW is hold-to-step back; the behaviour is the
    // caller's.
    ffVisible: Boolean = false,
    slowVisible: Boolean = false,
    rewindVisible: Boolean = false,
    slowOn: Boolean = false,
    onFfDown: () -> Unit = {},
    onFfUp: () -> Unit = {},
    onSlowToggle: () -> Unit = {},
    onRwDown: () -> Unit = {},
    onRwUp: () -> Unit = {},
    // The D-pad envelope split: the routed direction callback
    // (previous mask, new mask) — the press from neutral and the
    // cardinal roll take the envelope, a diagonal roll the plain
    // tick. Null keeps the editor preview on the plain tick for
    // every direction change.
    onDpadDirectionChange: ((Int, Int) -> Unit)? = null,
) {
    val alpha = layout.opacity / 100f
    // The filtered list is built once per layout/visibility, not
    // once per pass. Audit bug 5: when the opacity is 0 the
    // controls draw (invisibly) but take no touches — the flag
    // rides into every button.
    val inputEnabled = alpha > 0f
    val specs = remember(layout, ffVisible, slowVisible, rewindVisible) {
        layout.visibleControls(ffVisible, slowVisible, rewindVisible)
    }
    for (spec in specs) {
        val size = spec.sizeDp.toFloat()
        val height = if (spec.id == ControlId.L || spec.id == ControlId.R ||
            spec.id == ControlId.START || spec.id == ControlId.SELECT
        ) {
            size / 2f
        } else {
            size
        }
        PlacedControl(
            cx = spec.cx, cy = spec.cy,
            widthDp = size, heightDp = height,
            canvasWidthDp = canvasWidthDp, canvasHeightDp = canvasHeightDp,
            alpha = alpha, testTag = "controls-${spec.id.key}",
        ) {
            ControlButton(
                spec, held, paused, onInputChanged, onControlDown, leftControl,
                onControlUp = onControlUp,
                onDirectionTick = onDirectionTick,
                onLightDown = onLightDown,
                onShoulderDown = onShoulderDown,
                deadZone = deadZone,
                onStickStateChanged = onStickStateChanged,
                slowOn = slowOn,
                onFfDown = onFfDown, onFfUp = onFfUp, onSlowToggle = onSlowToggle,
                onRwDown = onRwDown, onRwUp = onRwUp,
                onDpadDirectionChange = onDpadDirectionChange,
                inputEnabled = inputEnabled,
            )
        }
    }
}

/**
 * The slim top row: Back, the title, Save state, Load state,
 * and Pause/Resume. Always on screen with the overlay. The
 * L/R pills are layout controls now, not tabs here.
 */
@Composable
fun PlayerTopRow(
    title: String,
    paused: Boolean,
    onExit: () -> Unit,
    onPauseToggle: () -> Unit,
    onSaveState: () -> Unit,
    onLoadState: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onExit) {
            Text("Back", color = AtomicColors.onBackground)
        }
        Spacer(Modifier.weight(1f))
        Text(
            title,
            color = AtomicColors.onBackground,
            fontSize = 15.sp,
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
    }
}
