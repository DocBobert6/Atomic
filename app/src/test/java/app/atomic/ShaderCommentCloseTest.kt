package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.65 — shader block-comment guard: no shipped shader may
// close a block comment mid-line with comment text after it.
//
// The defect (alpha.63, three games black-screened): the OAM
// fragment shader's fetchTexel doc comment carried
// `SPRITE_XBASE_*/SPRITE_YBASE_*` — the `*/` closed the comment
// early, and the rest of the line (`SPRITE_YBASE_* + LOAD_16
// path ...`) was parsed as code, so the shader failed to compile
// on the device and getProgram threw the chain into failGl. The
// host compiler (glslangValidator, installed 2026-11-21) finds
// it; this test is the in-tree guard so the class can never
// recur unnoticed. GLSL block comments do not nest (unlike
// Kotlin), so ANY `*/` inside a comment ends it.
//
// The rule, per line: a `*/` must be the last non-whitespace on
// its line (a closer line, or the end of a comment's last text
// line), unless a `//` precedes it on that line (a line comment
// swallows it). Every shipped shader satisfies this after the
// fix; the OAM fragment is named explicitly so a runner that
// stops copying it fails loudly instead of silently passing on
// the rest.
//
// Honest ceiling (same as ShaderPrecisionOrderTest): this is a
// source guard, not a real GLSL compile — CI unit tests run on
// the JVM and never compile GLSL. The host proof is
// glslangValidator over every shader in the tree.
// SPDX-License-Identifier: GPL-3.0-or-later
class ShaderCommentCloseTest {

    private fun shaderDir(): File {
        val candidates = listOf(
            "src/main/assets/shaders",
            "app/src/main/assets/shaders",
            ".",
        )
        for (candidate in candidates) {
            val dir = File(candidate)
            if (dir.isDirectory &&
                dir.listFiles()?.any { it.name.endsWith(".frag") } == true
            ) {
                return dir
            }
        }
        assumeTrue("no shader directory found under any known path", false)
        error("unreachable")
    }

    private fun shaderFiles(): List<File> {
        val dir = shaderDir()
        val files = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".frag") || it.name.endsWith(".vert")) }
            ?.sortedBy { it.name }
            ?: emptyList()
        assumeTrue("no .frag/.vert files found in ${dir.path}", files.isNotEmpty())
        return files
    }

    /**
     * A block-comment close that does not end its line (ignoring
     * trailing whitespace) closes the comment early — everything
     * after it on the line, and the comment's remaining lines,
     * are parsed as code. Returns the offending line numbers.
     */
    internal fun earlyCloses(text: String): List<Int> {
        val bad = ArrayList<Int>()
        text.lines().forEachIndexed { index, line ->
            var from = 0
            while (true) {
                val close = line.indexOf("*/", from)
                if (close == -1) break
                val slashSlash = line.indexOf("//")
                val inLineComment = slashSlash != -1 && slashSlash < close
                val after = line.substring(close + 2)
                if (!inLineComment && after.isNotBlank()) {
                    bad.add(index + 1)
                    break
                }
                from = close + 2
            }
        }
        return bad
    }

    @Test fun `no shader closes a block comment early`() {
        val files = shaderFiles()
        assertTrue(
            "oam-affine-upscale-2x.frag must be among the shaders checked",
            files.any { it.name == "oam-affine-upscale-2x.frag" },
        )
        for (file in files) {
            val bad = earlyCloses(file.readText())
            assertTrue("${file.name}: block comment closes early on lines $bad", bad.isEmpty())
        }
    }

    @Test fun `the oam comment defect is caught by the rule`() {
        // The exact alpha.63 text: `*/` mid-line with comment
        // prose after it. The guard must flag it, so a future
        // rewording that reintroduces it fails here, not on
        // Robert's device.
        val defective = " * tile area starts at VRAM+0x10000. Mirrors the core's\n" +
            " * SPRITE_XBASE_*/SPRITE_YBASE_* + LOAD_16 path and the proof's\n" +
            " * fetch_texel.\n" +
            " */\n"
        assertTrue(earlyCloses(defective) == listOf(2))
        // And the shipped wording passes it.
        val fixed = " * tile area starts at VRAM+0x10000. Mirrors the core's\n" +
            " * sprite-base fetch + LOAD_16 path and the proof's\n" +
            " * fetch_texel.\n" +
            " */\n"
        assertTrue(earlyCloses(fixed).isEmpty())
    }
}
