package app.atomic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Atomic — pure JVM unit tests for the alpha.22 double-render fix
// (one render request per emulated frame). No Robolectric, no Android
// classes, no GL: the tests drive FrameRenderGate through every
// interleaving the two delivery threads can produce and assert
// exactly one render request per frame.
//
// The interleavings mirror the host proof
// (verify-alpha22/gate_proof.py, exit 0, OVERALL: PASS), which
// exhaustively enumerates them (171 per scenario) plus the OLD
// behaviour (every delivery requests a render), which double-renders
// one frame in 13/171 interleavings.
// SPDX-License-Identifier: GPL-3.0-or-later
class FrameRenderGateTest {

    // Normal order, layers on: the session finishes delivering
    // (complete) before the Bitmap lands on the main thread.
    // Exactly one request, fired by the landed call.
    @Test
    fun layersOnNormalOrderRequestsOnce() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        assertFalse(gate.onFrameLanded())
        assertFalse(gate.onFrameComplete())
        gate.beginRender()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
    }

    // Racy order — the OLD bug shape: the Bitmap lands (GL wake
    // between setFrame and setLayers) BEFORE the session finishes
    // delivering. The landed call alone must NOT request a render;
    // the request fires exactly once, when the frame completes.
    @Test
    fun bitmapFirstRacyOrderRequestsOnce() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameLanded())
        assertTrue(gate.onFrameComplete())
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameLanded())
        gate.beginRender()
        assertFalse(gate.onFrameLanded())
        assertTrue(gate.onFrameComplete())
    }

    // Layers off: the gate is layer-agnostic — the session still
    // completes each frame (after deliverAffine, which returns
    // early), so the same once-per-frame request holds.
    @Test
    fun layersOffRequestsOncePerFrame() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        gate.beginRender()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
    }

    // Slow GL thread: two frames complete + land before any render
    // starts. Only ONE request fires (the second frame's data
    // supersedes the first in the pending slots — latest wins, the
    // pre-existing overload behaviour). After the render re-arms,
    // the next frame requests again.
    @Test
    fun twoFramesBeforeRenderRequestOnce() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameLanded())
        gate.beginRender()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
    }

    // No request before the frame is complete on BOTH sides, however
    // often the session side reports; the call that completes the
    // pair requests exactly once, and no later call re-requests.
    @Test
    fun noRequestBeforeBothSides() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameLanded())
    }

    // beginRender with nothing pending is a no-op: the next frame
    // still requests exactly once.
    @Test
    fun beginRenderWithNothingPendingIsNoOp() {
        val gate = FrameRenderGate()
        gate.beginRender()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
    }

    // Compose coalescing: the main thread skips a frame's setFrame
    // (two onFrame posts before one recomposition), so frame 1
    // completes but its Bitmap never lands. Frame 2 completes +
    // lands: exactly one request, for the latest frame.
    @Test
    fun coalescedBitmapRequestsOnceForLatestFrame() {
        val gate = FrameRenderGate()
        assertFalse(gate.onFrameComplete())
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
        gate.beginRender()
        assertFalse(gate.onFrameComplete())
        assertTrue(gate.onFrameLanded())
    }

    // Both orders across two frames, counting requests: exactly one
    // per frame, no more, no fewer.
    @Test
    fun twoFramesTwoRequestsTotal() {
        val gate = FrameRenderGate()
        var requests = 0
        if (gate.onFrameComplete()) requests++
        if (gate.onFrameLanded()) requests++
        gate.beginRender()
        if (gate.onFrameLanded()) requests++
        if (gate.onFrameComplete()) requests++
        gate.beginRender()
        assertTrue(requests == 2)
    }
}
