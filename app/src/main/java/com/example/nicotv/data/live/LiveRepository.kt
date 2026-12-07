package com.example.nicotv.data.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Result of a user-initiated reservation action. */
sealed interface LiveActionResult {
    data object Done : LiveActionResult
    data class Failed(val message: String) : LiveActionResult
}

/**
 * Live data entry point. Everything goes through the shared client (cookie jar: `user_session` when logged in,
 * `dlive_bid` once a stream was received), so the watch page reflects the user's permissions.
 */
class LiveRepository(private val client: OkHttpClient) {

    /** WebSocket: no read timeout (the server pings every ~30 s; LiveWatchSession has its own 90 s watchdog). */
    val webSocketClient: OkHttpClient by lazy { client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build() }

    /**
     * Reservation POST / PATCH: no redirects. OkHttp would turn a 302 (expired session -> login page) into a GET whose
     * 200 HTML looks like success.
     */
    private val actionClient: OkHttpClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /** NDGR view / segment long-polls last up to ~32 s. */
    val ndgr: NdgrClient by lazy { NdgrClient(client.newBuilder().readTimeout(45, TimeUnit.SECONDS).build()) }

    /** Reads and maps the watch page. Throws [LiveException] with a Japanese message. */
    suspend fun watchInfo(programId: String): LiveWatchInfo {
        if (!LiveEndpoints.isValidProgramId(programId)) throw LiveException("番組 ID が正しくありません（$programId）")
        val req = Request.Builder().url(LiveEndpoints.watchPageUrl(programId))
            .header("Accept-Language", "ja")
            .build()
        val (code, body, finalUrl) = execute(req)
        if ("age_auth" in finalUrl || finalUrl.startsWith("https://account.nicovideo.jp")) {
            throw LiveException("年齢制限のある番組です（ニコニコの設定でセンシティブな内容の表示を有効にしてください）")
        }
        when {
            code == 404 -> throw LiveException("番組が見つかりません")
            code !in 200..299 -> throw LiveException("番組ページを取得できませんでした（HTTP $code）")
        }
        return withContext(Dispatchers.Default) { LiveWatchPageParser.parse(body, programId) }
    }

    /** POST: timeshift reservation (未確認 with a logged-in account). An existing reservation counts as success. */
    suspend fun reserveTimeshift(programId: String): LiveActionResult =
        reservationCall(programId, "POST", "予約できませんでした")

    /** PATCH: starts the timeshift viewing right (the watch period begins now; 未確認). Only on explicit user action. */
    suspend fun startTimeshiftWatching(programId: String): LiveActionResult =
        reservationCall(programId, "PATCH", "視聴を開始できませんでした")

    private suspend fun reservationCall(programId: String, method: String, failure: String): LiveActionResult {
        if (!LiveEndpoints.isValidProgramId(programId)) return LiveActionResult.Failed("番組 ID が正しくありません")
        val req = Request.Builder().url(LiveEndpoints.timeshiftReservationUrl(programId))
            .method(method, ByteArray(0).toRequestBody(null))
            .header("X-Frontend-Id", LiveEndpoints.FRONTEND_ID)
            .header("Origin", LiveEndpoints.ORIGIN)
            .header("Referer", LiveEndpoints.REFERER)
            .build()
        val (code, body, finalUrl) = try {
            execute(req, actionClient)
        } catch (e: LiveException) {
            return LiveActionResult.Failed(e.message ?: failure)
        }
        if (!finalUrl.startsWith("https://live2.nicovideo.jp/")) {
            return LiveActionResult.Failed("$failure（想定外の応答先です）")
        }
        return reservationResult(method, code, body, failure)
    }

    private data class Fetched(val code: Int, val body: String, val finalUrl: String)

    private suspend fun execute(request: Request, via: OkHttpClient = client): Fetched {
        try {
            return withContext(Dispatchers.IO) {
                val call = via.newCall(request)
                val reg = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
                try {
                    call.execute().use { Fetched(it.code, it.body.string(), it.request.url.toString()) }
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
    }

    companion object {
        /** Maps the reservation API answer; the server's errorCode / message is shown when there is one. */
        internal fun reservationResult(method: String, code: Int, body: String, failure: String): LiveActionResult {
            val root = try {
                LiveJson.parseToJsonElement(body) as? JsonObject
            } catch (_: Exception) {
                null
            }
            val meta = root?.obj("meta")
            val errorCode = meta?.str("errorCode")
            val metaStatus = meta?.long("status")
            if (code in 300..399) {
                return LiveActionResult.Failed("$failure：ログインの有効期限が切れている可能性があります（HTTP $code）")
            }
            if (method == "POST" && errorCode == "DUPLICATED") return LiveActionResult.Done
            if (code in 200..299) {
                // Success needs the API's JSON envelope: {"meta":{"status":2xx}} without an error code.
                if (meta == null) return LiveActionResult.Failed("$failure（応答の形式が想定と異なります）")
                if ((metaStatus == null || metaStatus in 200L..299L) && (errorCode == null || errorCode == "OK")) {
                    return LiveActionResult.Done
                }
            }
            val serverText = meta?.str("errorMessage") ?: root?.obj("data")?.str("description") ?: root?.obj("data")?.str("message")
            val reason = when {
                code == 401 || errorCode == "NOT_LOGGED_IN" || errorCode == "UNAUTHORIZED" -> "ログインが必要です"
                code == 403 -> "この操作は許可されていません"
                code == 404 -> "番組が見つかりません"
                code == 429 -> "リクエストが多すぎます。しばらく待ってからやり直してください"
                else -> null
            }
            val detail = listOfNotNull(serverText?.takeIf { it.isNotBlank() }, errorCode ?: "HTTP $code").joinToString(" / ")
            return LiveActionResult.Failed(failure + (reason?.let { "：$it" } ?: "") + "（$detail）")
        }
    }
}
