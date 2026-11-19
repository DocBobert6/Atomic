package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.28 (audit S4/S5): the stop() teardown step order. Alpha.51 adds the auto-state write. */
class TeardownOrderTest {
    @Test fun `pinned order is joins, save, auto state, audio release, unload`() {
        assertEquals(
            listOf(
                TeardownStep.JOIN_EMU,
                TeardownStep.JOIN_AUDIO,
                TeardownStep.WRITE_SAVE,
                TeardownStep.WRITE_AUTO_STATE,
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

    @Test fun `the auto state is written after both joins and before the unload`() {
        val order = teardownStepOrder()
        val auto = order.indexOf(TeardownStep.WRITE_AUTO_STATE)
        assertTrue(auto > order.indexOf(TeardownStep.JOIN_EMU))
        assertTrue(auto > order.indexOf(TeardownStep.JOIN_AUDIO))
        assertTrue(auto < order.indexOf(TeardownStep.UNLOAD_CORE))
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
