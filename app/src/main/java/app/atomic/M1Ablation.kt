package app.atomic

// Atomic — M1 per-pass measurement (THERMAL-PLAN.md section 2).
//
// Dev-menu-only ablation toggles: one per pass-group of the
// layer chain (layer ScaleFX, composite, each of the six hybrid
// passes, RCAS, dither inversion, debanding). A toggle skips
// its group's draw calls for the next capture, so the capture's
// gl_draw delta is that group's cost. The picture WILL be wrong
// while a toggle is on — that is the measurement, not a bug —
// and every toggle defaults off, so normal play is unchanged.
// Nothing here is a setting: the toggles live only in memory,
// are never persisted, and never appear in main Settings.
//
// The GL thread reads [isSkipped] once per group per frame; the
// benchmark harness snapshots [skippedKeys] at capture start,
// so a toggle flipped mid-capture cannot mislabel the result.
// Pure Kotlin, no Android classes, so the group table and the
// timer-query check are unit-testable on the JVM.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One M1 pass-group: its export key and its dev-menu label. */
enum class M1Group(val key: String, val label: String) {
    LAYER_SCALEX("layer-scalefx", "Layer ScaleFX"),
    COMPOSITE("composite", "Composite"),
    XBR_PASS0("xbr-lv2-pass0", "xBR pass 0"),
    XBR_PASS1("xbr-lv2-pass1", "xBR pass 1"),
    BSPLINE_X("b-spline-x", "B-spline X"),
    BSPLINE_Y("b-spline-y", "B-spline Y"),
    JINC2_BILATERAL("jinc2-bilateral", "JINC2 bilateral"),
    DEBLUR("deblur-fast", "Deblur"),
    RCAS("rcas", "RCAS"),
    DITHER("dither", "Dither inversion"),
    DEBAND("deband", "Debanding"),
}

/** The GLES extension whose presence decides whether a later GPU-time split is possible. */
const val TIMER_QUERY_EXTENSION = "GL_EXT_disjoint_timer_query"

/**
 * True when the device's extension list names the disjoint
 * timer query extension. Pure, so the exact name is pinned
 * by a test — a near-miss spelling must not count.
 */
fun timerQueryExtensionAvailable(extensions: Collection<String>): Boolean =
    TIMER_QUERY_EXTENSION in extensions

object M1Ablation {
    /**
     * The groups currently skipped. Read-only from outside —
     * set it with [setSkipped] / [clearAll]. One volatile
     * write per toggle change; the GL thread reads the
     * reference, never a lock.
     */
    val skipped: Set<M1Group>
        get() = skippedBacking

    @Volatile
    private var skippedBacking: Set<M1Group> = emptySet()

    /** True when [group]'s draw calls are skipped. */
    fun isSkipped(group: M1Group): Boolean = group in skippedBacking

    /** Skips [group] when [skip] is true, un-skips it otherwise. */
    fun setSkipped(group: M1Group, skip: Boolean) {
        skippedBacking = if (skip) skippedBacking + group else skippedBacking - group
    }

    /** The skipped groups' export keys, in group order. */
    fun skippedKeys(): List<String> =
        M1Group.entries.filter { it in skippedBacking }.map { it.key }

    /** Un-skips every group. */
    fun clearAll() {
        skippedBacking = emptySet()
    }
}
