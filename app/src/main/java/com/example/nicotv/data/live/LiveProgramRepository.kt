package com.example.nicotv.data.live

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Program lists of ニコニコ生放送 (docs/LIVE.md §5). One request per call, nothing is prefetched or refreshed on its
 * own. Uses the shared client, so a logged-in session cookie is sent. Every failure is a [LiveException] with a
 * short Japanese message. HTTP status and top-level keys (never cookies, tokens or the keyword) go to Log tag `NicoLive`.
 *
 * [onUnauthorized] is called when a login-only list answers 401 (the stored session is no longer valid).
 */
class LiveProgramRepository(
    private val client: OkHttpClient,
    private val onUnauthorized: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** 人気: on-air ranking (official / channel programs, then user programs). One page. */
    suspend fun popular(): LiveProgramPage {
        val r = get(LiveEndpoints.RANKING_URL, "ranking", html = true)
        requireOk(r)
        val items = LiveProgramListParser.parseRanking(r.body) ?: throw formatError()
        return LiveProgramPage(items, hasNext = false)
    }

    /** カテゴリ: [page] is 1-based; the API's `offset` is the 0-based page index (70 items per request). */
    suspend fun category(category: LiveCategory, page: Int): LiveProgramPage {
        val index = page - 1
        val r = get(LiveEndpoints.recentUrl(category.tab, index), "recent")
        requireOk(r)
        return LiveProgramListParser.parseRecent(r.body, index) ?: throw formatError()
    }

    /** 検索: [page] is 1-based. A page beyond the server's limit ends the list. */
    suspend fun search(keyword: String, kind: LiveSearchKind, page: Int): LiveProgramPage {
        val r = get(LiveEndpoints.searchUrl(keyword, kind, page), "search")
        if (r.code == 400 && LiveProgramListParser.isPageLimit(r.body)) return LiveProgramPage(emptyList(), hasNext = false)
        requireOk(r)
        return LiveProgramListParser.parseSearch(r.body, page) ?: throw formatError()
    }

    /**
     * フォロー中 (login required, 未確認). First the follow-notification call the official page uses; only when that
     * answer is not usable on the first page, once more the `front/api` follow list.
     */
    suspend fun followed(page: Int): LiveProgramPage {
        val nb = get(LiveEndpoints.notifyBoxUrl(page), "notifybox")
        failIfUnauthorized(nb)
        if (nb.code in 200..299) {
            LiveProgramListParser.parseNotifyBox(nb.body, page, now())?.let { return it }
        }
        if (page > 1) throw formatError()
        val fb = get(LiveEndpoints.FOLLOW_URL, "follow")
        failIfUnauthorized(fb)
        requireOk(fb)
        return LiveProgramListParser.parseFollow(fb.body) ?: throw formatError()
    }

    /** タイムシフト予約 (login required, 未確認 shape). One page. */
    suspend fun timeshiftReservations(): LiveProgramPage {
        val r = get(LiveEndpoints.TIMESHIFT_RESERVATIONS_URL, "timeshift-reservations", html = true)
        failIfUnauthorized(r)
        requireOk(r)
        val items = LiveProgramListParser.parseTimeshiftReservations(r.body, now()) ?: throw formatError()
        // Key names only (never values): lets the real item shape be read off logcat.
        log("timeshift-reservations first item keys: ${LiveProgramListParser.reservationKeyTree(r.body) ?: "(no items)"}; " +
            "items=${items.size} withThumbnail=${items.count { it.thumbnailUrl != null }}")
        return LiveProgramPage(items, hasNext = false)
    }

    // ---- plumbing ----

    private class Fetched(val code: Int, val body: String)

    private fun failIfUnauthorized(r: Fetched) {
        if (r.code == 401) {
            onUnauthorized()
            throw LiveException("ログインが必要です（ログインし直してください）")
        }
    }

    private fun requireOk(r: Fetched) {
        when {
            r.code in 200..299 -> return
            r.code == 429 -> throw LiveException("リクエストが多すぎます。しばらく待ってからやり直してください")
            else -> throw LiveException("$LOAD_FAILED（HTTP ${r.code}）")
        }
    }

    private fun formatError() = LiveException(LOAD_FAILED)

    private suspend fun get(url: String, label: String, html: Boolean = false): Fetched {
        val req = Request.Builder().url(url)
            .header("Accept-Language", "ja")
            .header("Accept", if (html) "text/html,application/xhtml+xml" else "application/json")
            .build()
        val f = try {
            withContext(Dispatchers.IO) {
                val call = client.newCall(req)
                val reg = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
                try {
                    call.execute().use { Fetched(it.code, it.body.string()) }
                } finally {
                    reg.dispose()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw LiveException("ネットワークに接続できません", e)
        } catch (e: RuntimeException) {
            throw LiveException("ネットワークに接続できません", e)
        }
        logShape(label, f, html)
        return f
    }

    /** Status + top-level JSON keys (of the body, or of the HTML's embedded-data). Names only, no values. */
    private fun logShape(label: String, f: Fetched, html: Boolean) {
        val keys = try {
            val root = if (html) LiveProgramListParser.embeddedData(f.body)
            else LiveJson.parseToJsonElement(f.body) as? JsonObject
            root?.keys?.joinToString(",", "[", "]") ?: "(not json)"
        } catch (_: Exception) {
            "(not json)"
        }
        log("$label -> HTTP ${f.code} keys=$keys")
    }

    private fun log(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: RuntimeException) {
            // android.util.Log is not available in plain JVM unit tests.
        }
    }

    companion object {
        const val TAG = "NicoLive"
        const val LOAD_FAILED = "一覧を読み込めませんでした"
    }
}
