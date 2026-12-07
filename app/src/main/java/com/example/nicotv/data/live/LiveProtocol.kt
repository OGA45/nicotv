package com.example.nicotv.data.live

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Cookie

/** `stream.cookies[]` entry: `dlive_bid` for the AES key (docs/LIVE.md §3.1). */
data class StreamCookie(val name: String, val value: String, val domain: String, val path: String, val secure: Boolean) {
    /** Null when the cookie is unusable (bad domain / characters). */
    fun toOkHttp(): Cookie? = try {
        Cookie.Builder().name(name).value(value).domain(domain.trimStart('.')).path(path.ifBlank { "/" })
            .apply { if (secure) secure() }
            .build()
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Messages from the watch WebSocket that the app uses (docs/LIVE.md §2.2 / §2.4). */
sealed interface LiveServerMessage {
    data object Ping : LiveServerMessage
    data class Seat(val keepIntervalSec: Int) : LiveServerMessage
    data class Stream(
        val uri: String,
        val quality: String?,
        val availableQualities: List<String>,
        val cookies: List<StreamCookie>,
    ) : LiveServerMessage
    data class MessageServer(val viewUri: String, val vposBaseTimeMs: Long?) : LiveServerMessage
    data class Statistics(val viewers: Long?, val comments: Long?) : LiveServerMessage
    data class Schedule(val beginMs: Long?, val endMs: Long?) : LiveServerMessage
    data class ServerTime(val currentMs: Long) : LiveServerMessage
    data class Disconnect(val reason: String) : LiveServerMessage
    data class Reconnect(val audienceToken: String?, val waitTimeSec: Int) : LiveServerMessage
    data class Error(val code: String) : LiveServerMessage
    data class Other(val type: String) : LiveServerMessage
}

object LiveProtocol {
    const val PONG = """{"type":"pong"}"""
    const val KEEP_SEAT = """{"type":"keepSeat"}"""

    /** Null for anything that is not a JSON object with a `type`. */
    fun parse(text: String): LiveServerMessage? {
        val o = try {
            LiveJson.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val type = o.str("type") ?: return null
        val d = o.obj("data")
        return when (type) {
            "ping" -> LiveServerMessage.Ping
            "seat" -> LiveServerMessage.Seat(d?.long("keepIntervalSec")?.toInt() ?: 30)
            "stream" -> {
                val uri = d?.str("uri")?.takeIf { it.startsWith("https://") } ?: return LiveServerMessage.Other(type)
                LiveServerMessage.Stream(
                    uri = uri,
                    quality = d.str("quality"),
                    availableQualities = d.arr("availableQualities")?.mapNotNull { it.strOrNull() }.orEmpty(),
                    cookies = d.arr("cookies")?.mapNotNull { el ->
                        val c = el as? JsonObject ?: return@mapNotNull null
                        val name = c.str("name") ?: return@mapNotNull null
                        val value = c.str("value") ?: return@mapNotNull null
                        val domain = c.str("domain") ?: return@mapNotNull null
                        StreamCookie(name, value, domain, c.str("path") ?: "/", c.bool("secure") == true)
                    }.orEmpty(),
                )
            }
            "messageServer" -> {
                val view = d?.str("viewUri")?.takeIf { it.startsWith("https://") } ?: return LiveServerMessage.Other(type)
                LiveServerMessage.MessageServer(view, LiveTime.parseIso(d.str("vposBaseTime")))
            }
            "statistics" -> LiveServerMessage.Statistics(d?.long("viewers"), d?.long("comments"))
            "schedule" -> LiveServerMessage.Schedule(LiveTime.parseIso(d?.str("begin")), LiveTime.parseIso(d?.str("end")))
            "serverTime" -> LiveTime.parseIso(d?.str("currentMs"))?.let { LiveServerMessage.ServerTime(it) }
                ?: LiveServerMessage.Other(type)
            "disconnect" -> LiveServerMessage.Disconnect(d?.str("reason").orEmpty())
            "reconnect" -> LiveServerMessage.Reconnect(d?.str("audienceToken"), d?.long("waitTimeSec")?.toInt() ?: 0)
            // The official JS reads body.code when there is a body (CONNECT_ERROR), else data.code.
            "error" -> LiveServerMessage.Error(d?.obj("body")?.str("code") ?: d?.str("code") ?: "UNKNOWN")
            else -> LiveServerMessage.Other(type)
        }
    }

    /** Same shape as the official player's encoder (確認済み). */
    fun startWatching(quality: String, reconnect: Boolean): String = buildJsonObject {
        put("type", "startWatching")
        putJsonObject("data") {
            putJsonObject("stream") { streamFields(quality) }
            putJsonObject("room") {
                put("protocol", "webSocket")
                put("commentable", true) // as the official encoder sends it (false also works for reading, 確認済み)
            }
            put("reconnect", reconnect)
        }
    }.toString()

    /** Quality change; a new `stream` message follows in ~0.1 s with a new URI (確認済み). */
    fun changeStream(quality: String): String = buildJsonObject {
        put("type", "changeStream")
        putJsonObject("data") { streamFields(quality) }
    }.toString()

    private fun kotlinx.serialization.json.JsonObjectBuilder.streamFields(quality: String) {
        put("quality", quality)
        put("protocol", "hls")
        put("latency", "high")
        put("accessRightMethod", "single_cookie")
        put("chasePlay", false)
    }

    /** `disconnect.reason` -> Japanese (reasons from the official JS, 未確認 in practice except none). */
    fun disconnectMessage(reason: String): String = when (reason) {
        "END_PROGRAM" -> "番組が終了しました"
        "TAKEOVER" -> "別の場所で視聴が始まったため、視聴を終了しました"
        "NO_PERMISSION" -> "この番組を視聴する権限がありません"
        "CROWDED", "TEMPORARILY_CROWDED" -> "混雑のため視聴できません。しばらくしてからお試しください"
        "TOO_MANY_WATCHINGS", "TOO_MANY_CONNECTIONS" -> "同時に視聴している番組が多すぎます"
        "PING_TIMEOUT" -> "通信が途切れました"
        "SERVICE_TEMPORARILY_UNAVAILABLE", "MAINTENANCE_IN" -> "メンテナンス中または一時的に利用できません"
        "USER_BANNED" -> "このアカウントは視聴が制限されています"
        "TIMESHIFT_PERMISSION_EXPIRED" -> "タイムシフトの視聴期限が切れました"
        else -> "視聴が終了しました（$reason）"
    }

    fun errorMessage(code: String): String = when (code) {
        "BROADCAST_NOT_FOUND" -> "番組が見つかりません"
        "NOT_ON_AIR" -> "番組は放送されていません"
        "NO_PERMISSION" -> "この番組を視聴する権限がありません"
        "NO_STREAM_AVAILABLE", "CONTENT_NOT_READY" -> "映像を準備できませんでした。しばらくしてからお試しください"
        "INVALID_STREAM_QUALITY" -> "この画質は選択できません"
        "INTERNAL_SERVERERROR" -> "サーバーでエラーが発生しました"
        else -> "視聴を開始できませんでした（$code）"
    }

    /** Disconnect reasons that only mean "the connection broke": reconnect instead of stopping. */
    internal fun isTransientDisconnect(reason: String) = reason == "PING_TIMEOUT"
}

/**
 * The watch WebSocket's protocol logic, free of I/O so it can be unit-tested: feed it connection events and server
 * text, execute the returned [Effect]s. [LiveWatchSession] is the OkHttp/coroutines driver.
 *
 * `changeStream` is only sent on a connection that has already delivered a `stream` (a send queued before onOpen would
 * reach the server before `startWatching`). A `stream` is awaited for [STREAM_TIMEOUT_MS] after every startWatching /
 * changeStream ([Effect.StartStreamTimer]); [onStreamTimeout] then stops the session.
 */
class LiveSocketMachine(
    initialQuality: String,
    private val random: () -> Double = Math::random,
) {
    sealed interface Effect {
        data class Send(val text: String) : Effect
        /** (Re)start the keepSeat timer. */
        data class KeepSeatEvery(val intervalMs: Long) : Effect
        /** Hand a message to the player (stream, messageServer, statistics, schedule, serverTime). */
        data class Deliver(val message: LiveServerMessage) : Effect
        /**
         * Close the current socket and open a new one after [delayMs]. [refetchUrl] = re-read the watch page for a
         * fresh URL; [audienceToken] = server-supplied token to put in the current URL.
         */
        data class Reconnect(val delayMs: Long, val refetchUrl: Boolean, val audienceToken: String?) : Effect
        /** Stop for good. [retryable]: show 再試行 (connection problems), else only 戻る (program ended, …). */
        data class Stop(val message: String, val retryable: Boolean) : Effect
        /** Call [onStreamTimeout] after [timeoutMs] unless [CancelStreamTimer] comes first. */
        data class StartStreamTimer(val timeoutMs: Long) : Effect
        data object CancelStreamTimer : Effect
        /** The server refused a quality change; [quality] is back to the previous one and the session goes on. */
        data class ChangeRejected(val message: String) : Effect
    }

    /** Quality sent in startWatching (also after reconnects): the last one requested and not refused. */
    var quality: String = initialQuality
        private set
    /** Consecutive failed connections (reset by a `stream`). */
    var failures = 0
        private set
    private var isReconnect = false
    private var stopped = false
    /** The current connection is open (startWatching sent). */
    private var opened = false
    /** The current connection has delivered a `stream` (changeStream may be sent). */
    private var streaming = false
    /** A `stream` is expected (after startWatching / changeStream). */
    private var awaitingStream = false
    /** Quality before an unanswered changeStream (restored if the server answers with `error`). */
    private var qualityBeforeChange: String? = null
    /** changeStream asked for between startWatching and the first `stream`: sent once that stream arrives. */
    private var deferredChange: String? = null

    fun onOpen(): List<Effect> {
        if (stopped) return emptyList()
        opened = true
        streaming = false
        awaitingStream = true
        qualityBeforeChange = null
        deferredChange = null
        return listOf(Effect.Send(LiveProtocol.startWatching(quality, isReconnect)), Effect.StartStreamTimer(STREAM_TIMEOUT_MS))
    }

    fun changeStream(q: String): List<Effect> {
        if (stopped) return emptyList()
        if (!opened) {
            // Not connected yet: startWatching will ask for it.
            quality = q
            return emptyList()
        }
        if (!streaming) {
            deferredChange = q
            return emptyList()
        }
        return sendChange(q)
    }

    private fun sendChange(q: String): List<Effect> {
        qualityBeforeChange = quality
        quality = q
        awaitingStream = true
        return listOf(Effect.Send(LiveProtocol.changeStream(q)), Effect.StartStreamTimer(STREAM_TIMEOUT_MS))
    }

    fun onText(text: String): List<Effect> {
        if (stopped) return emptyList()
        return when (val m = LiveProtocol.parse(text) ?: return emptyList()) {
            LiveServerMessage.Ping -> listOf(Effect.Send(LiveProtocol.PONG))
            is LiveServerMessage.Seat -> listOf(Effect.KeepSeatEvery(m.keepIntervalSec.coerceIn(10, 120) * 1000L))
            is LiveServerMessage.Stream -> {
                failures = 0
                streaming = true
                awaitingStream = false
                qualityBeforeChange = null
                m.quality?.let { quality = it }
                val out = mutableListOf(Effect.CancelStreamTimer, Effect.Deliver(m))
                deferredChange?.let { q ->
                    deferredChange = null
                    if (q != quality) out += sendChange(q)
                }
                out
            }
            is LiveServerMessage.MessageServer, is LiveServerMessage.Statistics,
            is LiveServerMessage.Schedule, is LiveServerMessage.ServerTime,
            -> listOf(Effect.Deliver(m))
            is LiveServerMessage.Disconnect ->
                if (LiveProtocol.isTransientDisconnect(m.reason)) onConnectionLost()
                else stop(LiveProtocol.disconnectMessage(m.reason), retryable = m.reason != "END_PROGRAM" &&
                    m.reason != "TIMESHIFT_PERMISSION_EXPIRED")
            is LiveServerMessage.Reconnect -> {
                // Official player: wait max(3 s, waitTimeSec + random) and reconnect with the new token.
                isReconnect = true
                lostConnection()
                val delay = maxOf(3_000L, m.waitTimeSec * 1000L + (random() * 2_000).toLong())
                listOf(
                    Effect.CancelStreamTimer,
                    Effect.Reconnect(delay, refetchUrl = m.audienceToken.isNullOrBlank(), audienceToken = m.audienceToken),
                )
            }
            is LiveServerMessage.Error -> {
                val previous = qualityBeforeChange
                if (previous != null) {
                    // The answer to our changeStream (e.g. INVALID_STREAM_QUALITY): keep the current stream.
                    quality = previous
                    qualityBeforeChange = null
                    awaitingStream = false
                    listOf(Effect.CancelStreamTimer, Effect.ChangeRejected(LiveProtocol.errorMessage(m.code)))
                } else {
                    stop(LiveProtocol.errorMessage(m.code), retryable = true)
                }
            }
            is LiveServerMessage.Other -> emptyList()
        }
    }

    /** No `stream` within [STREAM_TIMEOUT_MS] of startWatching / changeStream. */
    fun onStreamTimeout(): List<Effect> =
        if (stopped || !awaitingStream) emptyList() else stop("映像を取得できませんでした", retryable = true)

    /** Socket failure, unexpected close or silence: bounded backoff, then an error with 再試行. */
    fun onConnectionLost(): List<Effect> {
        if (stopped) return emptyList()
        lostConnection()
        failures++
        if (failures > RETRY_DELAYS_MS.size) {
            return stop("サーバーとの接続が切れました。ネットワークを確認して再試行してください", retryable = true)
        }
        isReconnect = true
        return listOf(Effect.CancelStreamTimer, Effect.Reconnect(RETRY_DELAYS_MS[failures - 1], refetchUrl = true, audienceToken = null))
    }

    private fun lostConnection() {
        opened = false
        streaming = false
        awaitingStream = false
        // An unanswered change is retried by startWatching only if it was never refused; keep the requested quality.
        qualityBeforeChange = null
        deferredChange?.let { quality = it }
        deferredChange = null
    }

    private fun stop(message: String, retryable: Boolean): List<Effect> {
        stopped = true
        awaitingStream = false
        return listOf(Effect.CancelStreamTimer, Effect.Stop(message, retryable))
    }

    companion object {
        val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 10_000)
        /** How long to wait for a `stream` after startWatching / changeStream. */
        const val STREAM_TIMEOUT_MS = 20_000L
    }
}
