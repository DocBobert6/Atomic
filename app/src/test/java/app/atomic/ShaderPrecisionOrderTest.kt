package app.atomic

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

// Alpha.47 — shader precision-order guard: no shipped shader may
// use COMPAT_PRECISION before its #define.
//
// The defect (alpha.46, every game with layers ON): all six new
// hybrid fragment shaders declared
// `out COMPAT_PRECISION vec4 FragColor;` BEFORE the
// `#define COMPAT_PRECISION mediump` line, so at the `out` line
// the macro was an undefined identifier and Mali's compiler
// (Pixel 10a) rejected the declaration:
// "0:61: L0001: Invalid qualifier 'out' for interface block"
// (xbr-lv2-pass0.frag:61 vs define at 74; pass1 58 vs 71;
// b-spline-x/y 39 vs 52; jinc2-bilateral 71 vs 84; deblur-fast
// 57 vs 70). Pass0 dies on the first frame of the layer chain,
// so every game showed the graphics error. The fix moves the
// precision block above the `out` line in all six frags.
//
// The guard is a source-order check, not a real GLSL compile:
// there is no glslangValidator/glslc in the sandbox, the host
// proof is Python/numpy and never compiles GLSL, and CI unit
// tests run on the JVM and never compile GLSL. Device compile
// remains Robert's gate.
//
// The shaders are found where the test runs: the pure runner
// copies them next to the compiled tests, and Gradle unit tests
// run with the app/ module directory as the working directory.
// If they are nowhere to be found, the tests assume-away instead
// of failing on a missing file — the shader text is what is
// pinned, not the working directory.
// SPDX-License-Identifier: GPL-3.0-or-later
class ShaderPrecisionOrderTest {

    companion object {
        // The six alpha.46 hybrid fragment shaders — the regression
        // files. They must be among the shaders checked, so a
        // runner that stops copying one of them fails loudly
        // instead of silently passing on the rest.
        val HYBRID_FRAGS = listOf(
            "xbr-lv2-pass0.frag",
            "xbr-lv2-pass1.frag",
            "b-spline-x.frag",
            "b-spline-y.frag",
            "jinc2-bilateral.frag",
            "deblur-fast.frag",
        )
        // GLSL ES type names, used to find where an `out`
        // declaration's qualifiers end and its type begins.
        val GLSL_TYPES = setOf(
            "float", "int", "uint", "bool",
            "vec2", "vec3", "vec4",
            "ivec2", "ivec3", "ivec4",
            "uvec2", "uvec3", "uvec4",
            "bvec2", "bvec3", "bvec4",
            "mat2", "mat3", "mat4",
            "sampler2D", "samplerCube",
        )
        val WORD = Regex("[A-Za-z_][A-Za-z0-9_]*")
        val MACRO_LIKE = Regex("[A-Z][A-Z0-9_]*")
        val DEFINE_COMPAT = Regex("^\\s*#\\s*define\\s+COMPAT_PRECISION\\b")
        val DEFINE_ANY = Regex("^\\s*#\\s*define\\s+([A-Za-z_][A-Za-z0-9_]*)")
        val UNDEF_COMPAT = Regex("^\\s*#\\s*undef\\s+COMPAT_PRECISION\\b")
        val USE_COMPAT = Regex("\\bCOMPAT_PRECISION\\b")
        val OUT_DECL = Regex("\\bout\\b")
        val LAYOUT = Regex("layout\\s*\\([^)]*\\)")
    }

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

    /** Strip //- and /* */-comments; GLSL has no string literals. */
    internal fun stripComments(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var inBlock = false
        for (raw in lines) {
            var line = raw
            if (inBlock) {
                val end = line.indexOf("*/")
                if (end == -1) {
                    out.add("")
                    continue
                }
                line = line.substring(end + 2)
                inBlock = false
            }
            while (true) {
                val blockStart = line.indexOf("/*")
                val lineStart = line.indexOf("//")
                if (blockStart != -1 && (lineStart == -1 || blockStart < lineStart)) {
                    val end = line.indexOf("*/", blockStart + 2)
                    if (end == -1) {
                        line = line.substring(0, blockStart)
                        inBlock = true
                        break
                    }
                    line = line.substring(0, blockStart) + " " + line.substring(end + 2)
                } else {
                    break
                }
            }
            val slash = line.indexOf("//")
            if (slash != -1) line = line.substring(0, slash)
            out.add(line)
        }
        return out
    }

    /** First use-before-define of COMPAT_PRECISION, or null. */
    internal fun firstUseBeforeDefine(code: List<String>): String? {
        var defined = false
        for ((index, line) in code.withIndex()) {
            if (DEFINE_COMPAT.containsMatchIn(line)) {
                defined = true
                continue
            }
            if (UNDEF_COMPAT.containsMatchIn(line)) {
                defined = false
                continue
            }
            if (USE_COMPAT.containsMatchIn(line) && !defined) {
                return "line ${index + 1}: $line".trim()
            }
        }
        return null
    }

    /** `out` declarations whose macro-like qualifiers were not yet #defined. */
    internal fun outQualifierViolations(code: List<String>): List<String> {
        val violations = mutableListOf<String>()
        val defined = mutableSetOf<String>()
        for ((index, line) in code.withIndex()) {
            DEFINE_ANY.find(line)?.let { defined.add(it.groupValues[1]) }
            if (UNDEF_COMPAT.containsMatchIn(line)) defined.remove("COMPAT_PRECISION")
            val outAt = OUT_DECL.find(line) ?: continue
            val afterOut = LAYOUT.replace(line.substring(outAt.range.last + 1), " ")
            val words = WORD.findAll(afterOut).map { it.value }.toList()
            val typeAt = words.indexOfFirst { it in GLSL_TYPES }
            if (typeAt == -1) continue
            for (qualifier in words.subList(0, typeAt)) {
                if (MACRO_LIKE.matches(qualifier) && qualifier !in defined) {
                    violations.add(
                        "line ${index + 1}: out qualifier '$qualifier' " +
                            "used before its #define: ${line.trim()}",
                    )
                }
            }
        }
        return violations
    }

    @Test
    fun `every shipped shader defines COMPAT_PRECISION before any use`() {
        val files = shaderFiles()
        // The sweep must see the whole set: a runner that copies
        // only some shaders must fail here, not pass on a subset.
        assertTrue(
            "expected at least 40 shipped shaders, found ${files.size}",
            files.size >= 40,
        )
        for (name in HYBRID_FRAGS) {
            assertTrue(
                "$name must be among the shaders checked",
                files.any { it.name == name },
            )
        }
        val failures = mutableListOf<String>()
        for (file in files) {
            val code = stripComments(file.readLines())
            firstUseBeforeDefine(code)?.let { failures.add("${file.name}: $it") }
        }
        if (failures.isNotEmpty()) {
            fail(
                "COMPAT_PRECISION used before its #define in:\n" +
                    failures.joinToString("\n"),
            )
        }
    }

    @Test
    fun `every out declaration uses only qualifiers defined before its line`() {
        val failures = mutableListOf<String>()
        for (file in shaderFiles()) {
            val code = stripComments(file.readLines())
            for (violation in outQualifierViolations(code)) {
                failures.add("${file.name}: $violation")
            }
        }
        if (failures.isNotEmpty()) {
            fail("out qualifier used before its #define in:\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun `the six hybrid frags declare out after the COMPAT_PRECISION define`() {
        for (name in HYBRID_FRAGS) {
            val file = File(shaderDir(), name)
            assertTrue("$name must exist in the shader directory", file.isFile)
            val code = stripComments(file.readLines())
            val defineAt = code.indexOfFirst { DEFINE_COMPAT.containsMatchIn(it) }
            val outAt = code.indexOfFirst {
                OUT_DECL.containsMatchIn(it) && USE_COMPAT.containsMatchIn(it)
            }
            assertTrue("$name must define COMPAT_PRECISION", defineAt != -1)
            assertTrue("$name must declare out COMPAT_PRECISION", outAt != -1)
            assertTrue(
                "$name: out COMPAT_PRECISION (line ${outAt + 1}) must come " +
                    "after #define COMPAT_PRECISION (line ${defineAt + 1})",
                defineAt < outAt,
            )
        }
    }
}
