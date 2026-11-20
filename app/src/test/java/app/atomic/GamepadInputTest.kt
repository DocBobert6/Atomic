package app.atomic

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Alpha.57 — physical gamepad: mapping, axis threshold, state
// bookkeeping, merge with touch, and steering pass-through. Pure
// JVM: keyCodeToBit / axisDirections / GamepadState need only the
// key-code constants, and the merge + steering checks drive
// HeldInput / SteeringPulse directly. The event-gating checks
// (handleKeyEvent / handleMotionEvent) need real KeyEvent /
// MotionEvent objects and live in GamepadInputEventsTest
// (Robolectric, CI only).
// SPDX-License-Identifier: GPL-3.0-or-later
class GamepadInputTest {

    @Before
    fun resetPad() {
        GamepadInput.enabled = false
        GamepadInput.onMaskChanged = null
        GamepadInput.state.clear()
    }

    @Test
    fun `mapped keys reach the right GBA bit`() {
        assertEquals(GbaInput.UP, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(GbaInput.DOWN, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(GbaInput.LEFT, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(GbaInput.RIGHT, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(GbaInput.A, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(GbaInput.B, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(GbaInput.START, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_START))
        assertEquals(GbaInput.SELECT, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_SELECT))
        assertEquals(GbaInput.L, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(GbaInput.R, GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_R1))
    }

    @Test
    fun `X Y L2 R2 L3 R3 and Back are unmapped`() {
        // Decided, not overlooked: X/Y and L2/R2 are mGBA turbo
        // keys, the GBA has no X/Y, and Atomic has no turbo; L3/R3
        // are the thumb buttons (KEYCODE_BUTTON_THUMBL/R).
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_X))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_Y))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_L2))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_R2))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_THUMBL))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BUTTON_THUMBR))
        assertNull(GamepadInput.keyCodeToBit(KeyEvent.KEYCODE_BACK))
        assertNull(GamepadInput.keyCodeToBit(999))
    }

    @Test
    fun `axis threshold is 0 5 both ways on both axes`() {
        assertEquals(0, GamepadInput.axisDirections(0.5f, 0f))
        assertEquals(0, GamepadInput.axisDirections(-0.5f, 0f))
        assertEquals(0, GamepadInput.axisDirections(0f, 0.5f))
        assertEquals(0, GamepadInput.axisDirections(0f, -0.5f))
        assertEquals(GbaInput.RIGHT, GamepadInput.axisDirections(0.51f, 0f))
        assertEquals(GbaInput.LEFT, GamepadInput.axisDirections(-0.51f, 0f))
        assertEquals(GbaInput.DOWN, GamepadInput.axisDirections(0f, 0.51f))
        assertEquals(GbaInput.UP, GamepadInput.axisDirections(0f, -0.51f))
        assertEquals(0, GamepadInput.axisDirections(0f, 0f))
    }

    @Test
    fun `diagonals fall out of both axes past threshold`() {
        assertEquals(
            GbaInput.RIGHT or GbaInput.UP,
            GamepadInput.axisDirections(0.8f, -0.8f),
        )
        assertEquals(
            GbaInput.LEFT or GbaInput.DOWN,
            GamepadInput.axisDirections(-0.8f, 0.8f),
        )
    }

    @Test
    fun `state press release bookkeeping`() {
        val state = GamepadInput.state
        assertEquals(GbaInput.A, state.onKey(KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(GbaInput.A or GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_B, true))
        // Repeat down is idempotent: the button is already pressed.
        assertEquals(GbaInput.A or GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_A, false))
        // Release of an unpressed key is a no-op.
        assertEquals(GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_A, false))
        // An unmapped key never touches the mask.
        assertEquals(GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_X, true))
        assertEquals(GbaInput.B, state.onKey(KeyEvent.KEYCODE_BUTTON_X, false))
        assertEquals(0, state.onKey(KeyEvent.KEYCODE_BUTTON_B, false))
    }

    @Test
    fun `onAxes ORs stick and hat`() {
        val state = GamepadInput.state
        assertEquals(GbaInput.RIGHT or GbaInput.DOWN, state.onAxes(0.8f, 0f, 0f, 0.8f))
        assertEquals(GbaInput.LEFT, state.onAxes(-0.8f, 0f, 0f, 0f))
        assertEquals(0, state.onAxes(0f, 0f, 0f, 0f))
    }

    @Test
    fun `onAxes never drops a held button`() {
        val state = GamepadInput.state
        state.onKey(KeyEvent.KEYCODE_BUTTON_A, true)
        assertEquals(GbaInput.A, state.onAxes(0f, 0f, 0f, 0f))
        assertEquals(GbaInput.A or GbaInput.RIGHT, state.onAxes(0.8f, 0f, 0f, 0f))
    }

    @Test
    fun `clear zeroes everything`() {
        val state = GamepadInput.state
        state.onKey(KeyEvent.KEYCODE_BUTTON_A, true)
        state.onAxes(0.8f, 0f, 0f, 0f)
        assertTrue(state.mask != 0)
        state.clear()
        assertEquals(0, state.mask)
        // Clearing also forgets the buttons: a later release is a no-op.
        assertEquals(0, state.onKey(KeyEvent.KEYCODE_BUTTON_A, false))
    }

    @Test
    fun `merged mask is touch OR pad and each side survives the other release`() {
        val held = HeldInput()
        val pad = GamepadInput.state
        pad.onKey(KeyEvent.KEYCODE_BUTTON_A, true)
        held.setBit(GbaInput.B, true)
        assertEquals(GbaInput.A or GbaInput.B, held.mask or pad.mask)
        // The pad releases while touch still holds B: B survives.
        pad.onKey(KeyEvent.KEYCODE_BUTTON_A, false)
        assertEquals(GbaInput.B, held.mask or pad.mask)
        // Touch releases while the pad holds A: A survives.
        pad.onKey(KeyEvent.KEYCODE_BUTTON_A, true)
        held.setBit(GbaInput.B, false)
        assertEquals(GbaInput.A, held.mask or pad.mask)
    }

    @Test
    fun `a pad button held through a clearHeldInputs equivalent clears to zero`() {
        val held = HeldInput()
        val pad = GamepadInput.state
        held.setBit(GbaInput.B, true)
        pad.onKey(KeyEvent.KEYCODE_BUTTON_A, true)
        assertEquals(GbaInput.A or GbaInput.B, held.mask or pad.mask)
        held.clear()
        pad.clear()
        assertEquals(0, held.mask or pad.mask)
    }

    @Test
    fun `with steering on and the touch stick neutral a pad direction passes unpulsed`() {
        val pulse = SteeringPulse()
        val raw = GbaInput.RIGHT
        repeat(2 * ProportionalSteering.PERIOD_FRAMES) {
            assertEquals(raw, pulse.maskForFrame(raw, 0, 0f, true))
        }
    }

    @Test
    fun `with steering on the pad bit passes while the stick bit pulses`() {
        val pulse = SteeringPulse()
        val padBit = GbaInput.RIGHT
        val stickBit = GbaInput.UP
        val raw = padBit or stickBit
        var stickOnCount = 0
        repeat(2 * ProportionalSteering.PERIOD_FRAMES) {
            val out = pulse.maskForFrame(raw, stickBit, 0.5f, true)
            // The pad's bit is on every frame; the stick's bit is
            // gated by the pulse (half deflection, duty 0.25: 1 ON
            // frame in the first period, 2 in the second, carry
            // included — 3 of 12).
            assertTrue(out and padBit != 0)
            if (out and stickBit != 0) stickOnCount++
        }
        assertEquals(3, stickOnCount)
    }
}
