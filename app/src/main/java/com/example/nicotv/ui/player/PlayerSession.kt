package com.example.nicotv.ui.player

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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import com.example.nicotv.AppContainer
import com.example.nicotv.BuildConfig
import com.example.nicotv.data.model.Comment
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.VideoQuality
import com.example.nicotv.data.model.WatchData
import com.example.nicotv.diag.Diag
import com.example.nicotv.diag.DiagNames
import com.example.nicotv.diag.LogSnapshotter
import com.example.nicotv.diag.PlayerDiagListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Interceptor

private const val TAG = "NicoPlayer"

/**
 * Owns the ExoPlayer and the watch → access-rights → prepare flow for one video. Created per PlayerScreen
 * (remember(videoId)) and [release]d on dispose. All state is Compose snapshot state, mutated on the main thread.
 */
@Stable
@OptIn(UnstableApi::class)
class PlayerSession(
    context: Context,
    private val container: AppContainer,
    val videoId: String,
) {
    sealed interface Phase {
        data object Loading : Phase
        data object Ready : Phase
        data class Error(val message: String) : Phase
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repo = container.videoRepository

    /**
     * Playlists, fMP4 segments and the AES-128 key all go through the shared client (cookie jar → domand_bid).
     * Debug builds add a tiny logging interceptor on a derived client (same pool / cookie jar).
     */
    private val callFactory: Call.Factory =
        if (BuildConfig.DEBUG) container.okHttpClient.newBuilder().addInterceptor(HlsLogInterceptor).build()
        else container.okHttpClient
    private val mediaSourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(callFactory))

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    /** Decoder allocate/release journal. Never removed: the callbacks of `player.release()` must still arrive. */
    private val diagListener = PlayerDiagListener("video")
    private var readyLogged = false

    private val settingsStore = PlayerSettingsStore(context)

    /** Loop playback (REPEAT_MODE_ONE). Persisted; re-applied on every [prepare]. */
    var loop by mutableStateOf(settingsStore.loop)
        private set

    var phase by mutableStateOf<Phase>(Phase.Loading)
        private set
    var watch by mutableStateOf<WatchData?>(null)
        private set
    var comments by mutableStateOf<List<Comment>?>(null)
        private set
    var qualityId by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var playbackState by mutableIntStateOf(Player.STATE_IDLE)
        private set
    var playWhenReady by mutableStateOf(false)
        private set
    /** Bumped on every seek / discontinuity, so position-derived UI (comments) can redraw while paused. */
    var positionVersion by mutableIntStateOf(0)
        private set
    /** One-shot notice for a toast-like label (comment fetch failure, quality change, ...). */
    var notice by mutableStateOf<Pair<Long, String>?>(null)
        private set

    private var loadJob: Job? = null
    private var commentsJob: Job? = null
    private var resumeAtMs = 0L
    private var lastAutoRefreshAt = -1L

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
        }

        override fun onPlayWhenReadyChanged(pwr: Boolean, reason: Int) {
            playWhenReady = pwr
            Diag.log("VIDEO_PLAY_WHEN_READY", "video" to videoId, "value" to pwr, "reason" to DiagNames.playWhenReadyReason(reason))
        }

        override fun onPlaybackStateChanged(state: Int) {
            playbackState = state
            if (state == Player.STATE_ENDED) {
                Diag.log("VIDEO_ENDED", "video" to videoId)
            } else if (state == Player.STATE_READY && !readyLogged) {
                readyLogged = true // first READY after each prepare only (not every seek / rebuffer)
                Diag.log("VIDEO_READY", "video" to videoId, "pos_ms" to player.currentPosition)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            positionVersion++
        }

        override fun onPlayerError(error: PlaybackException) = handlePlayerError(error)
    }

    init {
        player.addListener(listener)
        player.addAnalyticsListener(diagListener)
        Diag.log("VIDEO_OPEN", "video" to videoId)
        if (BuildConfig.DEBUG) player.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger("NicoExo"))
        load(resumeMs = 0L, playWhenReady = true)
    }

    fun updateLoop(enabled: Boolean) {
        loop = enabled
        Diag.log("VIDEO_LOOP", "video" to videoId, "enabled" to enabled)
        settingsStore.loop = enabled
        player.repeatMode = repeatModeFor(enabled)
    }

    fun retry() = load(resumeAtMs, playWhenReady = true)

    fun changeQuality(id: String) {
        val w = watch ?: return
        if (id == qualityId || phase != Phase.Ready) return
        val pos = player.currentPosition
        val pwr = player.playWhenReady
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val url = try {
                    repo.createHlsUrl(w, id)
                } catch (e: NicoException) {
                    // accessRightKey may have expired: refresh the watch data once.
                    Log.w(TAG, "access-rights failed (${e.message}); refreshing watch", e)
                    val fresh = repo.watch(videoId)
                    watch = fresh
                    repo.createHlsUrl(fresh, id)
                }
                Diag.log("VIDEO_QUALITY", "video" to videoId, "from" to qualityId, "to" to id, "pos_ms" to pos)
                qualityId = id
                prepare(url, pos, pwr)
                val label = w.videoQualities.firstOrNull { it.id == id }?.label ?: id
                Log.i(TAG, "quality -> $id at ${pos}ms")
                postNotice("画質: $label")
            } catch (e: CancellationException) {
                throw e
            } catch (e: NicoException) {
                postNotice("画質を変更できませんでした: ${e.message}")
            }
        }
    }

    private fun load(resumeMs: Long, playWhenReady: Boolean) {
        loadJob?.cancel()
        phase = Phase.Loading
        loadJob = scope.launch {
            try {
                val w = repo.watch(videoId)
                watch = w
                // threadKey is per-watch: (re)load comments if we don't have them yet, in parallel with playback.
                if (comments == null && commentsJob?.isActive != true) loadComments(w)
                val q = qualityId?.takeIf { id -> w.availableVideoQualities.any { it.id == id } }
                    ?: defaultQuality(w)?.id
                val url = repo.createHlsUrl(w, q)
                qualityId = q ?: w.defaultVideoQualityId
                Log.i(TAG, "watch ok: $videoId '${w.title}' quality=$qualityId resume=${resumeMs}ms")
                Diag.log("VIDEO_WATCH_OK", "video" to videoId, "title" to w.title, "quality" to qualityId)
                prepare(url, resumeMs, playWhenReady)
                phase = Phase.Ready
            } catch (e: CancellationException) {
                throw e
            } catch (e: NicoException) {
                Log.w(TAG, "load failed: ${e.message}", e)
                Diag.log("VIDEO_LOAD_FAIL", "video" to videoId, "exc" to e.javaClass.simpleName, "msg" to e.message)
                resumeAtMs = resumeMs
                phase = Phase.Error(e.message ?: "再生できません")
            } catch (e: Exception) {
                Log.e(TAG, "load failed", e)
                Diag.log("VIDEO_LOAD_FAIL", "video" to videoId, "exc" to e.javaClass.simpleName, "msg" to e.message)
                resumeAtMs = resumeMs
                phase = Phase.Error("再生できません（${e.javaClass.simpleName}）")
            }
        }
    }

    private fun loadComments(w: WatchData) {
        commentsJob = scope.launch {
            try {
                val list = repo.comments(w)
                Log.i(TAG, "comments: ${list.size}")
                comments = list
            } catch (e: CancellationException) {
                throw e
            } catch (e: NicoException) {
                Log.w(TAG, "comments failed: ${e.message}", e)
                postNotice("コメントを取得できませんでした: ${e.message}")
            }
        }
    }

    private fun prepare(url: String, positionMs: Long, playWhenReady: Boolean) {
        Diag.log("VIDEO_PREPARE", "video" to videoId, "quality" to qualityId, "resume_ms" to positionMs, "play" to playWhenReady)
        readyLogged = false
        val source = mediaSourceFactory.createMediaSource(MediaItem.fromUri(url))
        // Repeat mode is a player property that survives setMediaSource, but set it here anyway so quality
        // changes, retries and automatic refreshes can never lose it.
        player.repeatMode = repeatModeFor(loop)
        player.setMediaSource(source, positionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    private fun handlePlayerError(error: PlaybackException) {
        val pos = player.currentPosition
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        Log.w(TAG, "player error ${error.errorCodeName} http=${http?.responseCode} at ${pos}ms", error)
        val decoderFailure = isDecoderInitFailure(error)
        Diag.log(
            "VIDEO_ERROR", "video" to videoId, "code" to error.errorCodeName, "http" to http?.responseCode,
            "decoder_failure" to decoderFailure, "pos_ms" to pos, "open_decoders" to diagListener.openDecoders(),
        )
        if (decoderFailure) snapshotAfterDecoderFailure()
        val now = SystemClock.elapsedRealtime()
        // Expired domand_bid / content URL (e.g. after a long pause): silently refresh once per minute.
        if (http != null && http.responseCode in REFRESHABLE_CODES &&
            (lastAutoRefreshAt < 0 || now - lastAutoRefreshAt > 60_000)
        ) {
            lastAutoRefreshAt = now
            load(pos, playWhenReady = true)
            return
        }
        resumeAtMs = pos
        phase = Phase.Error(
            when {
                isDecoderInitFailure(error) -> DECODER_STUCK_MESSAGE
                http != null -> "動画データを取得できませんでした（HTTP ${http.responseCode}）"
                error.errorCode in NETWORK_ERRORS -> "ネットワークに接続できません"
                else -> "再生できませんでした（${error.errorCodeName}）"
            },
        )
    }

    /** Decoder stuck: save the system log now (rate-limited, needs READ_LOGS) and say so on the error screen. */
    private fun snapshotAfterDecoderFailure() {
        scope.launch {
            val r = container.logSnapshots.captureAuto("decoder_init_failure_video")
            val p = phase
            if (r is LogSnapshotter.Result.Saved && p is Phase.Error && p.message == DECODER_STUCK_MESSAGE) {
                phase = Phase.Error(p.message + DIAG_SAVED_SUFFIX)
            }
        }
    }

    private fun postNotice(text: String) {
        notice = SystemClock.elapsedRealtime() to text
    }

    fun release() {
        Diag.log("VIDEO_RELEASE", "video" to videoId, "pos_ms" to player.currentPosition, "open_decoders" to diagListener.openDecoders())
        diagListener.flushDropped()
        scope.cancel()
        player.removeListener(listener)
        player.release()
    }

    private object HlsLogInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val req = chain.request()
            val res = chain.proceed(req)
            val path = req.url.encodedPath
            val isSegment = path.endsWith(".cmfv") || path.endsWith(".cmfa") || path.endsWith(".m4s") ||
                path.endsWith(".ts") || path.endsWith(".mp4")
            if (!isSegment || !res.isSuccessful) {
                Log.d("NicoHls", "${res.code} ${req.url.host}${path.takeLast(60)}")
            }
            return res
        }
    }

    companion object {
        private val REFRESHABLE_CODES = setOf(401, 403, 404, 410)
        private val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )

        /** Highest available quality (1080p for premium accounts, otherwise up to 720p). */
        fun defaultQuality(w: WatchData): VideoQuality? =
            w.availableVideoQualities.maxByOrNull { it.qualityLevel }
    }
}
