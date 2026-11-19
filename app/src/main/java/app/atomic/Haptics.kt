package app.atomic

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import kotlin.math.roundToInt

// Atomic — haptics (alpha.39, ported from Poing! as-is, refined).
//
// A short click for EVERY overlay button (D-pad, A/B, L/R,
// Start/Select), not just D-pad and A/B. The click itself is the
// system's own hardware-tuned click primitive where the device
// has one — VibrationEffect.EFFECT_CLICK on API 29+, scaled
// through the composition primitives on API 30+ — so the button
// feels like a real click, not a buzz. Below that, or on a
// vibrator that cannot play primitives, it falls back to the old
// 12ms one-shot, quieter when the strength is turned down.
//
// Per-button character: a real rubber-dome button has TWO tactile
// events (dome collapse on press, spring-back on release) and the
// D-pad is a rocker, so each button feels like its own hardware
// instead of the same click everywhere. A/B keep the full click;
// Start/Select click lighter; a D-pad direction change while held
// is a lighter tick (holding one direction steady fires nothing,
// only a change ticks); GBA L/R are click + low thud, the longer
// travel; every release is a soft envelope settle — the dome
// springing back, not another tick (alpha.54; a tick where the
// device has no envelopes). Each primitive is
// probed at runtime and falls back to the plain click when
// unsupported — never to a longer one-shot or a square waveform
// (50ms+ ringing reads as a notification buzz), and a release
// is never at press strength.
//
// The envelope click (API 36, BasicEnvelopeBuilder): instant
// attack, ~15ms total, sharpness placed at the actuator's
// resonant frequency from the frequency profile. It is a
// refinement of the press click only. A/B are back on the plain
// click (device verdict: the envelope is worse on A/B);
// Start/Select keep the envelope; L/R take the envelope for the
// CLICK part only (the thud stays exactly as it is); the D-pad
// takes the envelope only on a press from neutral or a roll to a
// cardinal — a roll to a diagonal takes the plain tick (the
// alpha.27 split). Where envelopes are unsupported the roll
// falls back to the tick, whose scale is 0.6 — clearly present,
// still obviously below A/B's full click. The stick NEVER takes
// the envelope path — plain tick only. A button clicks unless
// its effect fails: the fallback-first structure means an
// unproven envelope falls back to the plain click, but if that
// fallback also fails, the button stays silent and play()
// reports THREW (alpha.48 — the old "can never silence a
// button" claim was wrong: it held only while the fallback
// itself built). Nothing here claims the envelope feels better
// — that is a device verdict, not something tests can settle.
// The envelope path is unproven on the Pixel 10a and
// untestable under Robolectric's SDK-35 harness
// (BasicEnvelopeBuilder does not exist there).
//
// Audit bug 12 (fixed here): Poing!'s shoulder thud was
// fire-and-forget — rapid L/R mashing queued stacked thuds, and
// the thud still fired if the game was paused/quit within the
// 20 ms. Here the thud is one pending token: each press cancels
// the previous pending thud before posting the new one, and
// [cancelPendingThud] drops it when the session ends.
// Alpha.48: [cancelPendingThud] also cancels any vibration
// already in flight, so the COMPOSITION route's embedded thud
// cannot outlive the session either; and a new press cancels
// the previous token before building its own thud, so a compose
// failure cannot leave the old one scheduled.
//
// Alpha.41 probe: play() now returns what happened (played /
// rejected / threw) instead of a Boolean, and the public effect
// methods return it too. The game ignores the return — it stays
// silent and crash-proof, exactly as before. Only the probe
// screen in Settings reports the outcome, next to the button that
// fired the effect, alongside the phone's live support facts
// ([probeFacts]). Alpha.48: a refusal is also logged with its
// exception, so a future Threw names its cause in logcat —
// before this, the missing VIBRATE permission threw here for a
// month with nothing in the log.
//
// [enabled] is the Settings toggle (on by default). [strength]
// is the Settings slider, 0–100 (100 by default); 0 means off,
// the same as the toggle off. A null vibrator — a device without
// one — is a silent no-op, never a crash, and a vibrator that
// rejects an effect never crashes the player either: haptics is
// cosmetic, gameplay is not.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Log tag for the haptics failure log (alpha.48): a refused vibrate() names its cause in logcat. */
private const val TAG = "AtomicHaptics"

class Haptics(
    private val vibrator: Vibrator?,
    private val enabled: Boolean = true,
    private val strength: Int = DEFAULT_STRENGTH,
) {
    /** Which effect a click is, for this strength and device. */
    enum class EffectKind {
        /** The scaled click primitive (API 30+, vibrator plays primitives). */
        PRIMITIVE_CLICK,

        /** The system's prebaked click (API 29+, full strength only — it has no amplitude). */
        PREDEFINED_CLICK,

        /** The 12ms one-shot, amplitude scaled (older devices, or a reduced strength on API 29). */
        ONE_SHOT,
    }

    /** Which effect a tick is, for this device. */
    enum class TickEffectKind {
        /** The scaled tick primitive (API 30+, vibrator plays primitives). */
        PRIMITIVE_TICK,

        /** The 8ms one-shot, amplitude scaled (no tick primitive). */
        ONE_SHOT,
    }

    /** Which effect an L/R press is, for this device. */
    enum class ShoulderEffectKind {
        /** Click + low thud (API 30+, both primitives play). */
        CLICK_THUD,

        /** Click alone (thud primitive unsupported). */
        CLICK_ONLY,

        /** The plain click effect (no primitives at all). */
        PLAIN_CLICK,
    }

    /** Which route the shoulder click takes. */
    enum class ShoulderClickRoute {
        /** Envelope click now, thud scheduled 20ms later. */
        ENVELOPE_THEN_THUD,

        /** Envelope click alone (no thud primitive). */
        ENVELOPE_ONLY,

        /** The current composition: click + thud, click alone, or plain click. */
        COMPOSITION,
    }

    /** Which effect a D-pad direction change is, for the alpha.27 split. */
    enum class DirectionEffectKind {
        /** The direction envelope (alpha.15 strength and sharpness). */
        ENVELOPE,

        /** The plain tick primitive at 0.6. */
        PLAIN_TICK,
    }

    /** A/B: the full click — the alpha.12 press, no envelope. */
    fun click(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        return play(v) { buildEffect(strength, Build.VERSION.SDK_INT, primitivesSupported(v)) }
    }

    /** Start/Select: the same click, lighter — a smaller pill. */
    fun lightClick(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        val effectiveStrength = (strength * START_SELECT_SCALE).roundToInt()
        return play(v) { pressClickEffect(v, effectiveStrength) }
    }

    /**
     * The probe's envelope click (alpha.41): the envelope press
     * path at full strength — the same pressClickEffect
     * Start/Select and the L/R click take, where the device
     * supports envelopes. The game never calls this; only the
     * probe screen does, so the game is untouched.
     */
    fun envelopeClick(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        return play(v) { pressClickEffect(v, strength) }
    }

    /**
     * A joystick direction change while held: the stick rolling
     * onto a new direction. The plain PRIMITIVE_TICK at 0.6 —
     * the stick never takes the envelope path. A tick, not a
     * click: the dome is already half down, so the event is
     * lighter than the press. This is also the D-pad's fallback
     * where no routing is supplied (the editor preview).
     */
    fun directionTick(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        return play(v) { buildTickEffect(DIRECTION_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v)) }
    }

    /**
     * A D-pad direction change while held, routed by the split:
     * a press from neutral (any direction) and a roll to a
     * cardinal take the direction envelope; a roll to a diagonal
     * takes the plain tick at 0.6. Where the device has no
     * envelopes, or an envelope it claims to support will not
     * build, the envelope branch falls back to the same tick, so
     * the choice is only about character, never about how hard
     * the roll lands. The release never comes through here — it
     * has its own hook ([releaseTick]), fired only on full
     * release. [newMask] is never 0 on this path: the D-pad only
     * calls it on a change to a non-empty set.
     */
    fun directionTick(previousMask: Int, newMask: Int): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        return when (directionEffectKind(previousMask, newMask)) {
            DirectionEffectKind.ENVELOPE -> play(v) { directionTickEffect(v) }
            DirectionEffectKind.PLAIN_TICK ->
                play(v) { buildTickEffect(DIRECTION_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v)) }
        }
    }

    /**
     * The D-pad's envelope event: the envelope where the device
     * supports envelope effects (API 36+), at the direction
     * strength and a softer sharpness than the press — a rocker
     * onto a dome, not a button press. Where the device has no
     * envelopes, or an envelope it claims to support will not
     * build, the fallback is the tick at 0.6x — the same
     * amplitude the envelope lands at, so the choice is only
     * about character, never about how hard the roll lands.
     * Built lazily, inside [play]'s guard, like every effect.
     */
    private fun directionTickEffect(v: Vibrator): VibrationEffect {
        if (useEnvelopeClick(Build.VERSION.SDK_INT, envelopeSupported(v))) {
            return try {
                val (attackMs, decayMs) =
                    envelopeClickDurations(minControlPointDurationMs(v))
                buildEnvelopeClickEffect(
                    directionEnvelopeStrength(strength),
                    directionEnvelopeSharpness(envelopeSharpness(v)),
                    attackMs, decayMs,
                )
            } catch (_: Exception) {
                buildTickEffect(DIRECTION_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v))
            }
        }
        return buildTickEffect(DIRECTION_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v))
    }

    /**
     * A release: the dome springing back. A soft envelope settle
     * (alpha.54), not another tick — a roll and a release felt
     * alike when both were the same 8ms tick at 0.6 vs 0.5, so
     * the release now takes the envelope at half sharpness with
     * a gentle decay, at the same amplitude the old tick landed
     * at. Lighter than the press, always. Where the device has
     * no envelopes, or an envelope it claims to support will
     * not build, the fallback is the tick at 0.5x — the same
     * amplitude the envelope lands at, so the choice is only
     * about character, never about how hard the release lands.
     * Built lazily, inside [play]'s guard, like every effect.
     * The probe fires this directly, so the new shape is
     * feelable there with no probe change.
     */
    fun releaseTick(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        return play(v) { releaseEffect(v) }
    }

    /**
     * The release envelope: the envelope where the device
     * supports envelope effects (API 36+), at the release
     * strength and half sharpness with a gentle decay — a
     * settle, the dome springing back. Where the device has no
     * envelopes, or an envelope it claims to support will not
     * build, the fallback is the tick at 0.5x.
     */
    private fun releaseEffect(v: Vibrator): VibrationEffect {
        if (useEnvelopeClick(Build.VERSION.SDK_INT, envelopeSupported(v))) {
            return try {
                val (attackMs, decayMs) =
                    releaseEnvelopeDurations(minControlPointDurationMs(v))
                buildEnvelopeClickEffect(
                    releaseEnvelopeStrength(strength),
                    releaseEnvelopeSharpness(envelopeSharpness(v)),
                    attackMs, decayMs,
                )
            } catch (_: Exception) {
                buildTickEffect(RELEASE_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v))
            }
        }
        return buildTickEffect(RELEASE_TICK_SCALE, strength, Build.VERSION.SDK_INT, tickSupported(v))
    }

    /**
     * GBA L/R: the shoulder's longer travel — a click plus a low
     * thud 20ms later, one thunk. The CLICK is the envelope
     * where the device supports it (the same envelope press
     * Start/Select use); the thud follows 20ms later, once the
     * ~15ms click has finished. Without the thud primitive it is
     * just the (envelope) click; without primitives at all it is
     * the plain click effect.
     */
    fun shoulderClick(): HapticsFireOutcome {
        val v = vibrator ?: return HapticsFireOutcome.REJECTED
        val kind = shoulderEffectKind(
            Build.VERSION.SDK_INT,
            primitivesSupported(v),
            thudSupported(v),
        )
        return when (shoulderClickRoute(Build.VERSION.SDK_INT, envelopeSupported(v), kind)) {
            ShoulderClickRoute.ENVELOPE_THEN_THUD -> {
                val outcome = play(v) { pressClickEffect(v, strength) }
                if (outcome != HapticsFireOutcome.PLAYED) {
                    outcome
                } else {
                    postShoulderThud(v)
                    HapticsFireOutcome.PLAYED
                }
            }
            ShoulderClickRoute.ENVELOPE_ONLY -> {
                play(v) { pressClickEffect(v, strength) }
            }
            ShoulderClickRoute.COMPOSITION -> {
                play(v) { buildShoulderEffect(strength, Build.VERSION.SDK_INT, primitivesSupported(v), thudSupported(v)) }
            }
        }
    }

    /**
     * The shoulder's thud, fired 20ms after the envelope click
     * starts. The click is ~15ms, so it has finished by then and
     * this second vibrate() never cuts it off. The thud is a
     * composition with a single thud primitive at the same 0.3x
     * scale — the 20ms gap is the post delay, not a composition
     * offset, so the thud's timing and scale are exactly as
     * before. The token is the guard: [cancelPendingThud] drops
     * it when the session ends, so no thud fires after the game
     * is paused or quit — and it also cancels any vibration
     * already in flight, so the COMPOSITION route's embedded
     * thud cannot outlive the session either (alpha.48).
     *
     * Audit bug 12: one pending token only. A new press cancels
     * the previous pending thud before posting its own, so rapid
     * L/R mashing never stacks thuds; [cancelPendingThud] drops
     * the token when the session ends, so no thud fires after
     * the game is paused or quit.
     */
    private var pendingThud: Runnable? = null

    /**
     * Drop the pending shoulder thud token without touching the
     * vibrator: the envelope click is still playing when a new
     * press posts its thud, so cancelling the vibrator here
     * would cut the click off. Only [cancelPendingThud] — the
     * session-end path — cancels the vibration itself.
     */
    private fun dropPendingThud() {
        try {
            pendingThud?.let { Handler(Looper.getMainLooper()).removeCallbacks(it) }
        } catch (_: Exception) {
            // No looper: nothing was posted.
        }
        pendingThud = null
    }

    private fun postShoulderThud(v: Vibrator) {
        // Cancel the previous pending thud FIRST (alpha.48): if
        // building the new one throws below, the old one must not
        // survive — the old code built first and returned on a
        // compose failure before ever cancelling it.
        dropPendingThud()
        val thud = try {
            VibrationEffect.startComposition()
                .addPrimitive(
                    VibrationEffect.Composition.PRIMITIVE_THUD,
                    shoulderThudScale(strength),
                )
                .compose()
        } catch (_: Exception) {
            return
        }
        try {
            val handler = Handler(Looper.getMainLooper())
            val runnable = Runnable {
                pendingThud = null
                try {
                    v.vibrate(thud)
                } catch (_: Exception) {
                    // Silent, like every haptics failure.
                }
            }
            pendingThud = runnable
            handler.postDelayed(runnable, SHOULDER_THUD_DELAY_MS.toLong())
        } catch (_: Exception) {
            // No looper to post on: the click already played.
        }
    }

    /**
     * Drop a pending shoulder thud (session end / pause): no thud
     * fires after the game stops. Also cancels any vibration
     * already in flight — the COMPOSITION route embeds its thud
     * in the single effect, so dropping the token alone could
     * not stop it (alpha.48).
     */
    fun cancelPendingThud() {
        dropPendingThud()
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
            // A vibrator that cannot cancel: nothing to stop.
        }
    }

    /**
     * The press click for Start/Select (A/B no longer come
     * through here — they are back on the alpha.12 click): the
     * envelope click where the device supports envelope effects
     * (API 36+), else the current click. An envelope the device
     * claims to support but will not build still falls back to
     * the plain click — unless the fallback itself fails, in
     * which case play() reports THREW and the button stays
     * silent (alpha.48). Built lazily, inside [play]'s guard,
     * like every effect.
     */
    private fun pressClickEffect(v: Vibrator, clickStrength: Int): VibrationEffect {
        if (useEnvelopeClick(Build.VERSION.SDK_INT, envelopeSupported(v))) {
            return try {
                val (attackMs, decayMs) =
                    envelopeClickDurations(minControlPointDurationMs(v))
                buildEnvelopeClickEffect(clickStrength, envelopeSharpness(v), attackMs, decayMs)
            } catch (_: Exception) {
                buildEffect(clickStrength, Build.VERSION.SDK_INT, primitivesSupported(v))
            }
        }
        return buildEffect(clickStrength, Build.VERSION.SDK_INT, primitivesSupported(v))
    }

    /**
     * True when this vibrator can play envelope effects (API
     * 36+). The SDK guard runs first: the probe method does not
     * exist below API 36, and a vibrator that cannot answer
     * falls back to the current click.
     */
    private fun envelopeSupported(vibrator: Vibrator): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        return try {
            vibrator.areEnvelopeEffectsSupported()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * The envelope sharpness for this vibrator: the resonant
     * frequency's place in the profile's supported range, so the
     * click lives in the actuator's resonant band. No profile (or
     * a profile that cannot answer) takes the full sharpness —
     * the documented snappiest value. Only ever called on the
     * envelope path (API 36+).
     */
    private fun envelopeSharpness(vibrator: Vibrator): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            return DEFAULT_ENVELOPE_SHARPNESS
        }
        return try {
            val profile = vibrator.frequencyProfile ?: return DEFAULT_ENVELOPE_SHARPNESS
            resonantSharpness(
                profile.minFrequencyHz,
                profile.maxFrequencyHz,
                vibrator.resonantFrequency,
            )
        } catch (_: Exception) {
            DEFAULT_ENVELOPE_SHARPNESS
        }
    }

    /**
     * The fastest step this vibrator's envelope effects can take,
     * from its own effect info — the attack duration. 1ms where
     * the info is unavailable. Only ever called on the envelope
     * path (API 36+).
     */
    private fun minControlPointDurationMs(vibrator: Vibrator): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return 1L
        return try {
            vibrator.envelopeEffectInfo?.minControlPointDurationMillis?.coerceAtLeast(1L) ?: 1L
        } catch (_: Exception) {
            1L
        }
    }

    /**
     * The one guard: enabled, strength, a real vibrator, never a
     * crash. The effect is built lazily, after the guard —
     * createOneShot rejects amplitude 0, so building it first
     * would throw at strength 0 before the guard ever ran.
     * Returns what happened: PLAYED when the vibrator took the
     * effect, REJECTED when the guard stopped the fire before it
     * reached the vibrator, THREW when the vibrator was asked and
     * refused. The game ignores the return and stays silent; only
     * the alpha.41 probe screen reports it. A refusal is also
     * logged with its exception (alpha.48): the missing VIBRATE
     * permission threw here for a month with nothing in the log,
     * and the next failure must name itself. The hasVibrator()
     * check sits inside the try for the same reason — a throw
     * there becomes THREW instead of escaping play().
     */
    private fun play(v: Vibrator, effect: () -> VibrationEffect): HapticsFireOutcome {
        if (!enabled || strength <= 0) return HapticsFireOutcome.REJECTED
        return try {
            if (!v.hasVibrator()) return HapticsFireOutcome.REJECTED
            v.vibrate(effect())
            HapticsFireOutcome.PLAYED
        } catch (e: Exception) {
            // A vibrator that rejects the effect: silent, never a
            // crash — but logged, so the next failure is
            // diagnosable instead of destroyed.
            Log.w(TAG, "vibrate() refused the effect", e)
            HapticsFireOutcome.THREW
        }
    }

    /**
     * The probe's live facts (alpha.41): the phone's reported
     * vibrator support, read from the same vibrator the game
     * uses, plus the effective settings this instance was built
     * with — the same enabled + strength the game reads from the
     * store. Every call is guarded: a vibrator that cannot answer
     * reports "not supported", never a crash. A null vibrator
     * reports no vibrator and no support.
     */
    fun probeFacts(): HapticsProbeFacts {
        val v = vibrator
        return HapticsProbeFacts(
            apiLevel = Build.VERSION.SDK_INT,
            hasVibrator = try {
                v?.hasVibrator() == true
            } catch (_: Exception) {
                false
            },
            envelopeSupported = if (v == null) false else envelopeSupported(v),
            clickSupported = if (v == null) false else primitivesSupported(v),
            tickSupported = if (v == null) false else tickSupported(v),
            thudSupported = if (v == null) false else thudSupported(v),
            hapticsEnabled = enabled,
            hapticStrength = strength,
        )
    }

    companion object {
        const val CLICK_MS = 12L
        const val TICK_MS = 8L
        const val DEFAULT_STRENGTH = 100
        const val MIN_STRENGTH = 0
        const val MAX_STRENGTH = 100

        /** Release tick scale: 0.5 — still clearly below the 0.6 roll tick and the full press. The release envelope lands at this scale too, and the no-envelope fallback is the tick at this scale. */
        const val RELEASE_TICK_SCALE = 0.5f

        /** Direction-change tick scale: 0.6. A roll is an actuation, so it ticks harder than a release. */
        const val DIRECTION_TICK_SCALE = 0.6f

        /** The direction envelope's sharpness scale: the resonant sharpness pulled down a quarter (0.75x). */
        const val DIRECTION_ENVELOPE_SHARPNESS_SCALE = 0.75f

        /** Start/Select click scale: a lighter click, still clearly a click. */
        const val START_SELECT_SCALE = 0.6f

        /** L/R thud scale: low, the shoulder's deeper travel under the click. */
        const val SHOULDER_THUD_SCALE = 0.3f

        /** L/R thud delay: 15–25ms after the click starts, one thunk. */
        const val SHOULDER_THUD_DELAY_MS = 20

        /** The envelope click's total length, attack + decay: ~15ms, inside the 10–20ms a crisp click wants. */
        const val ENVELOPE_CLICK_TOTAL_MS = 15L

        /**
         * The release envelope's total length, attack + decay:
         * ~25ms (alpha.54) — longer than the 15ms click, so it
         * reads as a settle rather than another click, still well
         * inside the 50ms a notification buzz wants.
         */
        const val RELEASE_ENVELOPE_TOTAL_MS = 25L

        /** The release envelope's sharpness scale: half the resonant sharpness (0.5x) — softer than the direction envelope's 0.75x, so the release feels like a settle, not a roll. */
        const val RELEASE_ENVELOPE_SHARPNESS_SCALE = 0.5f

        /** Envelope sharpness with no frequency profile: the full sharpness, the snappiest value. */
        const val DEFAULT_ENVELOPE_SHARPNESS = 1.0f

        /**
         * Amplitude floor for the primitive/envelope paths
         * (alpha.48): at strength 1 the tick primitive was
         * 0.01 × 0.6 = 0.006 and the thud 0.01 × 0.3 = 0.003 —
         * nonzero floats that may sit below the actuator's
         * perceptible threshold. Strength 0 still means off;
         * anything above it lands at least at this floor, so
         * the weakest setting is still felt. At strength 5
         * and above the floor never binds (5/100 = 0.05).
         */
        const val MIN_PRIMITIVE_SCALE = 0.05f

        // SDK levels as plain ints, so the pure routing functions
        // below stay JVM-testable without android.jar stubs.
        const val SDK_Q = 29
        const val SDK_R = 30
        const val SDK_UPSIDE_DOWN_CAKE = 34
        const val SDK_BAKLAVA = 36

        fun effectKind(strength: Int, sdkInt: Int, primitivesSupported: Boolean): EffectKind =
            when {
                sdkInt >= SDK_R && primitivesSupported ->
                    EffectKind.PRIMITIVE_CLICK
                sdkInt >= SDK_Q && strength >= MAX_STRENGTH ->
                    EffectKind.PREDEFINED_CLICK
                else -> EffectKind.ONE_SHOT
            }

        /**
         * The 0–100 strength as a 0.0–1.0 primitive scale.
         * Strength 0 is 0.0 (off); any strength above 0 lands
         * at least at [MIN_PRIMITIVE_SCALE], so the weakest
         * setting is still felt (alpha.48). The one-shot path
         * already floors at amplitude 1 in [scaledAmplitude].
         */
        fun primitiveScale(strength: Int): Float {
            if (strength <= 0) return 0f
            return (strength.coerceIn(MIN_STRENGTH, MAX_STRENGTH) / 100f)
                .coerceAtLeast(MIN_PRIMITIVE_SCALE)
        }

        /** The 0–100 strength as a 1–255 one-shot amplitude (0 means off). */
        fun scaledAmplitude(strength: Int): Int {
            if (strength <= 0) return 0
            return (strength.coerceIn(1, MAX_STRENGTH) * 255 / 100).coerceIn(1, 255)
        }

        fun buildEffect(strength: Int, sdkInt: Int, primitivesSupported: Boolean): VibrationEffect =
            when (effectKind(strength, sdkInt, primitivesSupported)) {
                EffectKind.PRIMITIVE_CLICK -> VibrationEffect.startComposition()
                    .addPrimitive(
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                        primitiveScale(strength),
                    )
                    .compose()
                EffectKind.PREDEFINED_CLICK ->
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                EffectKind.ONE_SHOT ->
                    VibrationEffect.createOneShot(CLICK_MS, scaledAmplitude(strength))
            }

        /**
         * The envelope click or the current click: the envelope
         * only where the device is API 36+ and reports envelope
         * effects supported. A pure function, so the choice pins
         * in the tests; the envelope effect itself can only be
         * proven on a real API 36 device, never under
         * Robolectric's SDK-35 harness.
         */
        fun useEnvelopeClick(sdkInt: Int, envelopeSupported: Boolean): Boolean =
            sdkInt >= SDK_BAKLAVA && envelopeSupported

        /**
         * The sharpness that puts the click at the actuator's
         * resonant frequency: the resonant frequency's place in
         * the profile's supported range.
         */
        fun resonantSharpness(minHz: Float, maxHz: Float, resonantHz: Float): Float {
            if (resonantHz <= 0f || maxHz <= minHz) return DEFAULT_ENVELOPE_SHARPNESS
            return ((resonantHz - minHz) / (maxHz - minHz)).coerceIn(0f, 1f)
        }

        /**
         * The envelope click's two steps from the device's
         * fastest envelope step: the attack is that step, the
         * decay takes the rest of the ~15ms total — never shorter
         * than the attack, since a step shorter than the device's
         * minimum would be rejected.
         */
        fun envelopeClickDurations(minStepMs: Long): Pair<Long, Long> {
            val attackMs = minStepMs.coerceAtLeast(1L)
            val decayMs = (ENVELOPE_CLICK_TOTAL_MS - attackMs).coerceAtLeast(attackMs)
            return attackMs to decayMs
        }

        /** The envelope press click: instant attack to the strength-scaled intensity, then a fast decay to silence. */
        fun buildEnvelopeClickEffect(
            strength: Int,
            sharpness: Float,
            attackMs: Long,
            decayMs: Long,
        ): VibrationEffect =
            VibrationEffect.BasicEnvelopeBuilder()
                .setInitialSharpness(sharpness)
                .addControlPoint(primitiveScale(strength), sharpness, attackMs)
                .addControlPoint(0f, sharpness, decayMs)
                .build()

        /**
         * A tick at [scale] of the user's strength: the tick
         * primitive where the vibrator plays it, else a short
         * one-shot at the tick's reduced amplitude. Never the
         * predefined click — it has no amplitude, so it would
         * land at press strength, which a tick must never do.
         */
        fun buildTickEffect(scale: Float, strength: Int, sdkInt: Int, tickSupported: Boolean): VibrationEffect =
            when (tickEffectKind(sdkInt, tickSupported)) {
                TickEffectKind.PRIMITIVE_TICK -> VibrationEffect.startComposition()
                    .addPrimitive(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        (primitiveScale(strength) * scale).coerceIn(0f, 1f),
                    )
                    .compose()
                TickEffectKind.ONE_SHOT -> VibrationEffect.createOneShot(
                    TICK_MS,
                    (scaledAmplitude(strength) * scale).roundToInt().coerceIn(1, 255),
                )
            }

        fun tickEffectKind(sdkInt: Int, tickSupported: Boolean): TickEffectKind =
            if (sdkInt >= SDK_R && tickSupported) {
                TickEffectKind.PRIMITIVE_TICK
            } else {
                TickEffectKind.ONE_SHOT
            }

        /**
         * The D-pad split routing: a press from neutral — the
         * previous mask empty — takes the envelope whatever the
         * new direction is; a roll to a cardinal takes the
         * envelope; a roll to a diagonal takes the plain tick.
         */
        fun directionEffectKind(previousMask: Int, newMask: Int): DirectionEffectKind =
            when {
                previousMask == 0 -> DirectionEffectKind.ENVELOPE
                isCardinalDirection(newMask) -> DirectionEffectKind.ENVELOPE
                else -> DirectionEffectKind.PLAIN_TICK
            }

        /**
         * True when [mask] holds exactly one direction — a
         * straight up / down / left / right. Two bits is a
         * diagonal; no bits is neutral (never routed here — a
         * release has its own hook). Only the four direction
         * bits count, so an unrelated bit never changes the
         * answer.
         */
        fun isCardinalDirection(mask: Int): Boolean {
            val dirs = mask and (
                GbaInput.UP or GbaInput.DOWN or
                    GbaInput.LEFT or GbaInput.RIGHT
                )
            return dirs != 0 && (dirs and (dirs - 1)) == 0
        }

        /**
         * The direction envelope's strength: the user's strength
         * times the 0.6x direction scale — the envelope lands at
         * exactly the fallback tick's amplitude, so the
         * envelope-or-tick choice changes only the character of
         * the roll, never how hard it lands.
         */
        fun directionEnvelopeStrength(strength: Int): Int =
            (strength * DIRECTION_TICK_SCALE).roundToInt()

        /** The direction envelope's sharpness: the resonant sharpness pulled down a quarter (0.75x). */
        fun directionEnvelopeSharpness(resonantSharpness: Float): Float =
            (resonantSharpness * DIRECTION_ENVELOPE_SHARPNESS_SCALE).coerceIn(0f, 1f)

        /**
         * The release envelope's strength: the user's strength
         * times the 0.5x release scale — the envelope lands at
         * exactly the old tick's amplitude, so the
         * envelope-or-tick choice changes only the character of
         * the release, never how hard it lands.
         */
        fun releaseEnvelopeStrength(strength: Int): Int =
            (strength * RELEASE_TICK_SCALE).roundToInt()

        /** The release envelope's sharpness: the resonant sharpness pulled down by half (0.5x). */
        fun releaseEnvelopeSharpness(resonantSharpness: Float): Float =
            (resonantSharpness * RELEASE_ENVELOPE_SHARPNESS_SCALE).coerceIn(0f, 1f)

        /**
         * The release envelope's two steps from the device's
         * fastest envelope step: the attack is that step, the
         * decay takes the rest of the ~25ms total — never shorter
         * than the attack, since a step shorter than the device's
         * minimum would be rejected. The decay dominates, so the
         * release reads as a gentle settle.
         */
        fun releaseEnvelopeDurations(minStepMs: Long): Pair<Long, Long> {
            val attackMs = minStepMs.coerceAtLeast(1L)
            val decayMs = (RELEASE_ENVELOPE_TOTAL_MS - attackMs).coerceAtLeast(attackMs)
            return attackMs to decayMs
        }

        /**
         * L/R: a click, plus a low thud 20ms later where the
         * vibrator plays it. Without the thud primitive it is
         * just the click; without primitives at all it is the
         * plain click effect.
         */
        fun buildShoulderEffect(
            strength: Int,
            sdkInt: Int,
            primitivesSupported: Boolean,
            thudSupported: Boolean,
        ): VibrationEffect =
            when (shoulderEffectKind(sdkInt, primitivesSupported, thudSupported)) {
                ShoulderEffectKind.CLICK_THUD -> {
                    val composition = VibrationEffect.startComposition()
                        .addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_CLICK,
                            primitiveScale(strength),
                        )
                    val thudScale = shoulderThudScale(strength)
                    // The 4-arg form (delay type) is API 34+;
                    // below that the 3-arg form carries the
                    // same delay.
                    if (sdkInt >= SDK_UPSIDE_DOWN_CAKE) {
                        composition.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_THUD,
                            thudScale,
                            SHOULDER_THUD_DELAY_MS,
                            VibrationEffect.Composition.DELAY_TYPE_RELATIVE_START_OFFSET,
                        )
                    } else {
                        composition.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_THUD,
                            thudScale,
                            SHOULDER_THUD_DELAY_MS,
                        )
                    }
                    composition.compose()
                }
                ShoulderEffectKind.CLICK_ONLY -> VibrationEffect.startComposition()
                    .addPrimitive(
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                        primitiveScale(strength),
                    )
                    .compose()
                ShoulderEffectKind.PLAIN_CLICK -> buildEffect(strength, sdkInt, primitivesSupported)
            }

        fun shoulderEffectKind(
            sdkInt: Int,
            primitivesSupported: Boolean,
            thudSupported: Boolean,
        ): ShoulderEffectKind =
            when {
                sdkInt >= SDK_R && primitivesSupported && thudSupported ->
                    ShoulderEffectKind.CLICK_THUD
                sdkInt >= SDK_R && primitivesSupported ->
                    ShoulderEffectKind.CLICK_ONLY
                else -> ShoulderEffectKind.PLAIN_CLICK
            }

        /** The shoulder's route: the envelope where the device is API 36+ and reports envelope effects supported. */
        fun shoulderClickRoute(
            sdkInt: Int,
            envelopeSupported: Boolean,
            kind: ShoulderEffectKind,
        ): ShoulderClickRoute =
            when {
                useEnvelopeClick(sdkInt, envelopeSupported) && kind == ShoulderEffectKind.CLICK_THUD ->
                    ShoulderClickRoute.ENVELOPE_THEN_THUD
                useEnvelopeClick(sdkInt, envelopeSupported) ->
                    ShoulderClickRoute.ENVELOPE_ONLY
                else -> ShoulderClickRoute.COMPOSITION
            }

        /** The shoulder thud's amplitude: the user's strength times the 0.3x thud scale. */
        fun shoulderThudScale(strength: Int): Float =
            (primitiveScale(strength) * SHOULDER_THUD_SCALE).coerceIn(0f, 1f)

        /** True when this vibrator can play the scaled click primitive. A vibrator that cannot answer falls back. */
        fun primitivesSupported(vibrator: Vibrator): Boolean =
            allPrimitivesSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_CLICK)

        /** True when this vibrator can play the tick primitive. */
        fun tickSupported(vibrator: Vibrator): Boolean =
            allPrimitivesSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_TICK)

        /** True when this vibrator can play the thud primitive. */
        fun thudSupported(vibrator: Vibrator): Boolean =
            allPrimitivesSupported(vibrator, VibrationEffect.Composition.PRIMITIVE_THUD)

        private fun allPrimitivesSupported(vibrator: Vibrator, vararg primitiveIds: Int): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            return try {
                vibrator.areAllPrimitivesSupported(*primitiveIds)
            } catch (_: Exception) {
                false
            }
        }
    }
}
