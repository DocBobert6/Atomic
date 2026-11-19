package app.atomic

/**
 * Transient-message auto-hide (alpha.40).
 *
 * The player's short messages — save/load ("State saved", "State loaded",
 * "No saved state yet", …) and the benchmark export notice — used to stay
 * on screen until another message replaced them, because nothing ever
 * cleared the slot. They now auto-hide after [TRANSIENT_MESSAGE_HIDE_MS]:
 * a message set at time T is visible while `now - T < 3000` and hidden
 * after. Three seconds is the old overlay's auto-hide: long enough to
 * read a short message, short enough that no message can linger across
 * scenes.
 *
 * The decision is pure so the host pure-test runner can pin it. The
 * Compose wiring (GameScreen) keeps one [TransientMessage] in state and
 * runs a `LaunchedEffect` keyed on it: a newer message cancels the old
 * effect and starts a fresh 3 s delay, so it gets its own full window;
 * after the delay the effect clears the slot only if the message still
 * showing is the one the delay was scheduled for
 * ([shouldHideTransientMessage]), so a stale hide can never clobber a
 * newer message.
 *
 * The error screen (SessionState.Error / PlayerError) is a different
 * path with its own message and its own lifetime — it never goes
 * through this slot and is untouched by the hide.
 */
internal const val TRANSIENT_MESSAGE_HIDE_MS = 3000L

/** One transient message: its text and the moment it was set (uptime ms). */
internal data class TransientMessage(val text: String, val setAtMs: Long)

/** Visible while fewer than [TRANSIENT_MESSAGE_HIDE_MS] have passed since it was set. */
internal fun transientMessageVisible(message: TransientMessage?, nowMs: Long): Boolean =
    message != null && nowMs - message.setAtMs < TRANSIENT_MESSAGE_HIDE_MS

/**
 * Whether the hide scheduled for [shown] should clear [current] now.
 * True only when the message still showing is the one the hide was
 * scheduled for AND its window has expired — a newer message (a
 * different text, or the same text set later) is never cleared by a
 * stale hide.
 */
internal fun shouldHideTransientMessage(
    current: TransientMessage?,
    shown: TransientMessage,
    nowMs: Long,
): Boolean = current == shown && nowMs - shown.setAtMs >= TRANSIENT_MESSAGE_HIDE_MS
