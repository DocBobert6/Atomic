package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — fast-forward / slow-motion pacing and priority.
class PlaySpeedTest {

    private fun assertIntervalNear(expectedNs: Long, actualNs: Long) {
        assertTrue(
            "expected ~$expectedNs ns, got $actualNs ns",
            kotlin.math.abs(actualNs - expectedNs) <= 5_000L,
        )
    }

    @Test
    fun `fromMultiplier maps 2 3 4 and defaults anything else to normal`() {
        assertEquals(PlaySpeed.FF2, PlaySpeed.fromMultiplier(2))
        assertEquals(PlaySpeed.FF3, PlaySpeed.fromMultiplier(3))
        assertEquals(PlaySpeed.FF4, PlaySpeed.fromMultiplier(4))
        assertEquals(PlaySpeed.NORMAL, PlaySpeed.fromMultiplier(1))
        assertEquals(PlaySpeed.NORMAL, PlaySpeed.fromMultiplier(0))
        assertEquals(PlaySpeed.NORMAL, PlaySpeed.fromMultiplier(99))
    }

    @Test
    fun `frame interval divides by the multiplier`() {
        // 59.73 fps at normal speed is ~16.74 ms.
        assertIntervalNear(16_741_000L, PlaySpeed.frameIntervalNs(59.73, PlaySpeed.NORMAL))
        assertIntervalNear(8_370_000L, PlaySpeed.frameIntervalNs(59.73, PlaySpeed.FF2))
        assertIntervalNear(33_482_000L, PlaySpeed.frameIntervalNs(59.73, PlaySpeed.SLOW))
        assertEquals(0L, PlaySpeed.frameIntervalNs(0.0, PlaySpeed.NORMAL))
        assertEquals(0L, PlaySpeed.frameIntervalNs(-1.0, PlaySpeed.NORMAL))
    }

    @Test
    fun `speed adjusted interval divides the base interval`() {
        assertEquals(16_741_000L, PlaySpeed.speedAdjustedIntervalNs(16_741_000L, PlaySpeed.NORMAL))
        assertEquals(8_370_500L, PlaySpeed.speedAdjustedIntervalNs(16_741_000L, PlaySpeed.FF2))
        assertEquals(33_482_000L, PlaySpeed.speedAdjustedIntervalNs(16_741_000L, PlaySpeed.SLOW))
        assertEquals(0L, PlaySpeed.speedAdjustedIntervalNs(0L, PlaySpeed.FF2))
        assertEquals(0L, PlaySpeed.speedAdjustedIntervalNs(-5L, PlaySpeed.FF2))
    }

    @Test
    fun `effective speed - FF wins over slow motion, else slow, else normal`() {
        assertEquals(PlaySpeed.FF3, effectivePlaySpeed(true, PlaySpeed.FF3, true))
        assertEquals(PlaySpeed.FF2, effectivePlaySpeed(true, PlaySpeed.FF2, false))
        assertEquals(PlaySpeed.SLOW, effectivePlaySpeed(false, PlaySpeed.FF2, true))
        assertEquals(PlaySpeed.NORMAL, effectivePlaySpeed(false, PlaySpeed.FF2, false))
    }
}
