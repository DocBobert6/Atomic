package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the rewind ring buffer.
class RewindBufferTest {

    @Test
    fun `push peek pop clear`() {
        val buffer = RewindBuffer()
        assertTrue(buffer.isEmpty)
        assertEquals(0, buffer.size)
        assertNull(buffer.peek())
        assertNull(buffer.pop())
        buffer.push(byteArrayOf(1))
        buffer.push(byteArrayOf(2))
        assertEquals(2, buffer.size)
        assertEquals(2, buffer.peek()?.state?.get(0)?.toInt())
        assertEquals(2, buffer.pop()?.state?.get(0)?.toInt())
        assertEquals(1, buffer.peek()?.state?.get(0)?.toInt())
        buffer.clear()
        assertTrue(buffer.isEmpty)
    }

    @Test
    fun `oldest goes when the ring is full`() {
        val buffer = RewindBuffer(capacity = 3)
        buffer.push(byteArrayOf(1))
        buffer.push(byteArrayOf(2))
        buffer.push(byteArrayOf(3))
        buffer.push(byteArrayOf(4))
        assertEquals(3, buffer.size)
        // Newest first: 4, 3, 2 — the oldest (1) is gone.
        assertEquals(4, buffer.pop()?.state?.get(0)?.toInt())
        assertEquals(3, buffer.pop()?.state?.get(0)?.toInt())
        assertEquals(2, buffer.pop()?.state?.get(0)?.toInt())
        assertNull(buffer.pop())
    }

    @Test
    fun `default capacity is 30 snapshots at one a second`() {
        assertEquals(30, RewindBuffer.MAX_SNAPSHOTS)
        assertEquals(60, RewindBuffer.CAPTURE_EVERY_FRAMES)
        val buffer = RewindBuffer()
        repeat(35) { buffer.push(byteArrayOf(it.toByte())) }
        assertEquals(30, buffer.size)
    }
}
