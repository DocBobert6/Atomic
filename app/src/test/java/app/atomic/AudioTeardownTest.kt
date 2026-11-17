package app.atomic

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — regression tests for the alpha.11 crash fix.
//
// Robert's 2026-11-17 bug report showed the app crashing on closing
// a game with "stop() called on uninitialized AudioTrack": the audio
// thread released its track on exit AND stop() called stop() on it
// afterwards. The fix makes the track single-owner with a
// release-once gate; these tests pin the guard logic and the gate.
// AudioTrack itself cannot be instantiated on the JVM, so the tests
// cover the extracted decision ([shouldStopReleaseTrack]) and the
// gate ([AudioTrackReleaseGate]), not the Android class.
// SPDX-License-Identifier: GPL-3.0-or-later

class AudioTeardownTest {

    @Test
    fun stopNeverTouchesTrackWhileAudioThreadAlive() {
        // The thread will release it on exit; touching it here would
        // race a track.write() in progress.
        assertFalse(shouldStopReleaseTrack(audioThreadAlive = true, trackReleased = false))
        assertFalse(shouldStopReleaseTrack(audioThreadAlive = true, trackReleased = true))
    }

    @Test
    fun stopNeverTouchesAlreadyReleasedTrack() {
        // The crash: the audio thread had released the track, and
        // stop() called stop() on it anyway.
        assertFalse(shouldStopReleaseTrack(audioThreadAlive = false, trackReleased = true))
    }

    @Test
    fun stopMayReleaseOnlyDeadThreadUnreleasedTrack() {
        // The defensive fallback: the thread exited without
        // releasing (only possible if it died before its finally
        // block — the gate still makes a second release impossible).
        assertTrue(shouldStopReleaseTrack(audioThreadAlive = false, trackReleased = false))
    }

    @Test
    fun releaseGateClaimsExactlyOnce() {
        val gate = AudioTrackReleaseGate()
        assertFalse(gate.isClaimed)
        assertTrue(gate.tryClaim())
        assertTrue(gate.isClaimed)
        assertFalse(gate.tryClaim())
        assertFalse(gate.tryClaim())
    }

    @Test
    fun releaseGateResetArmsForNextTrack() {
        val gate = AudioTrackReleaseGate()
        assertTrue(gate.tryClaim())
        assertFalse(gate.tryClaim())
        gate.reset()
        assertFalse(gate.isClaimed)
        assertTrue(gate.tryClaim())
        assertFalse(gate.tryClaim())
    }

    @Test
    fun releaseGateClaimsExactlyOnceAcrossThreads() {
        // Sixteen racing owners: exactly one may release. The
        // AtomicBoolean getAndSet makes this deterministic, not
        // timing-dependent.
        val gate = AudioTrackReleaseGate()
        val wins = AtomicInteger(0)
        val threads = List(16) {
            Thread { if (gate.tryClaim()) wins.incrementAndGet() }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, wins.get())
    }
}
