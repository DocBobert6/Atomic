package app.atomic

// Atomic — immersive mode in a game (alpha.42).
//
// The app has no system-bars code at all before this build: in a
// game both the status bar (clock, battery) and the navigation bar
// are drawn, shrinking the game area and breaking the full-screen
// picture. In a game both bars are now hidden completely —
// Android gives all-or-nothing on the status bar, so there is no
// battery icon in a game either (drawing our own was declined).
// The library, Settings, Licences, Developer and Trace screens
// keep the bars exactly as they are today.
//
// The decision is pure so the host pure-test runner can pin it:
// which screen hides the bars. Pausing the game and opening the
// layout editor do not change the screen — both are states inside
// the Player composition — so the bars stay hidden through both.
// The window wiring (MainActivity.applySystemBars) is driven by
// this function and cannot run host-side; CI is the gate for it
// (see INSPECTION.md).
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Whether the system bars (status + navigation) are hidden on
 * [screen]. Only the game hides them: the Player screen, in
 * every state it can be in — running, paused, and with the
 * layout editor open over the paused game. Every other screen
 * shows the bars, exactly as before.
 */
internal fun shouldHideSystemBars(screen: AtomicScreen): Boolean =
    screen is AtomicScreen.Player
