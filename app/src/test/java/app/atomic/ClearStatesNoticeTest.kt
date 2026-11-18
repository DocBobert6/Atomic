package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Alpha.33 (F17): the clear-saved-states notice reports the honest outcome. */
class ClearStatesNoticeTest {
    @Test fun `cleared reports saved states cleared`() {
        assertEquals("Saved states cleared", clearStatesNotice(true))
    }

    @Test fun `failed clear reports could not clear`() {
        assertEquals("Could not clear saved states", clearStatesNotice(false))
    }
}
