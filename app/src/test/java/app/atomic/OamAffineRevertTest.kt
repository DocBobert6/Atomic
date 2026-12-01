package app.atomic

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.66 — revert of the alpha.63 affine-sprite pass (item 17).
// On alpha.65 the pass's shader compiles but its output is wrong on
// device: affine sprites render upside-down/mirrored (Robert
// 2026-11-21, Mario Kart screenshots + benchmark — the alpha.65
// device gate FAILED on the picture). The pass is OFF behind a
// named gate, so the OBJ layer renders ScaleFX-only, the alpha.62
// picture. The revert is a gate, not a deletion: the pass and the
// failure export stay in the tree for the real fix (host GL run of
// the real shader) afterwards.
//
// Alpha.70 — the revert is LIFTED. The host GL run of the real
// shader showed the flip was in the pass-through, not the affine
// math (the ScaleFX 2x texture is written flipped once; the shader
// sampled it as if unflipped), the shader now mirrors the
// pass-through row, and the gate is ON. This suite now pins the
// re-enabled state: the gate is true, the oamApplies wiring and
// the kept pass/export are unchanged. Pins the gate at
// the source, in the style of OamSpritePassTest: the pure runner
// copies the real sources next to the compiled tests as .txt, and
// the real shader next to them. The Compose/GL behaviour itself is
// CI-gated; the device gate is Robert's eye on the three racing
// games vs alpha.69.
//
// Alpha.71 — the TEMPORARY fallback is REMOVED (Robert's standing
// rule: no fallbacks in the final product). The pass and the
// failure export stay; the decision, the latch, and every
// TEMPORARY marker are gone.
// SPDX-License-Identifier: GPL-3.0-or-later
class OamAffineRevertTest {

    private fun sourceFile(vararg candidates: String): File {
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("source file not found under any known path", false)
        error("unreachable")
    }

    private fun glRenderer(): String = sourceFile(
        "GlRenderer.kt.txt",
        "src/main/java/app/atomic/GlRenderer.kt",
        "app/src/main/java/app/atomic/GlRenderer.kt",
    ).readText()

    private fun gameScreen(): String = sourceFile(
        "GameScreen.kt.txt",
        "src/main/java/app/atomic/GameScreen.kt",
        "app/src/main/java/app/atomic/GameScreen.kt",
    ).readText()

    private fun settings(): String = sourceFile(
        "Settings.kt.txt",
        "src/main/java/app/atomic/Settings.kt",
        "app/src/main/java/app/atomic/Settings.kt",
    ).readText()

    private fun shader(): String = sourceFile(
        "oam-affine-upscale-2x.frag",
        "src/main/assets/shaders/oam-affine-upscale-2x.frag",
        "app/src/main/assets/shaders/oam-affine-upscale-2x.frag",
    ).readText()

    @Test
    fun `oam affine pass is on in alpha 70`() {
        assertTrue(OAM_AFFINE_PASS_ENABLED)
    }

    @Test
    fun `oamApplies carries the gate`() {
        val text = glRenderer()
        assertTrue(text.contains("val oamApplies = OAM_AFFINE_PASS_ENABLED && oamHasAffineSprite && vramTextureAllocated &&"))
    }

    @Test
    fun `the obj layer falls back to the plain scalefx pass`() {
        val text = glRenderer()
        // The chain's final else: ScaleFX into the layer target,
        // producer SCALEFX — the alpha.62 picture. With the gate on
        // this is the branch the OBJ layer takes when the pass does
        // not apply (no affine sprite in the frame).
        assertTrue(text.contains("drawScalefx2xLayer(layerTextures[i], target)\n                    actualProducer = PRODUCER_SCALEFX"))
    }

    @Test
    fun `alpha 71 — the fallback is gone, pass and export stay in the tree`() {
        val text = glRenderer()
        assertTrue(text.contains("private fun drawOamAffinePass(layer: Int, sourceTex: Int, target: GlTarget)"))
        assertTrue(text.contains("drawOamAffinePass(i, intermediate.texture, target)"))
        assertTrue(text.contains("GlFailureReport.recordFailure("))
        assertTrue(text.contains("i == LayerFrame.LAYER_COUNT - 1 && oamApplies -> PRODUCER_OAM_AFFINE"))
        // Alpha.71: the TEMPORARY fallback is gone — the decision,
        // the latch, and every TEMPORARY marker are gone with it.
        // This test FAILS if any of them comes back.
        assertFalse(text.contains("decideOamFallback"))
        assertFalse(text.contains("OamFallbackDecision"))
        assertFalse(text.contains("oamFallbackEngaged"))
        assertFalse(text.contains("TEMPORARY"))
        // The export both access points stay: the error-screen
        // button and the dedicated Settings section.
        assertTrue(gameScreen().contains("Text(\"Export failure report\""))
        assertTrue(settings().contains("SectionTitle(\"Graphics failure report\")"))
    }

    @Test
    fun `the shader comment fix stays`() {
        val text = shader()
        // Alpha.65 rewrote the line-157 doc comment that closed
        // early (SPRITE_XBASE_*/SPRITE_YBASE_*); the revert must
        // not bring the defective text back.
        assertTrue(text.contains("sprite-base fetch + LOAD_16 path"))
        assertFalse(text.contains("SPRITE_XBASE"))
    }
}
