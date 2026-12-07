package com.example.nicotv.ui.live.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.hls.HlsMediaSource
import com.example.nicotv.AppContainer
import com.example.nicotv.data.live.LiveActionResult
import com.example.nicotv.data.live.LiveAvailability
import com.example.nicotv.data.live.LiveException
import com.example.nicotv.data.live.LiveQualities
import com.example.nicotv.data.live.LiveServerMessage
import com.example.nicotv.data.live.LiveWatchInfo
import com.example.nicotv.data.live.LiveWatchSession
import com.example.nicotv.data.live.NdgrClient
import com.example.nicotv.data.live.NdgrProto
import com.example.nicotv.data.model.Comment
import com.example.nicotv.diag.Diag
import com.example.nicotv.diag.DiagNames
import com.example.nicotv.diag.LogSnapshotter
import com.example.nicotv.diag.PlayerDiagListener
import com.example.nicotv.ui.player.comment.CommentFeed
import com.example.nicotv.ui.player.comment.CommentStream
import com.example.nicotv.ui.player.DECODER_STUCK_MESSAGE
import com.example.nicotv.ui.player.DIAG_SAVED_SUFFIX
import com.example.nicotv.ui.player.isDecoderInitFailure
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "NicoLive"

/**
 * One live / timeshift program on screen: watch page -> WebSocket seat -> ExoPlayer (HLS) + NDGR comments.
 * Created per screen (remember(programId)); [start] / [stop] follow ON_START / ON_STOP (the seat, the comment stream
 * and the decoder are released in the background and rebuilt on return, timeshift at the same position); [release] on
 * dispose. Compose state, main thread only.
 */
@Stable
@OptIn(UnstableApi::class)
class LivePlayerSession(
    context: Context,
    private val container: AppContainer,
    val programId: String,
) {
    sealed interface Phase {
        data class Loading(val label: String) : Phase
        /** Cannot play (yet): message + possible reservation action. */
        data class Blocked(val availability: LiveAvailability) : Phase
        data object Playing : Phase
        /** Error (retryable: 再試行) or the end of the program. */
        data class Stopped(val message: String, val retryable: Boolean) : Phase
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Last line of defence: an unexpected exception in any session coroutine stops playback instead of the app. */
    private val crashGuard = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "unexpected error", e)
        Diag.log("LIVE_UNEXPECTED_ERROR", "program" to programId, "exc" to e.javaClass.simpleName, "msg" to e.message)
        mainHandler.post { failUnexpectedly() }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + crashGuard)
    private val repo = container.liveRepository
    private var released = false

    /** Same approach as PlayerSession: shared client, so the cookie jar adds `dlive_bid` to the key requests. */
    private val mediaSourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(container.okHttpClient))
    /** Live only: LL-HLS reduced to plain HLS (see [LlHlsFilter] for why). */
    private val liveSourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(container.okHttpClient))
        .setPlaylistParserFactory(PlainHlsPlaylistParserFactory())

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    /** Decoder allocate/release journal. Never removed: the callbacks of `player.release()` must still arrive. */
    private val diagListener = PlayerDiagListener("live")
    private var readyLogged = false

    val timeSource = LiveTimeSource(player)
    private val feed = CommentFeed()

    var phase by mutableStateOf<Phase>(Phase.Loading("番組情報を読み込み中…"))
        private set
    var info by mutableStateOf<LiveWatchInfo?>(null)
        private set
    var viewers by mutableStateOf<Long?>(null)
        private set
    var commentCount by mutableStateOf<Long?>(null)
        private set
    var scheduleEndMs by mutableStateOf<Long?>(null)
        private set
    var qualities by mutableStateOf<List<String>>(emptyList())
        private set
    var quality by mutableStateOf<String?>(null)
        private set
    var comments by mutableStateOf<CommentStream?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var playbackState by mutableIntStateOf(Player.STATE_IDLE)
        private set
    var playWhenReady by mutableStateOf(false)
        private set
    var positionVersion by mutableIntStateOf(0)
        private set
    var notice by mutableStateOf<Pair<Long, String>?>(null)
        private set
    /** A reservation action is running. */
    var actionBusy by mutableStateOf(false)
        private set
    /** Result message of the last failed reservation action. */
    var actionError by mutableStateOf<String?>(null)
        private set

    val isLive: Boolean get() = info?.isTimeshift != true

    private var started = false
    private var socket: LiveWatchSession? = null
    private var loadJob: Job? = null
    private var commentJob: Job? = null
    private var seekRestartJob: Job? = null
    private var viewUri: String? = null
    private var commentGeneration = 0
    private val batches = Channel<Pair<Int, NdgrClient.Batch>>(256, BufferOverflow.DROP_OLDEST)

    /** Set once the user picks a quality; until then the highest available one is chosen automatically. */
    private var userQuality: String? = null
    private var autoQualityTried = false
    /** First stream, held while the automatic best-quality changeStream is answered. */
    private var streamBeforeAutoQuality: LiveServerMessage.Stream? = null
    /** The next `stream` message must (re)prepare the player (quality change, expired URL). */
    private var prepareOnNextStream = false
    private var hasMedia = false
    /** Timeshift position to resume at (background / quality change / refresh). */
    private var resumeAtMs: Long? = null
    private var lastRefreshAt = -1L
    private val recoveries = RecoveryBudget()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
        }

        override fun onPlayWhenReadyChanged(pwr: Boolean, reason: Int) {
            playWhenReady = pwr
            Diag.log("LIVE_PLAY_WHEN_READY", "program" to programId, "value" to pwr, "reason" to DiagNames.playWhenReadyReason(reason))
        }

        override fun onPlaybackStateChanged(state: Int) {
            playbackState = state
            if (state == Player.STATE_ENDED) {
                Diag.log("LIVE_ENDED", "program" to programId)
            } else if (state == Player.STATE_READY && !readyLogged) {
                readyLogged = true // first READY after each prepare only (not every rebuffer)
                Diag.log("LIVE_READY", "program" to programId, "pos_ms" to player.currentPosition)
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            positionVersion++
            // Timeshift seek: refetch comments around the new position (debounced; SeekController commits once).
            if (reason == Player.DISCONTINUITY_REASON_SEEK && !isLive && viewUri != null) {
                seekRestartJob?.cancel()
                seekRestartJob = scope.launch {
                    delay(400)
                    startComments()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) = handlePlayerError(error)
    }

    private val socketListener = object : LiveWatchSession.Listener {
        override fun onMessage(message: LiveServerMessage) {
            try {
                handleMessage(message)
            } catch (e: RuntimeException) {
                // e.g. Media3 rejecting a malformed stream URI: stop this session, keep the app.
                Log.e(TAG, "failed to handle ${message::class.simpleName}", e)
                failUnexpectedly()
            }
        }

        override fun onChangeRejected(message: String) {
            Diag.log("LIVE_CHANGE_REJECTED", "program" to programId, "msg" to message)
            // The previous stream keeps playing; undo what the change request prepared.
            val held = streamBeforeAutoQuality
            streamBeforeAutoQuality = null
            when {
                // The automatic "best quality" request was refused: play the stream we already have.
                held != null && !hasMedia -> playStream(held)
                player.playerError != null -> {
                    stopWork()
                    phase = Phase.Stopped("映像を取得できませんでした（$message）", retryable = true)
                }
                else -> {
                    prepareOnNextStream = false
                    resumeAtMs = null
                    userQuality = quality
                    postNotice("画質を変更できませんでした: $message")
                }
            }
        }

        private fun handleMessage(message: LiveServerMessage) {
            when (message) {
                is LiveServerMessage.Stream -> onStream(message)
                is LiveServerMessage.MessageServer -> {
                    message.vposBaseTimeMs?.let { timeSource.vposBaseMs = it }
                    if (message.viewUri != viewUri) {
                        viewUri = message.viewUri
                        startComments()
                    }
                }
                is LiveServerMessage.Statistics -> {
                    message.viewers?.let { viewers = it }
                    message.comments?.let { commentCount = it }
                }
                is LiveServerMessage.Schedule -> message.endMs?.let { scheduleEndMs = it }
                is LiveServerMessage.ServerTime -> timeSource.serverOffsetMs = message.currentMs - System.currentTimeMillis()
                else -> Unit
            }
        }

        override fun onStopped(message: String, retryable: Boolean) {
            if (released) return
            Log.i(TAG, "session stopped: $message")
            Diag.log("LIVE_SESSION_STOPPED", "program" to programId, "msg" to message, "retryable" to retryable)
            socket = null
            if (!isLive && hasMedia) resumeAtMs = player.currentPosition
            stopWork()
            player.stop()
            phase = Phase.Stopped(message, retryable)
        }

        override fun onReconnecting(failures: Int) {
            Diag.log("LIVE_RECONNECTING", "program" to programId, "failures" to failures)
            if (failures > 0) postNotice("再接続しています…")
        }
    }

    init {
        player.addListener(playerListener)
        player.addAnalyticsListener(diagListener)
        Diag.log("LIVE_OPEN", "program" to programId)
        scope.launch { consumeComments() }
    }

    /** ON_START (also delivered right after the screen subscribes): connect if not connected. */
    fun start() {
        if (started) return
        started = true
        Diag.log("LIVE_START", "program" to programId)
        connect()
    }

    /** ON_STOP: give the seat back, stop comments and the decoder; [start] rebuilds everything. */
    fun stop() {
        if (!started) return
        started = false
        Diag.log("LIVE_STOP", "program" to programId, "open_decoders" to diagListener.openDecoders())
        if (!isLive && hasMedia) resumeAtMs = player.currentPosition
        stopWork()
        player.stop()
        player.clearMediaItems()
        hasMedia = false
    }

    fun retry() {
        Diag.log("LIVE_RETRY", "program" to programId)
        recoveries.reset()
        stopWork()
        player.stop()
        player.clearMediaItems()
        hasMedia = false
        started = true
        connect()
    }

    fun release() {
        Diag.log("LIVE_RELEASE", "program" to programId, "open_decoders" to diagListener.openDecoders())
        diagListener.flushDropped()
        released = true
        stopWork()
        scope.cancel()
        batches.close()
        player.removeListener(playerListener)
        player.release()
    }

    fun changeQuality(q: String) {
        val s = socket ?: return
        if (q == quality || q !in qualities) return
        userQuality = q
        Diag.log("LIVE_QUALITY", "program" to programId, "from" to quality, "to" to q)
        if (!isLive && hasMedia) resumeAtMs = player.currentPosition
        prepareOnNextStream = true
        s.changeStream(q)
        postNotice("画質: ${LiveQualities.label(q)}")
    }

    /** Live: pause, or resume at the live edge. Timeshift: plain play/pause. */
    fun togglePlay() {
        when {
            player.playWhenReady -> player.pause()
            isLive -> {
                player.seekToDefaultPosition()
                player.play()
            }
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
            }
            else -> player.play()
        }
    }

    /** 「タイムシフト予約する」 (POST). Only after an explicit confirmation in the UI. */
    fun reserveTimeshift() = runAction { repo.reserveTimeshift(programId) }

    /** 「視聴を開始する」 (PATCH: starts the viewing period). Only after an explicit confirmation in the UI. */
    fun startTimeshiftWatching() = runAction { repo.startTimeshiftWatching(programId) }

    private fun runAction(call: suspend () -> LiveActionResult) {
        if (actionBusy) return
        actionBusy = true
        actionError = null
        scope.launch {
            val r = call()
            actionBusy = false
            when (r) {
                LiveActionResult.Done -> if (started) connect() // re-read the page: reserved / playable now
                is LiveActionResult.Failed -> actionError = r.message
            }
        }
    }

    // ---- connection ----

    private fun connect() {
        loadJob?.cancel()
        phase = Phase.Loading("番組情報を読み込み中…")
        loadJob = scope.launch {
            val i = try {
                repo.watchInfo(programId)
            } catch (e: LiveException) {
                Diag.log("LIVE_INFO_FAIL", "program" to programId, "msg" to e.message)
                phase = Phase.Stopped(e.message ?: "番組情報を取得できませんでした", retryable = true)
                return@launch
            }
            info = i
            Diag.log("LIVE_INFO", "program" to programId, "title" to i.title, "mode" to if (i.isTimeshift) "timeshift" else "live", "status" to i.status)
            timeSource.vposBaseMs = i.vposBaseTimeMs ?: 0L
            timeSource.isLive = !i.isTimeshift
            val availability = i.availability(System.currentTimeMillis())
            val url = i.webSocketUrl
            if (availability !is LiveAvailability.Playable || url == null) {
                Diag.log("LIVE_BLOCKED", "program" to programId, "availability" to availability.javaClass.simpleName)
                phase = Phase.Blocked(availability)
                return@launch
            }
            phase = Phase.Loading("接続中…")
            socket?.close()
            val wasTimeshift = i.isTimeshift
            val session = LiveWatchSession(
                repo.webSocketClient, scope,
                refreshUrl = {
                    val fresh = repo.watchInfo(programId)
                    when {
                        // The live program ended while we were reconnecting: its page now offers the timeshift seat.
                        fresh.isTimeshift != wasTimeshift ->
                            throw LiveWatchSession.StopException("番組が終了しました", retryable = false)
                        else -> fresh.webSocketUrl
                            ?: throw LiveWatchSession.StopException("この番組は現在視聴できません", retryable = true)
                    }
                },
                listener = socketListener,
            )
            socket = session // before start(): start() may already report a failure
            session.start(url, quality ?: userQuality ?: LiveQualities.INITIAL)
        }
    }

    private fun onStream(s: LiveServerMessage.Stream) {
        val added = container.cookieStore.addSessionCookies(s.cookies.mapNotNull { it.toOkHttp() })
        qualities = s.availableQualities
        Log.i(TAG, "stream quality=${s.quality} available=${s.availableQualities} cookies=$added")
        Diag.log("LIVE_STREAM", "program" to programId, "quality" to s.quality, "available" to s.availableQualities.size)
        // Highest quality by default (as for videos): ask once for the best one and prepare with that stream.
        if (userQuality == null && !autoQualityTried) {
            autoQualityTried = true
            val best = LiveQualities.best(s.availableQualities)
            if (best != null && best != s.quality) {
                streamBeforeAutoQuality = s
                socket?.changeStream(best)
                return
            }
        }
        streamBeforeAutoQuality = null
        playStream(s)
    }

    private fun playStream(s: LiveServerMessage.Stream) {
        quality = s.quality
        if (prepareOnNextStream || !hasMedia || player.playerError != null || player.playbackState == Player.STATE_IDLE) {
            prepareOnNextStream = false
            prepare(s.uri)
        }
        phase = Phase.Playing
    }

    private fun prepare(uri: String) {
        Diag.log("LIVE_PREPARE", "program" to programId, "mode" to if (isLive) "live" else "timeshift", "quality" to quality, "resume_ms" to resumeAtMs, "open_decoders" to diagListener.openDecoders())
        readyLogged = false
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .apply {
                if (isLive) {
                    setLiveConfiguration(
                        MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(LIVE_TARGET_OFFSET_MS).build(),
                    )
                }
            }
            .build()
        // Timeshift playlists list every 6-s segment of the program (a 26-h program is ~33k lines / several MB) and
        // are parsed in full on every prepare: prepare only when needed (start, quality change, expired URL).
        val source = (if (isLive) liveSourceFactory else mediaSourceFactory).createMediaSource(item)
        if (isLive) {
            player.setMediaSource(source)
        } else {
            player.setMediaSource(source, (resumeAtMs ?: 0L).coerceAtLeast(0L))
        }
        resumeAtMs = null
        player.prepare()
        player.playWhenReady = true
        hasMedia = true
    }

    private fun handlePlayerError(error: PlaybackException) {
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        Log.w(TAG, "player error ${error.errorCodeName} http=${http?.responseCode}", error)
        val decoderFailure = isDecoderInitFailure(error)
        Diag.log(
            "LIVE_ERROR", "program" to programId, "code" to error.errorCodeName, "http" to http?.responseCode,
            "decoder_failure" to decoderFailure, "open_decoders" to diagListener.openDecoders(),
        )
        if (decoderFailure) snapshotAfterDecoderFailure()
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            Diag.log("LIVE_RECOVER", "program" to programId, "kind" to "behind_live_window")
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        if (!isLive) resumeAtMs = player.currentPosition
        val now = SystemClock.elapsedRealtime()
        val s = socket
        // Signed URL / key expired: ask the seat for the stream again (same quality), once a minute at most.
        if (http != null && http.responseCode in REFRESHABLE_CODES && s != null &&
            (lastRefreshAt < 0 || now - lastRefreshAt > 60_000)
        ) {
            lastRefreshAt = now
            Diag.log("LIVE_RECOVER", "program" to programId, "kind" to "refresh_stream", "http" to http.responseCode)
            prepareOnNextStream = true
            s.changeStream(quality ?: LiveQualities.ABR)
            return
        }
        // Any other mid-stream source error on live (bad data, a stall, …): ask the seat for the stream again and
        // re-prepare at the live edge, a few times per 5 minutes at most.
        if (isLive && s != null && hasMedia && (error as? ExoPlaybackException)?.type == ExoPlaybackException.TYPE_SOURCE &&
            http?.responseCode !in REFRESHABLE_CODES && recoveries.tryUse(now)
        ) {
            Log.i(TAG, "recovering from ${error.errorCodeName}")
            Diag.log("LIVE_RECOVER", "program" to programId, "kind" to "restart_source", "code" to error.errorCodeName)
            prepareOnNextStream = true
            phase = Phase.Loading("映像を読み込み直しています…")
            s.changeStream(quality ?: LiveQualities.ABR)
            return
        }
        stopWork()
        phase = Phase.Stopped(
            when {
                isDecoderInitFailure(error) -> DECODER_STUCK_MESSAGE
                http != null -> "映像を取得できませんでした（HTTP ${http.responseCode}）"
                error.errorCode in NETWORK_ERRORS -> "ネットワークに接続できません"
                else -> "再生できませんでした（${error.errorCodeName}）"
            },
            retryable = true,
        )
    }

    /** Socket, comments and pending work (not the player). */
    private fun stopWork() {
        loadJob?.cancel()
        loadJob = null
        socket?.close()
        socket = null
        seekRestartJob?.cancel()
        commentJob?.cancel()
        commentJob = null
        viewUri = null
        streamBeforeAutoQuality = null
        commentGeneration++
    }

    // ---- comments ----

    /** Comment clock, also valid before the player has media (timeshift resume position). */
    private fun commentNowMs(): Long =
        if (!isLive && !hasMedia) resumeAtMs ?: 0L else timeSource.positionMs()

    private fun startComments() {
        val view = viewUri ?: return
        commentJob?.cancel()
        commentGeneration++
        comments = feed.reset()
        val gen = commentGeneration
        val sink: (NdgrClient.Batch) -> Unit = { batches.trySend(gen to it) }
        commentJob = scope.launch {
            if (isLive) {
                repo.ndgr.runLive(view, sink)
            } else {
                fun atSec() = (timeSource.vposBaseMs + commentNowMs()) / 1000
                repo.ndgr.runTimeshift(
                    view, atSec(), endAtSec = info?.endTimeMs?.let { it / 1000 }, positionSec = { atSec() }, onBatch = sink,
                )
            }
        }
    }

    /** Main: coalesces NDGR batches into one overlay update per ~250 ms. */
    private suspend fun consumeComments() {
        val pending = ArrayList<Pair<Int, NdgrClient.Batch>>()
        while (scope.isActive) {
            pending += batches.receiveCatching().getOrNull() ?: return
            while (true) pending += batches.tryReceive().getOrNull() ?: break
            publish(pending)
            pending.clear()
            delay(250)
        }
    }

    private fun publish(list: List<Pair<Int, NdgrClient.Batch>>) {
        val now = commentNowMs()
        val live = isLive
        val out = ArrayList<Comment>()
        for ((gen, b) in list) {
            if (gen != commentGeneration) continue
            b.statistics?.let { st ->
                st.viewers?.let { viewers = it }
                st.comments?.let { commentCount = it }
            }
            for (c in b.chats) {
                val vpos = c.vpos * 10L
                val shown = if (live) LiveClockMath.liveDisplayVposMs(vpos, now) ?: continue else vpos
                out += NdgrProto.toComment(c, shown)
            }
        }
        if (out.isNotEmpty()) comments = feed.append(out)
    }

    /** Decoder stuck: save the system log now (rate-limited, needs READ_LOGS) and say so on the error screen. */
    private fun snapshotAfterDecoderFailure() {
        scope.launch {
            val r = container.logSnapshots.captureAuto("decoder_init_failure_live")
            val p = phase
            if (r is LogSnapshotter.Result.Saved && p is Phase.Stopped && p.message == DECODER_STUCK_MESSAGE) {
                phase = Phase.Stopped(p.message + DIAG_SAVED_SUFFIX, p.retryable)
            }
        }
    }

    /** Unexpected exception: stop the seat, comments and player; offer 再試行. */
    private fun failUnexpectedly() {
        if (released) return
        stopWork()
        player.stop()
        phase = Phase.Stopped("再生できませんでした", retryable = true)
    }

    private fun postNotice(text: String) {
        notice = SystemClock.elapsedRealtime() to text
    }

    companion object {
        private val REFRESHABLE_CODES = setOf(401, 403, 404, 410)
        private val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
    }
}
