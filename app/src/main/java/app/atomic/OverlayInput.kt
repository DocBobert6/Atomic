package app.atomic

import kotlin.math.abs
import kotlin.math.sqrt

// Atomic — overlay input math (alpha.39, ported from Poing!).
//
// The D-pad direction gate, the joystick direction gate, and the
// actuation rule, as pure Kotlin with no Android dependency, so
// they run under the plain-JVM pure tests.
//
// Audit bug 20 (shared constants): the dead zone 0.22 and the
// diagonal ratio 0.35 live here, once, with names that say what
// each gates — Poing! had 0.22 in two files and 0.35 meaning three
// different things in three files. The D-pad and the stick share
// both numbers.
//
// Audit bug 2 (D-pad diagonal dead band): Poing!'s D-pad used a
// radial dead zone (0.22) PLUS per-axis thresholds (0.35), which
// left a wedge (magnitude 0.22–0.495 at 45°) reporting nothing —
// diagonals needed ~41% harder push than cardinals. Both controls
// here use the stick's ratio rule instead: past the dead zone, a
// push counts as a diagonal when the smaller axis is at least
// 0.35 of the larger, so a 45° push registers as soon as it
// clears the dead zone, exactly like a cardinal.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The control in the left-hand slot: the D-pad cross, or a joystick. One slot holds EITHER, never both. */
enum class LeftControl {
    DPAD,
    STICK,
}

fun leftControlFromName(raw: String?): LeftControl = when (raw?.lowercase()) {
    "stick" -> LeftControl.STICK
    else -> LeftControl.DPAD
}

object OverlayInput {
    /**
     * Inside this normalised radius from the centre, no direction.
     * Shared by the D-pad (fixed) and the stick (its default — the
     * stick's own value is adjustable 0–50% in Settings).
     */
    const val DEAD_ZONE = 0.22f

    /**
     * Ratio of the smaller axis to the larger at which a push
     * counts as a diagonal (both directions on). 0.35 gives a
     * diagonal band of about 19 to 71 degrees off horizontal
     * (~51 degrees); a deliberate straight push keeps its
     * cardinal (each cardinal keeps a ~19-degree band).
     */
    const val DIAGONAL_RATIO = 0.35f

    /** Direction bits from a press at (x, y) inside a pad of [size] px. +x is right, +y is down. */
    fun dpadDirection(x: Float, y: Float, size: Float): Int {
        if (size <= 0f) return 0
        val half = size / 2f
        if (half <= 0f) return 0
        val dx = ((x - half) / half).coerceIn(-1f, 1f)
        val dy = ((y - half) / half).coerceIn(-1f, 1f)
        return directionFromOffset(dx, dy, DEAD_ZONE)
    }

    /**
     * Direction bits from a normalised offset (dx, dy), each in
     * units of full travel (1.0 = the edge). The shared gate for
     * the D-pad and the stick: radial dead zone, then the ratio
     * rule for diagonals. [deadZone] is the gate, in the same
     * units — below it nothing, above it the exact same rule.
     */
    fun directionFromOffset(dx: Float, dy: Float, deadZone: Float): Int {
        val ax = abs(dx)
        val ay = abs(dy)
        val mag = sqrt(dx * dx + dy * dy)
        if (mag < deadZone) return 0
        return if (minOf(ax, ay) >= DIAGONAL_RATIO * maxOf(ax, ay)) {
            var mask = 0
            if (dy < 0) mask = mask or GbaInput.UP else mask = mask or GbaInput.DOWN
            if (dx < 0) mask = mask or GbaInput.LEFT else mask = mask or GbaInput.RIGHT
            mask
        } else if (ax >= ay) {
            if (dx < 0) GbaInput.LEFT else GbaInput.RIGHT
        } else {
            if (dy < 0) GbaInput.UP else GbaInput.DOWN
        }
    }
}

object StickInput {
    /** The adjustable dead zone, in percent of full travel: 0–50 in steps of 5, 22 by default. */
    const val DEAD_ZONE_MIN_PCT = 0
    const val DEAD_ZONE_MAX_PCT = 50
    const val DEAD_ZONE_DEFAULT_PCT = 22
    const val DEAD_ZONE_STEP_PCT = 5

    /** The default dead zone in units of full travel (22%). */
    const val DEAD_ZONE = OverlayInput.DEAD_ZONE

    /** A dead-zone percent as a fraction of full travel, clamped to the 0–50% range. */
    fun deadZoneFraction(pct: Int): Float =
        pct.coerceIn(DEAD_ZONE_MIN_PCT, DEAD_ZONE_MAX_PCT) / 100f

    /**
     * Direction bits from the knob offset (dx, dy), each in units
     * of full travel. [deadZone] is the gate, in the same units.
     * A pure gate: no rescaling, because the stick outputs
     * directions, not an analog value.
     */
    fun direction(dx: Float, dy: Float, deadZone: Float = DEAD_ZONE): Int =
        OverlayInput.directionFromOffset(dx, dy, deadZone)

    /** Clamp a knob offset to the stick's maximum travel, so the knob never leaves the base ring. */
    fun clamp(dx: Float, dy: Float): Pair<Float, Float> {
        val mag = sqrt(dx * dx + dy * dy)
        if (mag <= 1.0f) return dx to dy
        return (dx / mag) to (dy / mag)
    }
}

/**
 * The microswitch click rule: the click fires only when the
 * stick crosses an actuation threshold (neutral -> a direction,
 * or one direction -> another). A release back to neutral stays
 * silent. Button bits are ignored — only the direction set
 * matters, so a button press while holding a direction never
 * re-clicks the stick.
 */
object ActuationDetector {
    /** The direction bits of a joypad mask (up/down/left/right). */
    val DIRECTION_BITS: Int = GbaInput.UP or GbaInput.DOWN or GbaInput.LEFT or GbaInput.RIGHT

    /** True when the stick crossed an actuation threshold between these two masks. */
    fun isActuation(previousMask: Int, newMask: Int): Boolean {
        val previous = previousMask and DIRECTION_BITS
        val current = newMask and DIRECTION_BITS
        return current != 0 && current != previous
    }
}
