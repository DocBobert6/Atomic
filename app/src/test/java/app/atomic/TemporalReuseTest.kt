package app.atomic

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

// Atomic — pure JVM unit tests for temporal stabilisation (Phase 3,
// item 5.5). No Robolectric, no Android classes, no GL.
//
// The E1 hash vectors are the oracle's values
// (verify-alpha19/temporal_proof.py E1, exit 0): the Kotlin hash
// must reproduce them exactly, so a drift in either implementation
// is caught, not shipped. The E2 truth table is the oracle's gate
// (temporal_proof.py E2, 15 cases) ported to the tracker, plus the
// tracker's own state rules (baseline, toggle flip, reset, actual
// producer correction — the 2.2 R2 pin: a predicted stamp that fell
// back to ScaleFX must be recorded as ScaleFX).
// SPDX-License-Identifier: GPL-3.0-or-later

class TemporalReuseTest {

    // ---------------------------------------------------------- helpers

    private fun zeroPlane(): ByteBuffer =
        ByteBuffer.allocateDirect(TEMPORAL_PLANE_BYTES)
            .order(ByteOrder.nativeOrder())

    private fun planeWithByte(off: Int, value: Byte): ByteBuffer {
        val buf = zeroPlane()
        buf.put(off, value)
        return buf
    }

    private fun planeWithTexel(x: Int, y: Int, r: Byte, g: Byte, b: Byte, flag: Byte): ByteBuffer {
        val buf = zeroPlane()
        val off = (y * 240 + x) * 4
        buf.put(off, r)
        buf.put(off + 1, g)
        buf.put(off + 2, b)
        buf.put(off + 3, flag)
        return buf
    }

    private fun hashesOf(plane: ByteBuffer): LongArray {
        val h = hashLayerPlane(plane)
        return LongArray(MOTION_LAYERS) { h }
    }

    private fun scalefxProducers(): IntArray = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }

    /** A field whose staticLayers are exactly [static]. */
    private fun fieldWith(static: BooleanArray): MotionField {
        val per = Array(MOTION_SCANLINES) { _ ->
            Array(MOTION_LAYERS) { i -> LayerMotion(0, 0, !static[i], null) }
        }
        return MotionField(per, static.copyOf(), static.any { !it })
    }

    private fun allStaticField(): MotionField =
        fieldWith(BooleanArray(MOTION_LAYERS) { true })

    /** Baseline (first) update, then the update under test. Returns the second decision. */
    private fun secondDecision(
        tracker: TemporalReuseTracker,
        field: MotionField?,
        hashes: LongArray,
        producers: IntArray,
        vramVersion: Int? = 7,
        epoch: Int? = 3,
        enabled: Boolean = true,
    ): BooleanArray {
        tracker.update(field, hashes, producers, vramVersion, epoch, enabled)
        return tracker.update(field, hashes, producers, vramVersion, epoch, enabled)
    }

    // ---------------------------------------------------------- E1: hash

    @Test
    fun zeroPlaneHashMatchesOracleVector() {
        assertEquals(0x1100fdb97cd50325L, hashLayerPlane(zeroPlane()))
    }

    @Test
    fun firstByteChangeMatchesOracleVector() {
        assertEquals(0x10290b97e42de3daL, hashLayerPlane(planeWithByte(0, 0xFF.toByte())))
    }

    @Test
    fun lastByteChangeMatchesOracleVector() {
        assertEquals(
            0x1100fcb97cd50172L,
            hashLayerPlane(planeWithByte(TEMPORAL_PLANE_BYTES - 1, 0x01)),
        )
    }

    @Test
    fun midTexelWhiteFlagMatchesOracleVector() {
        val plane = planeWithTexel(120, 80, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x80.toByte())
        // 0x9568df88a4db673c as a signed long (hex form exceeds
        // Long.MAX_VALUE, so the decimal two's-complement form,
        // the TileKey.kt FNV_OFFSET precedent).
        assertEquals(-7680643386505992388L, hashLayerPlane(plane))
    }

    @Test
    fun hashIsDeterministic() {
        val plane = planeWithTexel(10, 20, 0x12, 0x34, 0x56, 0x80.toByte())
        assertEquals(hashLayerPlane(plane), hashLayerPlane(plane))
    }

    @Test
    fun singleTexelChangeAnywhereDiffers() {
        val base = hashLayerPlane(zeroPlane())
        // First texel, last texel, and a flag-only change (coverage
        // bit) — the FNV-1a step is a bijection, so none can collide.
        assertTrue(hashLayerPlane(planeWithTexel(0, 0, 1, 0, 0, 0)) != base)
        assertTrue(hashLayerPlane(planeWithTexel(239, 159, 0, 0, 1, 0)) != base)
        assertTrue(hashLayerPlane(planeWithTexel(120, 80, 0, 0, 0, 0x80.toByte())) != base)
    }

    @Test
    fun hashRejectsShortBuffer() {
        val short = ByteBuffer.allocateDirect(100).order(ByteOrder.nativeOrder())
        try {
            hashLayerPlane(short)
            fail("expected IllegalArgumentException for a short buffer")
        } catch (e: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun hashLeavesPositionAndLimitAlone() {
        val plane = zeroPlane()
        plane.position(0)
        plane.limit(TEMPORAL_PLANE_BYTES)
        hashLayerPlane(plane)
        assertEquals(0, plane.position())
        assertEquals(TEMPORAL_PLANE_BYTES, plane.limit())
    }

    // ---------------------------------------------------------- E2: gate

    @Test
    fun firstFrameRendersEverything() {
        val tracker = TemporalReuseTracker()
        val out = tracker.update(allStaticField(), hashesOf(zeroPlane()), scalefxProducers(), 7, 3, true)
        assertTrue(out.all { !it })
    }

    @Test
    fun identicalSecondFrameReusesAll() {
        val tracker = TemporalReuseTracker()
        val out = secondDecision(tracker, allStaticField(), hashesOf(zeroPlane()), scalefxProducers())
        assertTrue(out.all { it })
    }

    @Test
    fun nullFieldMeansNoReuse() {
        val tracker = TemporalReuseTracker()
        val out = secondDecision(tracker, null, hashesOf(zeroPlane()), scalefxProducers())
        assertTrue(out.all { !it })
    }

    @Test
    fun nonStaticLayerDoesNotReuse() {
        val tracker = TemporalReuseTracker()
        val static = booleanArrayOf(true, false, true, true, true)
        val out = secondDecision(tracker, fieldWith(static), hashesOf(zeroPlane()), scalefxProducers())
        assertTrue(out[0])
        assertFalse(out[1])
        assertTrue(out[2])
        assertTrue(out[4])
    }

    @Test
    fun hashChangeBlocksOnlyThatLayer() {
        val tracker = TemporalReuseTracker()
        val h0 = hashesOf(zeroPlane())
        tracker.update(allStaticField(), h0, scalefxProducers(), 7, 3, true)
        val h1 = h0.copyOf()
        h1[2] = hashLayerPlane(planeWithTexel(5, 5, 1, 0, 0, 0))
        val out = tracker.update(allStaticField(), h1, scalefxProducers(), 7, 3, true)
        assertTrue(out[0])
        assertFalse(out[2])
        assertTrue(out[4])
    }

    @Test
    fun producerChangeBlocksReuse() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        val stamp = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        stamp[1] = PRODUCER_STAMP
        val out = tracker.update(allStaticField(), hashes, stamp, 7, 3, true)
        assertTrue(out[0])
        assertFalse(out[1])
    }

    @Test
    fun affineVramBumpBlocksReuse() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val affine = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        affine[2] = PRODUCER_AFFINE
        tracker.update(allStaticField(), hashes, affine, 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, affine, 8, 3, true)
        assertFalse(out[2])
        assertTrue(out[0])
    }

    @Test
    fun affineEpochBumpBlocksReuse() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val affine = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        affine[2] = PRODUCER_AFFINE
        tracker.update(allStaticField(), hashes, affine, 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, affine, 7, 4, true)
        assertFalse(out[2])
        assertTrue(out[0])
    }

    @Test
    fun affineStableReuses() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val affine = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        affine[2] = PRODUCER_AFFINE
        val out = secondDecision(tracker, allStaticField(), hashes, affine)
        assertTrue(out.all { it })
    }

    @Test
    fun bitmapVramBumpBlocksReuse() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val bitmap = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        bitmap[2] = PRODUCER_BITMAP
        tracker.update(allStaticField(), hashes, bitmap, 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, bitmap, 8, 3, true)
        assertFalse(out[2])
    }

    @Test
    fun bitmapStableReuses() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val bitmap = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        bitmap[2] = PRODUCER_BITMAP
        val out = secondDecision(tracker, allStaticField(), hashes, bitmap)
        assertTrue(out.all { it })
    }

    @Test
    fun scalefxIgnoresVramBump() {
        // The VRAM/epoch guard is affine/bitmap-only: a ScaleFX
        // producer reads only the plane, and the hash covers it.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, scalefxProducers(), 99, 3, true)
        assertTrue(out.all { it })
    }

    @Test
    fun affineWithNullVersionsDoesNotReuse() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val affine = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        affine[2] = PRODUCER_AFFINE
        tracker.update(allStaticField(), hashes, affine, 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, affine, null, null, true)
        assertFalse(out[2])
    }

    @Test
    fun toggleOffRendersEverything() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        val out = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, false)
        assertTrue(out.all { !it })
    }

    @Test
    fun toggleFlipRendersBaselineThenResumes() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, false)
        // Flip back on: the flip frame is a baseline (all render),
        // the next identical frame reuses.
        val flip = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(flip.all { !it })
        val next = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(next.all { it })
    }

    @Test
    fun resetRendersBaselineThenResumes() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        tracker.reset()
        val afterReset = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(afterReset.all { !it })
        val next = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(next.all { it })
    }

    @Test
    fun actualProducerCorrection() {
        // R2 pin (plan §7): a predicted stamp that fell back to
        // ScaleFX must be recorded as ScaleFX. Frame 1 predicts STAMP
        // for layer 1 and renders ScaleFX; frame 2 predicting STAMP
        // must NOT reuse (the stored texture is ScaleFX), while frame
        // 2 predicting ScaleFX must reuse.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val stamp = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        stamp[1] = PRODUCER_STAMP
        tracker.update(allStaticField(), hashes, stamp, 7, 3, true)
        tracker.noteActualProducer(1, PRODUCER_SCALEFX)
        val againStamp = tracker.update(allStaticField(), hashes, stamp, 7, 3, true)
        assertFalse(againStamp[1])
        assertTrue(againStamp[0])
        // The renderer rendered ScaleFX again on that dynamic frame,
        // so a later ScaleFX prediction matches the stored texture.
        tracker.noteActualProducer(1, PRODUCER_SCALEFX)
        val asMmpx = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(asMmpx[1])
    }

    @Test
    fun disabledLayerClearsState() {
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, false)
        // Re-enable: baseline frame, then resume.
        val reEnable = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(reEnable.all { !it })
        val next = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(next.all { it })
    }

    @Test
    fun ditherProducerChangeBlocksReuse() {
        // Phase 3, 5.2: inversion state is part of the producer
        // identity — a toggle flip (ScaleFX -> ScaleFX_DITHER) with an
        // unchanged plane must NOT reuse that frame.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        val dither = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        dither[1] = PRODUCER_SCALEFX_DITHER
        val out = tracker.update(allStaticField(), hashes, dither, 7, 3, true)
        assertTrue(out[0])
        assertFalse(out[1])
    }

    @Test
    fun ditherProducerStableReuses() {
        // ...and once the dither producer is the stored one, reuse
        // resumes the next frame.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val dither = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX_DITHER }
        val out = secondDecision(tracker, allStaticField(), hashes, dither)
        assertTrue(out.all { it })
    }

    @Test
    fun ditherActualProducerCorrection() {
        // A predicted ScaleFX_DITHER that fell back to ScaleFX (e.g. the
        // dither target allocation failed) must be recorded as ScaleFX:
        // the next frame predicting DITHER must NOT reuse, while
        // predicting ScaleFX must reuse — the 5.5 R2 pin, for 5.2.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val dither = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        dither[1] = PRODUCER_SCALEFX_DITHER
        tracker.update(allStaticField(), hashes, dither, 7, 3, true)
        tracker.noteActualProducer(1, PRODUCER_SCALEFX)
        val againDither = tracker.update(allStaticField(), hashes, dither, 7, 3, true)
        assertFalse(againDither[1])
        assertTrue(againDither[0])
        tracker.noteActualProducer(1, PRODUCER_SCALEFX)
        val asMmpx = tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        assertTrue(asMmpx[1])
    }

    @Test
    fun debandProducerChangeBlocksReuse() {
        // Phase 3, debanding: debanding state is part of the
        // producer identity — a toggle flip (ScaleFX -> ScaleFX_DEBAND)
        // with an unchanged plane must NOT reuse that frame.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        tracker.update(allStaticField(), hashes, scalefxProducers(), 7, 3, true)
        val deband = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX }
        deband[1] = PRODUCER_SCALEFX_DEBAND
        val out = tracker.update(allStaticField(), hashes, deband, 7, 3, true)
        assertTrue(out[0])
        assertFalse(out[1])
    }

    @Test
    fun debandProducerStableReuses() {
        // ...and once the deband producer is the stored one, reuse
        // resumes the next frame.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val deband = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX_DEBAND }
        val out = secondDecision(tracker, allStaticField(), hashes, deband)
        assertTrue(out.all { it })
    }

    @Test
    fun ditherDebandProducerChangeBlocksReuse() {
        // The combined producer (deband first, then dither-invert)
        // is its own identity: ScaleFX_DITHER -> ScaleFX_DITHER_DEBAND
        // with an unchanged plane must NOT reuse that frame, and
        // reuse resumes once it is the stored producer.
        val tracker = TemporalReuseTracker()
        val hashes = hashesOf(zeroPlane())
        val dither = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX_DITHER }
        tracker.update(allStaticField(), hashes, dither, 7, 3, true)
        val both = IntArray(MOTION_LAYERS) { PRODUCER_SCALEFX_DITHER }
        both[1] = PRODUCER_SCALEFX_DITHER_DEBAND
        val out = tracker.update(allStaticField(), hashes, both, 7, 3, true)
        assertTrue(out[0])
        assertFalse(out[1])
        val stable = secondDecision(tracker, allStaticField(), hashes, both)
        assertTrue(stable.all { it })
    }

    @Test
    fun timingPrint() {
        // Reported, not asserted (CI must never flake on timing).
        val plane = zeroPlane()
        val t0 = System.nanoTime()
        repeat(1000) { hashLayerPlane(plane) }
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        println("TemporalReuse timing: 1000 hashes of one 153,600 B plane = %.2f ms (%.3f ms/hash)".format(ms, ms / 1000))
    }
}
