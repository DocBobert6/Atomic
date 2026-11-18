package app.atomic

// Atomic — one render request per emulated frame (alpha.22 double-render fix).
//
// With per-layer framebuffers on, each emulated frame used to draw TWICE —
// once per chain — alternating ~59 Hz, which is the sky/HUD flicker Robert
// reported (V-Rally 3 + Kirby, 2026-11-18). Root cause: the session makes
// four back-to-back requestRender() calls per frame (setFrame, setLayers,
// setTiles, setAffine) and the GL thread can wake between them, drawing
// the Phase 1 chain from the composited Bitmap on one wake and the layer
// chain on the next.
//
// The deliveries arrive on TWO threads, which is why four requests were
// needed in the first place: the layer/tiles/affine frames land on the
// session thread, directly in the emulation loop; the composited Bitmap
// lands later on the main thread (Handler post + Compose state +
// LaunchedEffect -> setFrame). So neither side alone knows the frame is
// complete — the gate is the meeting point:
//
//   * The session calls [onFrameComplete] when it has finished
//     delivering a frame (after deliverAffine, the last delivery).
//   * The main thread calls [onFrameLanded] when the frame Bitmap
//     lands (in setFrame).
//   * A render is requested exactly once per frame, by whichever side
//     completes the frame second. The other three deliveries never
//     request a render on their own.
//   * The GL thread calls [beginRender] after reading the pending
//     slots and before running the chain, which re-arms the gate for
//     the next frame.
//
// The gate does NOT decide which chain runs — onDrawFrame's branch
// (layer chain iff a layer frame is pending, else the Phase 1 chain)
// is unchanged. It only guarantees the GL thread wakes once per
// frame, after every delivery for that frame has landed, so the
// render that follows sees the complete frame.
//
// Thread safety: all methods are @Synchronized, so the check-and-set
// in [maybeRequest] is atomic across the session, main and GL threads.
// The gate holds no frame data — only three booleans.
//
// Host proof: verify-alpha22/gate_proof.py exhaustively enumerates
// every real interleaving of the two delivery threads (171 per
// scenario: layers on / off / flaky) and asserts the invariants:
// a completed+landed frame always has a render queued, at most one
// request per render epoch, no request before the frame is complete,
// each frame's data rendered at most once. The same enumeration run
// against the OLD behaviour (every delivery requests) double-renders
// one frame in 13/171 interleavings — the proof is not vacuous.
class FrameRenderGate {

    /** Session finished delivering this frame (after deliverAffine). */
    private var frameComplete = false

    /** This frame's Bitmap landed (setFrame, main thread). */
    private var bitmapLanded = false

    /** A render is already queued for the current frame. */
    private var renderRequested = false

    /**
     * Session thread: the frame's deliveries are done. Returns true
     * iff this call caused a render request (i.e. the Bitmap had
     * already landed and no request was queued yet).
     */
    @Synchronized
    fun onFrameComplete(): Boolean {
        frameComplete = true
        return maybeRequest()
    }

    /**
     * Main thread: the frame Bitmap landed. Returns true iff this
     * call caused a render request (i.e. the session had already
     * finished delivering the frame and no request was queued yet).
     */
    @Synchronized
    fun onFrameLanded(): Boolean {
        bitmapLanded = true
        return maybeRequest()
    }

    /**
     * GL thread: a render is starting (slots already read into
     * locals). Re-arms the gate for the next frame. Must be called
     * after reading the pending slots and before running the chain,
     * so a frame completing mid-render still gets its own request.
     */
    @Synchronized
    fun beginRender() {
        frameComplete = false
        bitmapLanded = false
        renderRequested = false
    }

    private fun maybeRequest(): Boolean {
        if (!frameComplete || !bitmapLanded) return false
        if (renderRequested) return false
        renderRequested = true
        return true
    }
}
