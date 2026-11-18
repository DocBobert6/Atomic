package app.atomic

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Test

/** Alpha.28 (audit S3): the lifecycle pause decision table. */
class LifecyclePauseTest {
    @Test fun `pause on ON_PAUSE`() {
        assertEquals(
            LifecyclePauseAction.PAUSE,
            lifecyclePauseAction(Lifecycle.Event.ON_PAUSE),
        )
    }

    @Test fun `no resume on ON_RESUME`() {
        assertEquals(
            LifecyclePauseAction.NONE,
            lifecyclePauseAction(Lifecycle.Event.ON_RESUME),
        )
    }

    @Test fun `no action on any other event`() {
        for (event in Lifecycle.Event.values()) {
            if (event == Lifecycle.Event.ON_PAUSE) continue
            assertEquals(
                "unexpected action for $event",
                LifecyclePauseAction.NONE,
                lifecyclePauseAction(event),
            )
        }
    }
}
