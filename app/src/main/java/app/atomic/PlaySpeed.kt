package app.atomic

// Atomic — fast-forward / slow motion (alpha.39, ported from Poing!).
//
// The emulation loop paces itself to the core's frame rate: one
// frame per interval. A speed multiplier divides that interval —
// 2x runs two frames in the time of one, 0.5x runs one frame in
// the time of two. The audio is muted whenever the speed is not
// normal (the core still produces samples at the multiplied rate,
// and playing them at 48 kHz would sound fast or slow — the
// session tells the core to discard them instead, via
// Bridge.nativeSetAudioDiscard).
//
// Pure Kotlin, no Android APIs, so the pacing math is unit-tested
// on the JVM.
// SPDX-License-Identifier: GPL-3.0-or-later

enum class PlaySpeed(val multiplier: Double, val label: String) {
    SLOW(0.5, "0.5x"),
    NORMAL(1.0, "1x"),
    FF2(2.0, "2x"),
    FF3(3.0, "3x"),
    FF4(4.0, "4x");

    companion object {
        /** The fast-forward speeds the Settings screen offers. */
        val FAST_FORWARD = listOf(FF2, FF3, FF4)

        /** The [PlaySpeed] for a stored fast-forward multiplier (2, 3 or 4); NORMAL for anything else. */
        fun fromMultiplier(multiplier: Int): PlaySpeed = when (multiplier) {
            2 -> FF2
            3 -> FF3
            4 -> FF4
            else -> NORMAL
        }

        /**
         * The nanoseconds between frames at [fps] core frames per
         * second, run at [speed]. A non-positive fps or speed is
         * not a pace at all — it returns 0, and the caller must
         * not sleep on it.
         */
        fun frameIntervalNs(fps: Double, speed: PlaySpeed): Long {
            if (fps <= 0.0 || speed.multiplier <= 0.0) return 0L
            return (1_000_000_000.0 / fps / speed.multiplier).toLong()
        }

        /**
         * A base frame interval (nanoseconds at normal speed)
         * adjusted for [speed]. A non-positive base interval is
         * not a pace — it returns 0, and the caller must not
         * sleep on it.
         */
        fun speedAdjustedIntervalNs(baseIntervalNs: Long, speed: PlaySpeed): Long {
            if (baseIntervalNs <= 0L || speed.multiplier <= 0.0) return 0L
            return (baseIntervalNs / speed.multiplier).toLong()
        }
    }
}

/**
 * The play speed in effect (alpha.39): fast-forward while the FF
 * button is held (at the stored FF speed), else slow motion while
 * the 0.5x toggle is on, else normal. FF wins over slow motion —
 * the two cannot both drive the pace. Pure, so the priority pins
 * in the tests.
 */
internal fun effectivePlaySpeed(ffHeld: Boolean, ffSpeed: PlaySpeed, slowOn: Boolean): PlaySpeed =
    when {
        ffHeld -> ffSpeed
        slowOn -> PlaySpeed.SLOW
        else -> PlaySpeed.NORMAL
    }
