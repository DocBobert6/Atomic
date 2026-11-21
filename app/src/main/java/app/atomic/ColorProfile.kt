package app.atomic

// Alpha.61 — colour profile: the core's colour correction, wired on
// for real at last.
//
// The finding (2026-11-21): colour correction was NEVER enabled at
// runtime in any shipped build. bridge.cpp seeds mgba_color_correction
// OFF, and no code anywhere ever called nativeSetOption for it — the
// only two callers were the low-pass calls. The "50%" in Settings was
// a label only; the picture Robert judged and approved is raw,
// uncorrected GBA colour, and the 2019 LUT never ran on a device.
// Alpha.61 wires it on (PlayerSession.applyColorCorrection, next to
// applyLowPassFilter) and adds the profile choice: Off keeps today's
// picture exactly; 2019 is the core's original curve; 2026 is the
// April 2026 Pokefan531 Gen 3 re-scan. Default Off, so nothing
// changes on update; flipping applies live while a game runs.
//
// The LUT math below is a faithful port of the fork's
// _initColorCorrection (libretro.c): gamma expansion, the matrix,
// gamma compression, 5-bit rounding — same types at every step
// (double pow, float matrix), so the spot checks pin the shipped
// C code. The profile key is a bridge-seeded GET_VARIABLE key, NOT
// a core option: libretro_core_options.h declares exactly 17
// mgba_* options and CI fails on 18.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The colour-correction profile: Off, the 2019 curve, or the
 *  April 2026 re-scan. Stored as "off" / "2019" / "2026". */
enum class ColourProfile(val stored: String, val label: String) {
    OFF("off", "Off"),
    GBA_2019("2019", "2019"),
    GBA_2026("2026", "2026 re-scan");

    companion object {
        fun fromStored(stored: String?): ColourProfile =
            entries.firstOrNull { it.stored == stored } ?: OFF
    }
}

/** Core option key for the correction switch (a declared option). */
const val COLOUR_CORRECTION_OPTION_KEY = "mgba_color_correction"

/** Profile key (bridge-seeded only — NOT a declared core option). */
const val COLOUR_PROFILE_OPTION_KEY = "mgba_gb_color_profile"

/** Default profile: Off — today's picture, unchanged on update. */
val DEFAULT_COLOUR_PROFILE: ColourProfile = ColourProfile.OFF

/** The mgba_color_correction value for a profile: OFF, or GBA. */
fun colourCorrectionOptionValue(profile: ColourProfile): String =
    if (profile == ColourProfile.OFF) "OFF" else "GBA"

/** The mgba_gb_color_profile value: "2019" unless 2026 is picked. */
fun colourProfileOptionValue(profile: ColourProfile): String =
    if (profile == ColourProfile.GBA_2026) "2026" else "2019"

// --- LUT math (faithful port of the fork's _initColorCorrection) ---

/** Target/display gamma, and the 5-bit channel max. */
private const val TARGET_GAMMA = 2.2f
private const val RGB_MAX = 31.0f

/** One constant set: luminance, the matrix (rows R/G/B as the
 *  fork's ccR/ccGR/ccBR, ccRG/ccG/ccBG, ccRB/ccGB/ccB), and the
 *  gamma adjustment added to the 2.2 target. */
private data class ColourConstants(
    val lum: Float,
    val r: Float,
    val g: Float,
    val b: Float,
    val rg: Float,
    val rb: Float,
    val gr: Float,
    val gb: Float,
    val br: Float,
    val bg: Float,
    val gammaAdj: Float,
)

/** 2019 constants (the core's original curve): gamma 2.2 + 1.0. */
private val CONSTANTS_2019 = ColourConstants(
    lum = 0.94f, r = 0.82f, g = 0.665f, b = 0.73f,
    rg = 0.125f, rb = 0.195f, gr = 0.24f, gb = 0.075f,
    br = -0.06f, bg = 0.21f, gammaAdj = 1.0f,
)

/** April 2026 re-scan constants (REPORT.md §5): gamma 2.2 + 0.0. */
private val CONSTANTS_2026 = ColourConstants(
    lum = 0.8915f, r = 0.8988f, g = 0.6217f, b = 0.5731f,
    rg = 0.1163f, rb = 0.1831f, gr = 0.2229f, gb = 0.2438f,
    br = -0.1217f, bg = 0.2620f, gammaAdj = 0.0f,
)

/** The 2026 re-scan's measured gamma ramp (REPORT.md §2): the GBA
 *  output level (0-255) for each 5-bit input value. */
private val GBA_GAMMA_2026 = intArrayOf(
    0, 3, 6, 10, 15, 25, 36, 50,
    62, 71, 82, 92, 102, 109, 116, 124,
    131, 138, 145, 152, 160, 168, 176, 184,
    193, 202, 211, 218, 229, 240, 249, 255,
)

/**
 * One 5-bit channel triple through the correction for [profile],
 * mirroring the fork's LUT loop body exactly: gamma expansion, the
 * matrix, gamma compression, 5-bit rounding. Off returns the input
 * unchanged (no LUT — uncorrected output is the raw input).
 */
fun correctColour(profile: ColourProfile, r: Int, g: Int, b: Int): Triple<Int, Int, Int> {
    if (profile == ColourProfile.OFF) return Triple(r, g, b)
    val c = if (profile == ColourProfile.GBA_2026) CONSTANTS_2026 else CONSTANTS_2019
    val rgbMaxInv = 1.0f / RGB_MAX
    val displayGammaInv = 1.0f / TARGET_GAMMA
    val adjustedGamma = TARGET_GAMMA + c.gammaAdj
    val rFloat: Float
    val gFloat: Float
    val bFloat: Float
    if (profile == ColourProfile.GBA_2026) {
        rFloat = Math.pow((GBA_GAMMA_2026[r].toFloat() * (1.0f / 255.0f)).toDouble(), TARGET_GAMMA.toDouble()).toFloat()
        gFloat = Math.pow((GBA_GAMMA_2026[g].toFloat() * (1.0f / 255.0f)).toDouble(), TARGET_GAMMA.toDouble()).toFloat()
        bFloat = Math.pow((GBA_GAMMA_2026[b].toFloat() * (1.0f / 255.0f)).toDouble(), TARGET_GAMMA.toDouble()).toFloat()
    } else {
        rFloat = Math.pow((r.toFloat() * rgbMaxInv).toDouble(), adjustedGamma.toDouble()).toFloat()
        gFloat = Math.pow((g.toFloat() * rgbMaxInv).toDouble(), adjustedGamma.toDouble()).toFloat()
        bFloat = Math.pow((b.toFloat() * rgbMaxInv).toDouble(), adjustedGamma.toDouble()).toFloat()
    }
    var rCorrect = c.lum * ((c.r * rFloat) + (c.gr * gFloat) + (c.br * bFloat))
    var gCorrect = c.lum * ((c.rg * rFloat) + (c.g * gFloat) + (c.bg * bFloat))
    var bCorrect = c.lum * ((c.rb * rFloat) + (c.gb * gFloat) + (c.b * bFloat))
    if (rCorrect < 0.0f) rCorrect = 0.0f
    if (gCorrect < 0.0f) gCorrect = 0.0f
    if (bCorrect < 0.0f) bCorrect = 0.0f
    rCorrect = Math.pow(rCorrect.toDouble(), displayGammaInv.toDouble()).toFloat()
    gCorrect = Math.pow(gCorrect.toDouble(), displayGammaInv.toDouble()).toFloat()
    bCorrect = Math.pow(bCorrect.toDouble(), displayGammaInv.toDouble()).toFloat()
    if (rCorrect > 1.0f) rCorrect = 1.0f
    if (gCorrect > 1.0f) gCorrect = 1.0f
    if (bCorrect > 1.0f) bCorrect = 1.0f
    val rOut = ((rCorrect * RGB_MAX) + 0.5f).toInt() and 0x1F
    val gOut = ((gCorrect * RGB_MAX) + 0.5f).toInt() and 0x1F
    val bOut = ((bCorrect * RGB_MAX) + 0.5f).toInt() and 0x1F
    return Triple(rOut, gOut, bOut)
}

/**
 * The full 65,536-entry RGB565 LUT for [profile], built through
 * [correctColour] — the same table the fork builds in
 * _initColorCorrection. Off has no LUT; this returns the identity
 * table (each entry maps to itself), which is what "no correction"
 * means on screen.
 */
fun buildColourLut(profile: ColourProfile): IntArray {
    val lut = IntArray(65536)
    for (color in 0 until 65536) {
        val r = color shr 11 and 0x1F
        val g = color shr 6 and 0x1F
        val b = color and 0x1F
        val (rOut, gOut, bOut) = correctColour(profile, r, g, b)
        lut[color] = rOut shl 11 or (gOut shl 6) or bOut
    }
    return lut
}
