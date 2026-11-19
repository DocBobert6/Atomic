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
// The filter is a plain on/off switch at the fixed 60% strength
// (Robert 2026-11-19 11:49: "Whatever sound thing we make will
// be just a switch for on and off"). There is no range slider
// and no range plumbing: the core's seeded 60% is the strength
// whenever the filter is on, and this file maps only the switch.
// The session applies it once per game launch, after the core is
// initialised and before the first frame runs. Pure Kotlin, no
// Android APIs.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Core option key for the low-pass filter switch. */
const val LOW_PASS_FILTER_OPTION_KEY = "mgba_audio_low_pass_filter"

/** Default: ON — the recommendation Robert approved. */
const val DEFAULT_LOW_PASS_ENABLED = true

/** The value nativeSetOption wants for the filter switch. */
fun lowPassFilterOptionValue(enabled: Boolean): String =
    if (enabled) "enabled" else "disabled"
