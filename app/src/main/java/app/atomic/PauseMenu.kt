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
//
// Alpha.68 — two pages, because the one-page menu overflowed on
// Robert's phone (2026-11-30: it cut off at "Colour profile" with
// "Report picture problem" buried below the fold) and he does NOT
// want it to scroll. Page 1 holds the five actions plus More
// options; page 2 holds the colour profile, the cleaner-music
// switch (detected games only) and the report button. Back from
// page 2 returns to page 1; back from page 1 resumes, as before.
// SPDX-License-Identifier: GPL-3.0-or-later
enum class PauseMenuAction {
    RESUME,
    SAVE_STATE,
    LOAD_STATE,
    MP2K_MIX,
    MOVE_CONTROLS,
    EXIT_TO_LIBRARY,
    MORE_OPTIONS,
    COLOUR_PROFILE,
    REPORT_PICTURE,
}

/** The pause menu's pages. */
enum class PauseMenuPage {
    MAIN,
    MORE,
}

/** The actions on one page, in display order. Resume first: it is
 *  the primary action. Alpha.63: the cleaner-music row appears
 *  only for a detected MP2K game, on the More page — the detached
 *  label + toggle at the menu's bottom is gone. */
fun pauseMenuPageActions(page: PauseMenuPage, mp2kDetected: Boolean = false): List<PauseMenuAction> =
    when (page) {
        PauseMenuPage.MAIN -> listOf(
            PauseMenuAction.RESUME,
            PauseMenuAction.SAVE_STATE,
            PauseMenuAction.LOAD_STATE,
            PauseMenuAction.MOVE_CONTROLS,
            PauseMenuAction.EXIT_TO_LIBRARY,
            PauseMenuAction.MORE_OPTIONS,
        )
        PauseMenuPage.MORE -> buildList {
            add(PauseMenuAction.COLOUR_PROFILE)
            if (mp2kDetected) add(PauseMenuAction.MP2K_MIX)
            add(PauseMenuAction.REPORT_PICTURE)
        }
    }

/** Where Back goes from a page: More returns to Main; Main has
 *  nowhere to go (null), so Back resumes via the existing toggle. */
fun pauseMenuPageAfterBack(page: PauseMenuPage): PauseMenuPage? =
    when (page) {
        PauseMenuPage.MORE -> PauseMenuPage.MAIN
        PauseMenuPage.MAIN -> null
    }

/** The exact label the player screen shows for each menu action.
 *  The cleaner-music row shows its current state. */
fun pauseMenuLabel(action: PauseMenuAction, mp2kEnabled: Boolean = false): String = when (action) {
    PauseMenuAction.RESUME -> "Resume"
    PauseMenuAction.SAVE_STATE -> "Save state"
    PauseMenuAction.LOAD_STATE -> "Load state"
    PauseMenuAction.MP2K_MIX -> if (mp2kEnabled) "♪ Cleaner music mix: On" else "♪ Cleaner music mix: Off"
    PauseMenuAction.MOVE_CONTROLS -> "Move controls"
    PauseMenuAction.EXIT_TO_LIBRARY -> "Exit to library"
    PauseMenuAction.MORE_OPTIONS -> "More options"
    PauseMenuAction.COLOUR_PROFILE -> "Colour profile"
    PauseMenuAction.REPORT_PICTURE -> "Report picture problem"
}
