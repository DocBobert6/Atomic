package app.atomic

import androidx.compose.runtime.Stable

// Atomic — the currently held inputs, as one mutable mask
// (alpha.39, ported from Poing!). Held in `remember` (not Compose
// state — the mask itself never needs a recomposition) and shared
// by the touch controls and the session. The pointer-input
// callbacks read the mask at call time, so they never go stale.
// SPDX-License-Identifier: GPL-3.0-or-later

@Stable
class HeldInput {
    @Volatile
    var mask: Int = 0
        private set

    fun setBit(bit: Int, held: Boolean): Int {
        mask = if (held) mask or bit else mask and bit.inv()
        return mask
    }

    fun setDirections(dirMask: Int): Int {
        val dirBits = GbaInput.UP or GbaInput.DOWN or GbaInput.LEFT or GbaInput.RIGHT
        mask = (mask and dirBits.inv()) or dirMask
        return mask
    }

    /** Clear every held input (pause / quit). Returns the new mask (0). */
    fun clear(): Int {
        mask = 0
        return mask
    }
}
