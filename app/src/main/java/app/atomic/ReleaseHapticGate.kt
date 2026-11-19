package app.atomic

// Atomic — lift-off gate for the D-pad / stick release haptic (alpha.54).
//
// Robert 2026-11-19: the release tick should fire only when the
// finger actually leaves the screen. The D-pad and the stick both
// used to fire it whenever the direction set went empty —
// including when the thumb slid back to neutral (D-pad centre,
// stick dead zone) while still touching — so a roll and a release
// felt alike. The gate remembers whether a direction was held
// during this gesture and fires exactly once, at the moment the
// last finger leaves. The input still clears the moment the
// direction goes empty; only the haptic waits for lift-off. A
// gesture that never held a direction (a tap on the centre)
// fires nothing. A pause restart drops the gate with the loop, so
// it never fires on pause (D-pad); the stick's finally also
// fires it on a pause restart — that is the documented
// spring-back tick, unchanged.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One release haptic per gesture, at lift-off only. */
internal class ReleaseHapticGate {
    private var hadDirection = false

    /** Note the current direction set; a non-empty set arms the gate. */
    fun noteDirections(mask: Int) {
        if (mask != 0) hadDirection = true
    }

    /**
     * True once, when a direction was held during this gesture.
     * The caller fires the release haptic on true. Resets, so a
     * second call without a new direction returns false.
     */
    fun releaseIfHeld(): Boolean {
        if (!hadDirection) return false
        hadDirection = false
        return true
    }

    /** Drop the armed state without firing (a pause restart). */
    fun reset() {
        hadDirection = false
    }
}
