package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Alpha.33 (F7): distinct save/load messages instead of one blanket failure string. */
class SaveLoadMessageTest {
    @Test fun `save ok says state saved`() {
        assertEquals("State saved", saveStateMessage(true))
    }

    @Test fun `save failure says could not save`() {
        assertEquals("Could not save state", saveStateMessage(false))
    }

    @Test fun `load ok says state loaded`() {
        assertEquals("State loaded", loadStateMessage(true, true))
    }

    @Test fun `load failure with a state file says corrupt`() {
        assertEquals("Saved state is corrupt", loadStateMessage(false, true))
    }

    @Test fun `load failure with no state file says no saved state yet`() {
        assertEquals("No saved state yet", loadStateMessage(false, false))
    }
}
