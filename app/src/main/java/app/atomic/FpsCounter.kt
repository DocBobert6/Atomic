package app.atomic

// Atomic — live fps counter option (alpha.54).
//
// Robert 2026-11-19: "We do want to add the option for a fps
// counter to be on in the onscreen overlay." A Settings toggle
// (default OFF) shows a live delivered-fps readout at the top of
// the player screen while playing, polled twice a second from the
// same live summary the benchmark line uses. A simple readout
// ("59.7 fps"), not the full benchmark line (no p95, no drops).
// While a benchmark capture is running the benchmark live line
// takes precedence — the counter hides, so the two never show
// together.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The fps counter is off by default: normal play stays clean. */
const val FPS_COUNTER_DEFAULT_ENABLED = false

/** Show the counter: the toggle is on and no benchmark capture is running. */
internal fun shouldShowFpsCounter(enabled: Boolean, capturing: Boolean): Boolean =
    enabled && !capturing

/**
 * The counter's text, or null when it must not show: the toggle
 * is off, a capture is running (the benchmark line shows instead),
 * or no live summary has landed yet.
 */
internal fun fpsCounterText(enabled: Boolean, capturing: Boolean, avgFps: Double?): String? {
    if (!shouldShowFpsCounter(enabled, capturing)) return null
    val fps = avgFps ?: return null
    return "%.1f fps".format(fps)
}
