package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.28 (audit S4/S5): the stop() teardown step order. */
class TeardownOrderTest {
    @Test fun `pinned order is joins, save, audio release, unload`() {
        assertEquals(
            listOf(
                TeardownStep.JOIN_EMU,
                TeardownStep.JOIN_AUDIO,
                TeardownStep.WRITE_SAVE,
                TeardownStep.RELEASE_AUDIO,
                TeardownStep.UNLOAD_CORE,
            ),
            teardownStepOrder(),
        )
    }

    @Test fun `the save comes after both joins`() {
        val order = teardownStepOrder()
        val save = order.indexOf(TeardownStep.WRITE_SAVE)
        assertTrue(save > order.indexOf(TeardownStep.JOIN_EMU))
        assertTrue(save > order.indexOf(TeardownStep.JOIN_AUDIO))
    }

    @Test fun `the unload is last`() {
        assertEquals(TeardownStep.UNLOAD_CORE, teardownStepOrder().last())
    }

    @Test fun `the runner calls each step once, in order`() {
        val seen = mutableListOf<TeardownStep>()
        runTeardownSteps(teardownStepOrder()) { seen.add(it) }
        assertEquals(teardownStepOrder(), seen)
    }
}
