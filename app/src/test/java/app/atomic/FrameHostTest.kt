package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Atomic — frame-holder tests (alpha.27, audit group 4, P5).
//
// The per-frame picture lives in FrameHost so only the player view
// recomposes per frame (GameScreen used to own the state and re-ran
// its whole body every frame). The holder is generic over the frame
// type, so its contract is testable on the JVM without an Android
// Bitmap — the player uses FrameHost<Bitmap>. What cannot be tested
// here is the recomposition scoping itself (a Compose behaviour),
// which is verified by inspection: only GameGlView reads
// frameHost.frame, so only that subtree subscribes to the state.
// SPDX-License-Identifier: GPL-3.0-or-later
class FrameHostTest {

    // No frame before the first post.
    @Test
    fun startsEmpty() {
        val host = FrameHost<String>()
        assertNull(host.frame)
    }

    // A posted frame is the holder's frame.
    @Test
    fun postFrameStoresTheValue() {
        val host = FrameHost<String>()
        host.postFrame("frame-1")
        assertEquals("frame-1", host.frame)
    }

    // The latest post wins — the holder never keeps an older frame
    // alongside the new one.
    @Test
    fun postFrameReplacesThePrevious() {
        val host = FrameHost<String>()
        host.postFrame("frame-1")
        host.postFrame("frame-2")
        assertEquals("frame-2", host.frame)
    }

    // Two holders are independent — posting to one never touches
    // the other (the player creates one holder per game entry).
    @Test
    fun holdersAreIndependent() {
        val first = FrameHost<String>()
        val second = FrameHost<String>()
        first.postFrame("a")
        assertEquals("a", first.frame)
        assertNull(second.frame)
        second.postFrame("b")
        assertEquals("a", first.frame)
        assertEquals("b", second.frame)
    }

    // The holder works for any frame type, including the value
    // types a test would use in place of a Bitmap.
    @Test
    fun worksForIntFrames() {
        val host = FrameHost<Int>()
        host.postFrame(42)
        assertEquals(42, host.frame)
    }
}
