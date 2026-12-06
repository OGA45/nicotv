package com.example.nicotv.data.remote

import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.SearchQuery
import com.example.nicotv.data.remote.dto.AccessRightsRequest
import com.example.nicotv.data.remote.dto.AccessRightsResponse
import com.example.nicotv.data.remote.dto.CommentsRequest
import com.example.nicotv.data.remote.dto.CommentsResponse
import com.example.nicotv.data.remote.dto.ErrorBodyDto
import com.example.nicotv.data.remote.dto.HistoryResponse
import com.example.nicotv.data.remote.dto.MeResponse
import com.example.nicotv.data.remote.dto.MylistItemsResponse
import com.example.nicotv.data.remote.dto.MylistsResponse
import com.example.nicotv.data.remote.dto.NicoJson
import com.example.nicotv.data.remote.dto.RankingResponse
import com.example.nicotv.data.remote.dto.SearchResponse
import com.example.nicotv.data.remote.dto.UserVideosResponse
import com.example.nicotv.data.remote.dto.WatchLaterResponse
import com.example.nicotv.data.remote.dto.WatchResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.serializer
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * Thin, pure-JVM HTTP layer (depends only on OkHttp + kotlinx.serialization + coroutines; no Android classes),
 * so it can be unit-tested off-device. The OkHttpClient is expected to carry the cookie jar and the
 * User-Agent / X-Frontend-* interceptor (see AppContainer); this class additionally sets the headers that are
 * request-specific (X-Access-Right-Key, X-Request-With, Content-Type) so it also works with a bare client.
 *
 * All failures are reported as [NicoException] (never raw IOException/SerializationException).
 */
class NicoApi(private val client: OkHttpClient) {

    // ---- public (guest) endpoints ----

    suspend fun ranking(genre: String, term: String): RankingResponse =
        getJson(NicoEndpoints.rankingUrl(genre, term))

    suspend fun search(query: SearchQuery, sortKey: String, sortOrder: String, page: Int, pageSize: Int): SearchResponse =
        getJson(NicoEndpoints.searchUrl(query, sortKey, sortOrder, page, pageSize))

    /** GET /v1/users/{id}: public profile (same shape as [me]). */
    suspend fun userProfile(userId: String): MeResponse = getJson(NicoEndpoints.userProfileUrl(userId))

    suspend fun userVideos(userId: String, sortKey: String, page: Int, pageSize: Int): UserVideosResponse =
        getJson(NicoEndpoints.userVideosUrl(userId, sortKey, page, pageSize))

    /** HTML of a ch.nicovideo.jp video list page (parse with ChannelPageParser). */
    suspend fun channelVideosHtml(channelId: String, sort: String, page: Int): String =
        withHttp(Request.Builder().url(NicoEndpoints.channelVideosUrl(channelId, sort, page)).get().build()) { res ->
            res.body.string()
        }

    /** v3 when [loggedIn] else v3_guest. Throws VideoUnavailable for 4xx bodies that carry a reasonCode. */
    suspend fun watch(videoId: String, loggedIn: Boolean): WatchResponse =
        getJson(NicoEndpoints.watchUrl(videoId, loggedIn, newActionTrackId()))

    /** Returns the master m3u8 URL (data.contentUrl). A `domand_bid` cookie is set on the shared cookie jar. */
    suspend fun accessRightsHls(
        videoId: String,
        watchTrackId: String,
        accessRightKey: String,
        outputs: List<List<String>>,
    ): String {
        val body = NicoJson.encodeToString(AccessRightsRequest(outputs))
        val req = Request.Builder()
            .url(NicoEndpoints.accessRightsHlsUrl(videoId, watchTrackId))
            .header(NicoEndpoints.HEADER_ACCESS_RIGHT_KEY, accessRightKey)
            .header(NicoEndpoints.HEADER_REQUEST_WITH, NicoEndpoints.ORIGIN)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val res = execute<AccessRightsResponse>(req)
        return res.data?.contentUrl?.takeIf { it.isNotBlank() }
            ?: throw NicoException.Parse(SerializationException("access-rights: no contentUrl"))
    }

    suspend fun comments(server: String, threadKey: String, params: JsonObject): CommentsResponse {
        val body = NicoJson.encodeToString(CommentsRequest(params = params, threadKey = threadKey))
        val req = Request.Builder()
            .url(NicoEndpoints.commentThreadsUrl(server))
            .header(NicoEndpoints.HEADER_REQUEST_WITH, NicoEndpoints.ORIGIN)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        return execute(req)
    }

    // ---- login-required endpoints (cookie `user_session`; 401 -> NicoException.Unauthorized) ----

    suspend fun me(): MeResponse = getJson(NicoEndpoints.meUrl())

    suspend fun watchHistory(limit: Int, cursor: String?): HistoryResponse =
        getJson(NicoEndpoints.watchHistoryUrl(limit, cursor))

    suspend fun mylists(sampleItemCount: Int): MylistsResponse =
        getJson(NicoEndpoints.mylistsUrl(sampleItemCount))

    suspend fun mylistItems(mylistId: String, page: Int, pageSize: Int): MylistItemsResponse =
        getJson(NicoEndpoints.mylistItemsUrl(mylistId, page, pageSize))

    suspend fun watchLater(page: Int, pageSize: Int): WatchLaterResponse =
        getJson(NicoEndpoints.watchLaterUrl(page, pageSize))

    // ---- raw fetch helpers (used for HLS verification in tests; also handy for diagnostics) ----

    suspend fun getText(url: String): String = withHttp(Request.Builder().url(url).build()) { res ->
        res.body.string()
    }

    suspend fun getBytes(url: String): ByteArray = withHttp(Request.Builder().url(url).build()) { res ->
        res.body.bytes()
    }

    // ---- internals ----

    private suspend inline fun <reified T> getJson(url: HttpUrl): T =
        execute(Request.Builder().url(url).get().build())

    private suspend inline fun <reified T> execute(request: Request): T {
        val text = withHttp(request) { res -> res.body.string() }
        // Decode off the caller's dispatcher (Main when called from viewModelScope).
        return withContext(Dispatchers.Default) {
            try {
                NicoJson.decodeFromString(serializer<T>(), text)
            } catch (e: SerializationException) {
                throw NicoException.Parse(e)
            } catch (e: IllegalArgumentException) {
                throw NicoException.Parse(e)
            }
        }
    }

    /**
     * Runs the blocking call on IO (execute(), not enqueue(): an unchecked exception thrown while OkHttp builds the
     * request, e.g. an invalid cookie header, then surfaces here instead of killing the dispatcher thread), cancels
     * the OkHttp call when the coroutine is cancelled, maps errors and non-2xx statuses to NicoException, and
     * hands successful responses to [handler].
     */
    private suspend fun <R> withHttp(request: Request, handler: (Response) -> R): R {
        try {
            return withContext(Dispatchers.IO) {
                val call = client.newCall(request)
                val reg = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
                try {
                    call.execute().use {
                        if (!it.isSuccessful) throw toException(it)
                        handler(it)
                    }
                } finally {
                    reg.dispose()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NicoException) {
            throw e
        } catch (e: IOException) {
            throw NicoException.Network(e)
        } catch (e: RuntimeException) {
            // e.g. IllegalArgumentException from an invalid header value
            throw NicoException.Network(e)
        }
    }

    private fun toException(res: Response): NicoException {
        val text = try { res.body.string() } catch (_: IOException) { "" }
        val parsed = try { NicoJson.decodeFromString<ErrorBodyDto>(text) } catch (_: Exception) { null }
        val errorCode = parsed?.meta?.errorCode
        val reason = parsed?.data?.reasonCode
        return when {
            reason != null -> NicoException.VideoUnavailable(reason)
            res.code == 401 -> NicoException.Unauthorized()
            else -> NicoException.Http(res.code, errorCode)
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        private const val ALPHANUM = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

        /** `{rand10}_{epochMs}` as used by the web player. */
        fun newActionTrackId(nowMs: Long = System.currentTimeMillis()): String {
            val rand = buildString { repeat(10) { append(ALPHANUM[Random.nextInt(ALPHANUM.length)]) } }
            return "${rand}_$nowMs"
        }
    }
}
