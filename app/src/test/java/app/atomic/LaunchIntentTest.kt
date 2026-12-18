package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Alpha.76 — launch-intent decision, pure JVM. Another app (a
// library frontend, a file manager) hands Atomic a game URI and
// Atomic boots straight into it through the normal import path;
// a bad or unreadable URI falls back to the library with a
// labelled message. These tests pin the parsing decision; the
// manifest filters pin in ManifestTest, the wiring in
// LaunchIntentWiringTest, and the device gate is Robert's
// (launch a game from the library frontend; launch a bad file).
// SPDX-License-Identifier: GPL-3.0-or-later
class LaunchIntentTest {

    private fun decide(
        action: String? = null,
        dataUri: String? = null,
        streamUri: String? = null,
        extraUri: String? = null,
        explicitComponent: Boolean = false,
    ) = decideLaunch(action, dataUri, streamUri, extraUri, explicitComponent)

    @Test
    fun `launcher launch is an ordinary library launch`() {
        assertEquals(
            LaunchDecision.None,
            decide(action = "android.intent.action.MAIN", explicitComponent = true),
        )
        assertEquals(LaunchDecision.None, decide())
        assertEquals(
            LaunchDecision.None,
            decide(action = "android.intent.action.MAIN"),
        )
    }

    @Test
    fun `view with a content uri opens it`() {
        assertEquals(
            LaunchDecision.Open(
                "content://com.example.documents/document/game.gba",
                "content",
                LaunchSource.VIEW_DATA,
            ),
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "content://com.example.documents/document/game.gba",
            ),
        )
    }

    @Test
    fun `explicit component intent with a data uri and no action opens it`() {
        // The library-frontend shape: component named directly,
        // game in the data slot, read grant on the intent.
        assertEquals(
            LaunchDecision.Open(
                "content://com.example.documents/document/game.zip",
                "content",
                LaunchSource.VIEW_DATA,
            ),
            decide(
                dataUri = "content://com.example.documents/document/game.zip",
                explicitComponent = true,
            ),
        )
    }

    @Test
    fun `file uri opens and is labelled file`() {
        assertEquals(
            LaunchDecision.Open(
                "file:///storage/emulated/0/Games/game.gba",
                "file",
                LaunchSource.VIEW_DATA,
            ),
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "file:///storage/emulated/0/Games/game.gba",
            ),
        )
    }

    @Test
    fun `send stream and extra uri are honoured in priority order`() {
        assertEquals(
            LaunchDecision.Open(
                "content://x/stream.gba", "content", LaunchSource.SEND_STREAM,
            ),
            decide(
                action = "android.intent.action.SEND",
                streamUri = "content://x/stream.gba",
                extraUri = "content://x/extra.gba",
            ),
        )
        assertEquals(
            LaunchDecision.Open(
                "content://x/extra.gba", "content", LaunchSource.EXTRA,
            ),
            decide(action = ACTION_PLAY_GAME, extraUri = "content://x/extra.gba"),
        )
        // Data beats both other slots.
        assertEquals(
            LaunchDecision.Open(
                "content://x/data.gba", "content", LaunchSource.VIEW_DATA,
            ),
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "content://x/data.gba",
                streamUri = "content://x/stream.gba",
                extraUri = "content://x/extra.gba",
            ),
        )
    }

    @Test
    fun `view send or play with no uri is a labelled rejection`() {
        val noUri = LaunchDecision.Reject(LaunchReject.NO_URI)
        assertEquals(noUri, decide(action = "android.intent.action.VIEW"))
        assertEquals(noUri, decide(action = "android.intent.action.SEND"))
        assertEquals(noUri, decide(action = ACTION_PLAY_GAME))
        assertEquals(
            noUri,
            decide(action = "android.intent.action.VIEW", dataUri = "  "),
        )
    }

    @Test
    fun `other schemes are rejected by name, never followed`() {
        val unsupported = LaunchDecision.Reject(LaunchReject.UNSUPPORTED_SCHEME)
        assertEquals(
            unsupported,
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "https://example.com/game.gba",
            ),
        )
        assertEquals(
            unsupported,
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "android.resource://app.atomic/1",
            ),
        )
        assertEquals(
            unsupported,
            decide(action = "android.intent.action.VIEW", dataUri = "game.gba"),
        )
    }

    @Test
    fun `scheme matching is case insensitive and the uri is trimmed`() {
        assertEquals(
            LaunchDecision.Open(
                "CONTENT://x/game.gba", "content", LaunchSource.VIEW_DATA,
            ),
            decide(
                action = "android.intent.action.VIEW",
                dataUri = "  CONTENT://x/game.gba  ",
            ),
        )
    }

    @Test
    fun `display name with a known extension wins`() {
        assertEquals(
            "My Game.gba",
            launchFileName("My Game.gba", "content://x/document/12345", null),
        )
        assertEquals(
            "My Game.ZIP",
            launchFileName("My Game.ZIP", "content://x/document/12345", null),
        )
        assertEquals(
            "old.gb",
            launchFileName("old.gb", "content://x/document/12345", null),
        )
    }

    @Test
    fun `opaque display name falls back to the uri segment`() {
        assertEquals(
            "game.gba",
            launchFileName(
                "12345",
                "content://x/document/primary%3AGames%2Fgame.gba",
                null,
            ),
        )
        assertEquals(
            "My Game.gbc",
            launchFileName(null, "file:///storage/My%20Game.gbc", null),
        )
    }

    @Test
    fun `no usable name gains an extension from the mime type`() {
        assertEquals(
            "12345.zip",
            launchFileName("12345", "content://x/document/12345", "application/zip"),
        )
        assertEquals(
            "12345.gba",
            launchFileName(
                "12345", "content://x/document/12345",
                "application/octet-stream",
            ),
        )
        assertEquals(
            "game.gba",
            launchFileName(null, "content://x/document/", null),
        )
        assertEquals(
            "game.zip",
            launchFileName(
                "", "content://x/document/", "application/x-zip-compressed",
            ),
        )
    }
}
