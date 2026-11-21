package app.atomic

import java.io.File
import java.security.MessageDigest

// Atomic — file-based store.
//
// Everything Atomic keeps lives under the app's own files directory:
//   games/    imported ROM copies (never pointers to the user's files)
//   presets/  one small JSON file per game, keyed by the ROM's SHA-256
//   states/   save states, one file per game and slot
//   saves/    battery saves (.sav) and RTC data (.rtc)
//
// The preset JSON is written and read by hand (no serialisation
// library) so the preset logic stays plain Kotlin with no Android
// dependency, which keeps it unit-testable on the JVM.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Per-game display preset. Null fields mean "use the global default".
 *
 *  Alpha.58 lock-in: the display fields (upscaler,
 *  colorCorrection, deDither, layersEnabled,
 *  temporalStabilisationEnabled, ditherInversionEnabled,
 *  debandingEnabled) are INERT — [PresetStore.resolve] returns the
 *  locked constants regardless of what a preset file carries. The
 *  fields are still parsed and written so old files keep parsing;
 *  they never feed the picture. Only tileDedupEnabled still
 *  resolves preset → global, and mp2kHookAddress / mp2kHleEnabled /
 *  sourceName are untouched (they are not display fields). */
data class GamePreset(
    val upscaler: String? = null,
    val colorCorrection: Float? = null,
    val deDither: Boolean? = null,
    /**
     * Per-layer framebuffers (Phase 2.1): composite the BG/OBJ layers
     * on the GPU at display resolution instead of upscaling the
     * composited frame. Null = use the global default (off).
     */
    val layersEnabled: Boolean? = null,
    /**
     * Tile dedup (Phase 2.2): upscale each unique 8x8 tile once and
     * reuse it everywhere, instead of MMPX-upscaling whole layers.
     * Null = use the global default (off). Inert when layers are off.
     */
    val tileDedupEnabled: Boolean? = null,
    /**
     * Temporal stabilisation (Phase 3, 5.5): reuse the previous
     * frame's upscaled layer when nothing on it changed (motion
     * field + plane hash + producer stability), instead of
     * re-upscaling it every frame. Null = use the global default
     * (on). Inert when layers are off: the picture is
     * pixel-identical either way.
     */
    val temporalStabilisationEnabled: Boolean? = null,
    /**
     * Dither inversion (Phase 3, 5.2): replace checkerboard dither
     * on background layers with the exact intended colour (the
     * linear-light average of the two dither colours), instead of
     * upscaling the checker. Null = use the global default (on).
     * Inert when layers are off.
     */
    val ditherInversionEnabled: Boolean? = null,
    /**
     * Debanding (Phase 3, gated): smooth the visible steps in large
     * gradients (skies, fades) that come from only 32 levels per
     * channel — detected in palette space, applied only to true
     * gradients, never blindly. Null = use the global default (on).
     * Inert when layers are off.
     */
    val debandingEnabled: Boolean? = null,
    /**
     * MP2K HLE (alpha.55): the r15 hook address of the game's
     * SoundMainRAM, found by the CRC scan at import. Null = the
     * engine was not detected (or the game predates the scan) —
     * no tile mark, no switch. Set once at import, never
     * re-scanned; a re-import recomputes it from the same bytes.
     */
    val mp2kHookAddress: Long? = null,
    /**
     * MP2K HLE (alpha.55): the per-game switch. Null/absent = OFF
     * — the HLE is opt-in per game, and the switch exists only
     * when mp2kHookAddress is set.
     */
    val mp2kHleEnabled: Boolean? = null,
    /**
     * Cover art (alpha.56): the original filename at import
     * ("Golden Sun (USA, Europe).gba"), preserved so the matcher
     * can try the full filename stem first. "" = the game predates
     * this build (or was imported without a name) — it keeps
     * header-only matching until re-imported. Set once at import,
     * never re-scanned; a re-import refreshes it from the same
     * filename. Stored in the preset, like mp2kHookAddress.
     */
    val sourceName: String = "",
    /**
     * Cover art (alpha.60): the .gba entry's name inside the zip
     * ("Nicktoons Unite! (USA).gba"), preserved so the matcher
     * can try it as a second stem when the zip itself is named
     * after the set. "" = not a zip, or the game predates this
     * build — the outer stem is tried on its own until
     * re-imported. Set once at import, like sourceName.
     */
    val innerName: String = "",
    /**
     * Tile redesign (alpha.64): the user's own name for the game,
     * set from the tile hold menu's Rename. "" = no rename — the
     * tile shows the cover-art title, the filename stem, or the
     * header title instead (see resolveDisplayName). Survives
     * re-import (import keeps the preset); an empty save clears
     * it. Stored in the preset, like sourceName.
     */
    val customName: String = "",
)

/**
 * Alpha.58 — graphics + sound lock-in: the locked picture, defined
 * ONCE. Every locked value is the value alpha.57 already shipped as
 * its default, so a fresh install's picture is identical — the
 * lock-in removes the CHOICE, not the picture. Every reader uses
 * these constants: [PresetStore.resolve], [GlobalDisplayDefaults]'s
 * own defaults, and [SettingsStore]'s locked getters (Settings.kt).
 * Stored non-default values (a user who picked MMPX, or turned
 * layers off) are left in SharedPreferences / preset files,
 * ignored — that IS the lock-in, decided. The per-game preset's
 * display fields are still parsed and written (old files still
 * parse); the reader never feeds the picture for the locked fields.
 * Dedup is NOT locked (kept toggle, default OFF) and still resolves
 * preset → global.
 */
object LockedDisplay {
    const val UPSCALER: String = PresetStore.UPSCALER_SCALFX
    const val COLOR_CORRECTION: Float = 0.5f
    const val DE_DITHER: Boolean = true
    const val LAYERS_ENABLED: Boolean = true
    const val TEMPORAL_STABILISATION_ENABLED: Boolean = true
    const val DITHER_INVERSION_ENABLED: Boolean = true
    const val DEBANDING_ENABLED: Boolean = true
}

/** Global display defaults, as stored by Settings. */
data class GlobalDisplayDefaults(
    val upscaler: String = LockedDisplay.UPSCALER,
    val colorCorrection: Float = LockedDisplay.COLOR_CORRECTION,
    val deDither: Boolean = LockedDisplay.DE_DITHER,
    /** Render resolution setting (auto / 1080p / 4k); see PresetStore. */
    val renderResolution: String = PresetStore.RESOLUTION_AUTO,
    /** Per-layer framebuffers (Phase 2.1). Default ON (alpha.35,
     *  locked alpha.58): the layer chain is the default picture.
     *  NOTE: this data-class default said OFF until alpha.58 while
     *  the shipped default was ON — the lock fixes it, or the
     *  renderer's initial preset (before GameScreen's LaunchedEffect
     *  overwrites it) would briefly carry the Phase 1 chain. */
    val layersEnabled: Boolean = LockedDisplay.LAYERS_ENABLED,
    /** Tile dedup (Phase 2.2). Default ON (alpha.61: the
     *  fill-cap fix proved it safe; the flip was approved after
     *  the alpha.59 device gate passed with dedup on). Inert when
     *  layers are off: the picture is pixel-identical to the layer
     *  path either way. NOT locked (alpha.58): the toggle stays. */
    val tileDedupEnabled: Boolean = true,
    /** Temporal stabilisation (Phase 3, 5.5). Default ON (decided
     *  2026-11-18: the host proof passed with zero misfires, and
     *  ON changes no pixel, only GPU work). Inert when layers are
     *  off. Locked ON (alpha.58). */
    val temporalStabilisationEnabled: Boolean = LockedDisplay.TEMPORAL_STABILISATION_ENABLED,
    /** Dither inversion (Phase 3, 5.2). Default ON (decided
     *  2026-11-18: the host proof passed every row — gradients
     *  invert, chessboard/brick/text do not, and no real-dump layer
     *  inverts over 5%). Inert when layers are off.
     *  Locked ON (alpha.58). */
    val ditherInversionEnabled: Boolean = LockedDisplay.DITHER_INVERSION_ENABLED,
    /** Debanding (Phase 3, gated). Default ON (decided 2026-11-18:
     *  the host proof passed every row — skies fire, cel/brick/text/
     *  cylinder do not, the chain fix is measured, and the verdicts
     *  are warp-identical under gamma 0.9/1.1). Inert when layers
     *  are off. Locked ON (alpha.58). */
    val debandingEnabled: Boolean = LockedDisplay.DEBANDING_ENABLED,
)

object PresetStore {
    const val UPSCALER_SCALFX = "scalefx"
    const val UPSCALER_MMPX = "mmpx"
    const val UPSCALER_XBRZ = "xbrz"
    val UPSCALERS = listOf(UPSCALER_SCALFX, UPSCALER_MMPX, UPSCALER_XBRZ)

    /**
     * Render resolution settings (alpha.7, Robert's choice: a Settings
     * choice, not a toggle). Auto follows the display (the plan's
     * rule: 4K on a 4K display, the phone's panel on the phone);
     * 1080p locks the 6.75x internal path; 4K forces the 13.5x
     * internal render, downsampled to the panel on a 1080p display
     * (supersampling). The setting is global only in this build: a
     * per-game preset does not override it. See resolveTargetHeight()
     * in DisplayRenderer.kt for how a setting becomes a target height.
     */
    const val RESOLUTION_AUTO = "auto"
    const val RESOLUTION_1080P = "1080p"
    const val RESOLUTION_4K = "4k"
    val RESOLUTIONS = listOf(RESOLUTION_AUTO, RESOLUTION_1080P, RESOLUTION_4K)

    fun defaultPreset(): GamePreset = GamePreset()

    /** Resolves a per-game preset against the global defaults.
     *
     *  Alpha.58 lock-in: the LOCKED fields (upscaler,
     *  colorCorrection, deDither, layersEnabled,
     *  temporalStabilisationEnabled, ditherInversionEnabled,
     *  debandingEnabled) resolve to [LockedDisplay] regardless of
     *  the stored preset AND regardless of the passed defaults —
     *  a preset carrying `layersEnabled=false` or `upscaler=mmpx`
     *  still resolves to the locked values. The preset fields are
     *  still parsed and written (old files still parse); the
     *  reader never feeds the picture. Dedup still resolves
     *  preset → global, and renderResolution is global-only, as
     *  before. */
    fun resolve(preset: GamePreset, defaults: GlobalDisplayDefaults): ResolvedPreset =
        ResolvedPreset(
            upscaler = LockedDisplay.UPSCALER,
            colorCorrection = LockedDisplay.COLOR_CORRECTION,
            deDither = LockedDisplay.DE_DITHER,
            renderResolution = defaults.renderResolution
                .takeIf { it in RESOLUTIONS } ?: RESOLUTION_AUTO,
            layersEnabled = LockedDisplay.LAYERS_ENABLED,
            tileDedupEnabled = preset.tileDedupEnabled ?: defaults.tileDedupEnabled,
            temporalStabilisationEnabled = LockedDisplay.TEMPORAL_STABILISATION_ENABLED,
            ditherInversionEnabled = LockedDisplay.DITHER_INVERSION_ENABLED,
            debandingEnabled = LockedDisplay.DEBANDING_ENABLED,
        )

    data class ResolvedPreset(
        val upscaler: String = LockedDisplay.UPSCALER,
        val colorCorrection: Float = LockedDisplay.COLOR_CORRECTION,
        val deDither: Boolean = LockedDisplay.DE_DITHER,
        val renderResolution: String = RESOLUTION_AUTO,
        val layersEnabled: Boolean = LockedDisplay.LAYERS_ENABLED,
        val tileDedupEnabled: Boolean = true,
        val temporalStabilisationEnabled: Boolean = LockedDisplay.TEMPORAL_STABILISATION_ENABLED,
        val ditherInversionEnabled: Boolean = LockedDisplay.DITHER_INVERSION_ENABLED,
        val debandingEnabled: Boolean = LockedDisplay.DEBANDING_ENABLED,
    )

    /** Minimal JSON writer for the known keys. */
    fun toJson(preset: GamePreset): String {
        val parts = mutableListOf<String>()
        preset.upscaler?.let { parts += "\"upscaler\":${jsonString(it)}" }
        preset.colorCorrection?.let { parts += "\"colorCorrection\":$it" }
        preset.deDither?.let { parts += "\"deDither\":$it" }
        preset.layersEnabled?.let { parts += "\"layersEnabled\":$it" }
        preset.tileDedupEnabled?.let { parts += "\"tileDedupEnabled\":$it" }
        preset.temporalStabilisationEnabled?.let { parts += "\"temporalStabilisationEnabled\":$it" }
        preset.ditherInversionEnabled?.let { parts += "\"ditherInversionEnabled\":$it" }
        preset.debandingEnabled?.let { parts += "\"debandingEnabled\":$it" }
        preset.mp2kHookAddress?.let { parts += "\"mp2kHookAddress\":$it" }
        preset.mp2kHleEnabled?.let { parts += "\"mp2kHleEnabled\":$it" }
        if (preset.sourceName.isNotEmpty()) parts += "\"sourceName\":${jsonString(preset.sourceName)}"
        if (preset.innerName.isNotEmpty()) parts += "\"innerName\":${jsonString(preset.innerName)}"
        if (preset.customName.isNotEmpty()) parts += "\"customName\":${jsonString(preset.customName)}"
        return "{${parts.joinToString(",")}}"
    }

    /** Minimal JSON reader for the known keys. Unknown keys are
     *  ignored; malformed values fall back to null (global default). */
    fun fromJson(json: String): GamePreset {
        val upscaler = stringValue(json, "upscaler")
        val colorCorrection = numberValue(json, "colorCorrection")?.toFloatOrNull()
        val deDither = booleanValue(json, "deDither")
        val layersEnabled = booleanValue(json, "layersEnabled")
        val tileDedupEnabled = booleanValue(json, "tileDedupEnabled")
        val temporalStabilisationEnabled = booleanValue(json, "temporalStabilisationEnabled")
        val ditherInversionEnabled = booleanValue(json, "ditherInversionEnabled")
        val debandingEnabled = booleanValue(json, "debandingEnabled")
        val mp2kHookAddress = numberValue(json, "mp2kHookAddress")?.toLongOrNull()
        val mp2kHleEnabled = booleanValue(json, "mp2kHleEnabled")
        val sourceName = stringValue(json, "sourceName") ?: ""
        val innerName = stringValue(json, "innerName") ?: ""
        val customName = stringValue(json, "customName") ?: ""
        return GamePreset(
            upscaler, colorCorrection, deDither, layersEnabled,
            tileDedupEnabled, temporalStabilisationEnabled,
            ditherInversionEnabled, debandingEnabled,
            mp2kHookAddress, mp2kHleEnabled, sourceName, innerName,
            customName,
        )
    }

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun stringValue(json: String, key: String): String? {
        val match = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)
            ?: return null
        return match.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\")
    }

    private fun numberValue(json: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)").find(json)?.groupValues?.get(1)

    private fun booleanValue(json: String, key: String): Boolean? =
        Regex("\"$key\"\\s*:\\s*(true|false)").find(json)?.groupValues?.get(1)?.toBoolean()
}

/**
 * SHA-256 hex of a byte array; the stable per-game identity.
 * Same digest as [AtomicStore.sha256] on a file holding the same
 * bytes, so an import can name its copy by hash before writing it.
 */
fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes)
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Writes [bytes] to [file] atomically (audit S8/F9): to a temp file
 * in the same directory, then renamed over the target. A crash or
 * failure mid-write leaves the old file intact (or no file at all),
 * never a truncated live file, and the temp file is deleted. The
 * temp file lives in the same directory precisely so the rename
 * never crosses filesystems (rename(2) is atomic within one).
 * Returns false, never throws, when the write or the rename fails.
 */
fun writeFileAtomically(file: File, bytes: ByteArray): Boolean {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, "${file.name}.tmp")
    return try {
        tmp.writeBytes(bytes)
        if (tmp.renameTo(file)) {
            true
        } else {
            tmp.delete()
            false
        }
    } catch (e: Exception) {
        tmp.delete()
        false
    }
}

/** Text form of [writeFileAtomically]. */
fun writeTextAtomically(file: File, text: String): Boolean =
    writeFileAtomically(file, text.toByteArray(Charsets.UTF_8))

/**
 * Tile redesign (alpha.64): the blurred-wash file for a game,
 * under the app's files root. One shared path for the store and
 * the cover repository, so a wash deleted in one place is gone
 * in the other — the two must never disagree about where it lives.
 */
fun coverBlurFile(root: File, sha: String): File =
    File(File(root, "cover-blurs"), "$sha.png")

/**
 * File access for games, presets, states, and saves, rooted at the
 * app's files directory. Plain java.io.File throughout: no Android
 * classes, so this is unit-testable on the JVM with a temp directory.
 */
class AtomicStore(private val root: File) {
    val gamesDir: File get() = File(root, "games")
    val presetsDir: File get() = File(root, "presets")
    val statesDir: File get() = File(root, "states")
    val savesDir: File get() = File(root, "saves")

    /** Cover art (alpha.56): fetched box art, one PNG per game, keyed by SHA. */
    val coversDir: File get() = File(root, "covers")

    /** Cover art (alpha.56): the user's own covers, never read or written by the fetch pipeline. */
    val customCoversDir: File get() = File(root, "custom-covers")

    /** The fetched cover file for a game, whether it exists or not. */
    fun coverFile(sha: String): File = File(coversDir, "$sha.png")

    /** The custom cover file for a game, whether it exists or not. */
    fun customCoverFile(sha: String): File = File(customCoversDir, "$sha.png")

    /** Tile redesign (alpha.64): the blurred wash behind a tile's
     *  box art, one PNG per game, keyed by SHA. Generated once
     *  from the cover (fetched or custom) and cached — never
     *  per frame. Deleted when the cover is replaced or the game
     *  is removed, so a stale wash can never outlive its art. */
    val coverBlursDir: File get() = File(root, "cover-blurs")

    /** The blurred-wash file for a game, whether it exists or not. */
    fun blurFile(sha: String): File = coverBlurFile(root, sha)

    fun ensureDirs() {
        gamesDir.mkdirs()
        presetsDir.mkdirs()
        statesDir.mkdirs()
        savesDir.mkdirs()
    }

    /** SHA-256 hex of a file's bytes; the stable per-game identity. */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** SHA-256 hex of a byte array; same digest as [sha256] on a
     *  file holding the same bytes. */
    fun sha256(bytes: ByteArray): String = sha256Hex(bytes)

    fun presetFile(sha: String): File = File(presetsDir, "$sha.json")

    fun loadPreset(sha: String): GamePreset {
        val file = presetFile(sha)
        if (!file.exists()) return PresetStore.defaultPreset()
        return runCatching { PresetStore.fromJson(file.readText()) }
            .getOrDefault(PresetStore.defaultPreset())
    }

    fun savePreset(sha: String, preset: GamePreset): Boolean {
        presetsDir.mkdirs()
        return writeTextAtomically(presetFile(sha), PresetStore.toJson(preset))
    }

    fun stateFile(sha: String, slot: Int): File = File(statesDir, "$sha-slot$slot.state")

    /**
     * Writes a state atomically (audit S8/F9): a crash mid-write
     * leaves the previous state intact instead of a truncated slot.
     * Returns false when the write fails; the caller reports it.
     */
    fun saveStateFile(sha: String, slot: Int, data: ByteArray): Boolean {
        statesDir.mkdirs()
        return writeFileAtomically(stateFile(sha, slot), data)
    }

    fun loadStateFile(sha: String, slot: Int): ByteArray? =
        stateFile(sha, slot).takeIf { it.exists() }?.readBytes()

    fun hasState(sha: String, slot: Int): Boolean = stateFile(sha, slot).exists()

    /**
     * The auto state (alpha.51): one dedicated file per game,
     * separate from the manual slots — `$sha-auto.state` can never
     * collide with a `$sha-slotN.state` name, so an auto write can
     * neither overwrite a manual slot nor be overwritten by one.
     * Written on clean exit and on backgrounding; loaded from the
     * Load picker, never automatically.
     */
    fun autoStateFile(sha: String): File = File(statesDir, "$sha-auto.state")

    /** Writes the auto state atomically (same S8/F9 shape as a manual slot). */
    fun saveAutoStateFile(sha: String, data: ByteArray): Boolean {
        statesDir.mkdirs()
        return writeFileAtomically(autoStateFile(sha), data)
    }

    fun loadAutoStateFile(sha: String): ByteArray? =
        autoStateFile(sha).takeIf { it.exists() }?.readBytes()

    fun hasAutoState(sha: String): Boolean = autoStateFile(sha).exists()

    /**
     * Last-modified time of a manual slot's file, or null when the
     * slot is empty — the picker shows it so the four slots are
     * distinguishable by when each was saved.
     */
    fun stateLastModifiedMs(sha: String, slot: Int): Long? =
        stateFile(sha, slot).takeIf { it.exists() }?.lastModified()

    /** Last-modified time of the auto file, or null when there is none. */
    fun autoStateLastModifiedMs(sha: String): Long? =
        autoStateFile(sha).takeIf { it.exists() }?.lastModified()

    fun clearStates(): Boolean = statesDir.listFiles()?.all { it.delete() } ?: true

    fun saveRamFile(sha: String): File = File(savesDir, "$sha.sav")

    fun rtcFile(sha: String): File = File(savesDir, "$sha.rtc")

    /** Total size of the games directory, in bytes. */
    fun gamesDirSizeBytes(): Long =
        gamesDir.listFiles()?.sumOf { it.length() } ?: 0L
}
