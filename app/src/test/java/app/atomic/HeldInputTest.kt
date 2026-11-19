package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Alpha.39 — the held-input mask.
class HeldInputTest {

    @Test
    fun `setBit sets and clears one bit, leaving the rest`() {
        val held = HeldInput()
        assertEquals(0, held.mask)
        held.setBit(GbaInput.A, true)
        assertEquals(GbaInput.A, held.mask)
        held.setBit(GbaInput.B, true)
        assertEquals(GbaInput.A or GbaInput.B, held.mask)
        held.setBit(GbaInput.A, false)
        assertEquals(GbaInput.B, held.mask)
    }

    @Test
    fun `setDirections replaces direction bits and preserves button bits`() {
        val held = HeldInput()
        held.setBit(GbaInput.A, true)
        held.setDirections(GbaInput.UP or GbaInput.RIGHT)
        assertEquals(GbaInput.A or GbaInput.UP or GbaInput.RIGHT, held.mask)
        held.setDirections(GbaInput.DOWN)
        assertEquals(GbaInput.A or GbaInput.DOWN, held.mask)
        held.setDirections(0)
        assertEquals(GbaInput.A, held.mask)
    }

    @Test
    fun `clear empties the mask`() {
        val held = HeldInput()
        held.setBit(GbaInput.A, true)
        held.setDirections(GbaInput.UP)
        assertEquals(0, held.clear())
        assertEquals(0, held.mask)
    }
}
