package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Atomic — alpha.72 (A): whole-chain static-frame skip tests.
//
// The skip decision is a conjunction: a previous frame was
// presented, the current frame's fingerprint equals it, the
// current frame had palette observability, the watchdog has not
// fired, no fade is active, no input arrived since the last
// frame, and no M1 ablation toggle is on. Any single failure
// draws — the safe direction is always to draw. The wiring
// itself (GlRenderer computing the fingerprint from the raw
// pending buffers and returning early on a skip) needs the GL
// view and is verified by inspection + the CI build, not here:
// the decision it calls is this pure function.
//
// Alpha.73 adds the fix tests (brief §proof (a)–(f)): the
// palette / BLDY / alpha-fade alternations, the VRAM-only and
// palette-generation-only changes, and the no-observability
// case. (c)–(f) FAIL on the 72 decision logic and PASS on the
// fixed logic (see verify-alpha73/discrim-run.py); (a)/(b)
// pass on both — they pin the alternation shape, not a new
// conjunct.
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
        vram: Long = if (affine) 606L else 0L,
        vramPresent: Boolean = affine,
        vramVersion: Int? = if (affine) 7 else null,
        epoch: Int? = if (affine) 3 else null,
        paletteGen: Long = 707L,
        paletteGenPresent: Boolean = true,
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
        vramHash = vram,
        vramPresent = vramPresent,
        vramVersion = vramVersion,
        epoch = epoch,
        paletteGenHash = paletteGen,
        paletteGenPresent = paletteGenPresent,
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

    // ---- Alpha.73: the fix (brief §proof (a)–(f)) ----

    @Test
    fun `three palette states never skip`() {
        // (a) The fade alternates between three palette states;
        // the planes differ each step, so no step may skip.
        val a = fp(planes = listOf(11L, 22L, 33L, 44L, 55L))
        val b = fp(planes = listOf(12L, 22L, 33L, 44L, 55L))
        val c = fp(planes = listOf(13L, 22L, 33L, 44L, 55L))
        assertFalse(skip(a, b))
        assertFalse(skip(b, c))
        assertFalse(skip(a, c))
    }

    @Test
    fun `bldy stepping draws`() {
        // (b) The brightness fade steps: the metadata hash
        // differs each step, so no step may skip — and a frame
        // carrying an active BLDY fade never skips even when the
        // meta bytes happen to match.
        assertFalse(skip(fp(meta = 101L), fp(meta = 102L)))
        assertFalse(skip(fp(meta = 102L), fp(meta = 103L)))
        assertFalse(skip(fp(), fp(), fadeActive = true))
    }

    @Test
    fun `alpha fade inhibits the skip`() {
        // (c) A BLEND_ALPHA fade with a real mix (EVA/EVB > 0,
        // targets set) is an active fade — 72 did not inhibit
        // it, so the same intro could skip through the fade.
        val alphaMeta = metaWithAlphaFade(0, eva = 8, evb = 8)
        assertTrue(metaHasActiveFade(alphaMeta))
        assertFalse(skip(fp(), fp(), fadeActive = metaHasActiveFade(alphaMeta)))
    }

    @Test
    fun `alpha blend with no mix is not a fade`() {
        // EVA 0, EVB 0, or no targets: the mix outputs one side
        // unchanged, so nothing animates and the skip may fire.
        assertFalse(metaHasActiveFade(metaWithAlphaFade(0, eva = 0, evb = 8)))
        assertFalse(metaHasActiveFade(metaWithAlphaFade(0, eva = 8, evb = 0)))
        assertFalse(metaHasActiveFade(metaWithAlphaFade(0, eva = 8, evb = 8, targets = false)))
    }

    @Test
    fun `vram-only change draws`() {
        // (d) Identical planes/meta/palette/OAM/tiles, different
        // VRAM: the affine pass reads VRAM directly, so the
        // output can change while every 72 field stays equal.
        assertFalse(skip(fp(), fp(vram = 607L)))
        assertFalse(skip(fp(), fp(vramVersion = 8)))
        assertFalse(skip(fp(), fp(epoch = 4)))
    }

    @Test
    fun `palette-generation-only change draws`() {
        // (e) Identical planes, bumped palette generations: the
        // palette write is visible in the explicit field even
        // though no plane byte changed.
        assertFalse(skip(fp(), fp(paletteGen = 708L)))
    }

    @Test
    fun `no palette observability draws`() {
        // (f) Neither tiles nor affine arrived: no palette was
        // observable, so the fingerprint cannot prove the
        // palette did not change — draw, even on identical
        // fingerprints.
        val noObs = fp(
            affine = false, palette = 0L,
            tile = 0L, tilePresent = false,
            vram = 0L, vramPresent = false,
            vramVersion = null, epoch = null,
            paletteGen = 0L, paletteGenPresent = false,
        )
        assertFalse(skip(noObs, noObs))
    }

    // ---- Alpha.73: the fingerprint-field helpers ----

    private fun tileVersions(paletteGens: IntArray, fill: Int = 0): ByteBuffer {
        // A TileFrame versions buffer: 32 palette gens, 3072
        // VRAM-slot gens, epoch, flags (12424 bytes).
        val buf = ByteBuffer.allocate(TileFrame.VERSIONS_BYTES)
            .order(ByteOrder.nativeOrder())
        val ints = buf.asIntBuffer()
        for (i in paletteGens.indices) ints.put(i, paletteGens[i])
        for (i in 32 until TileFrame.VERSIONS_BYTES / 4) ints.put(i, fill)
        return buf
    }

    private fun affineVersions(vramVersion: Int, epoch: Int, paletteGens: IntArray): ByteBuffer {
        val buf = ByteBuffer.allocate(AffineFrame.VERSIONS_BYTES)
            .order(ByteOrder.nativeOrder())
        val ints = buf.asIntBuffer()
        ints.put(AffineFrame.VRAM_VERSION_INDEX, vramVersion)
        ints.put(AffineFrame.EPOCH_INDEX, epoch)
        for (i in paletteGens.indices) {
            ints.put(AffineFrame.PALETTE_GENS_INDEX + i, paletteGens[i])
        }
        return buf
    }

    @Test
    fun `palette generations hash reads the tile versions`() {
        val gens = IntArray(32) { it + 1 }
        val (hash, present) = paletteGenerationsHash(tileVersions(gens), null)
        assertTrue(present)
        assertEquals(fnv1a64Window(tileVersions(gens), 0, 128), hash)
        // A change after the palette generations (a VRAM-slot
        // generation) does not move the palette hash — the tile
        // hash already covers the whole versions buffer.
        val other = tileVersions(gens, fill = 9)
        assertEquals(hash, paletteGenerationsHash(other, null).first)
        // A change inside the palette generations does.
        val changed = IntArray(32) { it + 1 }.also { it[31] = 99 }
        assertTrue(paletteGenerationsHash(tileVersions(changed), null).first != hash)
    }

    @Test
    fun `palette generations hash falls back to the affine versions`() {
        val gens = IntArray(32) { it + 1 }
        val (hash, present) = paletteGenerationsHash(null, affineVersions(5, 2, gens))
        assertTrue(present)
        assertEquals(fnv1a64Window(affineVersions(5, 2, gens), 8, 128), hash)
        // The VRAM version / epoch (u32s 0-1) are not palette
        // generations: changing them does not move the hash.
        assertEquals(hash, paletteGenerationsHash(null, affineVersions(6, 3, gens)).first)
    }

    @Test
    fun `palette generations hash is absent with no observability`() {
        assertEquals(0L to false, paletteGenerationsHash(null, null))
        assertEquals(
            0L to false,
            paletteGenerationsHash(ByteBuffer.allocate(64), ByteBuffer.allocate(64)),
        )
    }

    @Test
    fun `affine version and epoch read u32s zero and one`() {
        assertEquals(5 to 2, affineVersionEpoch(affineVersions(5, 2, IntArray(32))))
        assertEquals(null, affineVersionEpoch(null))
        assertEquals(null, affineVersionEpoch(ByteBuffer.allocate(4)))
    }

    @Test
    fun `fnv1a64 window hashes exactly the window`() {
        val bytes = ByteArray(64) { it.toByte() }
        val buf = ByteBuffer.wrap(bytes)
        val window = bytes.copyOfRange(8, 40)
        assertEquals(fnv1a64(window), fnv1a64Window(buf, 8, 32))
        // The window is independent of the buffer's position.
        buf.position(20)
        assertEquals(fnv1a64(window), fnv1a64Window(buf, 8, 32))
        assertEquals(20, buf.position())
    }

    // ---- Alpha.73: the skip-path tracker reset (wiring pin) ----

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    @Test
    fun `skip path resets the reuse and motion trackers`() {
        // H3: the next drawn frame after a skip run must
        // re-render fresh, so the skip branch resets both
        // trackers instead of leaving their retained state
        // (their update calls cannot run faithfully there).
        val src = sourceFile(
            "GlRenderer.kt.txt",
            "src/main/java/app/atomic/GlRenderer.kt",
            "app/src/main/java/app/atomic/GlRenderer.kt",
        ).readText()
        val skipBlock = src.substringAfter("shouldSkipStaticFrame(")
            .substringBefore("lastPresentedFingerprint = fingerprint")
        assertTrue(skipBlock.contains("motionTracker.reset()"))
        assertTrue(skipBlock.contains("reuseTracker.reset()"))
    }

    // ---- Alpha.74: the skip re-presents the last frame ----

    private fun skipBlock(): String {
        // The skip branch: from the decision call to the
        // presented-fingerprint update that follows it (a draw).
        val src = sourceFile(
            "GlRenderer.kt.txt",
            "src/main/java/app/atomic/GlRenderer.kt",
            "app/src/main/java/app/atomic/GlRenderer.kt",
        ).readText()
        return src.substringAfter("shouldSkipStaticFrame(")
            .substringBefore("lastPresentedFingerprint = fingerprint")
    }

    private fun presentBody(): String {
        // The shared present tail: from its declaration to the
        // uploadLayers doc comment that follows it. The function
        // must exist — substringAfter returns the whole file
        // when the delimiter is absent, which would silently
        // pass the tail tests on a source without the fix.
        val src = sourceFile(
            "GlRenderer.kt.txt",
            "src/main/java/app/atomic/GlRenderer.kt",
            "app/src/main/java/app/atomic/GlRenderer.kt",
        ).readText()
        assertTrue(src.contains("private fun presentFromLayer2x("))
        return src.substringAfter("private fun presentFromLayer2x(")
            .substringBefore("Uploads one LayerFrame")
    }

    @Test
    fun `skip path re-presents the last frame`() {
        // The 72/73 early return swapped in a stale BufferQueue
        // buffer; the skip must run the composite + final stage
        // from the persistent 2x targets instead.
        assertTrue(skipBlock().contains("presentFromLayer2x("))
    }

    @Test
    fun `skip path runs no layer pass`() {
        // The thermal win is the layer chain not running: no
        // layer upscale, no uploads, no fill planning, no
        // motion update on a skip. (Call sites with parens —
        // the comments name the passes in prose.)
        val block = skipBlock()
        for (call in listOf(
            "runLayerChain(", "uploadLayers(", "uploadAffine(",
            "uploadOam(", "uploadSource(", "drawScalefx2xLayer(",
            "drawAffinePass(", "drawBitmapPass(", "drawStampQuads(",
            "drawSheetFills(", "planFills(", "motionTracker.update(",
        )) {
            assertFalse("skip block calls $call", block.contains(call))
        }
    }

    @Test
    fun `skip path leaves the motion and fill timers at minus one`() {
        // M1: the timers are reset to -1 in onDrawFrame and only
        // the draw path sets them — a skipped frame must read -1
        // (did not run) for motion, fill, and uploads.
        val block = skipBlock()
        assertFalse(block.contains("cpuMotionNanos ="))
        assertFalse(block.contains("cpuFillNanos ="))
        assertFalse(block.contains("cpuUploadNanos ="))
    }

    @Test
    fun `skip path does not advance frameCount or update the presented fingerprint`() {
        // A re-present is not a draw: no new frame was drawn, so
        // the frame counter and the presented fingerprint stay.
        val block = skipBlock()
        assertFalse(block.contains("frameCount++"))
        assertFalse(block.contains("lastPresentedFingerprint ="))
    }

    @Test
    fun `skip path re-presents only from persistent targets`() {
        // Without the persistent 2x targets the layer chain
        // rendered into pool targets, which do not retain the
        // last frame — there is nothing faithful to re-present.
        assertTrue(skipBlock().contains("persistent2xAvailable"))
    }

    @Test
    fun `drawn path shares the present tail`() {
        // The drawn path must call the same tail the skip path
        // calls, with its own M1 flags — one source of truth for
        // the composite + final stage, so the re-presented frame
        // is the drawn frame's output by construction.
        val src = sourceFile(
            "GlRenderer.kt.txt",
            "src/main/java/app/atomic/GlRenderer.kt",
            "app/src/main/java/app/atomic/GlRenderer.kt",
        ).readText()
        val chain = src.substringAfter("private fun runLayerChain(")
            .substringBefore("private fun presentFromLayer2x(")
        assertTrue(chain.contains("presentFromLayer2x("))
        assertTrue(chain.contains("skipComposite, skipXbrPass0, skipXbrPass1,"))
        // The skip path passes every stage flag false (no M1
        // ablation toggle is active on a skip — the decision
        // forbids it).
        assertTrue(skipBlock().contains("skipComposite = false"))
        assertTrue(skipBlock().contains("skipRcas = false"))
    }

    @Test
    fun `present tail runs the composite, all six hybrid passes, and RCAS`() {
        // The tail is composite -> xbr pass0 -> xbr pass1 ->
        // b-spline x -> b-spline y -> jinc2-bilateral ->
        // deblur -> RCAS to screen. A missing step would change
        // the re-presented picture.
        val body = presentBody()
        assertTrue(body.contains("drawComposite(layer2x, metaTexture, compositeTarget)"))
        for (i in 0..5) {
            assertTrue("present tail is missing hybrid step $i", body.contains("steps[$i]"))
        }
        assertTrue(body.contains("PassSpec(\"rcas\", \"rcas.vert\", \"rcas.frag\", 1f, 1f)"))
        assertTrue(body.contains("drawPassToScreen("))
    }

    // ---- Alpha.75: the fingerprint resets on surface creation ----

    private fun surfaceCreatedBlock(): String {
        // onSurfaceCreated: from its declaration to the
        // persistent-targets creator that follows it. The
        // function must exist — substringAfter returns the
        // whole file when the delimiter is absent, which
        // would silently pass the reset test on a source
        // without it.
        val src = sourceFile(
            "GlRenderer.kt.txt",
            "src/main/java/app/atomic/GlRenderer.kt",
            "app/src/main/java/app/atomic/GlRenderer.kt",
        ).readText()
        assertTrue(src.contains("override fun onSurfaceCreated("))
        return src.substringAfter("override fun onSurfaceCreated(")
            .substringBefore("private fun createPersistentTargets(")
    }

    @Test
    fun `surface creation resets the presented fingerprint`() {
        // §2.4: the persistent targets are recreated EMPTY in
        // onSurfaceCreated, so the presented fingerprint must
        // not survive — a skip on the first frame after the
        // recreation would re-present the empty (black)
        // targets. Resetting it (and the watchdog counter)
        // forces the next frame to draw fresh and refill them.
        // FAILS on 74 code (no reset there), PASSES on the fix.
        val block = surfaceCreatedBlock()
        assertTrue(block.contains("lastPresentedFingerprint = null"))
        assertTrue(block.contains("framesSinceLastDraw = 0"))
        // The reset sits with the other recreation resets —
        // the targets are rebuilt and the reuse trackers are
        // cleared in the same place.
        assertTrue(block.contains("reuseValid.fill(false)"))
        assertTrue(block.contains("reuseTracker.reset()"))
    }

    @Test
    fun `a null presented fingerprint always draws`() {
        // The reset's consequence: with no presented frame the
        // decision draws, whatever the current frame is — so
        // the first frame after a recreation refills the
        // targets instead of re-presenting black. Passes on 74
        // code too (the decision is unchanged); it pins the
        // consequence, not the new wiring.
        assertFalse(skip(null, fp()))
        assertFalse(skip(null, fp(), framesSinceDraw = 29))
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

    private fun metaWithAlphaFade(
        scanline: Int,
        eva: Int,
        evb: Int,
        targets: Boolean = true,
    ): ByteBuffer {
        val buf = ByteBuffer.allocate(ScanlineMeta.FRAME_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        val base = scanline * ScanlineMeta.SIZE_BYTES
        // BLDCNT: BG0 as first target + backdrop as second target
        // when targets are set (bits 0 and 13).
        buf.putShort(base + 2, (if (targets) (1 or (1 shl 13)) else 0).toShort())
        // BLDALPHA: EVA low byte, EVB high byte (the same decode
        // CompositeRules uses).
        buf.putShort(base + 4, (eva or (evb shl 8)).toShort())
        buf.put(base + 76, CompositeRules.BLEND_ALPHA.toByte())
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
