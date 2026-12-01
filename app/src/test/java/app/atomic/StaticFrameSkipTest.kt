package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — alpha.72 (A): whole-chain static-frame skip tests.
//
// The skip decision is a conjunction: a previous frame was
// presented, the current frame's fingerprint equals it, the
// watchdog has not fired, no fade is active, no input arrived
// since the last frame, and no M1 ablation toggle is on. Any
// single failure draws — the safe direction is always to draw.
// The wiring itself (GlRenderer computing the fingerprint from
// the raw pending buffers and returning early on a skip) needs
// the GL view and is verified by inspection + the CI build, not
// here: the decision it calls is this pure function.
// SPDX-License-Identifier: GPL-3.0-or-later
class StaticFrameSkipTest {

    private fun fp(
        planes: List<Long> = listOf(11L, 22L, 33L, 44L, 55L),
        meta: Long = 101L,
        palette: Long = 202L,
        affine: Boolean = true,
        oam: Long = 303L,
        oamPresent: Boolean = true,
        tile: Long = 404L,
        tilePresent: Boolean = true,
        preset: PresetStore.ResolvedPreset = PresetStore.ResolvedPreset(),
        width: Int = 1920,
        height: Int = 1080,
    ) = StaticFrameFingerprint(
        planeHashes = planes,
        metaHash = meta,
        paletteHash = palette,
        affinePresent = affine,
        oamHash = oam,
        oamPresent = oamPresent,
        tileHash = tile,
        tilePresent = tilePresent,
        preset = preset,
        surfaceWidth = width,
        surfaceHeight = height,
    )

    private fun skip(
        previous: StaticFrameFingerprint?,
        current: StaticFrameFingerprint,
        framesSinceDraw: Int = 0,
        fadeActive: Boolean = false,
        inputSinceLastFrame: Boolean = false,
        ablationActive: Boolean = false,
    ): Boolean = shouldSkipStaticFrame(
        previous, current, framesSinceDraw,
        fadeActive, inputSinceLastFrame, ablationActive,
    )

    @Test
    fun `identical frame skips`() {
        assertTrue(skip(fp(), fp()))
    }

    @Test
    fun `one changed pixel draws`() {
        assertFalse(skip(fp(), fp(planes = listOf(12L, 22L, 33L, 44L, 55L))))
    }

    @Test
    fun `changed metadata draws`() {
        assertFalse(skip(fp(), fp(meta = 102L)))
    }

    @Test
    fun `changed palette draws`() {
        assertFalse(skip(fp(), fp(palette = 203L)))
    }

    @Test
    fun `changed OAM draws`() {
        assertFalse(skip(fp(), fp(oam = 304L)))
    }

    @Test
    fun `changed tiles draw`() {
        assertFalse(skip(fp(), fp(tile = 405L)))
    }

    @Test
    fun `changed preset draws`() {
        val other = PresetStore.ResolvedPreset().copy(tileDedupEnabled = false)
        assertFalse(skip(fp(), fp(preset = other)))
    }

    @Test
    fun `changed surface size draws`() {
        assertFalse(skip(fp(), fp(width = 1921)))
    }

    @Test
    fun `first frame always draws`() {
        assertFalse(skip(null, fp()))
    }

    @Test
    fun `watchdog forces a draw at 30 frames`() {
        assertFalse(skip(fp(), fp(), framesSinceDraw = 30))
    }

    @Test
    fun `watchdog allows a skip at 29 frames`() {
        assertTrue(skip(fp(), fp(), framesSinceDraw = 29))
    }

    @Test
    fun `an active fade inhibits the skip`() {
        assertFalse(skip(fp(), fp(), fadeActive = true))
    }

    @Test
    fun `input since the last frame forces a draw`() {
        assertFalse(skip(fp(), fp(), inputSinceLastFrame = true))
    }

    @Test
    fun `an active M1 ablation toggle inhibits the skip`() {
        assertFalse(skip(fp(), fp(), ablationActive = true))
    }

    @Test
    fun `absent affine on both sides still skips`() {
        assertTrue(skip(fp(affine = false, palette = 0L), fp(affine = false, palette = 0L)))
    }

    @Test
    fun `affine arriving on one frame only draws`() {
        assertFalse(skip(fp(affine = false, palette = 0L), fp(affine = true, palette = 202L)))
    }

    // ---- FNV-1a-64 ----

    @Test
    fun `fnv1a64 matches the known vectors`() {
        assertEquals(FNV1A_64_OFFSET, fnv1a64(ByteArray(0)))
        assertEquals(-5808556873153909620L, fnv1a64("a".toByteArray(Charsets.UTF_8)))
        assertEquals(-6615550055289275125L, fnv1a64("hello".toByteArray(Charsets.UTF_8)))
        assertEquals(
            -6615550055289275125L,
            fnv1a64(ByteBuffer.wrap("hello".toByteArray(Charsets.UTF_8))),
        )
    }

    @Test
    fun `fnv1a64 equals hashLayerPlane on a plane buffer`() {
        val buf = ByteBuffer.allocate(TEMPORAL_PLANE_BYTES)
        for (i in 0 until TEMPORAL_PLANE_BYTES) {
            buf.put((i * 31).toByte())
        }
        buf.flip()
        assertEquals(hashLayerPlane(buf), fnv1a64(buf))
    }

    @Test
    fun `one changed byte changes the hash`() {
        val a = ByteArray(64) { it.toByte() }
        val b = ByteArray(64) { it.toByte() }
        b[32] = (b[32] + 1).toByte()
        assertTrue(fnv1a64(a) != fnv1a64(b))
    }

    // ---- Fade detection from raw metadata ----

    private fun metaWithFade(scanline: Int, effect: Int, bldy: Int): ByteBuffer {
        val buf = ByteBuffer.allocate(ScanlineMeta.FRAME_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        val base = scanline * ScanlineMeta.SIZE_BYTES
        buf.putShort(base + 6, bldy.toShort())
        buf.put(base + 76, effect.toByte())
        return buf
    }

    @Test
    fun `fade is detected on the first scanline`() {
        assertTrue(metaHasActiveFade(metaWithFade(0, CompositeRules.BLEND_BRIGHTEN, 8)))
    }

    @Test
    fun `fade is detected on a later scanline`() {
        assertTrue(metaHasActiveFade(metaWithFade(100, CompositeRules.BLEND_DARKEN, 16)))
    }

    @Test
    fun `zero bldy is not a fade`() {
        assertFalse(metaHasActiveFade(metaWithFade(0, CompositeRules.BLEND_BRIGHTEN, 0)))
    }

    @Test
    fun `alpha blend is not a fade`() {
        assertFalse(metaHasActiveFade(metaWithFade(0, CompositeRules.BLEND_ALPHA, 8)))
    }

    @Test
    fun `a short metadata buffer inhibits`() {
        assertTrue(metaHasActiveFade(ByteBuffer.allocate(100)))
    }

    @Test
    fun `zero metadata has no fade`() {
        assertFalse(metaHasActiveFade(ByteBuffer.allocate(ScanlineMeta.FRAME_BYTES)))
    }
}
