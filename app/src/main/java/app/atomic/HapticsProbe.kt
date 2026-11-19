package app.atomic

// Atomic — haptics probe reporting (alpha.41).
//
// The probe screen in Settings fires each haptics effect on the
// real vibrator and reports what the phone actually says. The
// game's play() swallows every failure silently — the probe must
// NOT. The outcome of a fire is one of three values, and the
// phone's reported facts are a plain data holder, so both pin in
// the host tests. The live reads themselves (Vibrator,
// areEnvelopeEffectsSupported, areAllPrimitivesSupported) live in
// Haptics.probeFacts — they cannot run on the JVM, and CI is the
// gate for them.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The outcome of firing one haptics effect on the real vibrator. */
enum class HapticsFireOutcome {
    /** The vibrator accepted and played the effect. */
    PLAYED,

    /** The fire never reached the vibrator: haptics off, strength 0, or no vibrator. */
    REJECTED,

    /** The vibrator was asked and threw: the effect was rejected by the device. */
    THREW,
}

/** The probe's one-word report for a fire outcome, shown next to the button that fired it. */
fun hapticsFireOutcomeLabel(outcome: HapticsFireOutcome): String =
    when (outcome) {
        HapticsFireOutcome.PLAYED -> "Played"
        HapticsFireOutcome.REJECTED -> "Rejected"
        HapticsFireOutcome.THREW -> "Threw"
    }

/** The probe's one-word report for a support flag. */
fun hapticsSupportLabel(supported: Boolean): String =
    if (supported) "Supported" else "Not supported"

/**
 * The phone's live reported facts, read from the same vibrator the
 * game uses, plus the effective settings the game reads from the
 * store — so a settings mismatch would show up here.
 */
data class HapticsProbeFacts(
    val apiLevel: Int,
    val hasVibrator: Boolean,
    val envelopeSupported: Boolean,
    val clickSupported: Boolean,
    val tickSupported: Boolean,
    val thudSupported: Boolean,
    val hapticsEnabled: Boolean,
    val hapticStrength: Int,
)

/**
 * The facts as the probe screen shows them, one line each, in the
 * order the screen shows them. The envelope line is honest below
 * API 36: the probe method does not exist there, so "not
 * supported" is what the phone reports, not a guess.
 */
fun hapticsProbeFactsText(facts: HapticsProbeFacts): List<String> =
    listOf(
        "Android API ${facts.apiLevel}",
        "Vibrator: ${if (facts.hasVibrator) "present" else "absent"}",
        "Envelope effects: ${hapticsSupportLabel(facts.envelopeSupported)}",
        "CLICK primitive: ${hapticsSupportLabel(facts.clickSupported)}",
        "TICK primitive: ${hapticsSupportLabel(facts.tickSupported)}",
        "THUD primitive: ${hapticsSupportLabel(facts.thudSupported)}",
        "Haptics enabled: ${if (facts.hapticsEnabled) "on" else "off"}",
        "Haptic strength: ${facts.hapticStrength}%",
    )
