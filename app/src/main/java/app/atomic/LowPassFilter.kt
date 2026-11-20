package app.atomic

// Alpha.52 — wire the mGBA low-pass audio filter (Robert
// 2026-11-19: "yes to lowpass", accepting the audio-research
// recommendation: ON at mGBA's 60% default, with a toggle to
// switch it off).
//
// The core already ships the filter for exactly the "harsh"
// complaint — upstream's own words (RetroArch 1.9.13, Nov 2021):
// the core's audio is "somewhat 'harsh' sounding" and the filter
// "softens the generated output to a more comfortable level".
// The options are seeded in bridge.cpp (`mgba_audio_low_pass_filter`
// "disabled", `mgba_audio_low_pass_range` "60"), and nativeSetOption
// accepts any of the 17 seeded options — but it had zero callers
// anywhere in the app, a dead lever.
//
// Alpha.58 — sound lock-in (Robert 2026-11-19 12:17: "Low pass
// will be on and no toggle to turn off with only the strength
// slider"). The toggle is gone: the filter is always on, and the
// strength is a slider. The range values are the core's own
// declared values, re-verified against the pinned fork tip
// 20924c49 (branch atomic/mp2k-hle) before wiring: discrete
// 5, 10, 15, …, 95 (5% steps), default "60"
// (libretro_core_options.h, `mgba_audio_low_pass_range`). The
// session applies it once per game launch, after the core is
// initialised and before the first frame runs. Pure Kotlin, no
// Android APIs.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Core option key for the low-pass filter switch. */
const val LOW_PASS_FILTER_OPTION_KEY = "mgba_audio_low_pass_filter"

/** Core option key for the low-pass filter strength (range). */
const val LOW_PASS_RANGE_OPTION_KEY = "mgba_audio_low_pass_range"

/** Default: ON — the recommendation Robert approved. */
const val DEFAULT_LOW_PASS_ENABLED = true

/** Default strength: 60 — the core's seeded value, so the sound
 *  is identical to alpha.57 with the filter on. */
const val DEFAULT_LOW_PASS_RANGE = 60

/** The core's declared range: 5–95 in 5% steps. */
const val LOW_PASS_RANGE_MIN = 5
const val LOW_PASS_RANGE_MAX = 95
const val LOW_PASS_RANGE_STEP = 5

/** The value nativeSetOption wants for the filter switch. */
fun lowPassFilterOptionValue(enabled: Boolean): String =
    if (enabled) "enabled" else "disabled"

/**
 * The value nativeSetOption wants for the filter strength: an
 * Int 5–95 → the string the core wants. Out-of-range values are
 * coerced into 5–95 and snapped to the core's 5% steps (the core
 * declares only multiples of 5), so any stored value maps to a
 * value the core recognises.
 */
fun lowPassRangeOptionValue(range: Int): String {
    val coerced = range.coerceIn(LOW_PASS_RANGE_MIN, LOW_PASS_RANGE_MAX)
    val stepped = ((coerced + LOW_PASS_RANGE_STEP / 2) / LOW_PASS_RANGE_STEP) *
        LOW_PASS_RANGE_STEP
    return stepped.coerceIn(LOW_PASS_RANGE_MIN, LOW_PASS_RANGE_MAX).toString()
}

/** A stored strength, coerced into the core's range and snapped to its 5% steps. */
fun coerceLowPassRange(range: Int): Int =
    lowPassRangeOptionValue(range).toInt()
