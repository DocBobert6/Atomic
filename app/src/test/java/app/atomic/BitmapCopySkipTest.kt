package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — bitmap-copy skip tests (alpha.27, audit group 4, P4).
//
// The per-frame Bitmap.createBitmap copy in DisplayRenderer.setFrame
// is dead weight on the layer path, so the player skips it when the
// layer chain will draw the frame (see shouldSkipBitmapCopy). These
// tests pin the skip decision and the gate behaviour the skip path
// relies on. The wiring itself — GameGlView's effect calling
// noteFrameLanded instead of setFrame — needs the Android view and
// is verified by inspection + the CI build, not here: noteFrameLanded
// makes exactly the gate call setFrame makes (frameGate.
// onFrameLanded), so the two tests below drive the gate through the
// same two call orders and assert the same once-per-frame request.
// SPDX-License-Identifier: GPL-3.0-or-later
class BitmapCopySkipTest {

    // The skip decision is a conjunction of four conditions: layers
    // on, a GL renderer bound, the chain not failed, and a layer
    // frame actually pending for this frame. Exactly one of the 16
    // combinations skips; every other combination copies.
    @Test
    fun truthTableSkipsInExactlyOneCombination() {
        var skips = 0
        for (layers in booleanArrayOf(false, true)) {
            for (glReady in booleanArrayOf(false, true)) {
                for (glFailed in booleanArrayOf(false, true)) {
                    for (pending in booleanArrayOf(false, true)) {
                        if (shouldSkipBitmapCopy(layers, glReady, glFailed, pending)) {
                            skips++
                            assertTrue(layers)
                            assertTrue(glReady)
                            assertFalse(glFailed)
                            assertTrue(pending)
                        }
                    }
                }
            }
        }
        assertEquals(1, skips)
    }

    // Layers off: always copy — the Phase 1 chain reads the
    // bitmap every frame.
    @Test
    fun layersOffAlwaysCopies() {
        for (glReady in booleanArrayOf(false, true)) {
            for (glFailed in booleanArrayOf(false, true)) {
                for (pending in booleanArrayOf(false, true)) {
                    assertFalse(shouldSkipBitmapCopy(false, glReady, glFailed, pending))
                }
            }
        }
    }

    // No GL renderer bound yet (before the first frame's view
    // exists): always copy — the first frames must land in the
    // pending slot, so the chain draws them once the view exists.
    @Test
    fun noGlRendererAlwaysCopies() {
        for (glFailed in booleanArrayOf(false, true)) {
            for (pending in booleanArrayOf(false, true)) {
                assertFalse(shouldSkipBitmapCopy(true, false, glFailed, pending))
            }
        }
    }

    // GL chain failed: always copy — the chain draws nothing (the
    // player shows the error and stops the session), so a frame
    // already in flight still copies instead of being skipped into
    // a slot nothing reads.
    @Test
    fun glFailedAlwaysCopies() {
        for (pending in booleanArrayOf(false, true)) {
            assertFalse(shouldSkipBitmapCopy(true, true, true, pending))
        }
    }

    // No layer frame pending for this frame (the session's layer
    // fetch failed): always copy — onDrawFrame degrades to the
    // Phase 1 chain from the composited Bitmap, so the bitmap must
    // be this frame's, not a stale one. A persistent fetch failure
    // therefore keeps copying every frame instead of freezing.
    @Test
    fun noLayerFramePendingAlwaysCopies() {
        assertFalse(shouldSkipBitmapCopy(true, true, false, false))
    }

    // The one skipping combination: layers on, GL bound, chain
    // healthy, layer frame pending.
    @Test
    fun layerPathSkipsTheCopy() {
        assertTrue(shouldSkipBitmapCopy(true, true, false, true))
    }

    // The skip path still completes the frame gate exactly like
    // setFrame does: session completes first, then the landed call
    // (noteFrameLanded) requests exactly once.
    @Test
    fun skipPathGateRequestsOnceSessionFirst() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        assertFalse(gate.onFrameLanded())
        assertFalse(gate.onFrameComplete())
    }

    // Racy order: the landed call (noteFrameLanded) fires before
    // the session completes. The landed call alone must NOT request;
    // the request fires exactly once, when the frame completes.
    @Test
    fun skipPathGateRequestsOnceLandedFirst() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameLanded())
        assertTrue(gate.onFrameComplete())
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameLanded())
    }
}
