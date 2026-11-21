package app.atomic

import java.io.File
import java.net.HttpURLConnection
import java.text.SimpleDateFormat
import java.util.Locale

// Atomic — cover art, pure core (alpha.56).
//
// Everything here is pure Kotlin with no Android dependency, so it
// runs on the plain JVM in run-pure-tests.py: the cover states, the
// Wi-Fi gate decision, the status line, the 50 MB LRU, the failure
// attempt budget, the fetch planner, and the index-refresh decision.
// The Android parts live elsewhere: CoverRepository.kt (network,
// disk, coroutines — no Android imports either, so it runs on the
// JVM too, with injected fakes), CoverGateAndroid.kt (reads
// ConnectivityManager into the pure gate inputs) and CoverBitmaps.kt
// (Bitmap decode / re-encode).
//
// The two defects this port must NOT repeat (audit §3):
// - Poisoned terminal states: Failed and NoMatch are NEVER
//   permanent here. Failed auto-retries after a cooldown, at most
//   3 attempts per record lifetime, then backs off to manual Retry;
//   NoMatch is re-checked whenever the index refreshes. No failure
//   reason string is ever persisted — the attempt record holds only
//   a count and a timestamp, never a reason, and never a wall-clock
//   reset time.
// - No total cache cap: the cap is 50 MB, LRU eviction,
//   least-recently-shown first; custom covers are exempt.
// SPDX-License-Identifier: GPL-3.0-or-later

/** One game the cover pipeline knows about: SHA identity, filename stem, header title. */
/** One game, one match input. [stem] is the outer filename stem
 *  (the picked file's name); [innerStem] is the name inside the
 *  zip when the outer name is not the game's own (alpha.60: a zip
 *  named after the set still matches by the game inside it) — null
 *  when there is no inner name or it equals the outer stem. The
 *  matcher tries the outer stem first, the inner stem second, the
 *  header last. */
data class CoverGame(val sha: String, val stem: String, val innerStem: String? = null, val headerTitle: String)

/** One game, one state. The tile reads exactly this. */
sealed interface CoverState {
    /** Never attempted, or no file yet. */
    data object Missing : CoverState

    /** Download in flight. */
    data object Loading : CoverState

    /** A decodable file exists on disk. The file is the authority;
     *  no bitmap is retained for the session — the tile decodes on
     *  demand from this file. */
    data class Ready(val file: File) : CoverState

    /** The index has no art for this title. Re-checked whenever the index refreshes. */
    data class NoMatch(val detail: String) : CoverState

    /** "timed out", "HTTP 403", "undecodable", … — auto-retried on
     *  a later open while the attempt budget lasts, then manual-only. */
    data class Failed(val reason: String) : CoverState
}

/** The GBA index, one state. There is only one system, so one index. */
sealed interface CoverIndexState {
    data object NotLoaded : CoverIndexState
    data object Loading : CoverIndexState
    data class Ready(val entries: Int, val fromCache: Boolean, val snapshotDate: String) : CoverIndexState
    data class Failed(val reason: String) : CoverIndexState
}

/** What the Settings screen shows about the index. */
data class CoverIndexInfo(
    val entries: Int,
    val fromCache: Boolean,
    val snapshotDate: String,
    val lastRefreshDetail: String?,
)

/** Why the cover-art gate is open or closed. */
enum class CoverArtGate { OPEN, NO_NETWORK, METERED_NO_OPT_IN, UNVALIDATED }

/**
 * The gate decision, from resolved network facts — pure, so the
 * whole matrix is unit-testable. The Android reader
 * (CoverGateAndroid.kt) resolves the facts: VPN over Wi-Fi counts
 * as Wi-Fi (it inspects underlying networks), and a network that
 * has not validated (captive portal) never opens the gate, so it
 * cannot burn the index budget failing.
 *
 * OPEN iff the network validated AND (unmetered Wi-Fi OR the
 * mobile-data opt-in is on). No network never qualifies.
 */
fun coverArtGateState(
    hasNetwork: Boolean,
    isWifi: Boolean,
    isMetered: Boolean,
    isValidated: Boolean,
    allowMobileData: Boolean,
): CoverArtGate {
    if (!hasNetwork) return CoverArtGate.NO_NETWORK
    if (!isValidated) return CoverArtGate.UNVALIDATED
    if (isWifi && !isMetered) return CoverArtGate.OPEN
    return if (allowMobileData) CoverArtGate.OPEN else CoverArtGate.METERED_NO_OPT_IN
}

/** The gate reason, naming the actual transport — never "Wi-Fi OK" when on mobile data. */
fun coverGateLabel(gate: CoverArtGate, onMobileData: Boolean): String = when (gate) {
    CoverArtGate.OPEN -> if (onMobileData) "Mobile data OK" else "Wi-Fi OK"
    CoverArtGate.NO_NETWORK -> "no network"
    CoverArtGate.METERED_NO_OPT_IN -> "metered connection — mobile data off"
    CoverArtGate.UNVALIDATED -> "network not validated (captive portal?)"
}

/** "HH:mm:ss" for a rate-limit reset time. Pure, so it is unit-testable. */
fun formatTraceTime(atMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date(atMs))

/**
 * The outcome of one capped GET: the bytes on success, else the
 * HTTP status (when the server answered) and a short error.
 */
data class HttpFetchResult(
    val bytes: ByteArray?,
    val statusCode: Int?,
    val error: String?,
) {
    companion object {
        fun success(bytes: ByteArray) = HttpFetchResult(bytes, 200, null)
        fun httpFailure(statusCode: Int) = HttpFetchResult(null, statusCode, "HTTP $statusCode")
        fun transportFailure(e: Exception) =
            HttpFetchResult(
                null,
                null,
                when (e) {
                    is java.net.SocketTimeoutException -> "timed out"
                    is java.net.SocketException ->
                        if ((e.message ?: "").contains("closed", ignoreCase = true)) "cancelled"
                        else e.javaClass.simpleName
                    else -> e.javaClass.simpleName
                },
            )
    }
}

/**
 * The 403 reason when GitHub's rate limit is the cause. Null when
 * the 403 is not a rate-limit exhaustion. The reset time is a
 * DISPLAY reason only — it is never persisted (see
 * CoverAttemptStore: no reason strings are stored at all).
 */
fun rateLimitDetail(statusCode: Int, remaining: String?, resetEpochSeconds: String?): String? {
    if (statusCode != HttpURLConnection.HTTP_FORBIDDEN || remaining != "0") return null
    val reset = resetEpochSeconds?.toLongOrNull()?.let { " — resets ${formatTraceTime(it * 1000)}" } ?: ""
    return "HTTP 403 — rate limit$reset"
}

/** PNG magic (8 bytes) or JPEG SOI (2 bytes). The art is always PNG from libretro; JPEG is accepted because the old fetcher contract said PNG/JPEG. */
fun isPngOrJpeg(bytes: ByteArray): Boolean {
    if (bytes.size >= 8 &&
        bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
    ) return true
    return bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
}

/** Downsample factor (power of two) so a w×h image fits within maxDim on a side. */
fun sampleSizeFor(width: Int, height: Int, maxDim: Int = 512): Int {
    var sample = 1
    while (width / sample > maxDim || height / sample > maxDim) sample *= 2
    return sample
}

/**
 * Titles for the status line: up to three, then "and N more" — a
 * folder of new games must not turn the line into a paragraph.
 */
private fun nameList(titles: List<String>): String {
    if (titles.size <= 3) return titles.joinToString(", ")
    return titles.take(3).joinToString(", ") + " and ${titles.size - 3} more"
}

/**
 * One line for the library: what the fetch is doing, or why it is
 * not. Pure, so it is unit-testable — and so the line is derived
 * from the same map the tiles read, never a second truth.
 */
fun coverArtStatusLine(
    covers: Map<String, CoverState>,
    index: CoverIndexState?,
    gate: CoverArtGate?,
    gateOnMobileData: Boolean,
    games: List<CoverGame>,
): String {
    val ready = covers.values.count { it is CoverState.Ready }
    val failedCount = covers.values.count { it is CoverState.Failed } +
        (if (index is CoverIndexState.Failed) 1 else 0)
    // The first failure, deterministically: the index first, then
    // game failures in library order.
    val firstFailure: String? =
        (index as? CoverIndexState.Failed)?.let { "index: ${it.reason}" }
            ?: games.firstNotNullOfOrNull { game ->
                (covers[game.sha] as? CoverState.Failed)?.let { "art ${game.headerTitle}: ${it.reason}" }
            }
    val fetching = index is CoverIndexState.Loading ||
        covers.values.any { it is CoverState.Loading }
    if (fetching) {
        val loadingGames = games.filter { covers[it.sha] is CoverState.Loading }
        val stage = if (loadingGames.isNotEmpty()) {
            "art for ${nameList(loadingGames.map { it.headerTitle })}"
        } else if (index is CoverIndexState.Loading) {
            "gba index"
        } else {
            null
        }
        val what = stage?.let { "fetching $it… " } ?: "fetching… "
        return "Cover art: $what$ready landed" +
            (if (failedCount > 0) ", $failedCount failed" else "") +
            (firstFailure?.let { " · $it" } ?: "")
    }
    val gatePart = when (gate) {
        null -> "checking…"
        else -> coverGateLabel(gate, gateOnMobileData)
    }
    val indexPart = when (index) {
        null -> ""
        is CoverIndexState.Ready ->
            if (index.fromCache) " · gba index cached (${index.entries})" else " · gba index ${index.entries}"
        is CoverIndexState.Failed -> " · gba index failed (${index.reason})"
        CoverIndexState.NotLoaded -> " · gba index —"
        CoverIndexState.Loading -> " · gba index…"
    }
    val err = firstFailure?.let { " · $it" } ?: ""
    val failedPart = if (failedCount > 0) ", $failedCount failed" else ""
    val missingGames = games.filter { covers[it.sha] is CoverState.Missing }
    val missingPart = if (missingGames.isEmpty()) "" else
        " · still missing: ${nameList(missingGames.map { it.headerTitle })}"
    return "Cover art: $ready/${games.size} covers$failedPart · $gatePart$indexPart$err$missingPart"
}

/**
 * The auto-hide rule (Poing's): the status line hides after 4 s
 * UNLESS fetching, a failure, or a Missing game — the states where
 * the user still needs to see it.
 */
fun statusLineSticky(fetching: Boolean, hasFailure: Boolean, hasMissing: Boolean): Boolean =
    fetching || hasFailure || hasMissing

// ---------------------------------------------------------------------------
// Cache cap — 50 MB total, LRU eviction, custom covers exempt.
// ---------------------------------------------------------------------------

/** Per-file download cap (Poing's MAX_ART_BYTES, kept). */
const val MAX_ART_BYTES: Int = 2 * 1024 * 1024

/** Index JSON cap: ~2x the largest legitimate subtree response. */
const val MAX_TREE_BYTES: Int = 4 * 1024 * 1024

/** Total budget for one index download. */
const val INDEX_BUDGET_MS: Long = 60_000

/** Total budget for one art file. */
const val ART_BUDGET_MS: Long = 20_000

/** Total cover-cache cap (≈100 covers). Poing had none; Atomic must. */
const val COVER_CACHE_CAP_BYTES: Long = 50L * 1024 * 1024

/** Parallel art downloads (visible tiles first). */
const val COVER_FETCH_CONCURRENCY: Int = 3

/** How often the index SHA is re-checked on Wi-Fi when nobody asked manually. */
const val INDEX_CHECK_INTERVAL_MS: Long = 7L * 24 * 60 * 60 * 1000

/** A failed game waits this long before an automatic retry. This is
 *  what reconciles "Failed auto-retries on the next library open"
 *  with "a second open with no new games makes no network call":
 *  an immediate re-open is inside the cooldown and fetches nothing;
 *  a genuinely later open retries. */
const val FAILED_RETRY_COOLDOWN_MS: Long = 60L * 60 * 1000

/** Automatic retries per record lifetime, then manual-only. */
const val MAX_AUTO_ATTEMPTS: Int = 3

/** A failure record older than this is dropped — the game gets a fresh budget. */
const val ATTEMPT_RECORD_TTL_MS: Long = 24L * 60 * 60 * 1000

/** A NoMatch record older than this is dropped — the game is re-checked against the current index. */
const val NO_MATCH_RECORD_TTL_MS: Long = 7L * 24 * 60 * 60 * 1000

/** One cached cover file, for the eviction decision. */
data class CacheEntry(
    val sha: String,
    val bytes: Long,
    val lastShownSeq: Long,
    val isCustom: Boolean,
)

/**
 * Which covers to evict to get back under the cap: non-custom
 * files only, least-recently-shown first, until the total fits.
 * Custom covers are never evicted. Empty when already under the cap.
 */
fun selectEvictions(entries: List<CacheEntry>, capBytes: Long): List<String> {
    var total = entries.sumOf { it.bytes }
    if (total <= capBytes) return emptyList()
    val evict = ArrayList<String>()
    for (entry in entries.filter { !it.isCustom }.sortedBy { it.lastShownSeq }) {
        if (total <= capBytes) break
        evict += entry.sha
        total -= entry.bytes
    }
    return evict
}

// ---------------------------------------------------------------------------
// Attempt budget — in-memory counts + a small persisted record with TTL.
// ---------------------------------------------------------------------------

/**
 * The persisted attempt record for one game. It holds ONLY a count
 * and timestamps — never a failure reason string, and never a
 * wall-clock reset time. Format, one record per line:
 *   F <sha> <attempts> <lastAttemptMs>
 *   N <sha> <indexSha> <checkedAtMs>
 * A corrupt line is skipped, never fatal. Records expire (see the
 * TTL consts): nothing here is a permanent terminal state.
 */
class CoverAttemptStore {
    sealed interface Record {
        data class Failed(val attempts: Int, val lastAttemptMs: Long) : Record
        data class NoMatch(val indexSha: String, val checkedAtMs: Long) : Record
    }

    private val records = mutableMapOf<String, Record>()

    fun record(sha: String): Record? = records[sha]

    fun recordFailure(sha: String, nowMs: Long) {
        val prev = records[sha] as? Record.Failed
        records[sha] = Record.Failed((prev?.attempts ?: 0) + 1, nowMs)
    }

    fun recordNoMatch(sha: String, indexSha: String, nowMs: Long) {
        records[sha] = Record.NoMatch(indexSha, nowMs)
    }

    fun clear(sha: String) {
        records.remove(sha)
    }

    fun clearAll() {
        records.clear()
    }

    /** A failed game may auto-retry when its budget lasts, its
     *  cooldown has elapsed, and its record has not expired. */
    fun canAutoRetry(sha: String, nowMs: Long): Boolean {
        val record = records[sha] as? Record.Failed ?: return false
        if (nowMs - record.lastAttemptMs > ATTEMPT_RECORD_TTL_MS) return false
        if (record.attempts >= MAX_AUTO_ATTEMPTS) return false
        return nowMs - record.lastAttemptMs >= FAILED_RETRY_COOLDOWN_MS
    }

    /** A NoMatch game is re-checked when the index changed since it
     *  was checked, or its record expired. */
    fun shouldRecheckNoMatch(sha: String, currentIndexSha: String?, nowMs: Long): Boolean {
        val record = records[sha] as? Record.NoMatch ?: return true
        if (nowMs - record.checkedAtMs > NO_MATCH_RECORD_TTL_MS) return true
        return currentIndexSha != null && record.indexSha != currentIndexSha
    }

    /** Drop expired records: a stale record is no record at all. */
    fun pruneExpired(nowMs: Long) {
        val it = records.entries.iterator()
        while (it.hasNext()) {
            val (_, record) = it.next()
            val expired = when (record) {
                is Record.Failed -> nowMs - record.lastAttemptMs > ATTEMPT_RECORD_TTL_MS
                is Record.NoMatch -> nowMs - record.checkedAtMs > NO_MATCH_RECORD_TTL_MS
            }
            if (expired) it.remove()
        }
    }

    fun serialize(): String = records.entries.joinToString("\n") { (sha, record) ->
        when (record) {
            is Record.Failed -> "F $sha ${record.attempts} ${record.lastAttemptMs}"
            is Record.NoMatch -> "N $sha ${record.indexSha} ${record.checkedAtMs}"
        }
    }

    fun deserialize(text: String) {
        records.clear()
        for (line in text.lines()) {
            val parts = line.trim().split(' ').filter { it.isNotEmpty() }
            runCatching {
                when {
                    parts.size == 4 && parts[0] == "F" ->
                        records[parts[1]] = Record.Failed(parts[2].toInt(), parts[3].toLong())
                    parts.size == 4 && parts[0] == "N" ->
                        records[parts[1]] = Record.NoMatch(parts[2], parts[3].toLong())
                }
            }
        }
    }
}

/** The index SHA is re-checked on Wi-Fi at most weekly — or at once when the user asked manually. */
fun shouldCheckIndex(nowMs: Long, lastCheckedAtMs: Long?, manual: Boolean): Boolean {
    if (manual) return true
    if (lastCheckedAtMs == null) return true
    return nowMs - lastCheckedAtMs >= INDEX_CHECK_INTERVAL_MS
}

/**
 * The fetch planner: which games need a fetch right now. Missing
 * always; Failed only inside its auto-retry budget; Ready and
 * NoMatch never (NoMatch re-checks only on index refresh, via
 * shouldRecheckNoMatch). The gate and the fetch toggle close the
 * whole list. The repository calls this; the tests call it
 * directly for the fetch-on-open matrix.
 */
fun gamesNeedingFetch(
    games: List<CoverGame>,
    states: Map<String, CoverState>,
    attempts: CoverAttemptStore,
    gateOpen: Boolean,
    fetchEnabled: Boolean,
    nowMs: Long,
): List<CoverGame> {
    if (!gateOpen || !fetchEnabled) return emptyList()
    return games.filter { game ->
        when (states[game.sha]) {
            is CoverState.Missing -> true
            is CoverState.Failed -> attempts.canAutoRetry(game.sha, nowMs)
            else -> false
        }
    }
}
