package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alpha.29: the pause-screen benchmark buttons' state machine. */
class PauseCaptureTest {
    @Test fun `start enabled and export disabled with no capture yet`() {
        val ui = pauseCaptureUiState(
            isCapturing = false,
            captureProgress = 0,
            captureTargetFrames = 600,
            hasResult = false,
        )
        assertTrue(ui.startEnabled)
        assertEquals("Start capture", ui.startLabel)
        assertFalse(ui.exportEnabled)
        assertEquals("No capture yet", ui.exportHint)
    }

    @Test fun `capturing shows progress and disables both buttons`() {
        val ui = pauseCaptureUiState(
            isCapturing = true,
            captureProgress = 123,
            captureTargetFrames = 600,
            hasResult = true,
        )
        assertFalse(ui.startEnabled)
        assertEquals("Capturing… 123/600", ui.startLabel)
        assertFalse(ui.exportEnabled)
        assertEquals("Capture running — export when it finishes", ui.exportHint)
    }

    @Test fun `finished capture enables export`() {
        val ui = pauseCaptureUiState(
            isCapturing = false,
            captureProgress = 600,
            captureTargetFrames = 600,
            hasResult = true,
        )
        assertTrue(ui.startEnabled)
        assertEquals("Start capture", ui.startLabel)
        assertTrue(ui.exportEnabled)
        assertNull(ui.exportHint)
    }

    @Test fun `capturing with no previous result still refuses export`() {
        val ui = pauseCaptureUiState(
            isCapturing = true,
            captureProgress = 0,
            captureTargetFrames = 600,
            hasResult = false,
        )
        assertFalse(ui.startEnabled)
        assertEquals("Capturing… 0/600", ui.startLabel)
        assertFalse(ui.exportEnabled)
        assertEquals("Capture running — export when it finishes", ui.exportHint)
    }

    @Test fun `progress is reflected in the label`() {
        val ui = pauseCaptureUiState(
            isCapturing = true,
            captureProgress = 599,
            captureTargetFrames = 600,
            hasResult = false,
        )
        assertEquals("Capturing… 599/600", ui.startLabel)
    }
}
