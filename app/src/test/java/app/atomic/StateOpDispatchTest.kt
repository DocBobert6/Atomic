package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alpha.33 (S10): save/load work runs off the calling thread and
 * the result comes back through the main-thread poster. These tests
 * drive the extracted dispatch shape with recording runners — the
 * real wiring (the session's single state-op executor + main
 * Handler) is verified by inspection (see INSPECTION.md).
 */
class StateOpDispatchTest {
    @Test fun `work runs on background then result posts to main in order`() {
        val order = mutableListOf<String>()
        var delivered: Boolean? = null
        dispatchStateOp(
            runOnBackground = { block -> order += "background"; block() },
            postOnMain = { block -> order += "post"; block() },
            work = { order += "work"; true },
            onResult = { ok -> order += "callback"; delivered = ok },
        )
        assertEquals(listOf("background", "work", "post", "callback"), order)
        assertEquals(true, delivered)
    }

    @Test fun `a false result is delivered unchanged`() {
        var delivered: Boolean? = null
        dispatchStateOp(
            runOnBackground = { block -> block() },
            postOnMain = { block -> block() },
            work = { false },
            onResult = { ok -> delivered = ok },
        )
        assertEquals(false, delivered)
    }

    @Test fun `work does not run on the calling thread`() {
        var ran = false
        var captured: (() -> Unit)? = null
        dispatchStateOp(
            runOnBackground = { block -> captured = block },
            postOnMain = { block -> block() },
            work = { ran = true; true },
            onResult = {},
        )
        assertFalse(ran)
        captured!!()
        assertTrue(ran)
    }
}
