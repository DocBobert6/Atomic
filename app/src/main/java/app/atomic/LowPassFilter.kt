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
// anywhere in the app, a dead lever. This file is the pure mapping
// from the stored setting to the values nativeSetOption wants, so
// the mapping is host-testable; the session applies it once per
// game launch, after the core is initialised and before the first
// frame runs. Pure Kotlin, no Android APIs.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Core option key for the low-pass filter switch. */
const val LOW_PASS_FILTER_OPTION_KEY = "mgba_audio_low_pass_filter"

/** Core option key for the low-pass filter strength, 5..95 percent. */
const val LOW_PASS_RANGE_OPTION_KEY = "mgba_audio_low_pass_range"

/** Default: ON at mGBA's 60% — the recommendation Robert approved. */
const val DEFAULT_LOW_PASS_ENABLED = true

/** Default filter strength: mGBA's default, 60%. */
const val DEFAULT_LOW_PASS_RANGE = 60

/** The core's range window for the filter strength, in percent. */
const val LOW_PASS_RANGE_MIN = 5
const val LOW_PASS_RANGE_MAX = 95

/** The value nativeSetOption wants for the filter switch. */
fun lowPassFilterOptionValue(enabled: Boolean): String =
    if (enabled) "enabled" else "disabled"

/** The value nativeSetOption wants for the range: coerced to the
 *  core's 5..95 window, so a stored value outside it can never
 *  reach the core. */
fun lowPassRangeOptionValue(range: Int): String =
    range.coerceIn(LOW_PASS_RANGE_MIN, LOW_PASS_RANGE_MAX).toString()
