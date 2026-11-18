package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Alpha.33 (F17): the volume slider (0..100 percent) as an AudioTrack gain. */
class VolumeGainTest {
    @Test fun `zero percent is silence`() {
        assertEquals(0f, volumeGain(0), 0f)
    }

    @Test fun `eighty percent is 0 8 gain`() {
        assertEquals(0.8f, volumeGain(80), 0f)
    }

    @Test fun `one hundred percent is full gain`() {
        assertEquals(1f, volumeGain(100), 0f)
    }

    @Test fun `negative percent clamps to silence`() {
        assertEquals(0f, volumeGain(-10), 0f)
    }

    @Test fun `over one hundred percent clamps to full gain`() {
        assertEquals(1f, volumeGain(150), 0f)
    }
}
