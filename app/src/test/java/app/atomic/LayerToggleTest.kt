package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Atomic — pure JVM unit tests for the layer toggle decision
// (Phase 2.1). No Robolectric, no Android classes, no GL: the
// tests cover every combination of the three inputs to
// resolveLayerMode(), so the renderer takes the layer path only
// when the preset wants it, the core supports it, and a layer frame
// actually arrived — anything else is the Phase 1 chain.
// SPDX-License-Identifier: GPL-3.0-or-later
class LayerToggleTest {

    @Test
    fun offWhenPresetOff() {
        assertEquals(LayerMode.OFF, resolveLayerMode(false, true, true))
        assertEquals(LayerMode.OFF, resolveLayerMode(false, true, false))
        assertEquals(LayerMode.OFF, resolveLayerMode(false, false, true))
        assertEquals(LayerMode.OFF, resolveLayerMode(false, false, false))
    }

    @Test
    fun layersWhenAllThreeHold() {
        assertEquals(LayerMode.LAYERS, resolveLayerMode(true, true, true))
    }

    @Test
    fun fallbackWhenCoreUnavailable() {
        assertEquals(LayerMode.FALLBACK, resolveLayerMode(true, false, true))
        assertEquals(LayerMode.FALLBACK, resolveLayerMode(true, false, false))
    }

    @Test
    fun fallbackWhenNoLayerFrame() {
        assertEquals(LayerMode.FALLBACK, resolveLayerMode(true, true, false))
    }
}
