package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.41 — the haptics probe's reporting decisions: the outcome
// mapping (played / rejected / threw), the support-flag display
// values, and the facts lines the screen shows. The Compose screen
// and the real vibrator calls cannot run host-side — verified by
// inspection; CI is the gate.
class HapticsProbeTest {

    @Test
    fun `each outcome maps to its own word`() {
        assertEquals("Played", hapticsFireOutcomeLabel(HapticsFireOutcome.PLAYED))
        assertEquals("Rejected", hapticsFireOutcomeLabel(HapticsFireOutcome.REJECTED))
        assertEquals("Threw", hapticsFireOutcomeLabel(HapticsFireOutcome.THREW))
    }

    @Test
    fun `the three outcome words are all different`() {
        val labels = HapticsFireOutcome.values().map { hapticsFireOutcomeLabel(it) }
        assertEquals(3, labels.distinct().size)
    }

    @Test
    fun `support flags read as Supported or Not supported`() {
        assertEquals("Supported", hapticsSupportLabel(true))
        assertEquals("Not supported", hapticsSupportLabel(false))
    }

    @Test
    fun `facts lines name every reported fact in screen order`() {
        val facts = HapticsProbeFacts(
            apiLevel = 36,
            hasVibrator = true,
            envelopeSupported = true,
            clickSupported = true,
            tickSupported = true,
            thudSupported = false,
            hapticsEnabled = true,
            hapticStrength = 100,
        )
        assertEquals(
            listOf(
                "Android API 36",
                "Vibrator: present",
                "Envelope effects: Supported",
                "CLICK primitive: Supported",
                "TICK primitive: Supported",
                "THUD primitive: Not supported",
                "Haptics enabled: on",
                "Haptic strength: 100%",
            ),
            hapticsProbeFactsText(facts),
        )
    }

    @Test
    fun `facts lines report the off and absent cases honestly`() {
        val facts = HapticsProbeFacts(
            apiLevel = 35,
            hasVibrator = false,
            envelopeSupported = false,
            clickSupported = false,
            tickSupported = false,
            thudSupported = false,
            hapticsEnabled = false,
            hapticStrength = 0,
        )
        val lines = hapticsProbeFactsText(facts)
        assertEquals("Android API 35", lines[0])
        assertEquals("Vibrator: absent", lines[1])
        assertEquals("Envelope effects: Not supported", lines[2])
        assertEquals("CLICK primitive: Not supported", lines[3])
        assertEquals("TICK primitive: Not supported", lines[4])
        assertEquals("THUD primitive: Not supported", lines[5])
        assertEquals("Haptics enabled: off", lines[6])
        assertEquals("Haptic strength: 0%", lines[7])
    }

    @Test
    fun `facts agree with the routing functions they feed`() {
        // A phone that reports no envelope support never takes the
        // envelope route, whatever the API level says.
        assertTrue(!Haptics.useEnvelopeClick(36, false))
        // A phone that reports the click primitive takes the
        // primitive click at any strength.
        assertEquals(
            Haptics.EffectKind.PRIMITIVE_CLICK,
            Haptics.effectKind(50, 36, true),
        )
        // A phone that reports no tick primitive takes the
        // one-shot tick.
        assertEquals(
            Haptics.TickEffectKind.ONE_SHOT,
            Haptics.tickEffectKind(36, false),
        )
        // A phone that reports no thud primitive takes the
        // click-only shoulder.
        assertEquals(
            Haptics.ShoulderEffectKind.CLICK_ONLY,
            Haptics.shoulderEffectKind(36, true, false),
        )
        // With envelopes supported, the shoulder route is the
        // envelope-then-thud one the probe's shoulder button fires.
        assertEquals(
            Haptics.ShoulderClickRoute.ENVELOPE_THEN_THUD,
            Haptics.shoulderClickRoute(
                36,
                true,
                Haptics.ShoulderEffectKind.CLICK_THUD,
            ),
        )
    }
}
