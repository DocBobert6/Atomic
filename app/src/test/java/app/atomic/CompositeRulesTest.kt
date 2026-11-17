package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Atomic — pure JVM unit tests for the per-layer composite rules
// (Phase 2.1). No Robolectric, no Android classes, no GL: the tests
// exercise CompositeRules.compositePixel() against hand-computed
// values from mGBA's integer composite math (mColorMix5Bit /
// _brighten / _darken), so a rule regression shows here before it
// ever reaches the GLSL shader or a device.
// SPDX-License-Identifier: GPL-3.0-or-later
class CompositeRulesTest {

    /** A minimal scanline meta: mode 0, one window covering the whole
     *  line, everything enabled, backdrop black. */
    private fun meta(
        bldcnt: Int = 0,
        bldalpha: Int = 0x1000,
        bldy: Int = 0,
        backdrop: Int = 0,
        blendEffect: Int = 0,
        forceTarget1: Int = 0,
        forcedBlank: Int = 0,
        bgPriority: IntArray = intArrayOf(0, 1, 2, 3),
        bgEnabled: IntArray = intArrayOf(1, 1, 1, 1),
    ) = ScanlineMeta(
        dispcnt = 0, bldcnt = bldcnt, bldalpha = bldalpha, bldy = bldy,
        backdrop = backdrop, mosaic = 0,
        bgRefX = intArrayOf(0, 0), bgRefY = intArrayOf(0, 0),
        bgSx = intArrayOf(0, 0), bgSy = intArrayOf(0, 0),
        bgHofs = intArrayOf(0, 0, 0, 0), bgVofs = intArrayOf(0, 0, 0, 0),
        bgPa = intArrayOf(0, 0), bgPb = intArrayOf(0, 0),
        bgPc = intArrayOf(0, 0), bgPd = intArrayOf(0, 0),
        blendEffect = blendEffect, forceTarget1 = forceTarget1,
        forcedBlank = forcedBlank, stereo = 0, nWindows = 1,
        bgPriority = bgPriority, bgEnabled = bgEnabled,
        winEndX = intArrayOf(240, 0, 0, 0, 0),
        winControl = intArrayOf(0x3F, 0, 0, 0, 0),
        winoutControl = 0x3F, objwinControl = 0x3F,
        objwinMask = ByteArray(30),
    )

    private fun pixel(color: Int, flags: Int) = LayerPixel(color, flags)
    private fun uncovered() = LayerPixel(0, 0)
    private val covered = 0x80
    private val target1 = 0x04
    private val target2 = 0x08

    private fun layers(
        bg0: LayerPixel = uncovered(),
        bg1: LayerPixel = uncovered(),
        bg2: LayerPixel = uncovered(),
        bg3: LayerPixel = uncovered(),
        obj: LayerPixel = uncovered(),
    ) = arrayOf(bg0, bg1, bg2, bg3, obj)

    @Test
    fun mix5Identity() {
        assertEquals(0x7C00, CompositeRules.mix5(16, 0x7C00, 0, 0x001F))
        assertEquals(0x001F, CompositeRules.mix5(0, 0x7C00, 16, 0x001F))
    }

    @Test
    fun mix5HalfWhiteBlack() {
        // (white + black) / 2, in the 5-bit-green integer math: the
        // 0xF81F / 0x07C0 masks truncate the half-step, so it lands
        // at 0x7BCF, not the naive 0x7FEF.
        assertEquals(0x7BCF, CompositeRules.mix5(8, 0xFFFF, 8, 0x0000))
    }

    @Test
    fun brightenBlackHalf() {
        // Half-way to white, after the channel masks truncate.
        assertEquals(0x7BCF, CompositeRules.brighten(0x0000, 8))
    }

    @Test
    fun darkenWhiteHalf() {
        // Half-way to black, after the channel masks truncate.
        assertEquals(0x7BD0, CompositeRules.darken(0xFFFF, 8))
    }

    @Test
    fun forcedBlankReturnsWhite() {
        val m = meta(forcedBlank = 1)
        assertEquals(
            CompositeRules.COLOR_WHITE,
            CompositeRules.compositePixel(layers(), m, 0),
        )
    }

    @Test
    fun noCoverReturnsBackdrop() {
        val m = meta(backdrop = 0x001F)
        assertEquals(0x001F, CompositeRules.compositePixel(layers(), m, 0))
    }

    @Test
    fun singleBgWins() {
        val m = meta()
        val ls = layers(bg0 = pixel(0x7C00, covered))
        assertEquals(0x7C00, CompositeRules.compositePixel(ls, m, 0))
    }

    @Test
    fun higherPriorityBgWins() {
        // BG1 priority 0 (green) beats BG0 priority 1 (red).
        val m = meta(bgPriority = intArrayOf(1, 0, 2, 3))
        val ls = layers(
            bg0 = pixel(0x7C00, covered),
            bg1 = pixel(0x03E0, covered),
        )
        assertEquals(0x03E0, CompositeRules.compositePixel(ls, m, 0))
    }

    @Test
    fun spriteBeatsBgSamePriority() {
        val m = meta()
        val ls = layers(
            bg0 = pixel(0x7C00, covered),
            obj = pixel(0xFFFF, covered),
        )
        assertEquals(0xFFFF, CompositeRules.compositePixel(ls, m, 0))
    }

    @Test
    fun alphaBlendMixes() {
        // BG0 red (target1, prio 0) under BG1 blue (target2, prio 1):
        // eva=evb=8 mixes them half and half. The 5-bit-green mix
        // keeps the red's green spill in the high word, so the
        // result is 0x3A0F (the naive 0x380F forgets that spill).
        val m = meta(
            bldcnt = 0x40 or 0x01 or 0x200, // ALPHA, target1 BG0, target2 BG1
            bldalpha = 0x0808,
            blendEffect = CompositeRules.BLEND_ALPHA,
            bgPriority = intArrayOf(0, 1, 2, 3),
        )
        val ls = layers(
            bg0 = pixel(0x7C00, covered or target1),
            bg1 = pixel(0x001F, covered or target2),
        )
        assertEquals(0x3A0F, CompositeRules.compositePixel(ls, m, 0))
    }

    @Test
    fun brightenFadesTarget1Bg() {
        // Black BG0, target1, BRIGHTEN with evy=8: half-way to white.
        val m = meta(
            bldcnt = 0x01, // target1 BG0
            bldy = 8,
            blendEffect = CompositeRules.BLEND_BRIGHTEN,
        )
        val ls = layers(bg0 = pixel(0x0000, covered or target1))
        assertEquals(0x7BCF, CompositeRules.compositePixel(ls, m, 0))
    }

    @Test
    fun uncoveredSpriteDoesNotCover() {
        // An OBJ pixel with no covered bit must not win over BG0.
        val m = meta()
        val ls = layers(
            bg0 = pixel(0x7C00, covered),
            obj = pixel(0xFFFF, 0),
        )
        assertEquals(0x7C00, CompositeRules.compositePixel(ls, m, 0))
    }
}
