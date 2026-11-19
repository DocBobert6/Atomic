package app.atomic

// Alpha.51 — multi-slot save states + auto-state (Phase 5,
// features-audit item 1, Robert 2026-11-19: "Go ahead").
//
// The storage layer already supported slots 0..3
// (PlayerSession.saveState/loadState, Store.stateFile) — the UI
// only ever used slot 0. This file is the slot model the picker
// UI and the messages share: the manual slots, presented as
// Slots 1–4, and the one auto state, which lives in its own file
// ($sha-auto.state) and never collides with a manual slot.
// Pure Kotlin, no Android APIs, so the model is host-testable.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The manual slots. Presented to Robert as Slots 1–4. */
const val MANUAL_SLOT_COUNT = 4

/** Which picker the pause menu is showing, if any. */
enum class SlotPickerMode {
    SAVE,
    LOAD,
}

/** The display number of a manual slot: slot 0 is "Slot 1". */
fun slotDisplayNumber(slot: Int): Int {
    require(slot in 0 until MANUAL_SLOT_COUNT) { "slot out of range: $slot" }
    return slot + 1
}

/** The label of a manual slot: "Slot 1" .. "Slot 4". */
fun slotLabel(slot: Int): String = "Slot ${slotDisplayNumber(slot)}"

/**
 * The detail line under a slot's label in the picker: the saved
 * time when the slot is filled ("19 Nov 10:32", formatted by the
 * caller), "Empty" when it is not. The picker shows the time so
 * the four slots are distinguishable by when each was saved.
 */
fun slotDetail(filled: Boolean, savedAtText: String?): String =
    if (filled) savedAtText ?: "" else "Empty"

/** A manual slot is loadable exactly when it holds a state. */
fun isSlotLoadable(filled: Boolean): Boolean = filled

/** The auto state's label in the Load picker. */
fun autoPickerLabel(savedAtText: String?): String =
    if (savedAtText.isNullOrEmpty()) "Auto — last exit" else "Auto — last exit · $savedAtText"

/**
 * The Auto entry appears in the Load picker exactly when an auto
 * file exists. There is nothing to load otherwise, and the entry's
 * absence is the honest signal — no disabled row pretending
 * otherwise.
 */
fun showAutoEntry(hasAutoState: Boolean): Boolean = hasAutoState
