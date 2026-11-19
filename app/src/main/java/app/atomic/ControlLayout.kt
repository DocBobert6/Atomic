package app.atomic

// Atomic — overlay layout model (alpha.39, ported from Poing!'s
// fraction principle, not its file).
//
// Every control is one spec — its centre as a FRACTION of the
// full screen (so a layout survives rotation and screen sizes)
// plus its size in dp — and the controls can sit anywhere on
// screen, including over the game. The fractions are of the FULL
// screen, not the player area: Atomic's overlay is always on, but
// the fractions still keep positions stable across screen sizes,
// and the editor canvas is the full screen too, so what is edited
// is what is played.
//
// Atomic is GBA-only, so there is no per-handheld default tier
// and no popup chip: the tiers are per-game → the single default
// layout → the factory DEFAULT (see ControlLayoutStore).
//
// Pure Kotlin, no Android APIs, so the model is unit-tested on
// the JVM.
// SPDX-License-Identifier: GPL-3.0-or-later

enum class ControlId(val key: String) {
    DPAD("dpad"),
    A("a"),
    B("b"),
    L("l"),
    R("r"),
    START("start"),
    SELECT("select"),
    FF("ff"),
    SLOW("slow"),
    RW("rw"),
}

/** One control's place on screen: centre fraction + size in dp. */
data class OverlayControl(
    val id: ControlId,
    val cx: Float,
    val cy: Float,
    val sizeDp: Int,
) {
    /**
     * Keep the control on screen: a centre never closer than
     * 0.03 to any edge, so a control can sit over the game centre
     * but never slide off the screen; size in the 36–220dp range.
     * The editor passes tighter bounds derived from the display
     * cutout / navigation insets (audit bug 14), so a dragged
     * control cannot land under a cutout or gesture bar either.
     */
    fun clamped(
        minCx: Float = ControlLayout.MIN_FRACTION,
        maxCx: Float = ControlLayout.MAX_FRACTION,
        minCy: Float = ControlLayout.MIN_FRACTION,
        maxCy: Float = ControlLayout.MAX_FRACTION,
    ): OverlayControl = copy(
        cx = cx.coerceIn(minCx, maxCx),
        cy = cy.coerceIn(minCy, maxCy),
        sizeDp = sizeDp.coerceIn(ControlLayout.MIN_SIZE_DP, ControlLayout.MAX_SIZE_DP),
    )
}

data class ControlLayout(
    val controls: List<OverlayControl> = DEFAULT.controls,
    val opacity: Int = DEFAULT_OPACITY,
) {
    fun control(id: ControlId): OverlayControl =
        controls.firstOrNull { it.id == id }
            ?: DEFAULT.control(id)

    /**
     * The controls that render in play, given which utility
     * buttons are visible (audit bugs 6, 7): FF and slow motion
     * have SEPARATE visibility flags — Poing! gated both on one
     * toggle, so there was no way to show slow motion without
     * fast-forward. Hidden buttons render nowhere, including
     * the editor (see LayoutEditor).
     */
    fun visibleControls(ffVisible: Boolean, slowVisible: Boolean, rewindVisible: Boolean): List<OverlayControl> =
        controls.filter { spec ->
            when (spec.id) {
                ControlId.FF -> ffVisible
                ControlId.SLOW -> slowVisible
                ControlId.RW -> rewindVisible
                else -> true
            }
        }

    fun withControl(updated: OverlayControl): ControlLayout =
        copy(controls = controls.map { if (it.id == updated.id) updated else it })

    /**
     * Move one control to a new centre. Grouped (the default):
     * the whole cluster moves with it by the same delta — the
     * A/B pair, the L/R pair, the Start/Select pair, the D-pad
     * cross (a cluster of one), the FF / 0.5x / RW trio.
     * Separate: only that control moves. Every moved control is
     * clamped to the screen (or to [minFraction]/[maxFraction]
     * when the editor passes safe-area bounds).
     */
    fun moved(
        id: ControlId,
        cx: Float,
        cy: Float,
        grouped: Boolean,
        minCx: Float = MIN_FRACTION,
        maxCx: Float = MAX_FRACTION,
        minCy: Float = MIN_FRACTION,
        maxCy: Float = MAX_FRACTION,
    ): ControlLayout {
        val old = control(id)
        val dx = cx - old.cx
        val dy = cy - old.cy
        val cluster = if (grouped) clusterOf(id) else null
        return copy(
            controls = controls.map { spec ->
                when {
                    spec.id == id -> spec.copy(cx = cx, cy = cy).clamped(minCx, maxCx, minCy, maxCy)
                    cluster != null && clusterOf(spec.id) == cluster ->
                        spec.copy(cx = spec.cx + dx, cy = spec.cy + dy).clamped(minCx, maxCx, minCy, maxCy)
                    else -> spec
                }
            },
        )
    }

    /**
     * Resize one control, [SIZE_STEP_DP] at a time from the
     * editor stepper (audit bug 16: Poing!'s ±1 dp over a
     * 36–220 dp range was 36 taps to grow a stick). Grouped:
     * the whole cluster takes the new size. Separate: only
     * that control.
     */
    fun resized(id: ControlId, sizeDp: Int, grouped: Boolean): ControlLayout {
        val cluster = if (grouped) clusterOf(id) else null
        return copy(
            controls = controls.map { spec ->
                when {
                    spec.id == id -> spec.copy(sizeDp = sizeDp).clamped()
                    cluster != null && clusterOf(spec.id) == cluster ->
                        spec.copy(sizeDp = sizeDp).clamped()
                    else -> spec
                }
            },
        )
    }

    fun withOpacity(value: Int): ControlLayout =
        copy(opacity = value.coerceIn(MIN_OPACITY, MAX_OPACITY))

    /**
     * Racing mode's layout change (audit §6, a PROPOSAL, not a
     * measured value): the stick grows from its 144 dp factory
     * size to 160 dp. Turning racing off restores 144 dp, but
     * only when the stick is still at the racing size — a
     * hand-resized stick is left alone.
     */
    fun withRacingSize(): ControlLayout =
        withControl(control(ControlId.DPAD).copy(sizeDp = RACING_STICK_SIZE_DP))

    fun withoutRacingSize(): ControlLayout =
        if (control(ControlId.DPAD).sizeDp == RACING_STICK_SIZE_DP) {
            withControl(control(ControlId.DPAD).copy(sizeDp = FACTORY_STICK_SIZE_DP))
        } else {
            this
        }

    companion object {
        const val MIN_SIZE_DP = 36
        const val MAX_SIZE_DP = 220

        /** The editor's size-stepper step (audit bug 16): ±4 dp, not Poing!'s ±1 dp. */
        const val SIZE_STEP_DP = 4

        /** Mariner's clamp: a centre never closer than 0.03 to an edge. */
        const val MIN_FRACTION = 0.03f
        const val MAX_FRACTION = 0.97f

        /** Mariner's snap grid. */
        const val SNAP_GRID_DP = 8

        const val DEFAULT_OPACITY = 100
        const val MIN_OPACITY = 0
        const val MAX_OPACITY = 100

        /**
         * The reference canvas the defaults are measured on:
         * the Pixel 10a in landscape, 923x411dp. Poing!'s
         * factory positions, restyled — the spots are tuned
         * for this phone, so there is no reason to re-derive
         * them.
         */
        const val REFERENCE_WIDTH_DP = 923f
        const val REFERENCE_HEIGHT_DP = 411f

        /**
         * Racing mode's stick sizes (audit §6): 160 dp is a
         * PROPOSAL, not a measured value — inside the 36–220 dp
         * clamp, chosen so the stick has a wider neutral area
         * to steer in. 144 dp is the factory stick size.
         */
        const val RACING_STICK_SIZE_DP = 160
        const val FACTORY_STICK_SIZE_DP = 144

        /**
         * Racing mode's dead zone (audit §6): 30% is a PROPOSAL,
         * not a measured value — inside the 0–50% range on the
         * 5% step grid, and the dead-zone help text's own
         * reasoning (a bigger zone means a wider neutral area
         * in the middle of the stick, which is what steering
         * in a racing game wants).
         */
        const val RACING_DEAD_ZONE_PCT = 30

        /**
         * Which cluster a control belongs to: the D-pad cross,
         * the A/B pair, the L/R pair, the Start/Select pair,
         * and the FF / 0.5x / RW trio.
         */
        fun clusterOf(id: ControlId): String = when (id) {
            ControlId.DPAD -> "dpad"
            ControlId.A, ControlId.B -> "ab"
            ControlId.L, ControlId.R -> "lr"
            ControlId.START, ControlId.SELECT -> "startselect"
            ControlId.FF, ControlId.SLOW, ControlId.RW -> "ffrw"
        }

        /** Snap a centre point (in dp on the editor canvas) to the grid when snapping is on. */
        fun snap(dp: Float, on: Boolean): Float =
            if (on) {
                (dp / SNAP_GRID_DP).let { Math.round(it) * SNAP_GRID_DP.toFloat() }
            } else {
                dp
            }

        /**
         * Safe-area fraction bounds (audit bug 14): an inset in
         * dp on a canvas in dp becomes a fraction bound, never
         * tighter than the 0.03 screen clamp. Returns
         * (minFraction, maxFraction) for one axis.
         */
        fun safeFractionBounds(insetDp: Float, canvasDp: Float): Pair<Float, Float> {
            if (canvasDp <= 0f) return MIN_FRACTION to MAX_FRACTION
            val inset = (insetDp / canvasDp).coerceIn(0f, 0.5f)
            return maxOf(MIN_FRACTION, inset) to minOf(MAX_FRACTION, 1f - inset)
        }

        /**
         * The defaults, as fractions: Poing!'s factory spots on
         * the reference canvas — D-pad centred in the left flank
         * (box 144dp, 16dp in), A/B centred in the right flank
         * (64dp circles, 12dp apart, 16dp in), L/R shoulder pills
         * at the top corners (96x48dp, 16dp in, 60dp down), Start/
         * Select pills side by side at the bottom centre (64x32dp,
         * 16dp up), and the FF / 0.5x / RW trio as 48dp circles in
         * the bottom-right corner (16dp in, 16dp up, 12dp apart).
         * Listed in ControlId order — the store loads in that
         * order, and list equality is order-sensitive, so a
         * save/load round-trip depends on it.
         */
        val DEFAULT: ControlLayout = run {
            fun spec(id: ControlId, centreXDp: Float, centreYDp: Float, sizeDp: Int) =
                OverlayControl(
                    id = id,
                    cx = centreXDp / REFERENCE_WIDTH_DP,
                    cy = centreYDp / REFERENCE_HEIGHT_DP,
                    sizeDp = sizeDp,
                )
            ControlLayout(
                controls = listOf(
                    spec(ControlId.DPAD, 16f + 72f, 411f / 2f, 144),
                    spec(ControlId.A, 923f - 16f - 32f, 411f / 2f, 64),
                    spec(ControlId.B, 923f - 16f - 140f + 32f, 411f / 2f, 64),
                    spec(ControlId.L, 16f + 48f, 60f + 24f, 96),
                    spec(ControlId.R, 923f - 16f - 48f, 60f + 24f, 96),
                    spec(ControlId.START, (923f - 140f) / 2f + 32f, 411f - 16f - 16f, 64),
                    spec(ControlId.SELECT, (923f - 140f) / 2f + 32f + 76f, 411f - 16f - 16f, 64),
                    spec(ControlId.FF, 923f - 16f - 24f, 411f - 16f - 24f, 48),
                    spec(ControlId.SLOW, 923f - 16f - 24f - 60f, 411f - 16f - 24f, 48),
                    spec(ControlId.RW, 923f - 16f - 24f - 120f, 411f - 16f - 24f, 48),
                ),
            )
        }
    }
}

/**
 * What the editor's Done does with the draft (alpha.39): a draft
 * that lands exactly on the default layout clears the per-game
 * override instead of saving a stale copy — so a later edit of
 * the default flows through instead of being shadowed. Pure, so
 * the rule pins in the tests.
 */
internal enum class LayoutCommit { SAVE, CLEAR }

internal fun layoutCommitFor(draft: ControlLayout, default: ControlLayout): LayoutCommit =
    if (draft == default) LayoutCommit.CLEAR else LayoutCommit.SAVE
