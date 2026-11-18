package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Alpha.33 (F18): the navigation stack survives recreation as string keys. */
class NavStackTest {
    private val entry = GameEntry(sha = "abc123", title = "Test Game", fileName = "abc123.gba")

    @Test fun `library encodes to library`() {
        assertEquals("library", encodeNavScreen(AtomicScreen.Library))
    }

    @Test fun `player encodes by sha`() {
        assertEquals("player:abc123", encodeNavScreen(AtomicScreen.Player(entry)))
    }

    @Test fun `settings licences developer trace encode`() {
        assertEquals("settings", encodeNavScreen(AtomicScreen.Settings))
        assertEquals("licences", encodeNavScreen(AtomicScreen.Licences))
        assertEquals("developer", encodeNavScreen(AtomicScreen.Developer))
        assertEquals("trace", encodeNavScreen(AtomicScreen.Trace))
    }

    @Test fun `round trip restores the stack`() {
        val stack = listOf(AtomicScreen.Library, AtomicScreen.Player(entry), AtomicScreen.Settings)
        val keys = stack.map(::encodeNavScreen)
        val restored = decodeNavStack(keys) { sha -> if (sha == "abc123") entry else null }
        assertEquals(stack, restored)
    }

    @Test fun `a player whose game is gone falls back to the rest of the stack`() {
        val restored = decodeNavStack(listOf("library", "player:gone", "settings")) { null }
        assertEquals(listOf(AtomicScreen.Library, AtomicScreen.Settings), restored)
    }

    @Test fun `unknown keys are dropped and an empty stack becomes the library`() {
        assertEquals(listOf(AtomicScreen.Library), decodeNavStack(listOf("nope", "alsono")) { null })
        assertEquals(listOf(AtomicScreen.Library), decodeNavStack(emptyList()) { null })
    }
}
