package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.30 (audit S6 + S7): the GL failure latch. */
class GlFailureLatchTest {
    @Test fun `starts unfailed`() {
        assertFalse(GlFailureLatch().failed)
    }

    @Test fun `markFailed latches`() {
        val latch = GlFailureLatch()
        latch.markFailed()
        assertTrue(latch.failed)
    }

    @Test fun `markFailed is idempotent`() {
        val latch = GlFailureLatch()
        latch.markFailed()
        latch.markFailed()
        assertTrue(latch.failed)
    }

    @Test fun `clearOnSurfaceRebuilt unlatches after a failure`() {
        val latch = GlFailureLatch()
        latch.markFailed()
        latch.clearOnSurfaceRebuilt()
        assertFalse(latch.failed)
    }

    @Test fun `clearOnSurfaceRebuilt on an unfailed latch stays unfailed`() {
        val latch = GlFailureLatch()
        latch.clearOnSurfaceRebuilt()
        assertFalse(latch.failed)
    }

    @Test fun `a failure after a rebuild re-latches`() {
        val latch = GlFailureLatch()
        latch.markFailed()
        latch.clearOnSurfaceRebuilt()
        assertFalse(latch.failed)
        latch.markFailed()
        assertTrue(latch.failed)
    }

    @Test fun `two latches are independent`() {
        val a = GlFailureLatch()
        val b = GlFailureLatch()
        a.markFailed()
        assertTrue(a.failed)
        assertFalse(b.failed)
        b.markFailed()
        a.clearOnSurfaceRebuilt()
        assertFalse(a.failed)
        assertTrue(b.failed)
    }
}
