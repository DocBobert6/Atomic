package app.atomic

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Alpha.57 — physical gamepad event gating (Robolectric, CI
// only): handleKeyEvent / handleMotionEvent need real KeyEvent /
// MotionEvent objects, so they cannot run on the plain-JVM
// pure-test harness. The mapping / state / merge / steering half
// of the same feature is GamepadInputTest (pure JVM).
// SPDX-License-Identifier: GPL-3.0-or-later
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GamepadInputEventsTest {

    @Before
    fun setUp() {
        GamepadInput.enabled = false
        GamepadInput.onMaskChanged = null
        GamepadInput.state.clear()
    }

    @After
    fun tearDown() {
        GamepadInput.enabled = false
        GamepadInput.onMaskChanged = null
        GamepadInput.state.clear()
    }

    private fun key(action: Int, keyCode: Int, source: Int): KeyEvent =
        KeyEvent(0L, 0L, action, keyCode, 0, 0, 0, 0, 0, source)

    private fun gamepadKey(action: Int, keyCode: Int): KeyEvent =
        key(action, keyCode, InputDevice.SOURCE_GAMEPAD)

    private fun joystickMove(x: Float, y: Float, source: Int = InputDevice.SOURCE_JOYSTICK): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = 0f
            this.y = 0f
            setAxisValue(MotionEvent.AXIS_X, x)
            setAxisValue(MotionEvent.AXIS_Y, y)
        })
        return MotionEvent.obtain(
            0L, 0L, MotionEvent.ACTION_MOVE, 1, props, coords,
            0, 0, 1f, 1f, 0, 0, source, 0,
        )
    }

    @Test
    fun `handleKeyEvent returns false while disabled`() {
        assertFalse(GamepadInput.handleKeyEvent(gamepadKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)))
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleKeyEvent consumes a mapped gamepad button while enabled`() {
        GamepadInput.enabled = true
        var changedTo: Int? = null
        GamepadInput.onMaskChanged = { changedTo = it }
        assertTrue(GamepadInput.handleKeyEvent(gamepadKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)))
        assertEquals(GbaInput.A, GamepadInput.state.mask)
        assertEquals(GbaInput.A, changedTo)
        assertTrue(GamepadInput.handleKeyEvent(gamepadKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A)))
        assertEquals(0, GamepadInput.state.mask)
        assertEquals(0, changedTo)
    }

    @Test
    fun `handleKeyEvent ignores keyboard keys while enabled`() {
        GamepadInput.enabled = true
        assertFalse(
            GamepadInput.handleKeyEvent(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, InputDevice.SOURCE_KEYBOARD)),
        )
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleKeyEvent never swallows Back`() {
        GamepadInput.enabled = true
        assertFalse(GamepadInput.handleKeyEvent(gamepadKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertFalse(GamepadInput.handleKeyEvent(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_KEYBOARD)))
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleKeyEvent ignores unmapped pad keys`() {
        GamepadInput.enabled = true
        assertFalse(GamepadInput.handleKeyEvent(gamepadKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X)))
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleMotionEvent returns false while disabled`() {
        assertFalse(GamepadInput.handleMotionEvent(joystickMove(0.8f, 0f)))
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleMotionEvent consumes a joystick move while enabled`() {
        GamepadInput.enabled = true
        var changedTo: Int? = null
        GamepadInput.onMaskChanged = { changedTo = it }
        assertTrue(GamepadInput.handleMotionEvent(joystickMove(0.8f, 0f)))
        assertEquals(GbaInput.RIGHT, GamepadInput.state.mask)
        assertEquals(GbaInput.RIGHT, changedTo)
        assertTrue(GamepadInput.handleMotionEvent(joystickMove(0f, 0f)))
        assertEquals(0, GamepadInput.state.mask)
    }

    @Test
    fun `handleMotionEvent ignores a non-joystick move while enabled`() {
        GamepadInput.enabled = true
        assertFalse(GamepadInput.handleMotionEvent(joystickMove(0.8f, 0f, InputDevice.SOURCE_TOUCHSCREEN)))
        assertEquals(0, GamepadInput.state.mask)
    }
}
