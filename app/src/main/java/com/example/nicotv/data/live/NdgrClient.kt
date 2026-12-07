package com.example.nicotv.data.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Read-only NDGR comment client (docs/LIVE.md §4). Polite by construction: one view request at a time, its segments
 * are read one after another (a live segment is read while the view long-poll stays open, as the probe did), and
 * failures back off (3 s, 6 s, 12 s, … up to 60 s). Network work runs on IO; cancelling the calling coroutine cancels
 * the open OkHttp calls at once.
 *
 * [client] should allow ~45 s reads (view / live segment long-polls last up to ~32 s).
 */
class NdgrClient(private val client: OkHttpClient) {

    /** Chats of one burst (deduplicated by `meta.id`) plus the latest statistics seen in it. */
    class Batch(val chats: List<NdgrChat>, val statistics: NdgrStatistics?)

    /**
     * Live: `view?at=now` -> `next.at` -> `view?at=…` …, streaming each new (non-`previous`) segment as it comes.
     * Runs until cancelled. [onBatch] is called on an IO thread with every burst of chats (must be thread-safe and
     * must not block).
     */
    suspend fun runLive(viewUri: String, onBatch: (Batch) -> Unit) {
        val seen = RecentIds()
        var at = "now"
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            try {
                val started = System.nanoTime()
                val first = at == "now"
                val (next, segments) = io { calls ->
                    var next: Long? = null
                    var segments = 0
                    open(calls, viewUrl(viewUri, at)) { input ->
                        NdgrProto.readDelimited(input) { bytes ->
                            when (val e = NdgrProto.decodeEntry(bytes)) {
                                is NdgrEntry.Next -> next = e.at
                                // The at=now answer only carries `next`; `previous` holds already-past comments.
                                is NdgrEntry.Segment -> if (!first && !e.previous && e.uri.startsWith("https://")) {
                                    segments++
                                    readSegment(calls, e.uri, seen, onBatch)
                                }
                                else -> Unit
                            }
                            true
                        }
                    }
                    next to segments
                }
                failures = 0
                if (next == null) {
                    delay(3_000)
                    at = "now"
                    continue
                }
                // Never spin: an empty, instant answer waits a second before the next request.
                if (!first && segments == 0 && System.nanoTime() - started < 1_000_000_000L) delay(1_000)
                at = next.toString()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                failures++
                delay(backoffMs(failures))
                if (failures >= 3) at = "now"
            }
        }
    }

    /**
     * Timeshift: fetches the window around [startAtSec] (incl. `previous`), then keeps [PREFETCH_AHEAD_SEC] of comments
     * ahead of the playback time [positionSec] (epoch seconds, polled every 2 s) by following `next.at`
     * ([TimeshiftPrefetch] decides). Restart it after a seek. Runs until cancelled; stops fetching (but keeps running)
     * once the program end [endAtSec] is reached.
     */
    suspend fun runTimeshift(
        viewUri: String,
        startAtSec: Long,
        endAtSec: Long?,
        positionSec: suspend () -> Long,
        onBatch: (Batch) -> Unit,
    ) {
        val seen = RecentIds()
        val plan = TimeshiftPrefetch(startAtSec, endAtSec)
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            if (!plan.needsFetch(positionSec())) {
                delay(2_000)
                continue
            }
            try {
                val next = fetchWindow(
                    viewUri, plan.fetchedUntilSec, includePrevious = plan.first,
                    skipUntilMs = if (plan.first) 0 else plan.fetchedUntilSec * 1000, seen, onBatch,
                )
                failures = 0
                val wait = plan.onAnswer(next)
                if (wait > 0) delay(wait)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                failures++
                delay(backoffMs(failures))
            }
        }
    }

    /**
     * Timeshift: one `view?at=[atSec]` window (answers at once, ~44 s before to ~20 s after [atSec]) and its segments,
     * read sequentially. [includePrevious] also reads `previous` segments (first window after a seek); segments that
     * end at or before [skipUntilMs] are skipped (already fetched). Returns `next.at`, or null when there was none.
     */
    suspend fun fetchWindow(
        viewUri: String,
        atSec: Long,
        includePrevious: Boolean,
        skipUntilMs: Long,
        seen: RecentIds,
        onBatch: (Batch) -> Unit,
    ): Long? = io { calls ->
        val entries = ArrayList<NdgrEntry>()
        open(calls, viewUrl(viewUri, atSec.toString())) { input ->
            NdgrProto.readDelimited(input) { bytes ->
                entries += NdgrProto.decodeEntry(bytes)
                entries.size < 64
            }
        }
        for (e in entries) {
            if (e is NdgrEntry.Segment && (includePrevious || !e.previous) && e.untilMs > skipUntilMs &&
                e.uri.startsWith("https://")
            ) {
                readSegment(calls, e.uri, seen, onBatch)
            }
        }
        entries.filterIsInstance<NdgrEntry.Next>().lastOrNull()?.at
    }

    /** Blocking. Streams one segment, flushing a batch whenever nothing more is buffered. */
    private fun readSegment(calls: CallGroup, uri: String, seen: RecentIds, onBatch: (Batch) -> Unit) {
        val chats = ArrayList<NdgrChat>()
        var stats: NdgrStatistics? = null
        open(calls, uri) { input ->
            NdgrProto.readDelimited(
                input,
                onIdle = {
                    if (chats.isNotEmpty() || stats != null) {
                        onBatch(Batch(ArrayList(chats), stats))
                        chats.clear()
                        stats = null
                    }
                },
            ) { bytes ->
                val m = NdgrProto.decodeMessage(bytes)
                m.statistics?.let { stats = it }
                val c = m.chat
                if (c != null && c.content.isNotBlank() && (m.id.isEmpty() || seen.add(m.id))) chats += c
                true
            }
        }
    }

    /** Blocking GET of [url]; the call is registered in [calls] so cancellation can abort it. */
    private fun open(calls: CallGroup, url: String, body: (InputStream) -> Unit) {
        val call = try {
            client.newCall(
                Request.Builder().url(url)
                    .header("Origin", LiveEndpoints.ORIGIN)
                    .header("Referer", LiveEndpoints.REFERER)
                    .header("Accept", "*/*")
                    .build(),
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("bad NDGR URL", e) // malformed viewUri / segment uri from the server
        }
        if (!calls.register(call)) throw IOException("cancelled")
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) throw IOException("NDGR HTTP ${res.code}")
                body(res.body.byteStream())
            }
        } catch (e: RuntimeException) {
            throw IOException(e) // e.g. an invalid URL from the server
        } finally {
            calls.unregister(call)
        }
    }

    /**
     * Runs blocking [block] on IO. A watcher child coroutine cancels every call of the group when the caller is
     * cancelled, which makes the blocking reads throw and [block] return promptly.
     */
    private suspend fun <T> io(block: (CallGroup) -> T): T = coroutineScope {
        val calls = CallGroup()
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                calls.cancelAll()
            }
        }
        try {
            withContext(Dispatchers.IO) { block(calls) }
        } finally {
            watcher.cancel()
        }
    }

    private class CallGroup {
        private val calls = HashSet<Call>()
        private var cancelled = false

        @Synchronized fun register(c: Call): Boolean {
            if (cancelled) return false
            calls += c
            return true
        }

        @Synchronized fun unregister(c: Call) {
            calls -= c
        }

        @Synchronized fun cancelAll() {
            cancelled = true
            calls.forEach { it.cancel() }
            calls.clear()
        }
    }

    private fun viewUrl(viewUri: String, at: String) = viewUri + (if ('?' in viewUri) "&" else "?") + "at=" + at

    /** Bounded set of recently seen message ids (dedupe across overlapping segments / windows). */
    class RecentIds(private val capacity: Int = 4096) {
        private val set = HashSet<String>()
        private val order = ArrayDeque<String>()

        /** True if [id] was not seen yet. */
        @Synchronized fun add(id: String): Boolean {
            if (!set.add(id)) return false
            order.addLast(id)
            if (order.size > capacity) set.remove(order.removeFirst())
            return true
        }
    }

    companion object {
        /** Timeshift: keep this many seconds of comments fetched ahead of the playback position. */
        const val PREFETCH_AHEAD_SEC = 30L

        fun backoffMs(failures: Int): Long = minOf(60_000L, 3_000L shl (failures - 1).coerceIn(0, 5))
    }
}

/**
 * Timeshift prefetch bookkeeping (pure). Only the program end makes the stream "exhausted"; an answer without a usable
 * `next.at` before that is retried from the same point after a bounded wait (5, 10, … 30 s).
 */
internal class TimeshiftPrefetch(startAtSec: Long, private val endAtSec: Long?) {
    /** Epoch second the next `?at=` asks for (= everything before it is fetched, once [first] is false). */
    var fetchedUntilSec = startAtSec
        private set
    /** No window has been fetched yet (read `previous` too). */
    var first = true
        private set
    private var emptyAnswers = 0

    val exhausted: Boolean get() = endAtSec != null && fetchedUntilSec >= endAtSec

    fun needsFetch(positionSec: Long): Boolean =
        first || (!exhausted && fetchedUntilSec - positionSec < NdgrClient.PREFETCH_AHEAD_SEC)

    /** Records the answer's `next.at`; returns how long to wait before the next request (ms). */
    fun onAnswer(next: Long?): Long {
        if (next != null && next > fetchedUntilSec) {
            fetchedUntilSec = next
            first = false
            emptyAnswers = 0
            return 0
        }
        if (exhausted) {
            first = false
            return 0
        }
        emptyAnswers++
        return minOf(30_000L, 5_000L * emptyAnswers)
    }
}
