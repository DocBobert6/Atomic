package app.atomic

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alpha.33 (F16): coreReady resets at the end of teardown even when
 * a thread is still alive after its join — fail-closed, so the
 * guards refuse while the core is in an indeterminate state. The
 * decision ignores thread liveness; both cases pin that.
 */
class CoreReadyResetTest {
    @Test fun `reset after a clean teardown`() {
        assertTrue(shouldResetCoreReady(false))
    }

    @Test fun `reset even when the emu thread is still alive`() {
        assertTrue(shouldResetCoreReady(true))
    }
}
