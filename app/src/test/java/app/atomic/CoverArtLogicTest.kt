package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Alpha.56 — the cover-art gate, pure decision matrix.
//
// The decision lives in coverArtGateState() (CoverArt.kt); the
// Android reader (CoverGateAndroid.kt) only resolves the facts:
// VPN over Wi-Fi counts as Wi-Fi (it inspects underlying
// networks), and a network that has not validated (captive portal)
// never opens the gate. Plain JVM: no Android here.
// SPDX-License-Identifier: GPL-3.0-or-later
class CoverGateTest {

    @Test
    fun unmeteredWifiIsOpen() {
        assertEquals(
            CoverArtGate.OPEN,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = false,
                isValidated = true, allowMobileData = false,
            ),
        )
    }

    @Test
    fun meteredWifiIsClosedWithoutOptIn() {
        assertEquals(
            CoverArtGate.METERED_NO_OPT_IN,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = true,
                isValidated = true, allowMobileData = false,
            ),
        )
    }

    @Test
    fun meteredWifiIsOpenWithOptIn() {
        assertEquals(
            CoverArtGate.OPEN,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = true,
                isValidated = true, allowMobileData = true,
            ),
        )
    }

    @Test
    fun vpnOverWifiCountsAsWifi() {
        // The reader resolves this: a VPN transport whose
        // underlying network is Wi-Fi reports isWifi = true.
        // The decision itself just trusts the resolved fact.
        assertEquals(
            CoverArtGate.OPEN,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = false,
                isValidated = true, allowMobileData = false,
            ),
        )
    }

    @Test
    fun noNetworkIsClosed() {
        assertEquals(
            CoverArtGate.NO_NETWORK,
            coverArtGateState(
                hasNetwork = false, isWifi = false, isMetered = false,
                isValidated = false, allowMobileData = true,
            ),
        )
    }

    @Test
    fun mobileDataIsClosedWithoutOptIn() {
        assertEquals(
            CoverArtGate.METERED_NO_OPT_IN,
            coverArtGateState(
                hasNetwork = true, isWifi = false, isMetered = true,
                isValidated = true, allowMobileData = false,
            ),
        )
    }

    @Test
    fun mobileDataIsOpenWithOptIn() {
        assertEquals(
            CoverArtGate.OPEN,
            coverArtGateState(
                hasNetwork = true, isWifi = false, isMetered = true,
                isValidated = true, allowMobileData = true,
            ),
        )
    }

    @Test
    fun captivePortalDoesNotOpenTheGate() {
        // Unvalidated Wi-Fi must not spend the index budget
        // failing: the gate stays closed until validation.
        assertEquals(
            CoverArtGate.UNVALIDATED,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = false,
                isValidated = false, allowMobileData = false,
            ),
        )
        assertEquals(
            CoverArtGate.UNVALIDATED,
            coverArtGateState(
                hasNetwork = true, isWifi = true, isMetered = false,
                isValidated = false, allowMobileData = true,
            ),
        )
    }

    @Test
    fun gateLabelNamesTheActualTransport() {
        // Never "Wi-Fi OK" when on mobile data (audit §3 #11).
        assertEquals("Wi-Fi OK", coverGateLabel(CoverArtGate.OPEN, onMobileData = false))
        assertEquals("Mobile data OK", coverGateLabel(CoverArtGate.OPEN, onMobileData = true))
        assertEquals("no network", coverGateLabel(CoverArtGate.NO_NETWORK, onMobileData = false))
        assertEquals(
            "metered connection — mobile data off",
            coverGateLabel(CoverArtGate.METERED_NO_OPT_IN, onMobileData = false),
        )
        assertEquals(
            "network not validated (captive portal?)",
            coverGateLabel(CoverArtGate.UNVALIDATED, onMobileData = false),
        )
    }

    @Test
    fun rateLimitDetailNamesTheResetTimeForDisplayOnly() {
        // The reset time is a DISPLAY reason — the attempt store
        // never persists it (CoverAttemptsTest pins that).
        val detail = rateLimitDetail(403, "0", "1763660000")
        assertTrue(detail != null && detail.startsWith("HTTP 403 — rate limit"))
        assertTrue(detail!!.contains("resets"))
        assertNull(rateLimitDetail(403, "12", "1763660000"))
        assertNull(rateLimitDetail(404, "0", "1763660000"))
        assertEquals("HTTP 403 — rate limit", rateLimitDetail(403, "0", null))
    }
}

// ---------------------------------------------------------------------------
// Status line + auto-hide rule.
// ---------------------------------------------------------------------------

class CoverStatusLineTest {

    private fun game(sha: String, title: String) = CoverGame(sha, stem = "", headerTitle = title)

    @Test
    fun fetchingLineNamesTheGameAndCounts() {
        val games = listOf(game("g1", "TETRIS"), game("g2", "DR MARIO"))
        val covers = mapOf<String, CoverState>(
            "g1" to CoverState.Missing,
            "g2" to CoverState.Loading,
        )
        val line = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = false, "2026-11-19"),
            CoverArtGate.OPEN, false, games,
        )
        assertTrue(line.contains("fetching art for DR MARIO…"))
        assertTrue(line.contains("0 landed"))
    }

    @Test
    fun idleLineShowsCountsGateAndIndex() {
        val games = listOf(game("g1", "TETRIS"), game("g2", "DR MARIO"))
        val covers = mapOf<String, CoverState>(
            "g1" to CoverState.Ready(java.io.File("/covers/g1.png")),
            "g2" to CoverState.Missing,
        )
        val line = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = true, "2026-11-19"),
            CoverArtGate.OPEN, false, games,
        )
        assertTrue(line.contains("1/2 covers"))
        assertTrue(line.contains("Wi-Fi OK"))
        assertTrue(line.contains("gba index cached (5961)"))
        assertTrue(line.contains("still missing: DR MARIO"))
    }

    @Test
    fun firstFailureIsNamed() {
        val games = listOf(game("g1", "TETRIS"), game("g2", "DR MARIO"))
        val covers = mapOf<String, CoverState>(
            "g1" to CoverState.Failed("timed out"),
            "g2" to CoverState.Failed("HTTP 404"),
        )
        val line = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = false, "2026-11-19"),
            CoverArtGate.OPEN, false, games,
        )
        assertTrue(line.contains("art TETRIS: timed out"))
        assertTrue(line.contains("2 failed"))
    }

    @Test
    fun indexFailureIsNamedFirst() {
        val games = listOf(game("g1", "TETRIS"))
        val covers = mapOf<String, CoverState>("g1" to CoverState.Failed("HTTP 404"))
        val line = coverArtStatusLine(
            covers, CoverIndexState.Failed("timed out"),
            CoverArtGate.OPEN, false, games,
        )
        assertTrue(line.contains("index: timed out"))
    }

    @Test
    fun gateReasonIsShownPersistently() {
        // The gate reason is shown in the line itself, not only in
        // an auto-hiding bar (audit §3 #4).
        val games = listOf(game("g1", "TETRIS"))
        val covers = mapOf<String, CoverState>("g1" to CoverState.Missing)
        val line = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = false, "2026-11-19"),
            CoverArtGate.METERED_NO_OPT_IN, false, games,
        )
        assertTrue(line.contains("metered connection — mobile data off"))
        val mobile = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = false, "2026-11-19"),
            CoverArtGate.OPEN, true, games,
        )
        assertTrue(mobile.contains("Mobile data OK"))
        assertFalse(mobile.contains("Wi-Fi OK"))
    }

    @Test
    fun autoHideRule() {
        // Hides after 4 s UNLESS fetching / failure / Missing.
        assertFalse(statusLineSticky(fetching = false, hasFailure = false, hasMissing = false))
        assertTrue(statusLineSticky(fetching = true, hasFailure = false, hasMissing = false))
        assertTrue(statusLineSticky(fetching = false, hasFailure = true, hasMissing = false))
        assertTrue(statusLineSticky(fetching = false, hasFailure = false, hasMissing = true))
    }

    @Test
    fun perGameReasonIsInTheLine() {
        // The 11-14 cause stayed "never established" partly
        // because on-device diagnostics were thin: the line keeps
        // the per-game reason visible.
        val games = listOf(game("g1", "GOLDEN SUN"))
        val covers = mapOf<String, CoverState>("g1" to CoverState.Failed("HTTP 403 — rate limit"))
        val line = coverArtStatusLine(
            covers, CoverIndexState.Ready(5961, fromCache = false, "2026-11-19"),
            CoverArtGate.OPEN, false, games,
        )
        assertTrue(line.contains("art GOLDEN SUN: HTTP 403 — rate limit"))
    }
}

// ---------------------------------------------------------------------------
// 50 MB LRU cap.
// ---------------------------------------------------------------------------

class CoverLruTest {

    @Test
    fun underCapEvictsNothing() {
        val entries = listOf(
            CacheEntry("a", 10L * 1024 * 1024, lastShownSeq = 1, isCustom = false),
            CacheEntry("b", 10L * 1024 * 1024, lastShownSeq = 2, isCustom = false),
        )
        assertEquals(emptyList<String>(), selectEvictions(entries, COVER_CACHE_CAP_BYTES))
    }

    @Test
    fun overCapEvictsLeastRecentlyShownFirst() {
        val mb = 1024L * 1024
        val entries = listOf(
            CacheEntry("oldest", 20 * mb, lastShownSeq = 1, isCustom = false),
            CacheEntry("middle", 20 * mb, lastShownSeq = 2, isCustom = false),
            CacheEntry("newest", 20 * mb, lastShownSeq = 3, isCustom = false),
        )
        // 60 MB total, cap 50 MB: evicting "oldest" (20 MB) leaves 40 MB.
        assertEquals(listOf("oldest"), selectEvictions(entries, COVER_CACHE_CAP_BYTES))
    }

    @Test
    fun evictionContinuesUntilUnderCap() {
        val mb = 1024L * 1024
        val entries = listOf(
            CacheEntry("a", 30 * mb, lastShownSeq = 1, isCustom = false),
            CacheEntry("b", 30 * mb, lastShownSeq = 2, isCustom = false),
            CacheEntry("c", 30 * mb, lastShownSeq = 3, isCustom = false),
        )
        // 90 MB total: evict a (60 left), then b (30 left).
        assertEquals(listOf("a", "b"), selectEvictions(entries, COVER_CACHE_CAP_BYTES))
    }

    @Test
    fun customCoversAreNeverEvicted() {
        val mb = 1024L * 1024
        val entries = listOf(
            CacheEntry("custom-old", 40 * mb, lastShownSeq = 1, isCustom = true),
            CacheEntry("fetched", 20 * mb, lastShownSeq = 2, isCustom = false),
        )
        // 60 MB total: only the fetched cover may go, even though
        // the custom cover is older and bigger.
        assertEquals(listOf("fetched"), selectEvictions(entries, COVER_CACHE_CAP_BYTES))
    }

    @Test
    fun capIs50Mb() {
        assertEquals(50L * 1024 * 1024, COVER_CACHE_CAP_BYTES)
        assertEquals(2 * 1024 * 1024, MAX_ART_BYTES)
    }
}

// ---------------------------------------------------------------------------
// Attempt budget: Failed retries (≤3, then manual-only), NoMatch
// re-checks on index refresh, nothing permanent, no reason strings.
// ---------------------------------------------------------------------------

class CoverAttemptsTest {

    @Test
    fun failedAutoRetriesAfterCooldownUpToThree() {
        val store = CoverAttemptStore()
        val sha = "abc"
        assertFalse(store.canAutoRetry(sha, nowMs = 10_000L))
        store.recordFailure(sha, nowMs = 0L)
        // Inside the cooldown: no auto-retry yet.
        assertFalse(store.canAutoRetry(sha, nowMs = 30 * 60 * 1000L))
        // Past the cooldown: retry.
        assertTrue(store.canAutoRetry(sha, nowMs = 61 * 60 * 1000L))
        store.recordFailure(sha, nowMs = 61 * 60 * 1000L)
        assertTrue(store.canAutoRetry(sha, nowMs = 122 * 60 * 1000L))
        store.recordFailure(sha, nowMs = 122 * 60 * 1000L)
        // Three attempts spent: manual-only now.
        assertFalse(store.canAutoRetry(sha, nowMs = 183 * 60 * 1000L))
        assertFalse(store.canAutoRetry(sha, nowMs = 10 * 24 * 60 * 60 * 1000L))
    }

    @Test
    fun failedRecordExpiresAfterTtl() {
        val store = CoverAttemptStore()
        val sha = "abc"
        store.recordFailure(sha, nowMs = 0L)
        store.recordFailure(sha, nowMs = 61 * 60 * 1000L)
        store.recordFailure(sha, nowMs = 122 * 60 * 1000L)
        assertFalse(store.canAutoRetry(sha, nowMs = 183 * 60 * 1000L))
        // A day after the last attempt the record is gone: a
        // fresh budget, not a permanent refusal.
        store.pruneExpired(nowMs = 122 * 60 * 1000L + ATTEMPT_RECORD_TTL_MS + 1L)
        assertNull(store.record(sha))
    }

    @Test
    fun noMatchRechecksOnIndexRefresh() {
        val store = CoverAttemptStore()
        val sha = "abc"
        store.recordNoMatch(sha, indexSha = "sha-one", nowMs = 0L)
        // Same index: no re-check.
        assertFalse(store.shouldRecheckNoMatch(sha, currentIndexSha = "sha-one", nowMs = 1000L))
        // New index: re-check.
        assertTrue(store.shouldRecheckNoMatch(sha, currentIndexSha = "sha-two", nowMs = 1000L))
        // No record at all: re-check.
        assertTrue(store.shouldRecheckNoMatch("other", currentIndexSha = "sha-one", nowMs = 1000L))
    }

    @Test
    fun noMatchRecordExpiresAfterTtl() {
        val store = CoverAttemptStore()
        val sha = "abc"
        store.recordNoMatch(sha, indexSha = "sha-one", nowMs = 0L)
        assertFalse(store.shouldRecheckNoMatch(sha, currentIndexSha = "sha-one", nowMs = 1000L))
        store.pruneExpired(nowMs = NO_MATCH_RECORD_TTL_MS + 1L)
        assertNull(store.record(sha))
        assertTrue(store.shouldRecheckNoMatch(sha, currentIndexSha = "sha-one", nowMs = NO_MATCH_RECORD_TTL_MS + 1L))
    }

    @Test
    fun serializedRecordHoldsNoReasonString() {
        // The defect: a failure reason string containing a
        // wall-clock reset time persisted as a permanent record.
        // The record holds only counts and timestamps — never a
        // reason, never a "resets HH:mm:ss".
        val store = CoverAttemptStore()
        store.recordFailure("abc", nowMs = 1763660000000L)
        store.recordNoMatch("def", indexSha = "sha-one", nowMs = 1763660000000L)
        val text = store.serialize()
        assertFalse(text.contains("HTTP"))
        assertFalse(text.contains("timed out"))
        assertFalse(text.contains("resets"))
        assertFalse(text.contains(":"))
        // Round-trip: the same decisions come back.
        val restored = CoverAttemptStore()
        restored.deserialize(text)
        assertFalse(restored.canAutoRetry("abc", nowMs = 1763660000000L + 30 * 60 * 1000L))
        assertTrue(restored.canAutoRetry("abc", nowMs = 1763660000000L + 61 * 60 * 1000L))
        assertFalse(restored.shouldRecheckNoMatch("def", currentIndexSha = "sha-one", nowMs = 1763660001000L))
    }

    @Test
    fun deserializeSkipsCorruptLines() {
        val store = CoverAttemptStore()
        store.deserialize("garbage line\nF abc notanumber 0\nF abc 1 1000\n")
        assertEquals(CoverAttemptStore.Record.Failed(1, 1000L), store.record("abc"))
    }

    @Test
    fun manualRetryResetsTheBudget() {
        val store = CoverAttemptStore()
        val sha = "abc"
        repeat(3) { store.recordFailure(sha, nowMs = it * 61 * 60 * 1000L) }
        assertFalse(store.canAutoRetry(sha, nowMs = 200 * 60 * 1000L))
        store.clear(sha)
        store.recordFailure(sha, nowMs = 200 * 60 * 1000L)
        assertTrue(store.canAutoRetry(sha, nowMs = 261 * 60 * 1000L))
    }

    @Test
    fun indexCheckIsWeeklyUnlessManual() {
        assertTrue(shouldCheckIndex(nowMs = 1000L, lastCheckedAtMs = null, manual = false))
        assertTrue(shouldCheckIndex(nowMs = 1000L, lastCheckedAtMs = 0L, manual = true))
        assertFalse(shouldCheckIndex(nowMs = 6 * 24 * 60 * 60 * 1000L, lastCheckedAtMs = 0L, manual = false))
        assertTrue(shouldCheckIndex(nowMs = 7 * 24 * 60 * 60 * 1000L, lastCheckedAtMs = 0L, manual = false))
    }

    @Test
    fun plannerFetchesOnlyMissingAndRetryableFailed() {
        val attempts = CoverAttemptStore()
        val games = listOf(
            CoverGame("m", stem = "Missing Game", headerTitle = "MISSING"),
            CoverGame("r", stem = "Ready Game", headerTitle = "READY"),
            CoverGame("f", stem = "Failed Game", headerTitle = "FAILED"),
            CoverGame("n", stem = "NoMatch Game", headerTitle = "NOMATCH"),
            CoverGame("l", stem = "Loading Game", headerTitle = "LOADING"),
        )
        val states = mapOf<String, CoverState>(
            "m" to CoverState.Missing,
            "r" to CoverState.Ready(java.io.File("/covers/r.png")),
            "f" to CoverState.Failed("timed out"),
            "n" to CoverState.NoMatch("no art in index"),
            "l" to CoverState.Loading,
        )
        // Failed, inside its budget: fetched.
        attempts.recordFailure("f", nowMs = 0L)
        val want = gamesNeedingFetch(games, states, attempts, gateOpen = true, fetchEnabled = true, nowMs = 61 * 60 * 1000L)
        assertEquals(listOf("m", "f"), want.map { it.sha })
        // Failed, inside the cooldown: not fetched.
        val cool = gamesNeedingFetch(games, states, attempts, gateOpen = true, fetchEnabled = true, nowMs = 30 * 60 * 1000L)
        assertEquals(listOf("m"), cool.map { it.sha })
        // Gate closed or fetch off: nothing.
        assertEquals(
            emptyList<CoverGame>(),
            gamesNeedingFetch(games, states, attempts, gateOpen = false, fetchEnabled = true, nowMs = 61 * 60 * 1000L),
        )
        assertEquals(
            emptyList<CoverGame>(),
            gamesNeedingFetch(games, states, attempts, gateOpen = true, fetchEnabled = false, nowMs = 61 * 60 * 1000L),
        )
    }
}
