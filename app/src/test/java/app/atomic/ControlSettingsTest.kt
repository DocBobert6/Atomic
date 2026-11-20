package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the control-settings defaults and the reset map
// (audit bug 8: the reset iterates this map, so no field can be
// silently omitted).
class ControlSettingsTest {

    @Test
    fun `reset map holds every control key with its documented default`() {
        val reset = ControlSettings.RESET_VALUES
        assertEquals(13, reset.size)
        assertEquals(true, reset[ControlSettings.KEY_HAPTICS_ENABLED])
        assertEquals(100, reset[ControlSettings.KEY_HAPTIC_STRENGTH])
        assertEquals("dpad", reset[ControlSettings.KEY_LEFT_CONTROL])
        assertEquals(22, reset[ControlSettings.KEY_STICK_DEAD_ZONE_PCT])
        assertEquals(false, reset[ControlSettings.KEY_PROPORTIONAL_STEERING])
        assertEquals(false, reset[ControlSettings.KEY_FF_VISIBLE])
        assertEquals(2, reset[ControlSettings.KEY_FF_SPEED])
        assertEquals(false, reset[ControlSettings.KEY_SLOW_VISIBLE])
        assertEquals(false, reset[ControlSettings.KEY_REWIND_VISIBLE])
        assertEquals(false, reset[ControlSettings.KEY_RACING_GLOBAL])
        assertEquals(true, reset[ControlSettings.KEY_EDITOR_SNAP])
        assertEquals(true, reset[ControlSettings.KEY_EDITOR_TOGETHER])
        assertEquals("factory", reset[ControlSettings.KEY_DEFAULT_LAYOUT])
    }

    @Test
    fun `every reset value matches its named default constant`() {
        assertEquals(ControlSettings.DEFAULT_HAPTICS_ENABLED, ControlSettings.RESET_VALUES[ControlSettings.KEY_HAPTICS_ENABLED])
        assertEquals(ControlSettings.DEFAULT_HAPTIC_STRENGTH, ControlSettings.RESET_VALUES[ControlSettings.KEY_HAPTIC_STRENGTH])
        assertEquals(ControlSettings.DEFAULT_LEFT_CONTROL, ControlSettings.RESET_VALUES[ControlSettings.KEY_LEFT_CONTROL])
        assertEquals(ControlSettings.DEFAULT_STICK_DEAD_ZONE_PCT, ControlSettings.RESET_VALUES[ControlSettings.KEY_STICK_DEAD_ZONE_PCT])
        assertEquals(ControlSettings.DEFAULT_PROPORTIONAL_STEERING, ControlSettings.RESET_VALUES[ControlSettings.KEY_PROPORTIONAL_STEERING])
        assertEquals(ControlSettings.DEFAULT_FF_VISIBLE, ControlSettings.RESET_VALUES[ControlSettings.KEY_FF_VISIBLE])
        assertEquals(ControlSettings.DEFAULT_FF_SPEED, ControlSettings.RESET_VALUES[ControlSettings.KEY_FF_SPEED])
        assertEquals(ControlSettings.DEFAULT_SLOW_VISIBLE, ControlSettings.RESET_VALUES[ControlSettings.KEY_SLOW_VISIBLE])
        assertEquals(ControlSettings.DEFAULT_REWIND_VISIBLE, ControlSettings.RESET_VALUES[ControlSettings.KEY_REWIND_VISIBLE])
        assertEquals(ControlSettings.DEFAULT_RACING_GLOBAL, ControlSettings.RESET_VALUES[ControlSettings.KEY_RACING_GLOBAL])
        assertEquals(ControlSettings.DEFAULT_EDITOR_SNAP, ControlSettings.RESET_VALUES[ControlSettings.KEY_EDITOR_SNAP])
        assertEquals(ControlSettings.DEFAULT_EDITOR_TOGETHER, ControlSettings.RESET_VALUES[ControlSettings.KEY_EDITOR_TOGETHER])
        assertEquals(ControlSettings.DEFAULT_DEFAULT_LAYOUT, ControlSettings.RESET_VALUES[ControlSettings.KEY_DEFAULT_LAYOUT])
    }

    @Test
    fun `stored FF speed maps through PlaySpeed`() {
        assertEquals(PlaySpeed.FF2, ControlSettings.ffSpeedFromStored(2))
        assertEquals(PlaySpeed.NORMAL, ControlSettings.ffSpeedFromStored(7))
        assertTrue(ControlSettings.RESET_VALUES.keys.all { it.isNotBlank() })
    }
}
