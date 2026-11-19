package app.atomic

// Alpha.50 — the pause menu's contents, as pure data.
//
// The persistent top bar is gone (Robert 2026-11-19 09:42: it sat
// on top of the picture, white text washing out against bright game
// art). The pause menu — opened only by the device back gesture,
// per the alpha.36 rule, which does not change — holds the game
// name, Resume, Save state, Load state, and the rest. The player
// screen renders exactly these actions, in this order, with these
// labels, so a menu change goes through this model and its test
// instead of slipping into GameScreen unnoticed. The Save/Load
// actions call the same callbacks the old top bar used, so the
// alpha.40 transient messages ("State saved" / "State loaded" /
// "No saved state yet", auto-hide after 3 s) behave exactly as
// before. There is no on-screen button that opens the menu —
// nothing sits on the picture while playing.
// SPDX-License-Identifier: GPL-3.0-or-later
enum class PauseMenuAction {
    RESUME,
    SAVE_STATE,
    LOAD_STATE,
    MOVE_CONTROLS,
    EXIT_TO_LIBRARY,
}

/** The pause menu, in display order. Resume first: it is the primary action. */
fun pauseMenuActions(): List<PauseMenuAction> = listOf(
    PauseMenuAction.RESUME,
    PauseMenuAction.SAVE_STATE,
    PauseMenuAction.LOAD_STATE,
    PauseMenuAction.MOVE_CONTROLS,
    PauseMenuAction.EXIT_TO_LIBRARY,
)

/** The exact label the player screen shows for each menu action. */
fun pauseMenuLabel(action: PauseMenuAction): String = when (action) {
    PauseMenuAction.RESUME -> "Resume"
    PauseMenuAction.SAVE_STATE -> "Save state"
    PauseMenuAction.LOAD_STATE -> "Load state"
    PauseMenuAction.MOVE_CONTROLS -> "Move controls"
    PauseMenuAction.EXIT_TO_LIBRARY -> "Exit to library"
}
