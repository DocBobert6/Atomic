package app.atomic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

// Atomic — cover-art repository (alpha.56): the single source of
// truth for cover state. Port of Poing's CoverRepository.kt's shape
// (RealHttpClient, boundedGet race, decode-before-write, tmp+rename,
// startup re-verification, named states), with the audit's defects
// fixed instead of ported:
//
// - Bundled index: the GBA snapshot ships in the APK assets; the
//   index is NEVER downloaded to show the first tile. ensureIndex
//   reads memory → the disk cache (a refresh result) → the bundled
//   snapshot. Only refreshIndex touches the network, and only the
//   top-tree SHA check (1.4 KB) runs first; the subtree downloads
//   only when the SHA changed.
// - No poisoned terminal states: attempts persist ONLY as counts +
//   timestamps (CoverAttemptStore — no reason strings, no reset
//   times). Failed auto-retries after a cooldown, max 3 attempts,
//   then manual-only until the record expires. NoMatch re-checks
//   when the index refreshes.
// - Total cache cap: 50 MB, LRU eviction, least-recently-shown
//   first; custom covers are never evicted (they live in their
//   own directory and are never counted).
// - Parallel, visible-first downloads: 3 concurrent workers over
//   the queue in library (tray) order; one stall never blocks the
//   queue.
// - No bitmaps retained: Ready carries only the file. The tile
//   decodes on demand from disk; the disk file is the authority.
// - Fetch triggers: new games only + manual refresh + Wi-Fi
//   reconnect with pending work. A second open with no new games
//   makes no network call (pinned by CoverFetchOnOpenTest).
//
// This file has NO Android imports, so the pure JVM runner can
// compile and exercise it with injected fakes. The two platform
// pieces are injected: [decode] (true when the bytes are a
// decodable image — on device, CoverBitmaps.decodeCoverBytes) and
// [reencodePng512] (a picked image re-encoded as PNG at 512 px —
// on device, CoverBitmaps.reencodeCoverPng512). There are no
// defaults: the caller must pass them, so the device can never
// silently fall back to a magic-bytes-only check.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * A capped GET that is cancellable: the blocking read runs on the
 * caller's IO thread, and coroutine cancellation disconnects the
 * live socket. `Accept: application/vnd.github+json` is sent only
 * to api.github.com, not to raw.githubusercontent.com.
 */
class RealHttpClient {
    suspend fun get(url: String, maxBytes: Int): HttpFetchResult {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Atomic")
                if (url.contains("api.github.com")) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
            }
        } catch (e: Exception) {
            return HttpFetchResult.transportFailure(e)
        }
        try {
            return suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { conn.disconnect() }
                val result = try {
                    val code = conn.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        rateLimitDetail(
                            code,
                            conn.getHeaderField("X-RateLimit-Remaining"),
                            conn.getHeaderField("X-RateLimit-Reset"),
                        )?.let { HttpFetchResult(null, code, it) }
                            ?: HttpFetchResult.httpFailure(code)
                    } else {
                        readCapped(conn, maxBytes)
                    }
                } catch (e: Exception) {
                    HttpFetchResult.transportFailure(e)
                }
                if (cont.isActive) cont.resume(result) {}
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readCapped(conn: HttpURLConnection, maxBytes: Int): HttpFetchResult {
        val out = ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > maxBytes) {
                    return HttpFetchResult(null, HttpURLConnection.HTTP_OK, "over ${maxBytes}B cap")
                }
            }
        }
        return HttpFetchResult.success(out.toByteArray())
    }

    companion object {
        /** One shared client: it holds no state, and there is exactly one repository in the app. */
        val shared = RealHttpClient()
    }
}

/**
 * The cover-art repository: the single source of truth for cover
 * state. See the file header for the design.
 *
 * @param root the app's filesDir: covers at `covers/<sha>.png`,
 *   custom covers at `custom-covers/<sha>.png`, the refreshed
 *   index at `art-index-gba.txt`, its meta at
 *   `art-index-meta.txt`, attempt records at `cover-attempts.txt`.
 * @param bundledIndex the snapshot shipped in the APK assets
 *   (bare filenames, one per line) — the index of first resort.
 * @param bundledIndexDate the snapshot's date ("yyyy-MM-dd"), shown in Settings.
 * @param httpGet the network layer. The default is the real client; tests inject a fake.
 * @param decode true when the bytes decode as an image. On device this is the
 *   Bitmap decode; tests inject a controlled double.
 * @param reencodePng512 a picked image re-encoded as PNG at most 512 px on a side,
 *   null when the bytes are not a usable image. On device this is the Bitmap path.
 * @param scope the repository's scope. Pipelines run here; [close] cancels it.
 */
class CoverRepository(
    private val root: File,
    private val bundledIndex: List<String>,
    private val bundledIndexDate: String,
    private val httpGet: suspend (String, Int) -> HttpFetchResult = { url, maxBytes ->
        RealHttpClient.shared.get(url, maxBytes)
    },
    private val indexBudgetMs: Long = INDEX_BUDGET_MS,
    private val artBudgetMs: Long = ART_BUDGET_MS,
    private val decode: (ByteArray) -> Boolean,
    private val reencodePng512: (ByteArray) -> ByteArray?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    /** THE single source of truth. Tiles and the status line read this. */
    val covers: StateFlow<Map<String, CoverState>> get() = _covers.asStateFlow()
    private val _covers = MutableStateFlow<Map<String, CoverState>>(emptyMap())

    /** The GBA index state. */
    val index: StateFlow<CoverIndexState> get() = _index.asStateFlow()
    private val _index = MutableStateFlow<CoverIndexState>(CoverIndexState.NotLoaded)

    /** Index detail for Settings: entries, source, snapshot date, last refresh outcome. */
    val indexInfo: StateFlow<CoverIndexInfo?> get() = _indexInfo.asStateFlow()
    private val _indexInfo = MutableStateFlow<CoverIndexInfo?>(null)

    /** The gate as last set by [setGate]; null until the screen first reads it. */
    val gate: StateFlow<CoverArtGate?> get() = _gate.asStateFlow()
    private val _gate = MutableStateFlow<CoverArtGate?>(null)

    /** SHAs with a user-set custom cover. Tiles prefer these over fetched art. */
    val customCovers: StateFlow<Set<String>> get() = _customCovers.asStateFlow()
    private val _customCovers = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Alpha.64 — the cover-art title per game (SHA → the index
     * file's name without ".png"), for the tile's full name. It
     * is the SAME match the art pipeline makes
     * (Thumbnails.resolveArtFile), so the name a tile shows and
     * the art it shows can never disagree about which game this
     * is. A game with no match is simply absent here — the tile
     * falls through to the filename stem.
     */
    val indexTitles: StateFlow<Map<String, String>> get() = _indexTitles.asStateFlow()
    private val _indexTitles = MutableStateFlow<Map<String, String>>(emptyMap())

    /** The fetch toggle (Settings → Cover art). Off closes the gate for fetching. */
    @Volatile
    var fetchEnabled: Boolean = true

    private val coversDirFile: File by lazy { File(root, "covers").apply { mkdirs() } }
    private val customCoversDirFile: File by lazy {
        File(root, "custom-covers").apply { mkdirs() }
    }

    /** The parsed index, cached in memory for the repository's lifetime. */
    private var indexCache: List<Thumbnails.IndexedArt>? = null

    /** Identity of the index in memory: the subtree SHA after a refresh, "bundled" before that. */
    private var currentIndexSha: String = "bundled"

    /** When the index SHA was last checked (meta file), for the weekly rule. */
    private var lastIndexCheckedAtMs: Long? = null

    /** SHAs whose cover file on disk decoded in the startup scan. */
    private val verifiedFiles = ConcurrentHashMap.newKeySet<String>()

    /** SHAs with a verified custom-cover file on disk. */
    private val verifiedCustom = ConcurrentHashMap.newKeySet<String>()

    private val knownGames = ConcurrentHashMap<String, CoverGame>()

    /** Attempt records (counts + timestamps only — never reasons). Loaded from disk in init. */
    private val attempts = CoverAttemptStore()

    /** Games evicted by the LRU cap this session: they stay Missing
     *  and are not re-fetched until the next repository lifetime. */
    private val evictedThisSession = ConcurrentHashMap.newKeySet<String>()

    private var pipelineJob: Job? = null

    private val scanDone: Job = scope.launch(Dispatchers.IO) { scanDisk() }

    init {
        loadAttempts()
        loadIndexMeta()
        // The bundled snapshot is the index until a refresh says
        // otherwise — unless a disk cache from a previous refresh
        // is already in memory (loadIndexMeta restored it).
        if (indexCache == null) {
            val bundled = Thumbnails.normalizeIndex(bundledIndex)
            indexCache = bundled
            _index.value = CoverIndexState.Ready(bundled.size, fromCache = false, bundledIndexDate)
            _indexInfo.value = CoverIndexInfo(bundled.size, fromCache = false, bundledIndexDate, null)
        }
    }

    /** Cancel the scope: pipelines park, in-flight downloads abort. The screen's owner calls this. */
    fun close() {
        scope.cancel()
    }

    /**
     * Wait until the startup scan and the running pipeline are
     * done, or the timeout elapses. For tests (and only for tests
     * — production code observes the StateFlows). False when the
     * timeout elapsed with work still running.
     */
    suspend fun awaitIdle(timeoutMs: Long = 10_000): Boolean {
        return try {
            withTimeout(timeoutMs) {
                scanDone.join()
                while (true) {
                    val job = synchronized(this@CoverRepository) { pipelineJob }
                    if (job == null || job.isCompleted) break
                    job.join()
                }
                true
            }
        } catch (_: TimeoutCancellationException) {
            false
        }
    }

    /**
     * The library's game list changed (import, remove, first
     * open). Games with a verified file on disk reach Ready at
     * once, with no network; games with a recorded failure reach
     * Failed (or Missing again, inside their auto-retry budget)
     * with no network either; NoMatch games re-check only when
     * the index changed; the rest become Missing and the pipeline
     * starts, when the gate is open. States a game already holds
     * (Loading, Ready) are never reset by a later setGames — only
     * new games are classified, and removed games leave the map.
     */
    suspend fun setGames(games: List<CoverGame>) {
        scanDone.join()
        attempts.pruneExpired(System.currentTimeMillis())
        saveAttempts()
        val bySha = games.associateBy { it.sha }
        knownGames.clear()
        knownGames.putAll(bySha)
        _covers.update { cur -> cur.filterKeys { it in bySha } }
        _customCovers.value = verifiedCustom.filter { it in bySha.keys }.toSet()
        for (game in games) {
            if (_covers.value[game.sha] != null) continue
            if (evictedThisSession.contains(game.sha)) {
                publish(game.sha, CoverState.Missing)
                continue
            }
            if (verifiedFiles.contains(game.sha)) {
                publish(game.sha, CoverState.Ready(coverFile(game.sha)))
                continue
            }
            when (val record = attempts.record(game.sha)) {
                is CoverAttemptStore.Record.Failed -> {
                    if (attempts.canAutoRetry(game.sha, System.currentTimeMillis())) {
                        publish(game.sha, CoverState.Missing)
                    } else {
                        publish(game.sha, CoverState.Failed("failed before — retry on the tile"))
                    }
                }
                is CoverAttemptStore.Record.NoMatch -> {
                    if (attempts.shouldRecheckNoMatch(game.sha, currentIndexSha, System.currentTimeMillis())) {
                        attempts.clear(game.sha)
                        publish(game.sha, CoverState.Missing)
                    } else {
                        publish(game.sha, CoverState.NoMatch("no art in index"))
                    }
                }
                null -> publish(game.sha, CoverState.Missing)
            }
        }
        // Alpha.64 — the game list changed, so the index titles
        // recompute from the same matcher the art uses.
        refreshMatchedTitles()
        if (gateOpen()) ensurePipeline()
    }

    /**
     * Alpha.64 — rebuild the index-title map from the games this
     * repository knows and the index in memory, using the same
     * matcher the art pipeline uses (Thumbnails.resolveArtFile).
     * Called when the game list changes and when a new index
     * loads; a game with no match is absent, never a stale title.
     */
    private fun refreshMatchedTitles() {
        val index = indexCache ?: return
        val titles = HashMap<String, String>()
        for (game in knownGames.values) {
            val file = Thumbnails.resolveArtFile(game.stem, game.innerStem, game.headerTitle, index)
            indexTitleForFile(file)?.let { titles[game.sha] = it }
        }
        _indexTitles.value = titles
    }

    /**
     * The gate changed. Opening starts (or resumes) the pipeline
     * for games with work pending; closing parks it — the running
     * job is cancelled, and a game that was Loading returns to
     * Missing, not Failed: a cancel is not a failure.
     */
    suspend fun setGate(gate: CoverArtGate) {
        val prev = _gate.value
        _gate.value = gate
        if (gate == CoverArtGate.OPEN && prev != CoverArtGate.OPEN) {
            scanDone.join()
            ensurePipeline()
        } else if (gate != CoverArtGate.OPEN && prev == CoverArtGate.OPEN) {
            parkPipeline()
        }
    }

    /** The fetch toggle changed (Settings). Off parks the pipeline like a closed gate. */
    suspend fun setFetchEnabled(enabled: Boolean) {
        val wasOpen = gateOpen()
        fetchEnabled = enabled
        if (enabled && !wasOpen && _gate.value == CoverArtGate.OPEN) {
            scanDone.join()
            ensurePipeline()
        } else if (!enabled && wasOpen) {
            parkPipeline()
        }
    }

    private fun gateOpen(): Boolean = fetchEnabled && _gate.value == CoverArtGate.OPEN

    private suspend fun parkPipeline() {
        val job = synchronized(this@CoverRepository) { pipelineJob } ?: return
        job.cancel()
        job.join()
    }

    /**
     * Re-enqueue exactly the failed games — and only them. A Ready
     * game is untouched; a NoMatch game stays NoMatch (it
     * re-checks on index refresh, not on Retry). The attempt
     * budget for each retried game resets, so a manual retry is
     * never refused for an exhausted budget.
     */
    suspend fun retryFailed() {
        scanDone.join()
        val failedShas = _covers.value.entries
            .filter { it.value is CoverState.Failed }
            .map { it.key }
        if (failedShas.isEmpty()) return
        for (sha in failedShas) {
            attempts.clear(sha)
            evictedThisSession.remove(sha)
            publish(sha, CoverState.Missing)
        }
        saveAttempts()
        if (gateOpen()) ensurePipeline()
    }

    /** Re-enqueue one game from its own tile (decision 4). The status line's Retry remains as well. */
    suspend fun retryGame(sha: String) {
        scanDone.join()
        if (_covers.value[sha] !is CoverState.Failed) return
        attempts.clear(sha)
        evictedThisSession.remove(sha)
        publish(sha, CoverState.Missing)
        saveAttempts()
        if (gateOpen()) ensurePipeline()
    }

    /**
     * Alpha.60 — a re-import clears this game's cover-attempt
     * record (Failed or NoMatch), so the next setGames classifies
     * it Missing and the matcher runs again with the new stem.
     * Only this game's record — never clearAll. The game also
     * leaves knownGames, so a running pipeline cannot claim it
     * with the stale stem before the refresh's setGames re-adds
     * it with the new one. A Ready game is untouched (its file is
     * on disk); a Loading game is left to finish. Called from the
     * import path (LibraryRepository's onGameImported hook), not
     * from setGames.
     */
    fun clearAttempt(sha: String) {
        attempts.clear(sha)
        saveAttempts()
        knownGames.remove(sha)
        val cur = _covers.value[sha]
        if (cur is CoverState.NoMatch || cur is CoverState.Failed) {
            publish(sha, CoverState.Missing)
        }
    }

    /**
     * Refresh the index: top-tree call (1.4 KB) → download the
     * subtree only when the SHA changed. Opportunistic, never
     * gating: a failed refresh leaves the bundled snapshot (or
     * the disk cache) in place and reports the reason; it never
     * blanks tiles. Manual refresh bypasses the weekly rule.
     */
    suspend fun refreshIndex(manual: Boolean = false) {
        scanDone.join()
        val nowMs = System.currentTimeMillis()
        if (!shouldCheckIndex(nowMs, lastIndexCheckedAtMs, manual)) {
            updateIndexInfo(lastRefreshDetail = "checked recently — up to date")
            return
        }
        if (!gateOpen()) {
            updateIndexInfo(lastRefreshDetail = "not refreshed — ${coverGateLabel(_gate.value ?: CoverArtGate.NO_NETWORK, false)}")
            return
        }
        publishIndex(CoverIndexState.Loading)
        val topResult = boundedGet(Thumbnails.topTreeUrl(), MAX_TREE_BYTES, indexBudgetMs)
        val topJson = topResult.bytes?.decodeToString()
        if (topJson == null) {
            failRefresh(topResult.error ?: "no bytes")
            return
        }
        if (TRUNCATED_FLAG.containsMatchIn(topJson)) {
            failRefresh("index truncated")
            return
        }
        val sha = Thumbnails.parseBoxartsTreeSha(topJson)
        if (sha == null) {
            failRefresh("no Named_Boxarts tree")
            return
        }
        lastIndexCheckedAtMs = nowMs
        saveIndexMeta()
        if (sha == currentIndexSha) {
            restoreIndexState()
            if (manual) {
                // Alpha.60 — a manual Refresh is the user asking
                // for a re-check, not just an index update: NoMatch
                // games re-queue even though the index has not
                // changed. Automatic refreshes keep the old
                // behaviour (TTL-gated).
                val rechecked = requeueNoMatch()
                saveAttempts()
                updateIndexInfo(lastRefreshDetail = "up to date (${indexCache?.size ?: 0} entries) — re-checked $rechecked game${if (rechecked == 1) "" else "s"}")
                if (gateOpen()) ensurePipeline()
            } else {
                updateIndexInfo(lastRefreshDetail = "up to date (${indexCache?.size ?: 0} entries)")
            }
            return
        }
        val result = boundedGet(Thumbnails.subtreeUrl(sha), MAX_TREE_BYTES, indexBudgetMs)
        val json = result.bytes?.decodeToString()
        if (json == null) {
            failRefresh(result.error ?: "no bytes")
            return
        }
        if (TRUNCATED_FLAG.containsMatchIn(json)) {
            failRefresh("index truncated")
            return
        }
        val names = Thumbnails.parseTreeJson(json)
        if (names.isEmpty()) {
            failRefresh("empty index")
            return
        }
        runCatching {
            val tmp = File(root, "art-index-gba.txt.tmp")
            tmp.writeText(names.joinToString("\n") + "\n")
            if (!tmp.renameTo(indexFile())) tmp.delete()
        }
        val loaded = Thumbnails.normalizeIndex(names)
        indexCache = loaded
        currentIndexSha = sha
        saveIndexMeta()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
        publishIndex(CoverIndexState.Ready(loaded.size, fromCache = false, date))
        _indexInfo.value = CoverIndexInfo(loaded.size, fromCache = false, date, "refreshed — ${loaded.size} entries")
        // Alpha.64 — a new index can rename what the old one
        // could not (or rename it differently): the titles
        // recompute before the re-queue runs.
        refreshMatchedTitles()
        // A new index can match what the old one could not:
        // NoMatch games re-queue (their records clear).
        requeueNoMatch()
        saveAttempts()
        if (gateOpen()) ensurePipeline()
    }

    /**
     * Alpha.60 — re-queue every NoMatch game (its record clears,
     * so the matcher runs again): returns how many re-queued.
     * Called when the index changes, and on a manual refresh even
     * when it has not.
     */
    private fun requeueNoMatch(): Int {
        var count = 0
        for ((shaKey, state) in _covers.value) {
            if (state is CoverState.NoMatch && knownGames.containsKey(shaKey)) {
                attempts.clear(shaKey)
                publish(shaKey, CoverState.Missing)
                count++
            }
        }
        return count
    }

    private fun failRefresh(reason: String) {
        publishIndex(CoverIndexState.Failed(reason))
        updateIndexInfo(lastRefreshDetail = "refresh failed: $reason")
        // The previous index stays in memory (and the tiles keep
        // working from it): a failed refresh never blanks tiles.
        // The next successful refresh (or restart) restores the
        // Ready state; the failure is visible in the status line.
    }

    private fun restoreIndexState() {
        val cached = indexCache
        if (cached != null) {
            val fromCache = indexFile().isFile
            val date = _indexInfo.value?.snapshotDate ?: bundledIndexDate
            publishIndex(CoverIndexState.Ready(cached.size, fromCache, date))
        }
    }

    private fun updateIndexInfo(lastRefreshDetail: String) {
        val current = _indexInfo.value
        if (current != null) {
            _indexInfo.value = current.copy(lastRefreshDetail = lastRefreshDetail)
        }
    }

    /**
     * Set the user's own cover for a game: the picked image is
     * decoded (via [decode]) and re-encoded as PNG at 512 px
     * (via [reencodePng512]) into `custom-covers/`, never in
     * `covers/`, so a re-fetch can never replace it. False when
     * the bytes are not a usable image or the write fails;
     * nothing is written then, and the previous custom cover
     * (if any) stays.
     */
    suspend fun setCustomCover(sha: String, bytes: ByteArray): Boolean {
        val decodable = try {
            decode(bytes)
        } catch (_: Exception) {
            false
        }
        if (!decodable) return false
        val pngBytes = try {
            reencodePng512(bytes)
        } catch (_: Exception) {
            null
        } ?: return false
        if (pngBytes.isEmpty()) return false
        return try {
            val file = customCoverFile(sha)
            val tmp = File(customCoversDir(), "$sha.png.tmp")
            tmp.writeBytes(pngBytes)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeBytes(pngBytes)
            }
            verifiedCustom.add(sha)
            _customCovers.update { it + sha }
            // Alpha.64 — the cover changed, so the wash made from
            // the old one goes: the tile regenerates it from the
            // new art instead of showing a stale blur.
            runCatching { coverBlurFile(root, sha).delete() }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Fire-and-forget custom-cover set, for the activity's photo-picker callback. */
    fun setCustomCoverAsync(sha: String, bytes: ByteArray) {
        scope.launch { setCustomCover(sha, bytes) }
    }

    /** Remove the user's cover for a game: the file goes and the tile falls back to fetched art. */
    fun removeCustomCover(sha: String) {
        runCatching { customCoverFile(sha).delete() }
        verifiedCustom.remove(sha)
        _customCovers.update { it - sha }
        // Alpha.64 — the tile falls back to fetched art, whose
        // wash is a different image: drop the old wash so it
        // regenerates from the fetched art.
        runCatching { coverBlurFile(root, sha).delete() }
    }

    /** True when the user has set their own cover for this game. */
    fun hasCustomCover(sha: String): Boolean = _customCovers.value.contains(sha)

    /** The user's cover file for a game, whether it exists or not. */
    fun customCoverFile(sha: String): File = File(customCoversDir(), "$sha.png")

    fun customCoversDir(): File = customCoversDirFile

    /** The cover file for a game, whether it exists or not. */
    fun coverFile(sha: String): File = File(coversDir(), "$sha.png")

    fun coversDir(): File = coversDirFile

    /** The tile showed this cover: touch the file so the LRU
     *  eviction order follows what was actually shown. */
    fun markShown(sha: String) {
        runCatching { coverFile(sha).setLastModified(System.currentTimeMillis()) }
    }

    // -- internals ---------------------------------------------------------

    private fun attemptsFile(): File = File(root, "cover-attempts.txt")

    private fun loadAttempts() {
        val file = attemptsFile()
        if (!file.exists()) return
        runCatching { attempts.deserialize(file.readText()) }
    }

    private fun saveAttempts() {
        val file = attemptsFile()
        runCatching {
            val tmp = File(root, "cover-attempts.txt.tmp")
            tmp.writeText(attempts.serialize() + "\n")
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeText(attempts.serialize() + "\n")
            }
        }
    }

    private fun indexFile(): File = File(root, "art-index-gba.txt")

    private fun indexMetaFile(): File = File(root, "art-index-meta.txt")

    private fun loadIndexMeta() {
        val file = indexMetaFile()
        if (!file.exists()) return
        runCatching {
            for (line in file.readLines()) {
                val parts = line.split("=", limit = 2)
                if (parts.size != 2) continue
                when (parts[0]) {
                    "sha" -> currentIndexSha = parts[1].ifEmpty { "bundled" }
                    "checkedAtMs" -> lastIndexCheckedAtMs = parts[1].toLongOrNull()
                }
            }
        }
        // A disk index cache from a previous refresh is the
        // index in memory from the start — the bundled snapshot
        // is only the fallback.
        val cached = indexFile()
        if (cached.isFile) {
            val names = runCatching {
                cached.readLines().map { it.trim() }
                    .filter { it.endsWith(".png", ignoreCase = true) }
            }.getOrNull()
            if (!names.isNullOrEmpty()) {
                val loaded = Thumbnails.normalizeIndex(names)
                indexCache = loaded
                val date = _indexInfo.value?.snapshotDate ?: bundledIndexDate
                _index.value = CoverIndexState.Ready(loaded.size, fromCache = true, date)
                _indexInfo.value = CoverIndexInfo(loaded.size, fromCache = true, date, null)
            }
        }
    }

    private fun saveIndexMeta() {
        runCatching {
            indexMetaFile().writeText(
                "sha=$currentIndexSha\ncheckedAtMs=${lastIndexCheckedAtMs ?: 0L}\n",
            )
        }
    }

    private fun publish(sha: String, state: CoverState) {
        _covers.update { it + (sha to state) }
    }

    private fun publishIndex(state: CoverIndexState) {
        _index.value = state
    }

    /**
     * The startup scan: every file in covers/ and custom-covers/
     * is decoded, in memory, before it is trusted. A file that
     * decodes is kept; a file that does not is deleted, and its
     * game re-queues on the next setGames — the file is gone, so
     * the game is Missing again. No bitmap is retained: the scan
     * records only WHICH shas verified.
     */
    private fun scanDisk() {
        try {
            scanCoverDir(coversDirFile, verifiedFiles)
            scanCoverDir(customCoversDirFile, verifiedCustom)
            if (verifiedCustom.isNotEmpty()) {
                _customCovers.value = verifiedCustom.toSet()
            }
        } catch (_: Exception) {
            // A failed scan must not take the repository down:
            // the games simply fetch from the network instead.
        }
    }

    private fun scanCoverDir(dir: File, into: MutableSet<String>) {
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png", ignoreCase = true) }
            ?: emptyList()
        for (file in files) {
            val sha = file.nameWithoutExtension
            val bytes = runCatching { file.readBytes() }.getOrNull()
            val ok = bytes?.let { runCatching { decode(it) }.getOrNull() } ?: false
            if (ok) {
                into.add(sha)
            } else {
                runCatching { file.delete() }
            }
        }
    }

    private fun ensurePipeline() {
        val job = synchronized(this@CoverRepository) { pipelineJob }
        if (job != null && !job.isCompleted) return
        val newJob = scope.launch { runPipeline() }
        synchronized(this@CoverRepository) { pipelineJob = newJob }
        newJob.invokeOnCompletion {
            synchronized(this@CoverRepository) {
                if (pipelineJob === newJob) pipelineJob = null
            }
        }
    }

    /**
     * The pipeline: work the queue — up to 3 games at a time, in
     * library (tray) order, so the visible tiles fetch first —
     * until nothing needs fetching. A new game that arrives
     * mid-run is picked up by the same loop; a game that arrives
     * after the queue drained starts a fresh job through
     * [ensurePipeline]. Per-game failure is independent: one
     * stall never blocks the queue. The LRU cap is enforced once
     * the queue drains, never mid-run (evicting a Ready game to
     * Missing mid-run would re-queue it into the same run).
     */
    private suspend fun runPipeline() {
        val index = indexCache
        if (index == null) {
            val reason = (_index.value as? CoverIndexState.Failed)?.reason ?: "index failed"
            for (game in queuedGames()) {
                publish(game.sha, CoverState.Failed("index: $reason"))
            }
            return
        }
        supervisorScope {
            val semaphore = Semaphore(COVER_FETCH_CONCURRENCY)
            while (true) {
                val batch = claimBatch()
                if (batch.isEmpty()) break
                val jobs = batch.map { game ->
                    launch {
                        try {
                            semaphore.withPermit {
                                try {
                                    processGame(game, index)
                                } catch (e: CancellationException) {
                                    publish(game.sha, CoverState.Missing)
                                    throw e
                                } catch (e: Exception) {
                                    publish(game.sha, CoverState.Failed(e.javaClass.simpleName))
                                }
                            }
                        } catch (e: CancellationException) {
                            // Cancelled while waiting for a permit
                            // (or inside it): the game goes back to
                            // Missing — a cancel is not a failure —
                            // and the cancellation propagates.
                            publish(game.sha, CoverState.Missing)
                            throw e
                        }
                    }
                }
                jobs.forEach { it.join() }
            }
        }
        enforceCacheCap()
    }

    /** Games still waiting for a cover, in library order — Missing, plus retryable Failed. */
    private fun queuedGames(): List<CoverGame> {
        val nowMs = System.currentTimeMillis()
        val states = _covers.value
        return gamesNeedingFetch(
            knownGames.values.sortedBy { it.headerTitle.lowercase(Locale.ROOT) },
            states,
            attempts,
            gateOpen(),
            fetchEnabled = true,
            nowMs,
        ).filter { !evictedThisSession.contains(it.sha) }
    }

    /** Claim up to COVER_FETCH_CONCURRENCY waiting games: Missing/failed → Loading, atomically. */
    private fun claimBatch(): List<CoverGame> {
        val waiting = queuedGames()
        if (waiting.isEmpty()) return emptyList()
        val claimed = ArrayList<CoverGame>()
        _covers.update { cur ->
            var next = cur
            for (game in waiting) {
                if (claimed.size >= COVER_FETCH_CONCURRENCY) break
                if (next[game.sha] is CoverState.Missing ||
                    next[game.sha] is CoverState.Failed
                ) {
                    claimed += game
                    next = next + (game.sha to CoverState.Loading)
                }
            }
            next
        }
        return claimed
    }

    /**
     * One game, start to finish, in one worker step: match →
     * download → decode in memory → write file → publish
     * Ready. The write and the publish are adjacent and in
     * order, so there is no window in which the status says the
     * cover landed and the tile has nothing — and a decode
     * failure writes nothing at all.
     */
    private suspend fun processGame(game: CoverGame, index: List<Thumbnails.IndexedArt>) {
        val fileName = Thumbnails.resolveArtFile(game.stem, game.innerStem, game.headerTitle, index)
        if (fileName == null) {
            attempts.recordNoMatch(game.sha, currentIndexSha, System.currentTimeMillis())
            saveAttempts()
            publish(game.sha, CoverState.NoMatch("no art in index"))
            return
        }
        val result = boundedGet(Thumbnails.artUrl(fileName), MAX_ART_BYTES, artBudgetMs)
        val bytes = result.bytes
        if (bytes == null) {
            val detail = result.error ?: "no bytes"
            attempts.recordFailure(game.sha, System.currentTimeMillis())
            saveAttempts()
            publish(game.sha, CoverState.Failed(detail))
            return
        }
        val decodable = try {
            decode(bytes)
        } catch (_: Exception) {
            false
        }
        if (!decodable) {
            attempts.recordFailure(game.sha, System.currentTimeMillis())
            saveAttempts()
            publish(game.sha, CoverState.Failed("undecodable"))
            return
        }
        val file = coverFile(game.sha)
        try {
            val tmp = File(coversDir(), "${game.sha}.png.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeBytes(bytes)
            }
        } catch (_: Exception) {
            attempts.recordFailure(game.sha, System.currentTimeMillis())
            saveAttempts()
            publish(game.sha, CoverState.Failed("write failed"))
            return
        }
        verifiedFiles.add(game.sha)
        attempts.clear(game.sha)
        saveAttempts()
        publish(game.sha, CoverState.Ready(file))
    }

    /** Enforce the 50 MB total cap: evict least-recently-shown
     *  first. Evicted games go back to Missing and are not
     *  re-fetched this session (see evictedThisSession). */
    private fun enforceCacheCap() {
        val files = coversDirFile.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png", ignoreCase = true) }
            ?: return
        val entries = files.map { file ->
            CacheEntry(
                sha = file.nameWithoutExtension,
                bytes = file.length(),
                lastShownSeq = file.lastModified(),
                isCustom = false,
            )
        }
        for (sha in selectEvictions(entries, COVER_CACHE_CAP_BYTES)) {
            runCatching { coverFile(sha).delete() }
            verifiedFiles.remove(sha)
            evictedThisSession.add(sha)
            // Alpha.64 — the evicted cover's wash goes with it: a
            // re-downloaded cover regenerates a fresh wash.
            runCatching { coverBlurFile(root, sha).delete() }
            if (knownGames.containsKey(sha)) {
                publish(sha, CoverState.Missing)
            }
        }
    }

    /**
     * One capped GET with a TOTAL budget: the call returns within
     * [budgetMs] come what may. The budget is enforced by a RACE,
     * not by awaiting the call under a withTimeout: a withTimeout
     * around a blocking call cannot unwind the thread it is stuck
     * on. The call runs on its own IO thread and the pipeline
     * awaits the DEFERRED with a timeout: on timeout the thread
     * is abandoned and the pipeline moves on at the budget.
     */
    private suspend fun boundedGet(url: String, maxBytes: Int, budgetMs: Long): HttpFetchResult {
        val deferred = scope.async(Dispatchers.IO) { httpGet(url, maxBytes) }
        try {
            return withTimeout(budgetMs) { deferred.await() }
        } catch (_: TimeoutCancellationException) {
            return HttpFetchResult(null, null, "timed out")
        } finally {
            deferred.cancel()
        }
    }

    companion object {
        /** The git-trees response says whether it was cut short. A truncated tree is a failure, not a short index. */
        private val TRUNCATED_FLAG = Regex(""""truncated"\s*:\s*true""")
    }
}
