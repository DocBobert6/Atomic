package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — proportional steering: t-squared duty, error
// diffusion, and the pulse state machine.
class ProportionalSteeringTest {

    @Test
    fun `deflection is zero at and below the dead zone, one at full travel`() {
        assertEquals(0f, ProportionalSteering.deflection(0.1f, 0.0f, 0.22f), 0.001f)
        assertEquals(0f, ProportionalSteering.deflection(0.22f, 0.0f, 0.22f), 0.001f)
        assertEquals(1f, ProportionalSteering.deflection(1.0f, 0.0f, 0.22f), 0.001f)
        assertEquals(0.5f, ProportionalSteering.deflection(0.61f, 0.0f, 0.22f), 0.01f)
    }

    @Test
    fun `duty is t-squared`() {
        assertEquals(0f, ProportionalSteering.duty(0f), 0.001f)
        assertEquals(0.25f, ProportionalSteering.duty(0.5f), 0.001f)
        assertEquals(0.01f, ProportionalSteering.duty(0.1f), 0.001f)
        assertEquals(1f, ProportionalSteering.duty(1f), 0.001f)
    }

    @Test
    fun `on frames follow the duty with carry`() {
        // t = 0.5 -> duty 0.25 -> 6 * 0.25 = 1.5 frames; floor(1.5 + 0) = 1.
        assertEquals(1, ProportionalSteering.onFrames(0.5f, 0f))
        // The 0.5 remainder carries: next period floor(1.5 + 0.5) = 2.
        assertEquals(2, ProportionalSteering.onFrames(0.5f, 0.5f))
        assertEquals(6, ProportionalSteering.onFrames(1f, 0f))
        assertEquals(0, ProportionalSteering.onFrames(0f, 0f))
    }

    @Test
    fun `tiny deflection fires eventually through error diffusion`() {
        // t = 0.1 -> duty 0.01 -> 0.06 frames per period. Over many
        // periods the carry accumulates until one full-steering
        // frame fires, instead of nothing every period.
        var carry = 0f
        var totalOn = 0
        repeat(100) {
            totalOn += ProportionalSteering.onFrames(0.1f, carry)
            carry = ProportionalSteering.nextCarry(0.1f, carry)
        }
        // 100 periods * 0.06 = 6 frames, exactly (within rounding).
        assertEquals(6, totalOn)
        assertTrue(carry in 0f..1f)
    }

    @Test
    fun `pulsed mask gates only the stick direction bits`() {
        val stick = GbaInput.LEFT
        val raw = stick or GbaInput.A or GbaInput.B
        // ON step: everything passes.
        assertEquals(raw, ProportionalSteering.pulsedMask(raw, stick, 0, 6))
        // OFF step: only the stick bits drop; A/B pass through.
        assertEquals(GbaInput.A or GbaInput.B, ProportionalSteering.pulsedMask(raw, stick, 5, 0))
        // No stick direction held: the mask passes untouched.
        assertEquals(raw, ProportionalSteering.pulsedMask(raw, 0, 5, 0))
    }

    @Test
    fun `pulse machine holds the period count and resets`() {
        val pulse = SteeringPulse()
        val stick = GbaInput.RIGHT
        val raw = stick or GbaInput.A
        // Full deflection: held continuously for a whole period.
        repeat(ProportionalSteering.PERIOD_FRAMES) {
            assertEquals(raw, pulse.maskForFrame(raw, stick, 1f, true))
        }
        // Half deflection: duty 0.25 -> 1 ON frame, then OFF.
        pulse.reset()
        var onCount = 0
        repeat(ProportionalSteering.PERIOD_FRAMES) {
            if (pulse.maskForFrame(raw, stick, 0.5f, true) and stick != 0) onCount++
        }
        assertEquals(1, onCount)
        // Disabled: the raw mask passes, and the pulse restarts.
        assertEquals(raw, pulse.maskForFrame(raw, stick, 0.5f, false))
        // No stick held: the raw mask passes untouched.
        assertEquals(raw, pulse.maskForFrame(raw, 0, 0.5f, true))
    }

    @Test
    fun `pulse period is six frames`() {
        assertEquals(6, ProportionalSteering.PERIOD_FRAMES)
    }
}
