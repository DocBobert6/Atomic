package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Atomic — regression tests for the alpha.11 benchmark lifecycle gap.
//
// Closing a game never stopped a running benchmark capture: stop()
// did not touch Benchmark, so a capture stayed armed with a partial
// frame count (and a stale game title) for the next launch. stop()
// now calls Benchmark.cancelCapture(); these tests pin the capture
// lifecycle that wiring relies on. Benchmark is a global object,
// so each test starts from a cancelled state.
// SPDX-License-Identifier: GPL-3.0-or-later

class BenchmarkLifecycleTest {

    @Before
    fun cancelStaleCapture() {
        Benchmark.cancelCapture()
    }

    @Test
    fun cancelCaptureEndsRunningCapture() {
        assertTrue(Benchmark.startCapture(frames = 600))
        assertTrue(Benchmark.isCapturing)
        Benchmark.cancelCapture()
        assertFalse(Benchmark.isCapturing)
    }

    @Test
    fun cancelCaptureIsNoopWhenIdle() {
        assertFalse(Benchmark.isCapturing)
        Benchmark.cancelCapture()
        assertFalse(Benchmark.isCapturing)
    }

    @Test
    fun secondStartWhileCapturingFails() {
        assertTrue(Benchmark.startCapture(frames = 600))
        assertFalse(Benchmark.startCapture(frames = 600))
        Benchmark.cancelCapture()
        assertFalse(Benchmark.isCapturing)
    }

    @Test
    fun captureCanStartAgainAfterCancel() {
        assertTrue(Benchmark.startCapture(frames = 600))
        Benchmark.cancelCapture()
        assertTrue(Benchmark.startCapture(frames = 600))
        Benchmark.cancelCapture()
    }
}
