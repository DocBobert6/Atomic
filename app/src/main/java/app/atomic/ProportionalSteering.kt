package app.atomic

import kotlin.math.floor

// Atomic — proportional steering (alpha.39, ported from Poing!).
//
// The joystick's deflection controls HOW MUCH steering the game
// gets, not just on or off. Past the dead zone the stick's output
// is still a digital direction mask, so the deflection is turned
// into a duty cycle: a slight push pulses the direction in rapid
// gentle taps — like tapping the D-pad on real hardware — and full
// deflection holds it continuously. The duty follows t-squared, so
// slight pushes count for much less, and the fractional remainder
// carries forward across periods (error diffusion), so a tiny push
// gives one full-steering frame every N periods rather than
// nothing-or-a-sixth.
//
// The period is 6 emulated frames: at the GBA's 59.73 fps that is
// ~100 ms — derived from Atomic's frame cadence, not copied as a
// bare number (audit §7 item 10). The pulse lives in the emu loop
// in game time, so fast-forward keeps the steering consistent in
// game time; the haptics and the input display read the raw
// direction and never see the pulsing.
//
// Audit bug 21: Poing!'s pulsedMask took an `enabled` parameter
// that its only call site always passed as true — the toggle check
// had already happened upstream. The parameter is gone; the
// caller (SteeringPulse) owns the enabled check.
// SPDX-License-Identifier: GPL-3.0-or-later

object ProportionalSteering {
    /** The pulse period, in emulated frames: 6 frames is ~100 ms at the GBA's 59.73 fps. Fixed by design. */
    const val PERIOD_FRAMES = 6

    /**
     * The normalised deflection t in 0..1, from the knob offset
     * (cx, cy) in units of full travel and the dead zone in the
     * same units. The dead zone applies first: at or below it
     * t is 0 (nothing), and t reaches 1 at full travel.
     */
    fun deflection(dx: Float, dy: Float, deadZone: Float): Float {
        val mag = kotlin.math.sqrt(dx * dx + dy * dy)
        if (mag <= deadZone) return 0f
        return ((mag - deadZone) / (1f - deadZone)).coerceIn(0f, 1f)
    }

    /** The duty at deflection t: t-squared, not t. Full deflection is still exactly 1 — held continuously. */
    fun duty(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c
    }

    /**
     * The frames of the period the direction is ON at deflection
     * t, with the fractional remainder [carry] carried in from
     * earlier periods: floor(6 * duty + carry), clamped to the
     * period. The remainder is what makes a duty below one frame
     * per period still fire eventually instead of rounding down
     * to nothing every period.
     */
    fun onFrames(t: Float, carry: Float): Int =
        floor(PERIOD_FRAMES * duty(t) + carry).toInt().coerceIn(0, PERIOD_FRAMES)

    /**
     * The remainder left after this period's ON frames, to carry
     * into the next period: (6 * duty + carry) minus the frames
     * just counted, always in [0, 1).
     */
    fun nextCarry(t: Float, carry: Float): Float {
        val total = PERIOD_FRAMES * duty(t) + carry
        return (total - floor(total)).coerceIn(0f, 1f)
    }

    /** True when the pulse is ON at this step of the period (steps cycle 0..5). */
    fun isOn(step: Int, onFrames: Int): Boolean =
        (step % PERIOD_FRAMES) < onFrames.coerceIn(0, PERIOD_FRAMES)

    /**
     * The mask the core is handed this step. The stick's
     * direction bits ([stickMask], as reported by the stick
     * control) are gated by the pulse — [onFrames] is the
     * current period's ON count, computed once per period by
     * the caller; every other bit — the face buttons, the
     * D-pad when it is in the slot — passes through untouched.
     */
    fun pulsedMask(rawMask: Int, stickMask: Int, step: Int, onFrames: Int): Int {
        val stickBits = stickMask and ActuationDetector.DIRECTION_BITS
        if (stickBits == 0) return rawMask
        return if (isOn(step, onFrames)) rawMask else rawMask and stickBits.inv()
    }
}

/**
 * The pulse state machine, owned by the session's emu loop (one
 * step per emulated frame). The period's ON count is computed
 * once, at the period's first step, from the deflection live at
 * that moment, then held for the whole period; the carry survives
 * across periods so a sub-frame duty still fires eventually.
 * Disabled, or with no stick direction held, the mask reaches
 * the core exactly as it always did. Reset on resume and
 * whenever the pulse cannot run, so a stale step never gates
 * the first frame back.
 */
class SteeringPulse {
    private var step = 0
    private var carry = 0f
    private var periodOnFrames = ProportionalSteering.PERIOD_FRAMES

    /** The mask the core is handed for this emulated frame. Advances the pulse by one frame. */
    fun maskForFrame(rawMask: Int, stickMask: Int, deflection: Float, enabled: Boolean): Int {
        if (!enabled || (stickMask and ActuationDetector.DIRECTION_BITS) == 0) {
            reset()
            return rawMask
        }
        if (step == 0) {
            periodOnFrames = ProportionalSteering.onFrames(deflection, carry)
            carry = ProportionalSteering.nextCarry(deflection, carry)
        }
        val out = ProportionalSteering.pulsedMask(rawMask, stickMask, step, periodOnFrames)
        step = (step + 1) % ProportionalSteering.PERIOD_FRAMES
        return out
    }

    /** Restart the pulse: the next frame starts a fresh period with no carried remainder. */
    fun reset() {
        step = 0
        carry = 0f
        periodOnFrames = ProportionalSteering.PERIOD_FRAMES
    }
}
