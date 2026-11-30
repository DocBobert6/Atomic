package app.atomic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Alpha.67 (M1) — the ablation group table and toggle state:
// eleven groups with distinct keys and labels, the default
// all-off, set / unset / clear, the export-key order, and the
// timer-query extension check.
// SPDX-License-Identifier: GPL-3.0-or-later
class M1AblationTest {

    @Before
    fun clearState() {
        M1Ablation.clearAll()
    }

    @After
    fun resetState() {
        M1Ablation.clearAll()
    }

    @Test
    fun `eleven groups with distinct keys and labels`() {
        assertEquals(11, M1Group.entries.size)
        assertEquals(11, M1Group.entries.map { it.key }.toSet().size)
        assertEquals(11, M1Group.entries.map { it.label }.toSet().size)
    }

    @Test
    fun `group keys name the pass groups`() {
        val keys = M1Group.entries.map { it.key }
        assertTrue(keys.contains("layer-scalefx"))
        assertTrue(keys.contains("composite"))
        assertTrue(keys.contains("xbr-lv2-pass0"))
        assertTrue(keys.contains("xbr-lv2-pass1"))
        assertTrue(keys.contains("b-spline-x"))
        assertTrue(keys.contains("b-spline-y"))
        assertTrue(keys.contains("jinc2-bilateral"))
        assertTrue(keys.contains("deblur-fast"))
        assertTrue(keys.contains("rcas"))
        assertTrue(keys.contains("dither"))
        assertTrue(keys.contains("deband"))
    }

    @Test
    fun `nothing is skipped by default`() {
        assertTrue(M1Ablation.skipped.isEmpty())
        assertTrue(M1Ablation.skippedKeys().isEmpty())
        for (group in M1Group.entries) {
            assertFalse(M1Ablation.isSkipped(group))
        }
    }

    @Test
    fun `setSkipped skips and un-skips one group`() {
        M1Ablation.setSkipped(M1Group.RCAS, true)
        assertTrue(M1Ablation.isSkipped(M1Group.RCAS))
        assertFalse(M1Ablation.isSkipped(M1Group.COMPOSITE))
        assertEquals(listOf("rcas"), M1Ablation.skippedKeys())
        M1Ablation.setSkipped(M1Group.RCAS, false)
        assertFalse(M1Ablation.isSkipped(M1Group.RCAS))
        assertTrue(M1Ablation.skippedKeys().isEmpty())
    }

    @Test
    fun `skippedKeys follow group order`() {
        M1Ablation.setSkipped(M1Group.RCAS, true)
        M1Ablation.setSkipped(M1Group.LAYER_SCALEX, true)
        M1Ablation.setSkipped(M1Group.DITHER, true)
        assertEquals(
            listOf("layer-scalefx", "rcas", "dither"),
            M1Ablation.skippedKeys(),
        )
    }

    @Test
    fun `clearAll un-skips every group`() {
        for (group in M1Group.entries) {
            M1Ablation.setSkipped(group, true)
        }
        assertEquals(11, M1Ablation.skipped.size)
        M1Ablation.clearAll()
        assertTrue(M1Ablation.skipped.isEmpty())
    }

    @Test
    fun `timer query extension is detected by its exact name`() {
        assertTrue(
            timerQueryExtensionAvailable(
                listOf("GL_OES_vertex_array_object", "GL_EXT_disjoint_timer_query"),
            ),
        )
        assertFalse(timerQueryExtensionAvailable(emptyList()))
        assertFalse(timerQueryExtensionAvailable(listOf("GL_OES_vertex_array_object")))
        assertFalse(timerQueryExtensionAvailable(listOf("GL_EXT_disjoint_timer_query2")))
        assertFalse(timerQueryExtensionAvailable(listOf("gl_ext_disjoint_timer_query")))
    }
}
