package com.example.nicotv.ui.live.player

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
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.live.LiveAvailability
import com.example.nicotv.data.live.LiveQualities
import com.example.nicotv.data.live.LiveTime
import com.example.nicotv.data.live.LiveWatchInfo
import com.example.nicotv.data.model.VideoQuality
import com.example.nicotv.data.model.formatDuration
import com.example.nicotv.ui.components.formatCount
import com.example.nicotv.ui.player.BufferingIndicator
import com.example.nicotv.ui.player.LoadingView
import com.example.nicotv.ui.player.NoticeLabel
import com.example.nicotv.ui.player.PausedBadge
import com.example.nicotv.ui.player.PlayerControlsOverlay
import com.example.nicotv.ui.player.PlayerMenu
import com.example.nicotv.ui.player.SeekController
import com.example.nicotv.ui.player.comment.CommentOverlay
import com.example.nicotv.ui.player.comment.CommentSettingsStore
import kotlinx.coroutines.delay

private const val CONTROLS_TIMEOUT_MS = 4_000L
private val LiveRed = Color(0xFFE53935)

/**
 * ニコニコ生放送 / タイムシフト player. Same remote layout as the video player: Center = play/pause (live: resume at the
 * live edge), Left/Right = seek (timeshift only), Up / Menu = settings (comments, quality), Back = close menu → hide
 * controls → [onBack]. Programs that cannot be played show the reason (and, when logged in, the reservation actions).
 */
@Composable
fun LiveWatchScreen(programId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as NicoTvApp
    val session = remember(programId) { LivePlayerSession(app, app.container, programId) }
    DisposableEffect(session) { onDispose { session.release() } }

    // ON_START (also replayed right after subscribing) connects; ON_STOP gives the seat back.
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner, session) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> session.start()
                Lifecycle.Event.ON_STOP -> session.stop()
                else -> Unit
            }
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val view = LocalView.current
    DisposableEffect(view, session.isPlaying) {
        view.keepScreenOn = session.isPlaying
        onDispose { view.keepScreenOn = false }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        LiveContent(session, resumed, onBack)
    }
}

/** What a confirmation dialog would do. */
private enum class PendingAction { Reserve, StartWatching }

@OptIn(UnstableApi::class)
@Composable
private fun LiveContent(session: LivePlayerSession, resumed: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val player = session.player
    val scope = rememberCoroutineScope()
    val seek = remember(session) { SeekController(player, scope) }
    val settingsStore = remember { CommentSettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.load()) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<PendingAction?>(null) }
    val rootFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }

    fun poke() {
        controlsVisible = true
        interaction++
    }

    val phase = session.phase
    val playing = phase == LivePlayerSession.Phase.Playing
    val live = session.isLive
    val ended = !live && session.playbackState == Player.STATE_ENDED

    LaunchedEffect(controlsVisible, interaction, menuOpen, ended, seek.targetMs) {
        if (controlsVisible && !menuOpen && !ended && seek.targetMs == null) {
            delay(CONTROLS_TIMEOUT_MS)
            controlsVisible = false
        }
    }
    LaunchedEffect(menuOpen, playing) {
        if (!menuOpen && playing) runCatching { rootFocus.requestFocus() }
    }
    LaunchedEffect(playing) { if (!playing) menuOpen = false }

    fun handleBack() {
        when {
            confirm != null -> confirm = null
            menuOpen -> menuOpen = false
            seek.targetMs != null -> seek.cancel()
            playing && controlsVisible -> controlsVisible = false
            else -> onBack()
        }
    }
    BackHandler { handleBack() }

    fun togglePlay() {
        if (!live && seek.commit()) {
            player.play()
            return
        }
        session.togglePlay()
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.nativeKeyEvent.keyCode != AndroidKeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
                if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) handleBack()
                true
            }
            .focusRequester(rootFocus)
            .focusable(enabled = playing && !menuOpen)
            .onKeyEvent { ev ->
                if (menuOpen || !playing) return@onKeyEvent false
                val native = ev.nativeKeyEvent
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (native.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    AndroidKeyEvent.KEYCODE_SPACE,
                    -> {
                        if (native.repeatCount == 0) togglePlay()
                        poke(); true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (!session.playWhenReady) session.togglePlay()
                        poke(); true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); poke(); true }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!live) seek.seekBy(-1, native.repeatCount)
                        poke(); true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!live) seek.seekBy(+1, native.repeatCount)
                        poke(); true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_MENU -> {
                        if (native.repeatCount == 0) menuOpen = true
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { poke(); true }
                    else -> false
                }
            },
    ) {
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

        if (playing) {
            CommentOverlay(
                stream = session.comments,
                timeSource = session.timeSource,
                settings = settings,
                running = session.isPlaying && resumed,
                positionKey = session.positionVersion to session.isPlaying,
            )
            if (session.playbackState == Player.STATE_BUFFERING) BufferingIndicator(Modifier.align(Alignment.Center))
            if (!controlsVisible && !session.playWhenReady && !ended) {
                PausedBadge(Modifier.align(Alignment.TopEnd).padding(32.dp))
            }
        }

        AnimatedVisibility(
            visible = playing && controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (live) LiveControls(session, settings.enabled) else TimeshiftControls(session, seek, settings.enabled)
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
            visible = menuOpen && playing,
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
                loop = null,
                onLoopChange = {},
                qualities = session.qualities.map(::qualityItem),
                currentQualityId = session.quality,
                onQuality = {
                    session.changeQuality(it)
                    menuOpen = false
                    poke()
                },
                firstItemFocus = menuFocus,
            )
        }

        when (phase) {
            is LivePlayerSession.Phase.Loading -> LoadingView(session.info?.title ?: phase.label)
            is LivePlayerSession.Phase.Blocked -> BlockedView(
                info = session.info,
                availability = phase.availability,
                busy = session.actionBusy,
                actionError = session.actionError,
                dialogOpen = confirm != null,
                onAction = { confirm = it },
                onReload = session::retry,
                onBack = onBack,
            )
            is LivePlayerSession.Phase.Stopped -> MessageView(
                title = session.info?.title,
                message = phase.message,
                onRetry = if (phase.retryable) session::retry else null,
                onBack = onBack,
            )
            LivePlayerSession.Phase.Playing -> Unit
        }

        confirm?.let { action ->
            ConfirmDialog(
                action = action,
                onConfirm = {
                    confirm = null
                    when (action) {
                        PendingAction.Reserve -> session.reserveTimeshift()
                        PendingAction.StartWatching -> session.startTimeshiftWatching()
                    }
                },
                onCancel = { confirm = null },
            )
        }
    }
}

/** Menu rows reuse VideoQuality: id = the live quality name, sorted by qualityLevel (自動 first). */
private fun qualityItem(q: String) = VideoQuality(
    id = q,
    label = LiveQualities.label(q),
    width = 0,
    height = 0,
    bitRate = 0,
    qualityLevel = if (q == LiveQualities.ABR) Int.MAX_VALUE else LiveQualities.rank(q),
    isAvailable = true,
)

@Composable
private fun TimeshiftControls(session: LivePlayerSession, seek: SeekController, commentsOn: Boolean) {
    val player = session.player
    var position by remember { mutableLongStateOf(player.currentPosition) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            buffered = player.bufferedPosition
            duration = player.duration.takeIf { it > 0 } ?: 0L
            delay(250)
        }
    }
    PlayerControlsOverlay(
        title = "タイムシフト  ${session.info?.title.orEmpty()}",
        positionMs = position,
        durationMs = duration,
        bufferedMs = buffered,
        isPlaying = session.playWhenReady && session.playbackState != Player.STATE_ENDED,
        isBuffering = session.playbackState == Player.STATE_BUFFERING,
        isEnded = session.playbackState == Player.STATE_ENDED,
        seekTargetMs = seek.targetMs,
        seekDeltaMs = seek.deltaMs,
        qualityLabel = session.quality?.let(LiveQualities::label),
        commentsOn = commentsOn,
        loop = false,
    )
}

/** Live: no seek bar. 「LIVE」, time since the program began, viewers / comments. Display only. */
@Composable
private fun LiveControls(session: LivePlayerSession, commentsOn: Boolean) {
    val info = session.info
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(session) {
        while (true) {
            val i = session.info
            val begin = i?.beginTimeMs ?: i?.vposBaseTimeMs
            elapsedMs = if (begin != null) session.timeSource.positionMs() + session.timeSource.vposBaseMs - begin else 0L
            delay(500)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 48.dp),
        ) {
            Text(
                info?.title.orEmpty(),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            info?.providerName?.let {
                Text(it, color = Color(0xFFBBBBBB), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000))))
                .padding(start = 48.dp, end = 48.dp, top = 56.dp, bottom = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(4.dp)).background(LiveRed).padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                Spacer(Modifier.width(6.dp))
                Text("LIVE", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(16.dp))
            Text("経過 ${formatDuration((elapsedMs / 1000).toInt())}", color = Color.White, fontSize = 18.sp)
            session.scheduleEndMs?.let {
                Spacer(Modifier.width(12.dp))
                Text("（${LiveTime.formatJst(it).substringAfter(") ")} 終了予定）", color = Color(0xFFBBBBBB), fontSize = 16.sp)
            }
            Spacer(Modifier.width(20.dp))
            val state = when {
                !session.playWhenReady -> "一時停止中（決定ボタンでライブに戻る）"
                session.playbackState == Player.STATE_BUFFERING -> "読み込み中…"
                else -> null
            }
            if (state != null) Text(state, color = Color(0xFFBBBBBB), fontSize = 16.sp)
            val stats = listOfNotNull(
                session.viewers?.let { "来場者 ${formatCount(it)}" },
                session.commentCount?.let { "コメント ${formatCount(it)}" },
                session.quality?.let(LiveQualities::label),
                if (commentsOn) "コメント ON" else "コメント OFF",
            ).joinToString("  ·  ")
            // The stats take whatever width is left (right-aligned) and ellipsize first; the menu hint never wraps.
            Text(
                stats,
                color = Color(0xFFBBBBBB),
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            Spacer(Modifier.width(20.dp))
            Text("▲ メニュー", color = Color(0xFF888888), fontSize = 14.sp, maxLines = 1, softWrap = false)
        }
    }
}

/** Pre-play screen: why the program cannot be played, plus reservation actions when they apply. */
@Composable
private fun BlockedView(
    info: LiveWatchInfo?,
    availability: LiveAvailability,
    busy: Boolean,
    actionError: String?,
    dialogOpen: Boolean,
    onAction: (PendingAction) -> Unit,
    onReload: () -> Unit,
    onBack: () -> Unit,
) {
    val action = when {
        availability is LiveAvailability.NeedsReservation && availability.canReserve -> PendingAction.Reserve
        availability is LiveAvailability.ReservedNotStarted -> PendingAction.StartWatching
        else -> null
    }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(availability, dialogOpen, busy) {
        if (!dialogOpen && !busy) runCatching { firstFocus.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(Color(0xF0101114)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 900.dp).padding(48.dp)) {
            info?.let { ProgramHeader(it) }
            Spacer(Modifier.height(24.dp))
            Text(availability.message, color = Color.White, fontSize = 22.sp)
            if (actionError != null) {
                Spacer(Modifier.height(12.dp))
                Text(actionError, color = Color(0xFFFF8A80), fontSize = 18.sp)
            }
            if (busy) {
                Spacer(Modifier.height(12.dp))
                Text("処理中…", color = Color(0xFFBBBBBB), fontSize = 18.sp)
            }
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                when (action) {
                    PendingAction.Reserve -> Button(
                        onClick = { if (!busy) onAction(action) },
                        enabled = !dialogOpen,
                        modifier = Modifier.focusRequester(firstFocus),
                    ) { Text("タイムシフト予約する") }
                    PendingAction.StartWatching -> Button(
                        onClick = { if (!busy) onAction(action) },
                        enabled = !dialogOpen,
                        modifier = Modifier.focusRequester(firstFocus),
                    ) { Text("視聴を開始する") }
                    null -> Unit
                }
                if (availability is LiveAvailability.NotStarted || availability is LiveAvailability.TimeshiftNotPublished) {
                    OutlinedButton(
                        onClick = onReload,
                        enabled = !dialogOpen,
                        modifier = if (action == null) Modifier.focusRequester(firstFocus) else Modifier,
                    ) { Text("再読み込み") }
                    OutlinedButton(onClick = onBack, enabled = !dialogOpen) { Text("戻る") }
                } else {
                    OutlinedButton(
                        onClick = onBack,
                        enabled = !dialogOpen,
                        modifier = if (action == null) Modifier.focusRequester(firstFocus) else Modifier,
                    ) { Text("戻る") }
                }
            }
        }
    }
}

@Composable
private fun ProgramHeader(info: LiveWatchInfo) {
    Text(
        info.title,
        style = MaterialTheme.typography.headlineSmall,
        color = Color.White,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    val sub = listOfNotNull(
        info.providerName,
        info.beginTimeMs?.let { "${LiveTime.formatJst(it)} 開始" },
        if (info.isTimeshift) "タイムシフト" else null,
    ).joinToString("  ·  ")
    if (sub.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(sub, color = Color(0xFFBBBBBB), fontSize = 16.sp)
    }
}

/** Error / end of program: message, 再試行 (when it makes sense) and 戻る. */
@Composable
private fun MessageView(title: String?, message: String, onRetry: (() -> Unit)?, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(message) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 820.dp).padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            title?.let {
                Text(it, color = Color(0xFFBBBBBB), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
            }
            Text(message, color = Color.White, fontSize = 22.sp)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (onRetry != null) {
                    Button(onClick = onRetry, modifier = Modifier.focusRequester(focus)) { Text("再試行") }
                    OutlinedButton(onClick = onBack) { Text("戻る") }
                } else {
                    OutlinedButton(onClick = onBack, modifier = Modifier.focusRequester(focus)) { Text("戻る") }
                }
            }
        }
    }
}

/** Explicit confirmation before a reservation API call. キャンセル has the initial focus. */
@Composable
private fun ConfirmDialog(action: PendingAction, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val (title, body, confirmLabel) = when (action) {
        PendingAction.Reserve -> Triple(
            "タイムシフト予約",
            "この番組を、ログイン中のアカウントでタイムシフト予約します。\n" +
                "予約はアカウントの「タイムシフト予約」一覧に追加されます（予約できる数には上限があります）。",
            "予約する",
        )
        PendingAction.StartWatching -> Triple(
            "視聴を開始する",
            "タイムシフトの視聴を開始します。開始すると視聴期限が始まり、期限を過ぎると視聴できなくなります。\n" +
                "番組によっては一度しか視聴できません。視聴を開始しますか？",
            "視聴を開始する",
        )
    }
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(action) { runCatching { cancelFocus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xAA000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .widthIn(max = 760.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1E2126))
                .padding(36.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(16.dp))
            Text(body, color = Color(0xFFDDDDDD), fontSize = 18.sp)
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(cancelFocus)) { Text("キャンセル") }
                Button(onClick = onConfirm) { Text(confirmLabel) }
            }
        }
    }
}
