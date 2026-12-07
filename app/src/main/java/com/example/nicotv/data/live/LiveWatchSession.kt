package com.example.nicotv.data.live

import com.example.nicotv.diag.Diag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * One viewer seat on the watch WebSocket: startWatching, pong, keepSeat, changeStream, server-requested and
 * failure reconnects. The protocol decisions live in [LiveSocketMachine]; this class only does I/O and timers.
 *
 * Threading: every state change and every [Listener] call happens in [parentScope]'s dispatcher, which must be
 * single-threaded (Main in the app). OkHttp callbacks are funnelled through a channel, tagged with a connection
 * generation so events of an old socket are ignored. [close] cancels every timer and closes the socket (code 1000).
 */
class LiveWatchSession(
    private val client: OkHttpClient,
    parentScope: CoroutineScope,
    /**
     * Re-reads the watch page and returns a fresh (raw) webSocketUrl. Throw [StopException] when the session must end
     * (no URL any more, the program ended, …); a [LiveException] (network) keeps the old URL.
     */
    private val refreshUrl: suspend () -> String,
    private val listener: Listener,
) {
    interface Listener {
        fun onMessage(message: LiveServerMessage)
        /** The session is over (no more callbacks). */
        fun onStopped(message: String, retryable: Boolean)
        /** A reconnect is scheduled (failure count so far; 0 for a server-requested reconnect). */
        fun onReconnecting(failures: Int) {}
        /** The server refused a changeStream; the previous quality keeps playing. */
        fun onChangeRejected(message: String) {}
    }

    /** Thrown by [refreshUrl] to end the session with [message]. */
    class StopException(message: String, val retryable: Boolean) : Exception(message)

    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    private val events = Channel<Event>(Channel.UNLIMITED)

    private lateinit var machine: LiveSocketMachine
    private lateinit var url: String
    private var ws: WebSocket? = null
    private var generation = 0
    private var keepSeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var streamTimerJob: Job? = null
    private var lastActivityNs = 0L
    private var closed = false

    private sealed interface Event {
        val gen: Int
        data class Open(override val gen: Int) : Event
        data class Text(override val gen: Int, val text: String) : Event
        data class Lost(override val gen: Int) : Event
    }

    /** Current requested quality (what a reconnect will ask for). */
    val quality: String get() = machine.quality

    fun start(rawUrl: String, quality: String) {
        check(!::machine.isInitialized) { "start() twice" }
        machine = LiveSocketMachine(quality)
        url = LiveEndpoints.webSocketUrl(rawUrl)
        scope.launch { for (e in events) handle(e) }
        scope.launch { watchdog() }
        connect()
    }

    fun changeStream(quality: String) {
        if (closed || !::machine.isInitialized) return
        Diag.log("LIVE_CHANGE_STREAM", "quality" to quality)
        execute(machine.changeStream(quality))
    }

    fun close() {
        if (closed) return
        closed = true
        closeSocket()
        events.close()
        scope.cancel()
    }

    private fun connect() {
        val gen = ++generation
        lastActivityNs = System.nanoTime()
        Diag.log("LIVE_SOCKET_CONNECT", "gen" to gen)
        val request = try {
            Request.Builder().url(url).header("Origin", LiveEndpoints.ORIGIN).build()
        } catch (e: IllegalArgumentException) {
            // Malformed webSocketUrl / audience token from the server: nothing to retry.
            execute(listOf(LiveSocketMachine.Effect.Stop("視聴セッションの URL が正しくありません", retryable = true)))
            return
        }
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Diag.log("LIVE_SOCKET_OPEN", "gen" to gen)
                events.trySend(Event.Open(gen))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                events.trySend(Event.Text(gen, text))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Diag.log("LIVE_SOCKET_CLOSING", "gen" to gen, "code" to code, "reason" to reason)
                webSocket.close(1000, null)
                events.trySend(Event.Lost(gen))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Diag.log("LIVE_SOCKET_FAIL", "gen" to gen, "exc" to t.javaClass.simpleName, "http" to response?.code)
                events.trySend(Event.Lost(gen))
            }
        })
    }

    private fun handle(e: Event) {
        if (closed || e.gen != generation) return
        lastActivityNs = System.nanoTime()
        execute(
            when (e) {
                is Event.Open -> machine.onOpen()
                is Event.Text -> machine.onText(e.text)
                is Event.Lost -> machine.onConnectionLost()
            },
        )
    }

    private fun execute(effects: List<LiveSocketMachine.Effect>) {
        for (fx in effects) {
            if (closed) return
            when (fx) {
                is LiveSocketMachine.Effect.Send -> ws?.send(fx.text)
                is LiveSocketMachine.Effect.KeepSeatEvery -> {
                    Diag.log("LIVE_SEAT_CONNECTED", "keep_s" to fx.intervalMs / 1000)
                    keepSeatJob?.cancel()
                    keepSeatJob = scope.launch {
                        while (isActive) {
                            delay(fx.intervalMs)
                            ws?.send(LiveProtocol.KEEP_SEAT)
                        }
                    }
                }
                is LiveSocketMachine.Effect.Deliver -> listener.onMessage(fx.message)
                is LiveSocketMachine.Effect.StartStreamTimer -> {
                    streamTimerJob?.cancel()
                    streamTimerJob = scope.launch {
                        delay(fx.timeoutMs)
                        streamTimerJob = null
                        Diag.log("LIVE_STREAM_TIMEOUT", "timeout_ms" to fx.timeoutMs)
                        execute(machine.onStreamTimeout())
                    }
                }
                LiveSocketMachine.Effect.CancelStreamTimer -> {
                    streamTimerJob?.cancel()
                    streamTimerJob = null
                }
                is LiveSocketMachine.Effect.ChangeRejected -> listener.onChangeRejected(fx.message)
                is LiveSocketMachine.Effect.Reconnect -> scheduleReconnect(fx)
                is LiveSocketMachine.Effect.Stop -> {
                    Diag.log("LIVE_DISCONNECT", "msg" to fx.message, "retryable" to fx.retryable)
                    closed = true
                    closeSocket()
                    events.close()
                    listener.onStopped(fx.message, fx.retryable)
                    scope.cancel()
                    return
                }
            }
        }
    }

    private fun scheduleReconnect(fx: LiveSocketMachine.Effect.Reconnect) {
        Diag.log(
            "LIVE_RECONNECT", "delay_ms" to fx.delayMs, "refetch_url" to fx.refetchUrl,
            "new_token" to (fx.audienceToken != null), "failures" to machine.failures,
        )
        closeSocket()
        generation++ // anything still in flight from the old socket is now stale
        listener.onReconnecting(machine.failures)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(fx.delayMs)
            when {
                fx.audienceToken != null -> url = LiveEndpoints.withAudienceToken(url, fx.audienceToken)
                fx.refetchUrl -> try {
                    url = LiveEndpoints.webSocketUrl(refreshUrl())
                } catch (e: StopException) {
                    execute(listOf(LiveSocketMachine.Effect.Stop(e.message ?: "視聴を続けられません", e.retryable)))
                    return@launch
                } catch (e: LiveException) {
                    // Network trouble: keep the old URL (its token lasts ~24 h); the next failure counts.
                }
            }
            if (!closed) connect()
        }
    }

    /** The server pings every ~30 s; 90 s of silence means the connection is dead even if TCP has not noticed. */
    private suspend fun watchdog() {
        while (true) {
            delay(15_000)
            if (ws != null && System.nanoTime() - lastActivityNs > SILENCE_LIMIT_NS) {
                Diag.log("LIVE_SOCKET_SILENT", "limit_s" to SILENCE_LIMIT_NS / 1_000_000_000L)
                events.trySend(Event.Lost(generation))
            }
        }
    }

    private fun closeSocket() {
        keepSeatJob?.cancel()
        keepSeatJob = null
        ws?.let { if (!it.close(1000, null)) it.cancel() }
        ws = null
    }

    companion object {
        private const val SILENCE_LIMIT_NS = 90_000_000_000L
    }
}
