package com.example.nicotv.ui.player

import android.view.KeyEvent as AndroidKeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import com.example.nicotv.NicoTvApp
import com.example.nicotv.ui.player.comment.CommentOverlay
import com.example.nicotv.ui.player.comment.CommentSettingsStore
import kotlinx.coroutines.delay

private const val CONTROLS_TIMEOUT_MS = 4_000L

/**
 * Full-screen player. D-pad: Center = play/pause (+ controls), Left/Right = seek ±10s (accelerating),
 * Up / Menu = settings menu, Down = show controls, Back = close menu → hide controls → [onBack].
 */
@Composable
fun PlayerScreen(videoId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as NicoTvApp
    val session = remember(videoId) { PlayerSession(app, app.container, videoId) }
    DisposableEffect(session) { onDispose { session.release() } }

    // Pause when the activity stops (home button, screen off, ...).
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner, session) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> session.player.pause()
                else -> Unit
            }
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Keep the screen on only while actually playing.
    val view = LocalView.current
    DisposableEffect(view, session.isPlaying) {
        view.keepScreenOn = session.isPlaying
        onDispose { view.keepScreenOn = false }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        PlayerContent(session, resumed, onBack)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerContent(session: PlayerSession, resumed: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val player = session.player
    val scope = rememberCoroutineScope()
    val seek = remember(session) { SeekController(player, scope) }
    val settingsStore = remember { CommentSettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.load()) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }

    fun poke() {
        controlsVisible = true
        interaction++
    }

    val phase = session.phase
    val isError = phase is PlayerSession.Phase.Error
    val ready = phase == PlayerSession.Phase.Ready
    val ended = session.playbackState == Player.STATE_ENDED

    // Auto-hide controls.
    LaunchedEffect(controlsVisible, interaction, menuOpen, ended, seek.targetMs) {
        if (controlsVisible && !menuOpen && !ended && seek.targetMs == null) {
            delay(CONTROLS_TIMEOUT_MS)
            controlsVisible = false
        }
    }
    // Root keeps focus whenever no menu / error buttons are shown.
    LaunchedEffect(menuOpen, isError) {
        if (!menuOpen && !isError) runCatching { rootFocus.requestFocus() }
    }

    fun handleBack() {
        when {
            menuOpen -> menuOpen = false
            seek.targetMs != null -> seek.cancel()
            controlsVisible && !isError -> controlsVisible = false
            else -> onBack()
        }
    }
    // Fallback when nothing inside the screen has focus (normally the preview handler below gets Back first).
    BackHandler { handleBack() }

    fun togglePlay() {
        if (seek.commit()) {
            player.play()
            return
        }
        when {
            ended -> { player.seekTo(0); player.play() }
            session.playWhenReady -> player.pause()
            else -> player.play()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            // No background: the window is already black and a full-screen fill costs GPU time every frame.
            // Back is handled here, before Compose turns it into a focus "exit" (which would swallow the first press
            // while a menu item / error button is focused).
            .onPreviewKeyEvent { ev ->
                if (ev.nativeKeyEvent.keyCode != AndroidKeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
                if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) handleBack()
                true
            }
            .focusRequester(rootFocus)
            // Not focusable while the menu / error buttons are up, so focus can't leak out of them to the root.
            .focusable(enabled = !menuOpen && !isError)
            .onKeyEvent { ev ->
                if (menuOpen || !ready) return@onKeyEvent false
                val native = ev.nativeKeyEvent
                when (ev.type) {
                    KeyEventType.KeyDown -> when (native.keyCode) {
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        AndroidKeyEvent.KEYCODE_SPACE,
                        -> {
                            if (native.repeatCount == 0) togglePlay()
                            poke(); true
                        }
                        AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); poke(); true }
                        AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); poke(); true }
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> {
                            seek.seekBy(-1, native.repeatCount); poke(); true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                            seek.seekBy(+1, native.repeatCount); poke(); true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_MENU -> {
                            if (native.repeatCount == 0) menuOpen = true
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { poke(); true }
                        else -> false
                    }
                    else -> false
                }
            },
    ) {
        // Video surface (SurfaceView inside PlayerView, no built-in controller, never focusable).
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setKeepContentOnPlayerReset(true)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = FrameLayout.FOCUS_BLOCK_DESCENDANTS
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    this.player = player
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        CommentOverlay(
            player = player,
            comments = session.comments,
            settings = settings,
            running = session.isPlaying && resumed,
            positionKey = session.positionVersion to session.isPlaying,
        )

        if (ready && session.playbackState == Player.STATE_BUFFERING) {
            BufferingIndicator(Modifier.align(Alignment.Center))
        }
        if (ready && !controlsVisible && !session.playWhenReady && !ended) {
            PausedBadge(Modifier.align(Alignment.TopEnd).padding(32.dp))
        }

        AnimatedVisibility(
            visible = ready && controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            ControlsWithProgress(session, seek, settings.enabled, session.loop)
        }

        val notice = session.notice
        var noticeText by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(notice) {
            if (notice != null) {
                noticeText = notice.second
                delay(3_000)
                noticeText = null
            }
        }
        noticeText?.let { NoticeLabel(it, Modifier.align(Alignment.TopCenter).padding(top = 72.dp)) }

        AnimatedVisibility(
            visible = menuOpen && ready,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            PlayerMenu(
                settings = settings,
                onSettingsChange = {
                    settings = it
                    settingsStore.save(it)
                },
                loop = session.loop,
                onLoopChange = session::updateLoop,
                qualities = session.watch?.availableVideoQualities.orEmpty(),
                currentQualityId = session.qualityId,
                onQuality = {
                    session.changeQuality(it)
                    menuOpen = false
                    poke()
                },
                firstItemFocus = menuFocus,
            )
        }

        when (phase) {
            PlayerSession.Phase.Loading -> LoadingView(session.watch?.title)
            is PlayerSession.Phase.Error -> ErrorView(phase.message, onRetry = { session.retry() }, onBack = onBack)
            PlayerSession.Phase.Ready -> Unit
        }
    }
}

/** Controls with a 4 Hz progress poll that only runs while they are visible. */
@Composable
private fun ControlsWithProgress(session: PlayerSession, seek: SeekController, commentsOn: Boolean, loop: Boolean) {
    val player = session.player
    var position by remember { mutableLongStateOf(player.currentPosition) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            buffered = player.bufferedPosition
            duration = player.duration.takeIf { it > 0 } ?: ((session.watch?.durationSec ?: 0) * 1000L)
            delay(250)
        }
    }
    val qualityLabel = session.watch?.videoQualities?.firstOrNull { it.id == session.qualityId }?.label
    PlayerControlsOverlay(
        title = session.watch?.title.orEmpty(),
        positionMs = position,
        durationMs = duration,
        bufferedMs = buffered,
        isPlaying = session.playWhenReady && session.playbackState != Player.STATE_ENDED,
        isBuffering = session.playbackState == Player.STATE_BUFFERING,
        isEnded = session.playbackState == Player.STATE_ENDED,
        seekTargetMs = seek.targetMs,
        seekDeltaMs = seek.deltaMs,
        qualityLabel = qualityLabel,
        commentsOn = commentsOn,
        loop = loop,
    )
}
