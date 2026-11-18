package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.28 (audit S4): the core-ownership token. */
class CoreOwnershipTest {
    @Test fun `first claim is current`() {
        val token = CoreOwnership.claim()
        assertTrue(CoreOwnership.isCurrent(token))
    }

    @Test fun `a newer claim supersedes the old one`() {
        val first = CoreOwnership.claim()
        val second = CoreOwnership.claim()
        assertFalse(CoreOwnership.isCurrent(first))
        assertTrue(CoreOwnership.isCurrent(second))
    }

    @Test fun `claims are distinct`() {
        val a = CoreOwnership.claim()
        val b = CoreOwnership.claim()
        assertNotEquals(a, b)
    }

    @Test fun `an unknown token is not current`() {
        assertFalse(CoreOwnership.isCurrent(Long.MIN_VALUE))
    }
}
