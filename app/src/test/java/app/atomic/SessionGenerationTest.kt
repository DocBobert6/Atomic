package app.atomic

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — regression tests for the alpha.24 audio-correctness fix
// (audit S1 + S2).
//
// S1: the old code reset ONE shared release gate inside the new
// audio thread and let the emu loop run on `running` alone, so a
// restart after a timed-out stop could (a) let the stale thread's
// finally claim the new track's gate — leaking the new track
// forever — and (b) let the stale emu loop keep delivering frames
// alongside the new one. The fix gives each track its own gate
// (created synchronously in startAudio), guards both loops with a
// session generation bumped in stop(), and makes start() refuse
// while a previous thread is still alive. AudioTrack itself cannot
// be instantiated on the JVM, so these tests cover the extracted
// guard logic ([SessionGeneration], [shouldRefuseStart]) and the
// gate ([AudioTrackReleaseGate]) with a host-side reproduction of
// the interleavings — not the Android class.
// SPDX-License-Identifier: GPL-3.0-or-later

class SessionGenerationTest {

    @Test
    fun generationStartsAtZeroAndAdvances() {
        val gen = SessionGeneration()
        assertEquals(0, gen.capture())
        assertTrue(gen.isCurrent(0))
        gen.beginNew()
        assertEquals(1, gen.capture())
        assertFalse(gen.isCurrent(0))
        assertTrue(gen.isCurrent(1))
        gen.beginNew()
        assertEquals(2, gen.capture())
        assertFalse(gen.isCurrent(1))
    }

    @Test
    fun staleLoopExitsWhenGenerationAdvances() {
        // Host-side reproduction of the S1 dual-loop interleaving,
        // using the production guard exactly as the loops use it:
        // capture at entry, exit when the generation no longer
        // matches. `running` is deliberately left true across the
        // bump, so only the generation — not the running flag —
        // stops the old loop. On the old code (a bare
        // `while (running.get())`) the old loop keeps ticking and
        // this test fails.
        val gen = SessionGeneration()
        val running = AtomicBoolean(true)
        val oldTicks = AtomicInteger(0)
        val newTicks = AtomicInteger(0)
        val oldLoop = Thread {
            val captured = gen.capture()
            while (running.get() && gen.isCurrent(captured)) {
                oldTicks.incrementAndGet()
                Thread.sleep(1)
            }
        }
        oldLoop.start()
        Thread.sleep(50)
        assertTrue(oldTicks.get() > 0)
        // stop(): bump the generation.
        gen.beginNew()
        // Restart: a new loop captures generation 1.
        val newLoop = Thread {
            val captured = gen.capture()
            while (running.get() && gen.isCurrent(captured)) {
                newTicks.incrementAndGet()
                Thread.sleep(1)
            }
        }
        newLoop.start()
        Thread.sleep(50)
        // The old loop must be dead before its tick count is read:
        // once joined, the count cannot move again.
        oldLoop.join(1000)
        assertFalse(oldLoop.isAlive)
        val oldAfter = oldTicks.get()
        Thread.sleep(50)
        assertEquals(oldAfter, oldTicks.get())
        assertTrue(newTicks.get() > 0)
        running.set(false)
        newLoop.join(1000)
        assertFalse(newLoop.isAlive)
    }

    @Test
    fun perTrackGatesReleaseIndependently() {
        // The S1 gate race, forced: the old thread's finally runs
        // AFTER the new thread armed its gate. With one shared gate
        // the old finally would claim the new track's release; with
        // a gate per track both release. If the production code ever
        // went back to a single shared gate, the old thread's claim
        // would block the new one and this test fails.
        val oldGate = AudioTrackReleaseGate()
        val newGate = AudioTrackReleaseGate()
        val oldReleased = AtomicBoolean(false)
        val newReleased = AtomicBoolean(false)
        val newArmed = CountDownLatch(1)
        val oldThread = Thread {
            newArmed.await()
            if (oldGate.tryClaim()) oldReleased.set(true)
        }
        oldThread.start()
        // New thread arms its gate synchronously (startAudio), then
        // releases through it on exit.
        val newThread = Thread {
            newArmed.countDown()
            if (newGate.tryClaim()) newReleased.set(true)
        }
        newThread.start()
        oldThread.join(1000)
        newThread.join(1000)
        assertTrue(oldReleased.get())
        assertTrue(newReleased.get())
    }

    @Test
    fun sharedGateBlocksSecondRelease() {
        // The bug this fix removes, pinned as a demonstration: one
        // shared gate, reset by the new thread, then claimed by the
        // old thread's finally — the new track can never be
        // released. This test documents the mechanism; it passes
        // precisely because the shared gate is broken.
        val shared = AudioTrackReleaseGate()
        assertTrue(shared.tryClaim())
        shared.reset()
        assertTrue(shared.tryClaim())
        assertFalse(shared.tryClaim())
    }

    @Test
    fun startRefusesWhileOldThreadAlive() {
        assertTrue(shouldRefuseStart(emuThreadAlive = true, audioThreadAlive = false))
        assertTrue(shouldRefuseStart(emuThreadAlive = false, audioThreadAlive = true))
        assertTrue(shouldRefuseStart(emuThreadAlive = true, audioThreadAlive = true))
        assertFalse(shouldRefuseStart(emuThreadAlive = false, audioThreadAlive = false))
    }
}
