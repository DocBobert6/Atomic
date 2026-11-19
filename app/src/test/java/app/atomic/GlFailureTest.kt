package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

// Atomic — fallback-removal tests (alpha.38).
//
// The plain-bitmap fallback is gone: a GL failure shows the honest
// error instead of the old picture, and the draw-path label says
// which state the renderer is in. These tests pin the two pure
// decisions — the failure message per failure kind, and the
// draw-path label per renderer state — with old-code discrimination
// (see old-code-check.py). The Compose wiring (GameGlView calling
// onGlError, GameScreen turning it into SessionState.Error and
// stopping the session, the session never starting after a
// view-creation failure) needs the Android view and is verified by
// inspection (see INSPECTION.md); CI is the gate.
// SPDX-License-Identifier: GPL-3.0-or-later
class GlFailureTest {

    // The two failure kinds say different things: a view that
    // could not be created is a device that cannot start the
    // graphics layer; a chain that broke mid-game says it stopped.
    @Test
    fun viewCreationAndChainMessagesDiffer() {
        assertNotEquals(
            glFailureMessage(GlFailureKind.VIEW_CREATION),
            glFailureMessage(GlFailureKind.CHAIN),
        )
    }

    @Test
    fun viewCreationMessageNamesTheGraphicsLayer() {
        assertEquals(
            "Could not start the graphics layer on this device.",
            glFailureMessage(GlFailureKind.VIEW_CREATION),
        )
    }

    @Test
    fun chainMessageNamesTheStoppedLayer() {
        assertEquals(
            "The graphics layer stopped working.",
            glFailureMessage(GlFailureKind.CHAIN),
        )
    }

    // A failed chain reports gl:failed whatever else is true —
    // even with a view present and a chain name recorded.
    @Test
    fun failedChainReportsGlFailed() {
        assertEquals(
            "gl:failed",
            drawPathLabel(
                true,
                true,
                "gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
                "gl:dedither>scalefx3x+raa>jinc2>rcas",
            ),
        )
        assertEquals("gl:failed", drawPathLabel(false, true, null, null))
    }

    // No GL view yet (boot, before the first draw) reports
    // gl:pending — never the old plain-bitmap label.
    @Test
    fun noViewReportsGlPending() {
        assertEquals("gl:pending", drawPathLabel(false, false, null, null))
        assertEquals(
            "gl:pending",
            drawPathLabel(false, false, "gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas", "gl:x"),
        )
    }

    // A healthy chain reports the chain that actually drew.
    @Test
    fun healthyChainReportsActiveChain() {
        assertEquals(
            "gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
            drawPathLabel(
                true,
                false,
                "gl:layers>scalefx2x>composite2x>hybrid-jinc2-xbr>rcas",
                "gl:dedither>scalefx3x+raa>jinc2>rcas",
            ),
        )
    }

    // A healthy chain that has not drawn yet falls back to the
    // chain name, not to a stale label.
    @Test
    fun healthyChainWithoutActiveChainReportsChainName() {
        assertEquals(
            "gl:dedither>scalefx3x+raa>jinc2>rcas",
            drawPathLabel(true, false, "", "gl:dedither>scalefx3x+raa>jinc2>rcas"),
        )
        assertEquals(
            "gl:dedither>scalefx3x+raa>jinc2>rcas",
            drawPathLabel(true, false, null, "gl:dedither>scalefx3x+raa>jinc2>rcas"),
        )
    }

    // Healthy, view present, nothing drawn and no chain name at
    // all: still pending, never plain-bitmap.
    @Test
    fun healthyChainWithNoNameReportsPending() {
        assertEquals("gl:pending", drawPathLabel(true, false, null, null))
        assertEquals("gl:pending", drawPathLabel(true, false, "", null))
    }
}
