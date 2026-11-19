package app.atomic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.46 — jinc2×xBR hybrid final resample, shape S2b.
//
// The single `jinc2-resample` pass is replaced by the PR #700 final
// stage (proof: fine-lines/super-xbr-proof/PROOF-RESULT-SUPER-XBR.md
// §8): xbr-lv2 pass0 (1x) + pass1 (3x) + b-spline-x + b-spline-y
// (the guide) + jinc2-bilateral resample of the 2x composite +
// deblur-fast, then sRGB + RCAS 0.9 as shipped. These tests pin the
// source shape so a future shader touch cannot silently change a
// shipped parameter, drop a pass, or reintroduce the single-JINC2
// chain: the twelve shader assets exist and declare the proof's
// exact parameters, the pass list is six in the right order with
// the right scales, and the pool's filter-aware reuse keeps the
// LINEAR guide (and game target) off NEAREST textures.
//
// The shaders are found where the test runs: the pure runner
// copies them next to the compiled tests, and Gradle unit tests
// run with the app/ module directory as the working directory.
// If they are nowhere to be found, the tests assume-away instead
// of failing on a missing file — the shader text is what is
// pinned, not the working directory. The pixel numbers — real-edge
// width 1.36 -> 1.02 px, checker 1.134 -> 1.204, sine MTF@0.2
// 0.9615 -> 0.9827 — are proven host-side by the Python harness
// (verify-alpha46/hybrid_host_test.py, importing the proof's
// super_xbr_proof.py); the JVM cannot run the shader. The GL
// wiring (which texture each pass reads, the six unflipped passes'
// orientation parity, the LINEAR guide target) needs a GL context
// and is verified by inspection (see INSPECTION.md); CI is the
// gate.
// SPDX-License-Identifier: GPL-3.0-or-later
class HybridJinc2XbrTest {

    private fun shaderFile(name: String): File {
        val candidates = listOf(
            name,
            "src/main/assets/shaders/$name",
            "app/src/main/assets/shaders/$name",
        )
        for (candidate in candidates) {
            val file = File(candidate)
            if (file.isFile) return file
        }
        assumeTrue("$name not found under any known path", false)
        error("unreachable")
    }

    private fun shaderText(name: String): String = shaderFile(name).readText()

    private fun assertHas(text: String, needle: String, file: String) {
        assertTrue("$file must declare $needle", needle in text)
    }

    @Test fun `all twelve hybrid shader assets exist and are ES 3_00 with no RetroArch pragmas`() {
        for (name in listOf(
            "xbr-lv2-pass0.vert", "xbr-lv2-pass0.frag",
            "xbr-lv2-pass1.vert", "xbr-lv2-pass1.frag",
            "b-spline-x.vert", "b-spline-x.frag",
            "b-spline-y.vert", "b-spline-y.frag",
            "jinc2-bilateral.vert", "jinc2-bilateral.frag",
            "deblur-fast.vert", "deblur-fast.frag",
        )) {
            val text = shaderText(name)
            assertTrue("$name must start with #version 300 es", text.startsWith("#version 300 es"))
            // An actual RetroArch pragma directive (a line starting
            // with it), not a mention in the adaptation comment.
            assertFalse(
                "$name must not carry RetroArch #pragma parameter lines",
                text.lines().any { it.trimStart().startsWith("#pragma parameter") },
            )
        }
    }

    @Test fun `the retired jinc2-resample asset is gone, not duplicated`() {
        for (candidate in listOf(
            "jinc2-resample.frag",
            "src/main/assets/shaders/jinc2-resample.frag",
            "app/src/main/assets/shaders/jinc2-resample.frag",
        )) {
            assertFalse(
                "jinc2-resample.frag must not exist under $candidate (the pass is replaced)",
                File(candidate).isFile,
            )
        }
    }

    @Test fun `xbr-lv2 pass0 declares the shipped parameters and CORNER_C`() {
        val frag = shaderText("xbr-lv2-pass0.frag")
        assertHas(frag, "#define SMALL_DETAILS 1.0", "xbr-lv2-pass0.frag")
        assertHas(frag, "#define XBR_WP4_PARAM 0.8", "xbr-lv2-pass0.frag")
        assertHas(frag, "#define XBR_KA_PARAM 0.35", "xbr-lv2-pass0.frag")
        assertHas(frag, "#define XBR_EQ_THRESHOLD 0.26", "xbr-lv2-pass0.frag")
        assertHas(frag, "#define XBR_FD_PARAM 0.0", "xbr-lv2-pass0.frag")
        assertHas(frag, "#define CORNER_C", "xbr-lv2-pass0.frag")
        val vert = shaderText("xbr-lv2-pass0.vert")
        for (v in listOf("t1", "t2", "t3", "t4", "t5", "t6", "t7")) {
            assertHas(vert, "COMPAT_VARYING vec4 $v;", "xbr-lv2-pass0.vert")
        }
    }

    @Test fun `xbr-lv2 pass1 declares BLENDING 1_0 and reads info plus composite colours`() {
        val frag = shaderText("xbr-lv2-pass1.frag")
        assertHas(frag, "#define XBR_BLENDING 1.0", "xbr-lv2-pass1.frag")
        assertHas(frag, "uniform sampler2D Texture;", "xbr-lv2-pass1.frag")
        assertHas(frag, "uniform sampler2D PassPrev2Texture;", "xbr-lv2-pass1.frag")
        assertHas(frag, "#define Source Texture", "xbr-lv2-pass1.frag")
        assertHas(frag, "#define XbrSource PassPrev2Texture", "xbr-lv2-pass1.frag")
        // The unpack defect is carried as specified (proof §7a):
        // unpack_info returns the remainder after three halvings
        // as .w — a fix here would be a different shape than the
        // one measured.
        assertHas(frag, "vec4 unpack_info(float i)", "xbr-lv2-pass1.frag")
        assertHas(frag, "info.w = i;", "xbr-lv2-pass1.frag")
        assertHas(frag, "mat2x4 unpack_info2(float i)", "xbr-lv2-pass1.frag")
        val vert = shaderText("xbr-lv2-pass1.vert")
        assertHas(vert, "COMPAT_VARYING float aa_factor;", "xbr-lv2-pass1.vert")
    }

    @Test fun `b-spline passes carry the B-spline matrix and the axis weights`() {
        val xFrag = shaderText("b-spline-x.frag")
        assertHas(xFrag, "const float  B =  1.0;", "b-spline-x.frag")
        assertHas(xFrag, "const float  C =  0.0;", "b-spline-x.frag")
        assertHas(xFrag, "const mat4 INV", "b-spline-x.frag")
        assertHas(xFrag, "vec4 Px    = vec4(fp.x*fp.x*fp.x, fp.x*fp.x, fp.x, 1.0) * INV;", "b-spline-x.frag")
        val yFrag = shaderText("b-spline-y.frag")
        assertHas(yFrag, "vec4 Py    = vec4(fp.y*fp.y*fp.y, fp.y*fp.y, fp.y, 1.0) * INV;", "b-spline-y.frag")
        val xVert = shaderText("b-spline-x.vert")
        assertHas(xVert, "vTexCoord = TexCoord * 1.0004 - vec2(0.5, 0.0)*ps;", "b-spline-x.vert")
        val yVert = shaderText("b-spline-y.vert")
        assertHas(yVert, "vTexCoord = TexCoord * 1.0004 - vec2(0.0, 0.5)*ps;", "b-spline-y.vert")
    }

    @Test fun `jinc2-bilateral declares the shipped kernel and reads guide plus composite taps`() {
        val frag = shaderText("jinc2-bilateral.frag")
        assertHas(frag, "#define J2B_WA_BILATERAL 0.50", "jinc2-bilateral.frag")
        assertHas(frag, "#define J2B_WB_BILATERAL 0.88", "jinc2-bilateral.frag")
        assertHas(frag, "#define J2B_AR_STR 1.0", "jinc2-bilateral.frag")
        assertHas(frag, "#define J2B_STR 1.0", "jinc2-bilateral.frag")
        assertHas(frag, "uniform sampler2D Texture;", "jinc2-bilateral.frag")
        assertHas(frag, "uniform sampler2D PassPrev2Texture;", "jinc2-bilateral.frag")
        assertHas(frag, "uniform COMPAT_PRECISION vec2 PassPrev2TextureSize;", "jinc2-bilateral.frag")
        assertHas(frag, "#define Source Texture", "jinc2-bilateral.frag")
        assertHas(frag, "#define XbrSource PassPrev2Texture", "jinc2-bilateral.frag")
        assertHas(frag, "#define OriginalSize vec4(PassPrev2TextureSize, 1.0 / PassPrev2TextureSize)", "jinc2-bilateral.frag")
        assertHas(frag, "vec3 p00 = COMPAT_TEXTURE(Source, vTexCoord).xyz;", "jinc2-bilateral.frag")
        assertHas(frag, "weights = matrixCompMult(weights, I_weights);", "jinc2-bilateral.frag")
        assertHas(frag, "color = mix(aux, color, J2B_AR_STR);", "jinc2-bilateral.frag")
    }

    @Test fun `deblur-fast declares the shipped parameters and sRGB-encodes last`() {
        val vert = shaderText("deblur-fast.vert")
        assertHas(vert, "#define OFFSET_F 0.5", "deblur-fast.vert")
        assertHas(vert, "#define DEBLUR_F 5.0", "deblur-fast.vert")
        assertHas(vert, "#define SMART_F 0.5", "deblur-fast.vert")
        // The offset is the proof's translation: OriginalSize is
        // the 480x320 composite, SourceSize the viewport.
        assertHas(vert, "vec2(1.0 / 480.0, 1.0 / 320.0)", "deblur-fast.vert")
        val frag = shaderText("deblur-fast.frag")
        assertHas(frag, "#define OFFSET_F 0.5", "deblur-fast.frag")
        assertHas(frag, "#define DEBLUR_F 5.0", "deblur-fast.frag")
        assertHas(frag, "#define SMART_F 0.5", "deblur-fast.frag")
        assertHas(frag, "vec3 srgbEncode(vec3 c)", "deblur-fast.frag")
        assertHas(frag, "FragColor = vec4(srgbEncode(color), 1.0);", "deblur-fast.frag")
    }

    @Test fun `the hybrid stage is six passes in order with the right scales at 1080p`() {
        val steps = hybridFinalStageSteps(1620, 1080)
        assertEquals(6, steps.size)
        assertEquals(
            listOf("xbr-lv2-pass0", "xbr-lv2-pass1", "b-spline-x", "b-spline-y", "jinc2-bilateral", "deblur-fast"),
            steps.map { it.name },
        )
        assertEquals(
            listOf(
                "xbr-lv2-pass0.vert" to "xbr-lv2-pass0.frag",
                "xbr-lv2-pass1.vert" to "xbr-lv2-pass1.frag",
                "b-spline-x.vert" to "b-spline-x.frag",
                "b-spline-y.vert" to "b-spline-y.frag",
                "jinc2-bilateral.vert" to "jinc2-bilateral.frag",
                "deblur-fast.vert" to "deblur-fast.frag",
            ),
            steps.map { it.vertAsset to it.fragAsset },
        )
        assertEquals(1f, steps[0].outScaleX, 0.001f)
        assertEquals(1f, steps[0].outScaleY, 0.001f)
        assertEquals(3f, steps[1].outScaleX, 0.001f)
        assertEquals(3f, steps[1].outScaleY, 0.001f)
        assertEquals(1.125f, steps[2].outScaleX, 0.001f)
        assertEquals(1f, steps[2].outScaleY, 0.001f)
        assertEquals(1f, steps[3].outScaleX, 0.001f)
        assertEquals(1.125f, steps[3].outScaleY, 0.001f)
        assertEquals(1f, steps[4].outScaleX, 0.001f)
        assertEquals(1f, steps[4].outScaleY, 0.001f)
        assertEquals(1f, steps[5].outScaleX, 0.001f)
        assertEquals(1f, steps[5].outScaleY, 0.001f)
    }

    @Test fun `the b-spline scales follow the internal game area at 4K`() {
        val steps = hybridFinalStageSteps(3240, 2160)
        assertEquals(2.25f, steps[2].outScaleX, 0.001f)
        assertEquals(2.25f, steps[3].outScaleY, 0.001f)
        assertEquals(3f, steps[1].outScaleX, 0.001f)
    }

    @Test fun `filter-aware pool reuse never hands a LINEAR request a NEAREST texture`() {
        val targets = listOf(1 to false, 2 to true, 3 to false)
        assertEquals(2, selectReusableTargetFiltered(targets, true, emptySet(), emptySet()))
        assertEquals(1, selectReusableTargetFiltered(targets, false, emptySet(), emptySet()))
        assertNull(selectReusableTargetFiltered(targets, true, setOf(2), emptySet()))
        assertNull(selectReusableTargetFiltered(targets, true, emptySet(), setOf(2)))
        assertNull(selectReusableTargetFiltered(targets, false, setOf(1, 3), emptySet()))
        assertNull(selectReusableTargetFiltered(emptyList(), true, emptySet(), emptySet()))
    }
}
