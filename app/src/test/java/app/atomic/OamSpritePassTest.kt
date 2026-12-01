package app.atomic

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.63 — affine-sprite pass wiring (item 17). Pins the delivery
// chain at the source, in the style of Mp2kHleTest: the pure runner
// copies the real sources next to the compiled tests as .txt, and
// the real shader next to them. The Compose/GL behaviour itself is
// CI-gated; the device gate is Robert's eye on a game with affine
// sprites (Mario Kart) vs alpha.62.
// SPDX-License-Identifier: GPL-3.0-or-later
class OamSpritePassTest {

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun bridgeSource(): String = sourceFile(
        "Bridge.kt.txt",
        "src/main/java/app/atomic/Bridge.kt",
        "app/src/main/java/app/atomic/Bridge.kt",
    ).readText()

    private fun bridgeCppSource(): String = sourceFile(
        "bridge.cpp.txt",
        "bridge/jni/bridge.cpp",
    ).readText()

    private fun playerSession(): String = sourceFile(
        "PlayerSession.kt.txt",
        "src/main/java/app/atomic/PlayerSession.kt",
        "app/src/main/java/app/atomic/PlayerSession.kt",
    ).readText()

    private fun gameScreen(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    private fun displayRenderer(): String = sourceFile(
        "DisplayRenderer.kt.txt",
        "src/main/java/app/atomic/DisplayRenderer.kt",
        "app/src/main/java/app/atomic/DisplayRenderer.kt",
    ).readText()

    private fun glRenderer(): String = sourceFile(
        "GlRenderer.kt.txt",
        "src/main/java/app/atomic/GlRenderer.kt",
        "app/src/main/java/app/atomic/GlRenderer.kt",
    ).readText()

    private fun shader(): String = sourceFile(
        "oam-affine-upscale-2x.frag",
        "src/main/assets/shaders/oam-affine-upscale-2x.frag",
        "app/src/main/assets/shaders/oam-affine-upscale-2x.frag",
    ).readText()

    @Test
    fun `oam frame — the fork's three buffers and their sizes`() {
        assertEquals(1024, OamFrame.OAM_BYTES)
        assertEquals(240 * 160, OamFrame.SPRITE_INDEX_BYTES)
        assertEquals(160, OamFrame.GENERATIONS_U32)
        assertEquals(640, OamFrame.GENERATIONS_BYTES)
        assertEquals(0, OamFrame.GENERATIONS_INDEX)
        assertEquals(0xFF, OamFrame.SPRITE_INDEX_NONE)
        val frame = OamFrame(
            ByteBuffer.allocateDirect(OamFrame.OAM_BYTES),
            ByteBuffer.allocateDirect(OamFrame.SPRITE_INDEX_BYTES),
            ByteBuffer.allocateDirect(OamFrame.GENERATIONS_BYTES),
            hasAffineSprite = true,
        )
        assertTrue(frame.hasAffineSprite)
    }

    @Test
    fun `bridge declares nativeOamAvailable and nativeGetOam with three buffers`() {
        val text = bridgeSource()
        assertTrue(text.contains("external fun nativeOamAvailable(): Boolean"))
        assertTrue(text.contains("external fun nativeGetOam("))
        assertTrue(text.contains("oam: java.nio.ByteBuffer,"))
        assertTrue(text.contains("spriteIndex: java.nio.ByteBuffer,"))
        assertTrue(text.contains("generations: java.nio.ByteBuffer,"))
    }

    @Test
    fun `bridge cpp calls the fork's atomic_oam_* API with the size contract`() {
        val text = bridgeCppSource()
        assertTrue(text.contains("Java_app_atomic_Bridge_nativeOamAvailable"))
        assertTrue(text.contains("Java_app_atomic_Bridge_nativeGetOam"))
        assertTrue(text.contains("atomic_oam_available()"))
        assertTrue(text.contains("atomic_oam_snapshot_size()"))
        assertTrue(text.contains("atomic_oam_sprite_index_size()"))
        assertTrue(text.contains("atomic_oam_generations_size()"))
        assertTrue(text.contains("atomic_oam_get_snapshot(oamDst)"))
        assertTrue(text.contains("atomic_oam_get_sprite_index(indexDst)"))
        assertTrue(text.contains("atomic_oam_get_generations("))
        assertTrue(text.contains("OAM data size changed in the core."))
    }

    @Test
    fun `session delivers OAM after affine and decides hasAffineSprite from the decode`() {
        val text = playerSession()
        assertTrue(text.contains("private val onOam: (OamFrame) -> Unit"))
        assertTrue(text.contains("private fun oamBuffers()"))
        assertTrue(text.contains("private fun deliverOam()"))
        assertTrue(text.contains("Bridge.nativeOamAvailable()"))
        assertTrue(text.contains("Bridge.nativeGetOam(oam, spriteIndex, generations)"))
        assertTrue(text.contains("hasRenderableAffineSprite(decodeOam(bytes))"))
        assertTrue(text.contains("onOam(OamFrame(oam, spriteIndex, generations, hasAffine))"))
        // The delivery order: OAM after affine, before the frame
        // completes.
        val affineCall = text.indexOf("deliverAffine()")
        val oamCall = text.indexOf("deliverOam()")
        val completeCall = text.indexOf("onFrameComplete()")
        assertTrue(affineCall >= 0 && oamCall > affineCall && completeCall > oamCall)
    }

    @Test
    fun `game screen wires onOam straight to the renderer`() {
        val text = gameScreen()
        assertTrue(text.contains("onOam = { oam -> renderer.setOam(oam) }"))
    }

    @Test
    fun `display renderer holds the OAM slot next to the affine slot`() {
        val text = displayRenderer()
        assertTrue(text.contains("class OamFrame("))
        assertTrue(text.contains("var pendingOam: OamFrame? = null"))
        assertTrue(text.contains("fun setOam(frame: OamFrame)"))
        assertTrue(text.contains("fun clearPendingOam(frame: OamFrame)"))
    }

    @Test
    fun `gl renderer uploads OAM and runs the sprite pass after ScaleFX for the OBJ layer`() {
        val text = glRenderer()
        assertTrue(text.contains("private fun uploadOam(oam: OamFrame)"))
        assertTrue(text.contains("private fun drawOamAffinePass(layer: Int, sourceTex: Int, target: GlTarget)"))
        assertTrue(text.contains("getProgram(\"common.vert\", \"oam-affine-upscale-2x.frag\")"))
        assertTrue(text.contains("drawOamAffinePass(i, intermediate.texture, target)"))
        // Alpha.71: the TEMPORARY fallback is gone — the producer
        // is OAM_AFFINE directly when the pass runs. A throw
        // reaches failGl instead of degrading to ScaleFX-only.
        assertTrue(text.contains("actualProducer = PRODUCER_OAM_AFFINE"))
        assertTrue(text.contains("i == LayerFrame.LAYER_COUNT - 1 && oamApplies -> PRODUCER_OAM_AFFINE"))
        assertTrue(text.contains("oamVersion = oamVersion,"))
        // The sprite pass reads the same VRAM + palette textures as
        // the affine BG pass — it only runs once those are allocated.
        // Alpha.70: the revert is lifted — the gate is on, and it
        // is the first term of oamApplies.
        assertTrue(text.contains("val oamApplies = OAM_AFFINE_PASS_ENABLED && oamHasAffineSprite && vramTextureAllocated &&"))
        assertTrue(text.contains("paletteTextureAllocated"))
    }

    @Test
    fun `alpha 71 — the temporary OAM fallback is gone from the renderer`() {
        val text = glRenderer()
        // The decision, the latch, and every TEMPORARY fallback
        // marker are gone: a shader failure surfaces on failGl
        // instead of degrading to a ScaleFX-only OBJ layer. This
        // test FAILS if any of them comes back.
        assertFalse(text.contains("decideOamFallback"))
        assertFalse(text.contains("OamFallbackDecision"))
        assertFalse(text.contains("oamFallbackEngaged"))
        assertFalse(text.contains("TEMPORARY"))
        // The pass itself and the failure export stay.
        assertTrue(text.contains("private fun drawOamAffinePass(layer: Int, sourceTex: Int, target: GlTarget)"))
        assertTrue(text.contains("GlFailureReport.recordFailure("))
    }

    @Test
    fun `shader reads the strided matrices, the generations and the index plane`() {
        val text = shader()
        assertTrue(text.contains("uniform usampler2D uSpriteIndex;"))
        assertTrue(text.contains("uniform usampler2D uOam;"))
        assertTrue(text.contains("uniform usampler2D uOamGen;"))
        assertTrue(text.contains("uniform sampler2D uScalefx;"))
        // Strided matrix elements: a at +0, b at +8, c at +16, d at +24.
        assertTrue(text.contains("int ma = oamS16(matBase);"))
        assertTrue(text.contains("int mb = oamS16(matBase + 8);"))
        assertTrue(text.contains("int mc = oamS16(matBase + 16);"))
        assertTrue(text.contains("int md = oamS16(matBase + 24);"))
        // The winner plane: 0xFF means no sprite won the pixel.
        assertTrue(text.contains("if (winner == 0xFF)"))
        // Mid-frame OAM rewrite: fall back to the 1x plane.
        assertTrue(text.contains("if (genY != gen0)"))
        // Mosaic affine sprites fall back in v1.
        assertTrue(text.contains("|| mosaic)"))
        // Passthrough copies the ScaleFX texel exactly.
        assertTrue(text.contains("FragColor = sfx;"))
    }
}
