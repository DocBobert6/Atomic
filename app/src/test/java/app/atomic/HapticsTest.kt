package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.39 — the haptics routing: pure companion functions only
// (the vibrator itself is never touched on the JVM).
class HapticsTest {

    @Test
    fun `effect kind prefers the primitive click, then predefined, then one-shot`() {
        assertEquals(Haptics.EffectKind.PRIMITIVE_CLICK, Haptics.effectKind(50, 30, true))
        assertEquals(Haptics.EffectKind.PRIMITIVE_CLICK, Haptics.effectKind(100, 30, true))
        assertEquals(Haptics.EffectKind.PREDEFINED_CLICK, Haptics.effectKind(100, 29, false))
        assertEquals(Haptics.EffectKind.ONE_SHOT, Haptics.effectKind(50, 29, false))
        assertEquals(Haptics.EffectKind.ONE_SHOT, Haptics.effectKind(50, 28, true))
    }

    @Test
    fun `strength scales to primitive scale and one-shot amplitude`() {
        assertEquals(1.0f, Haptics.primitiveScale(100), 0.001f)
        assertEquals(0.5f, Haptics.primitiveScale(50), 0.001f)
        assertEquals(0.0f, Haptics.primitiveScale(0), 0.001f)
        assertEquals(255, Haptics.scaledAmplitude(100))
        assertEquals(127, Haptics.scaledAmplitude(50))
        assertEquals(0, Haptics.scaledAmplitude(0))
        assertEquals(2, Haptics.scaledAmplitude(1))
    }

    @Test
    fun `primitive scale floors at the perceptibility floor above zero`() {
        // Alpha.48: at strength 1 the tick primitive was 0.006 and
        // the thud 0.003 — nonzero floats that may sit below the
        // actuator's perceptible threshold. Strength 0 still means
        // off; anything above it lands at least at the floor.
        assertEquals(0.05f, Haptics.primitiveScale(1), 0.001f)
        assertEquals(0.05f, Haptics.primitiveScale(4), 0.001f)
        assertEquals(0.05f, Haptics.primitiveScale(5), 0.001f)
        assertEquals(0.06f, Haptics.primitiveScale(6), 0.001f)
        assertEquals(0.0f, Haptics.primitiveScale(0), 0.001f)
    }

    @Test
    fun `envelope click needs API 36 and device support`() {
        assertTrue(Haptics.useEnvelopeClick(36, true))
        assertTrue(!Haptics.useEnvelopeClick(35, true))
        assertTrue(!Haptics.useEnvelopeClick(36, false))
    }

    @Test
    fun `resonant sharpness is the resonant frequency's place in the range`() {
        assertEquals(0.5f, Haptics.resonantSharpness(100f, 200f, 150f), 0.001f)
        assertEquals(1.0f, Haptics.resonantSharpness(100f, 200f, 0f), 0.001f)
        assertEquals(1.0f, Haptics.resonantSharpness(200f, 100f, 150f), 0.001f)
    }

    @Test
    fun `envelope decay is never shorter than attack`() {
        // At the smallest step the pair splits the 15ms total.
        assertEquals(1L to 14L, Haptics.envelopeClickDurations(1L))
        assertEquals(1L to 14L, Haptics.envelopeClickDurations(0L))
        // A longer step stretches the click; the decay still matches it.
        assertEquals(10L to 10L, Haptics.envelopeClickDurations(10L))
        assertEquals(20L to 20L, Haptics.envelopeClickDurations(20L))
    }

    @Test
    fun `dpad split routes neutral and cardinal to the envelope, diagonal to the tick`() {
        // Press from neutral (any direction) -> envelope.
        assertEquals(
            Haptics.DirectionEffectKind.ENVELOPE,
            Haptics.directionEffectKind(0, GbaInput.UP or GbaInput.RIGHT),
        )
        // Roll to a cardinal -> envelope.
        assertEquals(
            Haptics.DirectionEffectKind.ENVELOPE,
            Haptics.directionEffectKind(GbaInput.UP, GbaInput.RIGHT),
        )
        // Roll to a diagonal -> plain tick.
        assertEquals(
            Haptics.DirectionEffectKind.PLAIN_TICK,
            Haptics.directionEffectKind(GbaInput.UP, GbaInput.UP or GbaInput.RIGHT),
        )
    }

    @Test
    fun `cardinal means exactly one direction bit`() {
        assertTrue(Haptics.isCardinalDirection(GbaInput.UP))
        assertTrue(!Haptics.isCardinalDirection(GbaInput.UP or GbaInput.RIGHT))
        assertTrue(!Haptics.isCardinalDirection(0))
        // An unrelated bit never changes the answer.
        assertTrue(Haptics.isCardinalDirection(GbaInput.UP or GbaInput.A))
    }

    @Test
    fun `direction envelope lands at the fallback tick amplitude`() {
        // 0.6x strength, and 0.75x sharpness — the choice changes
        // only the character of the roll, never how hard it lands.
        assertEquals(60, Haptics.directionEnvelopeStrength(100))
        assertEquals(30, Haptics.directionEnvelopeStrength(50))
        assertEquals(0.75f, Haptics.directionEnvelopeSharpness(1.0f), 0.001f)
    }

    @Test
    fun `shoulder kind and route matrix`() {
        assertEquals(
            Haptics.ShoulderEffectKind.CLICK_THUD,
            Haptics.shoulderEffectKind(30, true, true),
        )
        assertEquals(
            Haptics.ShoulderEffectKind.CLICK_ONLY,
            Haptics.shoulderEffectKind(30, true, false),
        )
        assertEquals(
            Haptics.ShoulderEffectKind.PLAIN_CLICK,
            Haptics.shoulderEffectKind(29, true, true),
        )
        assertEquals(
            Haptics.ShoulderClickRoute.ENVELOPE_THEN_THUD,
            Haptics.shoulderClickRoute(36, true, Haptics.ShoulderEffectKind.CLICK_THUD),
        )
        assertEquals(
            Haptics.ShoulderClickRoute.ENVELOPE_ONLY,
            Haptics.shoulderClickRoute(36, true, Haptics.ShoulderEffectKind.CLICK_ONLY),
        )
        assertEquals(
            Haptics.ShoulderClickRoute.COMPOSITION,
            Haptics.shoulderClickRoute(35, true, Haptics.ShoulderEffectKind.CLICK_THUD),
        )
        assertEquals(0.3f, Haptics.shoulderThudScale(100), 0.001f)
    }

    @Test
    fun `tick kind prefers the primitive tick`() {
        assertEquals(Haptics.TickEffectKind.PRIMITIVE_TICK, Haptics.tickEffectKind(30, true))
        assertEquals(Haptics.TickEffectKind.ONE_SHOT, Haptics.tickEffectKind(30, false))
        assertEquals(Haptics.TickEffectKind.ONE_SHOT, Haptics.tickEffectKind(29, true))
    }
}
