package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.54 — release tick: lift-off only, soft decay (Robert
// 2026-11-19 12:25: "Yes, build it like that"). The roll and the
// release felt alike — both the same 8ms tick at 0.6 vs 0.5 — so
// the release is now a soft envelope settle, and it fires only
// when the finger actually leaves the screen on the D-pad and
// stick. The model tests pin the pure shape (Haptics.kt
// companion): a ~25ms envelope at half sharpness, landing at the
// old tick's amplitude, and the lift-off gate
// (ReleaseHapticGate.kt): one fire per gesture, at lift-off,
// never on a slide to neutral. The wiring — releaseTick takes
// the envelope path, and the D-pad / stick route the release
// through the gate — is pinned at the source, in the style of
// LowPassFilterTest: the pure runner copies Haptics.kt /
// OverlayControls.kt next to the compiled tests as .txt. The
// Compose behaviour itself is CI-gated; the device gate is
// Robert's feel, probe first, then in a game.
// SPDX-License-Identifier: GPL-3.0-or-later

class ReleaseTickTest {

    // ---- The shape (pure, Haptics companion) ----

    @Test
    fun releaseEnvelopeTotalIs25ms() {
        assertEquals(25L, Haptics.RELEASE_ENVELOPE_TOTAL_MS)
        assertTrue(
            "release envelope must stay well under the 50ms buzz line",
            Haptics.RELEASE_ENVELOPE_TOTAL_MS < 50L,
        )
    }

    @Test
    fun releaseEnvelopeDurationsSplitAttackAndDecay() {
        assertEquals(1L to 24L, Haptics.releaseEnvelopeDurations(1L))
        assertEquals(4L to 21L, Haptics.releaseEnvelopeDurations(4L))
        val (attackMs, decayMs) = Haptics.releaseEnvelopeDurations(2L)
        assertTrue("decay must dominate the settle", decayMs > attackMs)
        assertEquals(25L, attackMs + decayMs)
    }

    @Test
    fun releaseEnvelopeTotalStaysWellUnderTheBuzzLine() {
        for (minStepMs in 1L..12L) {
            val (attackMs, decayMs) = Haptics.releaseEnvelopeDurations(minStepMs)
            assertTrue(
                "total ${attackMs + decayMs}ms at minStep $minStepMs",
                attackMs + decayMs < 50L,
            )
        }
    }

    @Test
    fun releaseEnvelopeIsSofterThanTheDirectionEnvelope() {
        assertEquals(0.5f, Haptics.releaseEnvelopeSharpness(1.0f), 0.001f)
        assertEquals(0.4f, Haptics.releaseEnvelopeSharpness(0.8f), 0.001f)
        assertEquals(0.75f, Haptics.directionEnvelopeSharpness(1.0f), 0.001f)
        assertTrue(
            "release must be softer than the roll",
            Haptics.releaseEnvelopeSharpness(1.0f) < Haptics.directionEnvelopeSharpness(1.0f),
        )
    }

    @Test
    fun releaseEnvelopeLandsAtTheOldTickAmplitude() {
        assertEquals(50, Haptics.releaseEnvelopeStrength(100))
        assertEquals(60, Haptics.directionEnvelopeStrength(100))
        assertEquals(0, Haptics.releaseEnvelopeStrength(0))
        assertEquals(25, Haptics.releaseEnvelopeStrength(50))
    }

    @Test
    fun releaseEnvelopeIsLongerThanTheClickEnvelope() {
        assertTrue(
            "the settle must outlast the 15ms click",
            Haptics.RELEASE_ENVELOPE_TOTAL_MS > Haptics.ENVELOPE_CLICK_TOTAL_MS,
        )
    }

    // ---- The gate (pure, ReleaseHapticGate) ----

    @Test
    fun releaseFiresOnceAtLiftOffAfterADirection() {
        val gate = ReleaseHapticGate()
        gate.noteDirections(GbaInput.UP)
        assertTrue(gate.releaseIfHeld())
        assertFalse("the release must fire exactly once", gate.releaseIfHeld())
    }

    @Test
    fun releaseDoesNotFireWithoutADirection() {
        val gate = ReleaseHapticGate()
        assertFalse(gate.releaseIfHeld())
        gate.noteDirections(0)
        assertFalse("a tap on the centre is not a release", gate.releaseIfHeld())
    }

    @Test
    fun slidingToNeutralKeepsTheReleaseArmed() {
        val gate = ReleaseHapticGate()
        gate.noteDirections(GbaInput.UP)
        gate.noteDirections(0)
        assertTrue(
            "sliding to neutral must not cancel the pending release",
            gate.releaseIfHeld(),
        )
    }

    @Test
    fun resetDropsTheArmedRelease() {
        val gate = ReleaseHapticGate()
        gate.noteDirections(GbaInput.UP)
        gate.reset()
        assertFalse(gate.releaseIfHeld())
    }

    @Test
    fun secondGestureArmsAgain() {
        val gate = ReleaseHapticGate()
        gate.noteDirections(GbaInput.UP)
        assertTrue(gate.releaseIfHeld())
        gate.noteDirections(GbaInput.DOWN)
        assertTrue(gate.releaseIfHeld())
    }

    // ---- The wiring (source) ----

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun hapticsSource(): String = sourceFile(
        "Haptics.kt.txt",
        "src/main/java/app/atomic/Haptics.kt",
        "app/src/main/java/app/atomic/Haptics.kt",
    ).readText()

    private fun overlayControlsSource(): String = sourceFile(
        "OverlayControls.kt.txt",
        "src/main/java/app/atomic/OverlayControls.kt",
        "app/src/main/java/app/atomic/OverlayControls.kt",
    ).readText()

    @Test
    fun releaseTickTakesTheEnvelopePath() {
        val text = hapticsSource()
        assertTrue(text.contains("const val RELEASE_ENVELOPE_TOTAL_MS = 25L"))
        assertTrue(text.contains("fun releaseEnvelopeDurations("))
        assertTrue(text.contains("private fun releaseEffect(v: Vibrator)"))
        val releaseTick = text.indexOf("fun releaseTick()")
        assertTrue("releaseTick not found", releaseTick >= 0)
        val effect = text.indexOf("releaseEffect(v)", releaseTick)
        assertTrue("releaseTick does not take the envelope path", effect > releaseTick)
    }

    @Test
    fun dpadReleaseWaitsForLiftOff() {
        val text = overlayControlsSource()
        assertTrue(text.contains("releaseGate.noteDirections(newDirs)"))
        assertTrue(text.contains("if (active.isEmpty() && releaseGate.releaseIfHeld())"))
    }

    @Test
    fun stickReleaseWaitsForLiftOff() {
        val text = overlayControlsSource()
        assertTrue(text.contains("releaseGate.noteDirections(mask)"))
        assertTrue(text.contains("if (releaseGate.releaseIfHeld()) onDirectionsEmpty?.invoke()"))
        assertFalse(
            "the stick still fires the release when the mask goes empty mid-gesture",
            text.contains("if (previous != 0 && mask == 0)"),
        )
    }
}
