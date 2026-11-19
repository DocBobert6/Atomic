package app.atomic

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

// Atomic — the touch controls (alpha.39, ported from Poing!,
// restyled to Atomic's one theme: indigo on charcoal).
//
// D-pad: flat charcoal well + indigo arms, pressed arm brightens
// to full indigo. A/B: charcoal fill + thin indigo ring, pressed
// = solid indigo. L/R: wide pills, charcoal fill with indigo
// edge, pressed = indigo fill. Start/Select: small pills,
// charcoal, label in muted indigo-grey, pressed = indigo. Stick:
// flat charcoal disc + indigo ring + solid indigo nub. FF / 0.5x
// / RW: muted indigo-grey 48 dp circles. Modern sans labels
// everywhere; mono only for numbers (the editor's size labels).
// Nothing from Poing!'s look carries over — no silver, no bevel,
// no gold, no Pocket shell.
//
// Audit fixes in this file:
// - Bug 3: HoldButton / HoldActionButton have a try/finally —
//   the held bit clears on pointer-input restart, not only on
//   pause. (D-pad / stick already had it in Poing!.)
// - Bug 4: slide-off releases — each button tracks its down
//   pointer's id and releases when it lifts OR its position
//   exits the button bounds (with a small hysteresis).
// - Bug 5: opacity 0 is not touchable — controls take
//   [inputEnabled] and skip their pointer input entirely when
//   the layout opacity is 0 (the overlay passes alpha > 0).
// - Bug 13: no redundant native pushes — onInputChanged fires
//   only when the mask actually changes.
// - Bug 18: the stick nub is driven from the clamped direction
//   offset, so its edge sits flush with the base edge at full
//   deflection (direction offset * (baseR - knobR)).
// - Bug 19: decided explicitly — FF/RW are NOT silent: a light
//   click on press, a release tick on lift; the 0.5x toggle
//   clicks lightly. (Poing! left them silent, undocumented.)
// SPDX-License-Identifier: GPL-3.0-or-later

/** The slide-off hysteresis: a finger may drift this far past a button's edge before it releases. */
private val SLIDE_OFF_HYSTERESIS_DP = 8.dp

/**
 * A control placed by its centre as a fraction of the screen, at
 * its own size. Outside the editor it is a plain positioned Box:
 * all dragging, resizing and grouping live in the editor, so play
 * mode has no drag wiring at all. [alpha] is the layout's control
 * opacity; [inputEnabled] is false when the opacity is 0 (audit
 * bug 5) — the content still draws (invisibly) but takes no
 * touches, and the flag rides down into the buttons.
 */
@Composable
fun PlacedControl(
    cx: Float,
    cy: Float,
    widthDp: Float,
    heightDp: Float,
    canvasWidthDp: Float,
    canvasHeightDp: Float,
    alpha: Float,
    testTag: String,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .offset(
                x = (cx * canvasWidthDp - widthDp / 2f).dp,
                y = (cy * canvasHeightDp - heightDp / 2f).dp,
            )
            .size(widthDp.dp, heightDp.dp)
            .alpha(alpha)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Attach [block] as pointer input only when [enabled]; otherwise no gesture handling at all. */
private fun Modifier.conditionalPointerInput(
    enabled: Boolean,
    key: Any?,
    block: suspend androidx.compose.ui.input.pointer.PointerInputScope.() -> Unit,
): Modifier = if (enabled) {
    this.pointerInput(key, block)
} else {
    this
}

/**
 * A press-and-hold button: sets its joypad bit while a finger is
 * down on it, clears it on lift. Each button tracks its own
 * pointer, so multi-touch across buttons works (hold B while
 * tapping A, hold a D-pad direction while pressing Start).
 *
 * [sizeDp] is the circle's diameter; [shoulder] makes it a wide
 * pill instead (the L/R shoulder tabs); [pill] makes it a small
 * pill (the Start/Select pair).
 */
@Composable
fun HoldButton(
    label: String,
    bit: Int,
    held: HeldInput,
    paused: Boolean,
    onInputChanged: () -> Unit,
    sizeDp: Dp = 64.dp,
    shoulder: Boolean = false,
    pill: Boolean = false,
    inputEnabled: Boolean = true,
    // Per-button character: fires once when the finger lands.
    onDown: (() -> Unit)? = null,
    // The release hook: fires once when the finger lifts, after
    // the joypad bit clears. A pause restart abandons the loop,
    // so it never fires on pause — the same rule as the D-pad's.
    onUp: (() -> Unit)? = null,
) {
    var pressed by remember { mutableStateOf(false) }
    var sizePx by remember { mutableStateOf(0f) }
    var sizePy by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    val hysteresisPx = with(density) { SLIDE_OFF_HYSTERESIS_DP.toPx() }
    val shape = when {
        shoulder -> RoundedCornerShape(12.dp)
        pill -> RoundedCornerShape(16.dp)
        else -> CircleShape
    }
    val buttonModifier = when {
        shoulder -> Modifier.size(width = sizeDp, height = sizeDp / 2)
        pill -> Modifier.size(width = sizeDp, height = sizeDp / 2)
        else -> Modifier.size(sizeDp)
    }
    Box(
        modifier = buttonModifier
            .testTag("hold-$label")
            .clip(shape)
            .background(if (pressed) AtomicColors.indigo else AtomicColors.surface)
            .border(
                width = 1.dp,
                color = if (pressed) AtomicColors.indigo else AtomicColors.indigo.copy(alpha = 0.6f),
                shape = shape,
            )
            .onSizeChanged { sizePx = it.width.toFloat(); sizePy = it.height.toFloat() }
            // Keyed on [paused]: pausing restarts the gesture loop,
            // so a finger that lifts under the pause overlay cannot
            // leave this button stuck down. The try/finally below
            // clears the bit on that restart (audit bug 3) — the
            // visual state resets with the loop, and so does the
            // input. The down itself is inside the try, so a
            // restart with no finger down fires nothing.
            .conditionalPointerInput(inputEnabled, bit to paused) {
                pressed = false
                awaitEachGesture {
                    var started = false
                    try {
                        val down = awaitFirstDown()
                        val id = down.id
                        started = true
                        pressed = true
                        val before = held.mask
                        held.setBit(bit, true)
                        if (held.mask != before) onInputChanged()
                        onDown?.invoke()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == id }
                                ?: continue
                            // Audit bug 4: release when the tracked
                            // pointer lifts OR slides off the button
                            // (past the hysteresis). Compose keeps
                            // routing the captured pointer, so
                            // without the bounds check a slide-off
                            // would stay held forever.
                            if (!change.pressed) break
                            val pos = change.position
                            if (pos.x < -hysteresisPx || pos.x > sizePx + hysteresisPx ||
                                pos.y < -hysteresisPx || pos.y > sizePy + hysteresisPx
                            ) {
                                break
                            }
                        }
                    } finally {
                        if (started) {
                            pressed = false
                            val beforeClear = held.mask
                            held.setBit(bit, false)
                            if (held.mask != beforeClear) onInputChanged()
                            onUp?.invoke()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (pressed) Color.White else AtomicColors.onBackground,
        )
    }
}

/**
 * A press-and-hold button that drives an action instead of a
 * joypad bit: [onDown] fires when a finger lands, [onUp] when
 * the finger lifts or slides off. The fast-forward and rewind
 * buttons use it. Same gesture shape as [HoldButton] — tracked
 * pointer, slide-off release, pause-keyed loop with try/finally.
 * Audit bug 19, decided: these buttons click lightly (they are
 * not silent like Poing!'s) — the caller passes the light click
 * as [onDown] and the release tick as [onUp].
 */
@Composable
fun HoldActionButton(
    label: String,
    paused: Boolean,
    onDown: () -> Unit,
    onUp: () -> Unit,
    sizeDp: Dp = 48.dp,
    inputEnabled: Boolean = true,
    onHapticDown: (() -> Unit)? = null,
    onHapticUp: (() -> Unit)? = null,
) {
    var pressed by remember { mutableStateOf(false) }
    var sizePx by remember { mutableStateOf(0f) }
    var sizePy by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    val hysteresisPx = with(density) { SLIDE_OFF_HYSTERESIS_DP.toPx() }
    Box(
        modifier = Modifier
            .size(sizeDp)
            .testTag("hold-action-$label")
            .clip(CircleShape)
            .background(if (pressed) AtomicColors.indigo else AtomicColors.surface)
            .border(
                width = 1.dp,
                color = AtomicColors.indigo.copy(alpha = 0.5f),
                shape = CircleShape,
            )
            .onSizeChanged { sizePx = it.width.toFloat(); sizePy = it.height.toFloat() }
            .conditionalPointerInput(inputEnabled, paused) {
                pressed = false
                awaitEachGesture {
                    var started = false
                    try {
                        val down = awaitFirstDown()
                        val id = down.id
                        started = true
                        pressed = true
                        onDown()
                        onHapticDown?.invoke()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == id }
                                ?: continue
                            if (!change.pressed) break
                            val pos = change.position
                            if (pos.x < -hysteresisPx || pos.x > sizePx + hysteresisPx ||
                                pos.y < -hysteresisPx || pos.y > sizePy + hysteresisPx
                            ) {
                                break
                            }
                        }
                    } finally {
                        if (started) {
                            pressed = false
                            onUp()
                            onHapticUp?.invoke()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (pressed) Color.White else AtomicColors.muted,
        )
    }
}

/**
 * A small toggle button in the same muted style: [checked] is
 * solid indigo with white lettering, unchecked is charcoal with
 * a muted label. The slow-motion toggle uses it (0.5x on, 1x
 * off). Clicks lightly on toggle (audit bug 19, decided).
 */
@Composable
fun ToggleActionButton(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    sizeDp: Dp = 48.dp,
    inputEnabled: Boolean = true,
    onHapticToggle: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .size(sizeDp)
            .testTag("toggle-action-$label")
            .clip(CircleShape)
            .background(if (checked) AtomicColors.indigo else AtomicColors.surface)
            .border(
                width = 1.dp,
                color = AtomicColors.indigo.copy(alpha = 0.5f),
                shape = CircleShape,
            )
            .then(if (inputEnabled) Modifier.clickable(onClick = { onToggle(); onHapticToggle?.invoke() }) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (checked) Color.White else AtomicColors.muted,
        )
    }
}

/**
 * The 8-way D-pad: an indigo cross on a flat charcoal well, one
 * touch area, every active pointer's direction OR-ed together
 * (see OverlayInput — the ratio rule, so diagonals register as
 * soon as they clear the dead zone). Multi-touch inside the pad
 * works — a second thumb's direction adds to the first's.
 *
 * The held arm (or arms, for a diagonal) draws in full indigo
 * while held, and clears on release/pause exactly as the input
 * does — the highlight reads the same [dirs] state the gesture
 * loop maintains, so it can never disagree with the game.
 */
@Composable
fun DpadControl(
    held: HeldInput,
    paused: Boolean,
    onInputChanged: () -> Unit,
    // Haptics: fires when the direction set changes to something
    // non-empty — once per press and once per direction change
    // while held, never on release and never on a pointer event
    // that leaves the directions unchanged. The callback carries
    // both masks so the caller can tell a press from neutral
    // from a roll, and a cardinal from a diagonal, and route the
    // envelope or the plain tick accordingly.
    onDirectionChange: ((previousMask: Int, newMask: Int) -> Unit)? = null,
    // The release hook (alpha.54): fires once when the last
    // finger lifts after a direction was held — never when the
    // thumb slides back to neutral while still touching, and
    // never on a pause restart (the loop drops with a fresh
    // lastDirs, so it never fires on pause).
    onDirectionsEmpty: (() -> Unit)? = null,
    inputEnabled: Boolean = true,
    sizeDp: Dp = 144.dp,
) {
    var sizePx by remember { mutableStateOf(0f) }
    // The direction set currently held, as Compose state so the
    // highlight recomposes with it. Written by the gesture loop
    // below, read by the arms after the cross.
    var dirs by remember { mutableStateOf(0) }
    Box(
        modifier = Modifier
            .testTag("dpad")
            .size(sizeDp)
            .clip(RoundedCornerShape(16.dp))
            .background(AtomicColors.surface)
            .onSizeChanged { sizePx = it.width.toFloat() }
            // Keyed on [paused]: pausing restarts the loop and drops
            // its active-pointer map, so a direction held when the
            // pause overlay appears cannot stay stuck (the lift
            // under the overlay never reaches the loop). The visual
            // state resets with the loop, and the finally below
            // clears the input with it.
            .conditionalPointerInput(inputEnabled, paused) {
                dirs = 0
                awaitEachGesture {
                    val active = mutableMapOf<PointerId, Offset>()
                    var lastDirs = 0
                    // Alpha.54 — lift-off gate: the release haptic
                    // fires once, when the last finger leaves after
                    // a direction was held — never when the thumb
                    // slides back to neutral while still touching.
                    val releaseGate = ReleaseHapticGate()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                if (change.pressed) {
                                    active[change.id] = change.position
                                } else {
                                    active.remove(change.id)
                                }
                            }
                            val newDirs = active.values.fold(0) { acc, pos ->
                                acc or OverlayInput.dpadDirection(pos.x, pos.y, sizePx)
                            }
                            if (newDirs != lastDirs) {
                                if (newDirs != 0) {
                                    onDirectionChange?.invoke(lastDirs, newDirs)
                                }
                                // Audit bug 13: the mask and the
                                // callback only move when the
                                // directions actually changed —
                                // a JNI push per pointer-move
                                // event during a drag is gone.
                                lastDirs = newDirs
                                dirs = newDirs
                                held.setDirections(newDirs)
                                onInputChanged()
                            }
                            releaseGate.noteDirections(newDirs)
                            if (active.isEmpty() && releaseGate.releaseIfHeld()) {
                                onDirectionsEmpty?.invoke()
                            }
                            if (active.isEmpty()) break
                        }
                    } finally {
                        if (lastDirs != 0) {
                            lastDirs = 0
                            dirs = 0
                            held.setDirections(0)
                            onInputChanged()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // The cross: two bars in indigo. Each bar is a third as
        // wide as the pad and spans it.
        Box(
            Modifier
                .size(width = sizeDp / 3, height = sizeDp)
                .clip(RoundedCornerShape(8.dp))
                .background(AtomicColors.indigo.copy(alpha = 0.55f)),
        )
        Box(
            Modifier
                .size(width = sizeDp, height = sizeDp / 3)
                .clip(RoundedCornerShape(8.dp))
                .background(AtomicColors.indigo.copy(alpha = 0.55f)),
        )
        // The held arm (or arms): one half-bar per direction, in
        // full indigo, composed only while its direction is held.
        // The arms read [shownDirs], not [dirs] directly: while
        // paused the highlight is 0 in composition, so it clears
        // the moment the pause overlay appears — synchronously
        // with [paused] — instead of waiting on the pointer-input
        // coroutine restart below (whose timing is not synchronous
        // with composition). The loop's own `dirs = 0` on restart
        // stays as the second layer, so the state is clean again
        // on resume.
        val shownDirs = if (paused) 0 else dirs
        if (shownDirs and GbaInput.UP != 0) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .size(width = sizeDp / 3, height = sizeDp / 2)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                    .background(AtomicColors.indigo)
                    .testTag("dpad-highlight-up"),
            )
        }
        if (shownDirs and GbaInput.DOWN != 0) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .size(width = sizeDp / 3, height = sizeDp / 2)
                    .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp))
                    .background(AtomicColors.indigo)
                    .testTag("dpad-highlight-down"),
            )
        }
        if (shownDirs and GbaInput.LEFT != 0) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(width = sizeDp / 2, height = sizeDp / 3)
                    .clip(RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
                    .background(AtomicColors.indigo)
                    .testTag("dpad-highlight-left"),
            )
        }
        if (shownDirs and GbaInput.RIGHT != 0) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(width = sizeDp / 2, height = sizeDp / 3)
                    .clip(RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
                    .background(AtomicColors.indigo)
                    .testTag("dpad-highlight-right"),
            )
        }
    }
}

/**
 * The joystick option for the left-control slot. Flat charcoal
 * base disc with a thin indigo ring; the nub is solid indigo.
 *
 * Behaviour: fixed in place (it never follows the thumb). Touch
 * down inside the base (plus the grab margin) and drag; the nub
 * follows and the direction comes from the ratio rule. Release
 * snaps the nub back to centre and clears the direction. A
 * cancelled gesture clears it too, in the finally block — a stuck
 * direction is never left behind. Only one pointer is tracked, so
 * a second thumb on the buttons cannot steal the stick. A drag
 * that runs off the edge keeps its direction, clamped.
 *
 * Audit bug 18 (fixed): the nub is driven from the clamped
 * direction offset, not the raw finger offset — at full
 * deflection the nub centre sits at (baseR − knobR) and its edge
 * sits flush with the base edge. The input travel is unchanged
 * from Poing!'s (dead zone and diagonal band measured in units
 * of it); only the visual was wrong.
 *
 * It IS a D-pad at its core: the direction mask it reports is
 * the same joypad mask the D-pad reports. The click follows
 * ActuationDetector — it fires only when the stick crosses an
 * actuation threshold (neutral -> a direction, or one direction
 * -> another). A release back to neutral fires
 * [onDirectionsEmpty] instead (the spring-back settle) — only
 * when the finger leaves; sliding into the dead zone while still
 * touching fires nothing.
 */
@Composable
fun StickControl(
    held: HeldInput,
    paused: Boolean,
    onInputChanged: () -> Unit,
    // Haptics, the ActuationDetector rule: fires only on neutral
    // -> direction or direction -> direction, never on release.
    onDirectionChange: (() -> Unit)? = null,
    // The release hook (alpha.54): fires once when the finger
    // leaves after a direction was held — the nub snaps back.
    // Never when the stick slides into the dead zone while still
    // touching. Mutually exclusive with the actuation click. The
    // finally block also fires it on a pause restart (the nub
    // snaps back); a single light tick as the game pauses is the
    // spring-back, not a bug.
    onDirectionsEmpty: (() -> Unit)? = null,
    inputEnabled: Boolean = true,
    sizeDp: Dp = 144.dp,
    grabMarginDp: Dp = 8.dp,
    // The dead zone in effect for this game, in units of full
    // travel: the per-game override when it has one, otherwise
    // the global slider value. The nub still tracks the finger
    // inside the zone — only the direction is gated, never the
    // visual.
    deadZone: Float = StickInput.DEAD_ZONE,
    // Proportional steering: the stick's live state (direction
    // mask + normalised deflection t), reported on every knob
    // move and on release. The caller hands it to the session,
    // which pulses the mask the core is handed; null keeps the
    // editor preview on the old behaviour. It never fires the
    // haptics hooks — those read the direction mask only, so a
    // deeper push in the same direction reports new state
    // without re-clicking.
    onStickStateChanged: ((mask: Int, deflection: Float) -> Unit)? = null,
) {
    var sizePx by remember { mutableStateOf(0f) }
    var sizePy by remember { mutableStateOf(0f) }
    // The nub's offset, as the clamped direction offset (cx, cy)
    // in units of full input travel — not the raw finger offset
    // (audit bug 18). The draw below scales it to pixels so the
    // nub edge sits flush at full deflection.
    var knobDir by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val grabPx = with(density) { grabMarginDp.toPx() }

    // Geometry in px, from the measured touch square: the base
    // radius, the maximum input travel, and the nub radius. Null
    // until the first layout pass. The input travel is Poing!'s
    // (baseR − 0.38·baseR): the dead zone and the diagonal band
    // are measured in units of it, and it must not move.
    fun geometry(): Triple<Float, Float, Float>? {
        if (sizePx <= 0f) return null
        val baseR = sizePx / 2f - grabPx
        if (baseR <= 0f) return null
        val travelKnobR = baseR * 0.38f
        return Triple(baseR, baseR - travelKnobR, baseR * 0.55f)
    }

    Box(
        modifier = Modifier
            .testTag("stick")
            .size(sizeDp)
            .onSizeChanged {
                sizePx = it.width.toFloat()
                sizePy = it.height.toFloat()
            }
            // Keyed on [paused]: pausing restarts the loop, and
            // the finally block below clears the direction, so a
            // stick held when the pause overlay appears cannot
            // stay stuck — the same rule as the D-pad's loop.
            .conditionalPointerInput(inputEnabled, paused) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val id = down.id
                    var lastMask = 0
                    // Alpha.54 — lift-off gate: the release haptic
                    // fires once, in the finally below, when the
                    // finger leaves after a direction was held —
                    // never when the stick slides into the dead
                    // zone while still touching.
                    val releaseGate = ReleaseHapticGate()
                    fun setDirection(mask: Int) {
                        if (mask != lastMask) {
                            val previous = lastMask
                            lastMask = mask
                            held.setDirections(mask)
                            onInputChanged()
                            releaseGate.noteDirections(mask)
                            if (ActuationDetector.isActuation(previous, mask)) {
                                onDirectionChange?.invoke()
                            }
                        }
                    }
                    fun updateKnob(position: Offset) {
                        val (baseR, maxTravel, _) = geometry() ?: return
                        // The touch area is the measured sizePx x
                        // sizePy rect, so its centre is (sizePx / 2,
                        // sizePy / 2). The rect is square by intent
                        // (.size(sizeDp)), but the measured size is
                        // the truth: a non-square measurement must
                        // not shift the centre, or every touch reads
                        // as below-centre (a phantom DOWN).
                        val centre = Offset(sizePx / 2f, sizePy / 2f)
                        val raw = position - centre
                        // Direction: the drag normalised by the
                        // input travel, so the dead zone and the
                        // ratio diagonal band behave exactly as the
                        // stick's math defines them.
                        val (cx, cy) = StickInput.clamp(
                            raw.x / maxTravel,
                            raw.y / maxTravel,
                        )
                        // Nub visual (audit bug 18): the nub rides
                        // on the clamped direction offset, scaled
                        // at draw time so its edge sits flush with
                        // the base edge at full deflection — not on
                        // the raw finger offset, which overshoots
                        // the base once the finger passes the
                        // direction edge.
                        knobDir = Offset(cx, cy)
                        val mask = StickInput.direction(cx, cy, deadZone)
                        setDirection(mask)
                        // Proportional steering: the stick's live
                        // state for the session. Reported on every
                        // knob move, not only when the mask changes
                        // — a deeper push in the same direction is
                        // a new deflection with the same mask, and
                        // the pulse needs it.
                        onStickStateChanged?.invoke(
                            mask,
                            ProportionalSteering.deflection(cx, cy, deadZone),
                        )
                    }
                    try {
                        updateKnob(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == id }
                                ?: continue
                            if (!change.pressed) break
                            updateKnob(change.position)
                        }
                    } finally {
                        // Release or cancel: the nub snaps back
                        // and the direction clears. A scope restart
                        // with no drag is a no-op (the direction
                        // is already 0, so setDirection stays
                        // silent).
                        knobDir = Offset.Zero
                        setDirection(0)
                        // Alpha.54 — the release haptic fires here,
                        // once, when the finger leaves after a
                        // direction was held. The finally also fires
                        // it on a pause restart (the nub snaps
                        // back); a single light tick as the game
                        // pauses is the spring-back, not a bug.
                        if (releaseGate.releaseIfHeld()) onDirectionsEmpty?.invoke()
                        // Proportional steering: the stick is
                        // centred again, so the session drops the
                        // held state too. Without this a released
                        // stick would keep its last deflection
                        // until the next drag.
                        onStickStateChanged?.invoke(0, 0f)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val (baseR, _, knobR) = geometry() ?: Triple(0f, 0f, 0f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (baseR <= 0f) return@Canvas
            val centre = Offset(size.width / 2f, size.height / 2f)
            // Base: a flat charcoal disc with a thin indigo ring.
            drawCircle(color = AtomicColors.surface, radius = baseR, center = centre)
            drawCircle(
                color = AtomicColors.indigo.copy(alpha = 0.6f),
                radius = baseR,
                center = centre,
                style = Stroke(width = 1.dp.toPx()),
            )
            // Nub: a smaller solid-indigo disc riding inside the
            // base. Its centre is the direction offset scaled by
            // (baseR − knobR), so at full deflection its edge
            // sits flush with the base edge (audit bug 18).
            val nubCentre = centre + Offset(
                knobDir.x * (baseR - knobR),
                knobDir.y * (baseR - knobR),
            )
            drawCircle(color = AtomicColors.indigo, radius = knobR, center = nubCentre)
        }
    }
}

/**
 * One control's button, shared by the play overlay and the
 * editor so the two can never drift apart: the D-pad cross — or
 * the joystick, when the left-control choice says so — a round
 * A/B button, a wide L/R shoulder pill, or a small Start/Select
 * pill, in Atomic's one theme, at the spec's size. The FF / 0.5x
 * / RW buttons are 48dp circles here too: FF and RW hold, 0.5x
 * toggles. Visibility is the overlay's job, not this button's —
 * the overlay filters hidden buttons before this is reached.
 */
@Composable
fun ControlButton(
    spec: OverlayControl,
    held: HeldInput,
    paused: Boolean,
    onInputChanged: () -> Unit,
    onControlDown: () -> Unit,
    // Which control lives in the left-hand slot. The D-pad is
    // the default, so existing callers keep the cross unless
    // they pass the choice.
    leftControl: LeftControl = LeftControl.DPAD,
    // Per-button character: the release tick, the D-pad / stick
    // roll tick, the Start/Select light click, the L/R shoulder
    // click. Defaults keep the editor preview on the single
    // press click.
    onControlUp: () -> Unit = {},
    onDirectionTick: () -> Unit = onControlDown,
    onLightDown: () -> Unit = onControlDown,
    onShoulderDown: () -> Unit = onControlDown,
    // The joystick dead zone in effect for this game. The D-pad
    // never reads it.
    deadZone: Float = StickInput.DEAD_ZONE,
    // Proportional steering: the stick's live state for the
    // session. The editor preview keeps the null default.
    onStickStateChanged: ((mask: Int, deflection: Float) -> Unit)? = null,
    // The FF / 0.5x / RW actions. The editor previews with the
    // defaults (no-ops): a press there is inert, the game is
    // paused.
    slowOn: Boolean = false,
    onFfDown: () -> Unit = {},
    onFfUp: () -> Unit = {},
    onSlowToggle: () -> Unit = {},
    onRwDown: () -> Unit = {},
    onRwUp: () -> Unit = {},
    // The D-pad envelope split: the routed direction callback.
    // Null falls back to the plain roll tick.
    onDpadDirectionChange: ((Int, Int) -> Unit)? = null,
    // Audit bug 5: false when the layout opacity is 0 — the
    // buttons draw (invisibly) but take no touches.
    inputEnabled: Boolean = true,
) {
    when (spec.id) {
        ControlId.DPAD -> when (leftControl) {
            LeftControl.DPAD -> DpadControl(
                held, paused, onInputChanged,
                // The split: the routed callback when the caller
                // supplies one, else the plain roll tick for every
                // direction change.
                onDirectionChange = onDpadDirectionChange ?: { _, _ -> onDirectionTick() },
                onDirectionsEmpty = onControlUp,
                inputEnabled = inputEnabled,
                sizeDp = spec.sizeDp.dp,
            )
            // The joystick lives in the same slot: the same spec
            // (position, size) and the same layout opacity, so a
            // game that switches keeps its tuned spot, and the
            // editor moves and resizes it exactly like the D-pad.
            LeftControl.STICK -> StickControl(
                held, paused, onInputChanged, onDirectionChange = onDirectionTick,
                onDirectionsEmpty = onControlUp,
                inputEnabled = inputEnabled,
                sizeDp = spec.sizeDp.dp,
                deadZone = deadZone,
                onStickStateChanged = onStickStateChanged,
            )
        }
        ControlId.A -> HoldButton(
            "A", GbaInput.A, held, paused, onInputChanged, onDown = onControlDown, onUp = onControlUp,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.B -> HoldButton(
            "B", GbaInput.B, held, paused, onInputChanged, onDown = onControlDown, onUp = onControlUp,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.L -> HoldButton(
            "L", GbaInput.L, held, paused, onInputChanged, onDown = onShoulderDown, onUp = onControlUp, shoulder = true,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.R -> HoldButton(
            "R", GbaInput.R, held, paused, onInputChanged, onDown = onShoulderDown, onUp = onControlUp, shoulder = true,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.START -> HoldButton(
            "Start", GbaInput.START, held, paused, onInputChanged, onDown = onLightDown, onUp = onControlUp, pill = true,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.SELECT -> HoldButton(
            "Select", GbaInput.SELECT, held, paused, onInputChanged, onDown = onLightDown, onUp = onControlUp, pill = true,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
        )
        ControlId.FF -> HoldActionButton(
            "FF", paused, onDown = onFfDown, onUp = onFfUp,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
            // Audit bug 19, decided: the utility buttons click
            // lightly, like Start/Select — they are not silent.
            onHapticDown = onLightDown,
            onHapticUp = onControlUp,
        )
        ControlId.SLOW -> ToggleActionButton(
            "0.5x", checked = slowOn, onToggle = onSlowToggle,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
            onHapticToggle = onLightDown,
        )
        ControlId.RW -> HoldActionButton(
            "RW", paused, onDown = onRwDown, onUp = onRwUp,
            sizeDp = spec.sizeDp.dp,
            inputEnabled = inputEnabled,
            onHapticDown = onLightDown,
            onHapticUp = onControlUp,
        )
    }
}
