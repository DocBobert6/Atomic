package app.atomic

import java.io.File
import java.util.Properties

// Atomic — the per-game control-layout store (alpha.39, ported
// from Poing!'s three-tier resolution, simplified for a GBA-only
// app: one default layout, not one per handheld).
//
// One .properties file per game in filesDir/control-layouts/,
// named by the game's SHA-256 stem. The keys are one triple per
// control: `<id>.cx` / `<id>.cy` (fractions of the screen) /
// `<id>.size` (dp), plus `opacity` (0–100, default 100). The
// single default layout lives in the reserved file `default` in
// the same directory.
//
// Resolution: a game's own file wins; otherwise the default
// layout; otherwise ControlLayout.DEFAULT.
//
// Per-game sidecar overrides live in their own tiny files beside
// the layout file, deliberately NOT in the layout file so layout
// save/clear can't wipe them: `<base>.leftcontrol` ("dpad" /
// "stick"), `<base>.stickdeadzone` (int percent),
// `<base>.propsteering` ("on" / "off"). Null = follow global.
//
// Audit bug 9: Poing!'s clearOverride deleted only the layout
// file, leaving the sidecars behind — "forget this game's layout"
// left its stick/steering choice in place. Here clearOverride
// deletes the layout file AND all three sidecars.
//
// A missing file means the defaults. A value that does not parse
// (or is not finite) falls back to the default for that field
// only — a hand-edited file can never strand a control off
// screen, because every loaded control is clamped.
//
// Pure java.io — no Android APIs — so the whole store runs under
// plain JVM unit tests.
// SPDX-License-Identifier: GPL-3.0-or-later

class ControlLayoutStore(private val layoutsDir: File) {
    fun file(base: String): File = File(layoutsDir, "$base.properties")

    fun exists(base: String): Boolean = file(base).exists()

    /** The single default layout's base (GBA-only: one default, not one per handheld). */
    fun defaultBase(): String = DEFAULT_BASE

    /** The default layout, or the factory default when it was never customised. */
    fun loadDefault(): ControlLayout = load(defaultBase())

    fun saveDefault(layout: ControlLayout) = save(defaultBase(), layout)

    /** Forget the customised default: the factory default applies again. */
    fun clearDefault() {
        file(defaultBase()).delete()
    }

    fun hasDefault(): Boolean = exists(defaultBase())

    fun hasOverride(base: String): Boolean = exists(base)

    private fun leftControlFile(base: String): File = File(layoutsDir, "$base.leftcontrol")

    /** This game's left-control override, or null when it follows the global default. */
    fun leftControlOverride(base: String): LeftControl? {
        val f = leftControlFile(base)
        if (!f.exists()) return null
        val raw = try {
            f.readText().trim().lowercase()
        } catch (_: Exception) {
            return null
        }
        return when (raw) {
            "stick" -> LeftControl.STICK
            "dpad" -> LeftControl.DPAD
            else -> null
        }
    }

    /** Store (or clear, with null) this game's left-control override. */
    fun setLeftControlOverride(base: String, control: LeftControl?) {
        try {
            val f = leftControlFile(base)
            if (control == null) {
                f.delete()
            } else {
                f.parentFile?.mkdirs()
                f.writeText(control.name.lowercase())
            }
        } catch (_: Exception) {
            // A failed write leaves the previous choice in place.
        }
    }

    /** The left control in effect for a game: its own override when it has one, otherwise the customised default's override, otherwise the global value. */
    fun resolvedLeftControl(base: String, global: LeftControl): LeftControl =
        leftControlOverride(base) ?: leftControlOverride(DEFAULT_BASE) ?: global

    private fun stickDeadZoneFile(base: String): File = File(layoutsDir, "$base.stickdeadzone")

    /** This game's dead-zone override in percent, or null when it follows the global default. */
    fun stickDeadZoneOverridePct(base: String): Int? {
        val f = stickDeadZoneFile(base)
        if (!f.exists()) return null
        val raw = try {
            f.readText().trim().toIntOrNull()
        } catch (_: Exception) {
            return null
        } ?: return null
        return raw.takeIf { it in StickInput.DEAD_ZONE_MIN_PCT..StickInput.DEAD_ZONE_MAX_PCT }
    }

    /** Store (or clear, with null) this game's dead-zone override. An out-of-range value is ignored. */
    fun setStickDeadZoneOverridePct(base: String, pct: Int?) {
        if (pct != null && pct !in StickInput.DEAD_ZONE_MIN_PCT..StickInput.DEAD_ZONE_MAX_PCT) return
        try {
            val f = stickDeadZoneFile(base)
            if (pct == null) {
                f.delete()
            } else {
                f.parentFile?.mkdirs()
                f.writeText(pct.toString())
            }
        } catch (_: Exception) {
            // A failed write leaves the previous choice in place.
        }
    }

    /** The dead zone in effect for a game, in percent: the game's own override when it has one, otherwise the customised default's override, otherwise the global value. */
    fun resolvedStickDeadZonePct(base: String, globalPct: Int): Int =
        stickDeadZoneOverridePct(base) ?: stickDeadZoneOverridePct(DEFAULT_BASE) ?: globalPct

    private fun proportionalSteeringFile(base: String): File = File(layoutsDir, "$base.propsteering")

    /** This game's steering override, or null when it follows the global switch. */
    fun proportionalSteeringOverride(base: String): Boolean? {
        val f = proportionalSteeringFile(base)
        if (!f.exists()) return null
        val raw = try {
            f.readText().trim()
        } catch (_: Exception) {
            return null
        }
        return when (raw) {
            "on" -> true
            "off" -> false
            else -> null
        }
    }

    /** Store (or clear, with null) this game's steering override. */
    fun setProportionalSteeringOverride(base: String, enabled: Boolean?) {
        try {
            val f = proportionalSteeringFile(base)
            if (enabled == null) {
                f.delete()
            } else {
                f.parentFile?.mkdirs()
                f.writeText(if (enabled) "on" else "off")
            }
        } catch (_: Exception) {
            // A failed write leaves the previous choice in place.
        }
    }

    /** Proportional steering in effect for a game: the game's own override when it has one, otherwise the customised default's override, otherwise the global value. */
    fun resolvedProportionalSteering(base: String, global: Boolean): Boolean =
        proportionalSteeringOverride(base) ?: proportionalSteeringOverride(DEFAULT_BASE) ?: global

    /**
     * The effective default layout for the stored key: "factory"
     * (alpha.60) is the customised default file when one exists,
     * else the factory layout; a game SHA is that game's saved
     * layout, read from its file at call time — so a later edit
     * to the source game's layout flows through to every game
     * using it as the default instead of being shadowed by a
     * stale copy. A missing file degrades to the factory layout
     * ([load] returns ControlLayout.DEFAULT for it), so a deleted
     * game or a cleared layout needs no extra handling here.
     */
    fun loadEffectiveDefault(defaultKey: String): ControlLayout =
        if (defaultKey == ControlSettings.DEFAULT_LAYOUT_FACTORY) loadDefault() else load(defaultKey)

    /**
     * The resolution order: a game's own file wins; otherwise the
     * effective default for [defaultKey]; otherwise
     * ControlLayout.DEFAULT.
     */
    fun loadForGame(base: String, defaultKey: String): ControlLayout =
        if (exists(base)) load(base) else loadEffectiveDefault(defaultKey)

    /**
     * Forget a game's override: its default layout applies again —
     * AND its sidecar overrides go too (audit bug 9), so no
     * stick/steering choice survives a "forget this game".
     */
    fun clearOverride(base: String) {
        file(base).delete()
        leftControlFile(base).delete()
        stickDeadZoneFile(base).delete()
        proportionalSteeringFile(base).delete()
    }

    fun load(base: String): ControlLayout {
        val f = file(base)
        if (!f.exists()) return ControlLayout.DEFAULT
        val props = try {
            Properties().apply { f.inputStream().use { load(it) } }
        } catch (_: Exception) {
            return ControlLayout.DEFAULT
        }
        return readNew(props)
    }

    private fun readNew(props: Properties): ControlLayout {
        fun readControl(id: ControlId): OverlayControl {
            val def = ControlLayout.DEFAULT.control(id)
            val cx = props.getProperty("${id.key}.cx")?.toFloatOrNull()
                ?.takeIf { it.isFinite() } ?: def.cx
            val cy = props.getProperty("${id.key}.cy")?.toFloatOrNull()
                ?.takeIf { it.isFinite() } ?: def.cy
            val size = props.getProperty("${id.key}.size")?.toIntOrNull() ?: def.sizeDp
            return OverlayControl(id, cx, cy, size).clamped()
        }
        val opacity = props.getProperty("opacity")?.toIntOrNull()
            ?.coerceIn(ControlLayout.MIN_OPACITY, ControlLayout.MAX_OPACITY)
            ?: ControlLayout.DEFAULT_OPACITY
        return ControlLayout(
            controls = ControlId.entries.map { readControl(it) },
            opacity = opacity,
        )
    }

    fun save(base: String, layout: ControlLayout) {
        try {
            val props = Properties()
            for (spec in layout.controls) {
                props.setProperty("${spec.id.key}.cx", spec.cx.toString())
                props.setProperty("${spec.id.key}.cy", spec.cy.toString())
                props.setProperty("${spec.id.key}.size", spec.sizeDp.toString())
            }
            props.setProperty("opacity", layout.opacity.toString())
            file(base).parentFile?.mkdirs()
            file(base).outputStream().use {
                props.store(it, "Atomic control layout (fractions of the screen)")
            }
        } catch (_: Exception) {
            // A failed write leaves the previous file in place.
        }
    }

    companion object {
        const val DEFAULT_BASE = "default"
    }
}
