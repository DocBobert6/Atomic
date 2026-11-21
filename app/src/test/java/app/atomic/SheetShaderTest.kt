package app.atomic

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Atomic — batched ScaleFX stamp: sheet shader source pins
// (alpha.59, pure Kotlin). The three new shaders are pinned at the
// real shader sources, the way DefaultFlipTest pins Settings.kt and
// ScalefxPass2MetricFlipTest pins the pass-2 shaders: the runner
// copies every shader next to the compiled tests, and Gradle unit
// tests run with the app/ module directory as the working directory.
// If a shader is nowhere to be found, the tests assume-away instead
// of failing on a missing file — the declaration is what is pinned,
// not the working directory. (The precision-order rule for the new
// fragment is covered by ShaderPrecisionOrderTest, which scans every
// .frag/.vert in the shader dir.)
// SPDX-License-Identifier: GPL-3.0-or-later

class SheetShaderTest {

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

    private fun sheetPass2Vert() = shaderFile("scalefx-sheet-pass2.vert").readText()

    private fun sheetPass4Vert() = shaderFile("scalefx-sheet-pass4.vert").readText()

    private fun sheetLayerPass4Frag() = shaderFile("scalefx-sheet-layer-pass4.frag").readText()

    @Test
    fun `sheet pass2 takes metric UVs from a second attribute`() {
        val src = sheetPass2Vert()
        assertTrue("TexCoord2 attribute", "COMPAT_ATTRIBUTE vec4 TexCoord2;" in src)
        assertTrue(
            "PassPrev2TextureSize uniform",
            "uniform COMPAT_PRECISION vec2 PassPrev2TextureSize;" in src,
        )
    }

    @Test
    fun `sheet pass2 metric offsets are p0-sheet texels with inverted y signs`() {
        val src = sheetPass2Vert()
        assertTrue(
            "m1 uses +dy2",
            "m1 = TexCoord2.xxxy + vec4( -dx2,   0., dx2,  dy2);" in src,
        )
        assertTrue(
            "m2 uses no dy2",
            "m2 = TexCoord2.xxxy + vec4( -dx2,   0., dx2,    0.);" in src,
        )
        assertTrue(
            "m3 uses -dy2",
            "m3 = TexCoord2.xxxy + vec4( -dx2,   0., dx2, -dy2);" in src,
        )
    }

    @Test
    fun `sheet pass2 does not mirror the metric across the whole texture`() {
        // The shipped pass-2 vertex mirrors t across the whole
        // texture (m = vec4(t.xyz, 1.0 - t.w)); in sheets that maps
        // to the wrong grid block (p0 blocks 18x18 vs p1 16x16).
        val src = sheetPass2Vert()
        assertFalse("no whole-texture mirror", "1.0 - t1.w" in src)
        assertFalse("no whole-texture mirror", "1.0 - t2.w" in src)
        assertFalse("no whole-texture mirror", "1.0 - t3.w" in src)
    }

    @Test
    fun `sheet pass4 passes the layer UVs through and computes no t1-t4`() {
        val src = sheetPass4Vert()
        assertTrue("TexCoord2 attribute", "COMPAT_ATTRIBUTE vec4 TexCoord2;" in src)
        assertTrue("TEX1 varying", "COMPAT_VARYING vec4 TEX1;" in src)
        assertTrue("TEX1 passthrough", "TEX1.xy = TexCoord2.xy;" in src)
        assertFalse("no t1 varying", "COMPAT_VARYING vec4 t1;" in src)
        assertFalse("no t1 computation", "t1 = TEX0.xxxy" in src)
        assertFalse("no t4 computation", "t4 = TEX0.xyxy" in src)
    }

    @Test
    fun `sheet layer pass4 declares PassPrev5TextureSize`() {
        val src = sheetLayerPass4Frag()
        assertTrue(
            "PassPrev5TextureSize declared",
            "uniform COMPAT_PRECISION vec2 PassPrev5TextureSize;" in src,
        )
        assertTrue("TEX1 varying", "COMPAT_VARYING vec4 TEX1;" in src)
    }

    @Test
    fun `sheet layer pass4 samples the layer at the layer UVs`() {
        val src = sheetLayerPass4Frag()
        assertTrue(
            "sel from the layer UVs, res scaled by the layer size",
            "vec4 sel = COMPAT_TEXTURE(PassPrev5Texture, vTexCoord2 + res / PassPrev5TextureSize);" in src,
        )
        assertTrue(
            "flag from the layer UVs",
            "float flag = COMPAT_TEXTURE(PassPrev5Texture, vTexCoord2).a;" in src,
        )
    }

    @Test
    fun `sheet layer pass4 does not scale res by the tag size`() {
        // The shipped form (res / SourceSize) is correct only
        // because the full chain's tag and layer are both 240x160;
        // the p3 sheet and the layer differ, so it would step the
        // wrong distance. (The header comment names the shipped
        // form, so pin the exact code line, not the bare string.)
        val src = sheetLayerPass4Frag()
        assertFalse(
            "no res / SourceSize in the sel sample",
            "vTexCoord + res / SourceSize.xy" in src,
        )
    }
}
