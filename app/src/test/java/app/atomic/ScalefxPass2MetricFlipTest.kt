package app.atomic

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.45 — ScaleFX pass-2 metric-flip fix, pinned at the shader
// sources.
//
// The defect (alpha.6, still shipped in alpha.44): pass 2 sampled
// the metric texture (pass 0 output, flipped once vs the source)
// and the strength texture (pass 1 output, unflipped) at the same
// texcoords t1/t2/t3, so it combined strength(row r) with
// metric(row H−1−r) — the vertically mirrored pixel's metric.
// The fix: the vertex shader mirrors each of t1/t2/t3 into
// m1/m2/m3 (flipping the base v AND the ±dy neighbour offsets),
// and the fragment shader samples the metric at m1/m2/m3 while
// the strength stays at t1/t2/t3. The host proof
// (fine-lines/metric-flip-proof/PROOF-RESULT-METRIC-FLIP.md §6)
// proves the direction: on the asymmetric two-colour corner the
// shipped chain draws the wrong junction colour (128 LSB at 3x,
// 58 LSB at 2x) and the fixed chain equals the ground truth
// exactly. These tests pin the source shape so a future shader
// touch cannot silently reintroduce the single-varying form.
//
// The shaders are found where the test runs: the pure runner
// copies them next to the compiled tests, and Gradle unit tests
// run with the app/ module directory as the working directory.
// If they are nowhere to be found, the tests assume-away instead
// of failing on a missing file — the shader text is what is
// pinned, not the working directory.
// SPDX-License-Identifier: GPL-3.0-or-later
class ScalefxPass2MetricFlipTest {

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

    private fun vertText(): String = shaderFile("scalefx-pass2.vert").readText()
    private fun fragText(): String = shaderFile("scalefx-pass2.frag").readText()

    @Test
    fun `vert declares the mirrored varyings m1 m2 m3`() {
        val vert = vertText()
        for (v in listOf("m1", "m2", "m3")) {
            assertTrue(
                "scalefx-pass2.vert must declare COMPAT_VARYING vec4 $v",
                "COMPAT_VARYING vec4 $v;" in vert,
            )
        }
    }

    @Test
    fun `vert mirrors each of t1 t2 t3 individually`() {
        val vert = vertText()
        assertTrue(
            "m1 must flip the y of t1 (base v and -dy offset)",
            "m1 = vec4(t1.xyz, 1.0 - t1.w);" in vert,
        )
        assertTrue(
            "m2 must flip the y of t2 (base v)",
            "m2 = vec4(t2.xyz, 1.0 - t2.w);" in vert,
        )
        assertTrue(
            "m3 must flip the y of t3 (base v and +dy offset)",
            "m3 = vec4(t3.xyz, 1.0 - t3.w);" in vert,
        )
    }

    @Test
    fun `frag declares the mirrored varyings m1 m2 m3`() {
        val frag = fragText()
        for (v in listOf("m1", "m2", "m3")) {
            assertTrue(
                "scalefx-pass2.frag must declare COMPAT_VARYING vec4 $v",
                "COMPAT_VARYING vec4 $v;" in frag,
            )
        }
    }

    @Test
    fun `frag samples the metric at the mirrored coords`() {
        val frag = fragText()
        assertTrue(
            "metric row A/B must be sampled at m1",
            "TEXm(m1.xw)" in frag && "TEXm(m1.yw)" in frag,
        )
        assertTrue(
            "metric row D/E/F must be sampled at m2",
            "TEXm(m2.xw)" in frag && "TEXm(m2.yw)" in frag && "TEXm(m2.zw)" in frag,
        )
        assertTrue(
            "metric row G/H/I must be sampled at m3",
            "TEXm(m3.xw)" in frag && "TEXm(m3.yw)" in frag && "TEXm(m3.zw)" in frag,
        )
    }

    @Test
    fun `frag never samples the metric at the unmirrored coords`() {
        val frag = fragText()
        assertFalse(
            "the metric must never be sampled at t1/t2/t3 (that is the defect)",
            "TEXm(t1" in frag || "TEXm(t2" in frag || "TEXm(t3" in frag,
        )
    }

    @Test
    fun `frag strength still sampled at t1 t2 t3`() {
        val frag = fragText()
        for ((row, coords) in listOf(
            "t1" to listOf("TEXs(t1.xw)", "TEXs(t1.yw)", "TEXs(t1.zw)"),
            "t2" to listOf("TEXs(t2.xw)", "TEXs(t2.yw)", "TEXs(t2.zw)"),
            "t3" to listOf("TEXs(t3.xw)", "TEXs(t3.yw)", "TEXs(t3.zw)"),
        )) {
            for (sample in coords) {
                assertTrue("strength $row must still be sampled at $sample", sample in frag)
            }
        }
    }

    @Test
    fun `non-ES branch negates the metric y offsets only`() {
        val frag = fragText()
        // The #else branch is dead code on Android (GL_ES is always
        // defined) but carries the same fix for parity: the metric's
        // top row is at +1 and its bottom row at -1, the mirror of
        // the shipped -1/+1, while the strength rows are unchanged.
        assertTrue("metric top row must be at y +1", "TEXm(-1, 1)" in frag)
        assertTrue("metric top row must be at y +1", "TEXm( 0, 1)" in frag)
        assertTrue("metric bottom row must be at y -1", "TEXm(-1,-1)" in frag)
        assertTrue("metric bottom row must be at y -1", "TEXm( 0,-1)" in frag)
        assertTrue("strength top row stays at y -1", "TEXs(-1,-1)" in frag)
        assertTrue("strength bottom row stays at y +1", "TEXs(-1, 1)" in frag)
    }
}
