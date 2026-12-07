package com.example.nicotv.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.example.nicotv.data.model.VideoQuality
import com.example.nicotv.data.model.formatDuration
import com.example.nicotv.ui.player.comment.CommentSettings

private val Accent = Color(0xFF4FC3F7)

private fun fmt(ms: Long): String = formatDuration((ms / 1000).toInt())

/** Title on top, progress + times + state at the bottom. Display only (never focusable). */
@Composable
fun PlayerControlsOverlay(
    title: String,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isEnded: Boolean,
    seekTargetMs: Long?,
    seekDeltaMs: Long,
    qualityLabel: String?,
    commentsOn: Boolean,
    loop: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 48.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000))))
                .padding(start = 48.dp, end = 48.dp, top = 56.dp, bottom = 28.dp),
        ) {
            val shown = seekTargetMs ?: positionMs
            if (seekTargetMs != null) {
                val sign = if (seekDeltaMs >= 0) "+" else "−"
                Text(
                    "${fmt(seekTargetMs)}  ($sign${kotlin.math.abs(seekDeltaMs) / 1000}秒)",
                    color = Accent,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
            }
            ProgressBar(shown, durationMs, bufferedMs, scrubbing = seekTargetMs != null)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text("${fmt(shown)} / ${fmt(durationMs)}", color = Color.White, fontSize = 18.sp)
                Spacer(Modifier.width(20.dp))
                val state = when {
                    isEnded -> "再生終了"
                    isBuffering -> "読み込み中…"
                    !isPlaying -> "一時停止"
                    else -> null
                }
                if (state != null) Text(state, color = Color(0xFFBBBBBB), fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    playerStatusLine(qualityLabel, commentsOn, loop),
                    color = Color(0xFFBBBBBB),
                    fontSize = 16.sp,
                )
                Spacer(Modifier.width(20.dp))
                Text("▲ メニュー", color = Color(0xFF888888), fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun ProgressBar(positionMs: Long, durationMs: Long, bufferedMs: Long, scrubbing: Boolean) {
    val d = durationMs.coerceAtLeast(1).toFloat()
    val p = (positionMs / d).coerceIn(0f, 1f)
    val b = (bufferedMs / d).coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (scrubbing) 8.dp else 5.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0x55FFFFFF)),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(b).background(Color(0x88FFFFFF)))
        Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(Accent))
    }
}

/** Small spinner shown while buffering. Only animates while composed. */
@Composable
fun BufferingIndicator(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "buffering")
    val angle by transition.animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "angle",
    )
    Canvas(modifier.size(56.dp)) {
        drawArc(
            Color.White, startAngle = angle, sweepAngle = 270f, useCenter = false,
            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** Center: "paused" badge when controls are hidden. */
@Composable
fun PausedBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Icon(Icons.Filled.Pause, contentDescription = "一時停止", tint = Color.White, modifier = Modifier.size(28.dp))
    }
}

@Composable
fun NoticeLabel(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC202020))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text, color = Color.White, fontSize = 16.sp)
    }
}

/** Right-side settings menu. Opened with Up / Menu, closed with Back. */
@Composable
fun PlayerMenu(
    settings: CommentSettings,
    onSettingsChange: (CommentSettings) -> Unit,
    /** Loop playback row; null hides it (live / timeshift). */
    loop: Boolean?,
    onLoopChange: (Boolean) -> Unit,
    qualities: List<VideoQuality>,
    currentQualityId: String?,
    onQuality: (String) -> Unit,
    firstItemFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { runCatching { firstItemFocus.requestFocus() } }
    Surface(
        modifier = modifier.fillMaxHeight().widthIn(min = 300.dp, max = 340.dp),
        colors = SurfaceDefaults.colors(containerColor = Color(0xEE16181C)),
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("設定", style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(8.dp))
            MenuRow(
                "コメント",
                if (settings.enabled) "ON" else "OFF",
                Modifier.focusRequester(firstItemFocus),
            ) { onSettingsChange(settings.copy(enabled = !settings.enabled)) }
            MenuRow("コメントの大きさ", CommentSettings.scaleLabel(settings.scale)) {
                onSettingsChange(settings.copy(scale = cycle(CommentSettings.SCALES, settings.scale)))
            }
            MenuRow("コメントの不透明度", CommentSettings.opacityLabel(settings.opacity)) {
                onSettingsChange(settings.copy(opacity = cycle(CommentSettings.OPACITIES, settings.opacity)))
            }
            if (loop != null) MenuRow("ループ再生", if (loop) "ON" else "OFF") { onLoopChange(!loop) }
            Spacer(Modifier.height(12.dp))
            Text("画質", style = MaterialTheme.typography.titleMedium, color = Color(0xFFBBBBBB))
            for (q in qualities.sortedByDescending { it.qualityLevel }) {
                val selected = q.id == currentQualityId
                ListItem(
                    selected = selected,
                    onClick = { onQuality(q.id) },
                    headlineContent = { Text(q.label.ifBlank { q.id }) },
                    trailingContent = if (selected) {
                        { Icon(Icons.Filled.Check, contentDescription = "選択中") }
                    } else {
                        null
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Text("戻るボタンで閉じる", color = Color(0xFF888888), fontSize = 13.sp)
        }
    }
}

@Composable
private fun MenuRow(label: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(label) },
        trailingContent = { Text(value) },
        modifier = modifier,
    )
}

private fun cycle(options: FloatArray, current: Float): Float {
    val i = options.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
    return options[(i + 1).mod(options.size)]
}

@Composable
fun LoadingView(title: String?) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BufferingIndicator()
        Spacer(Modifier.height(16.dp))
        Text(title ?: "読み込み中…", color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ErrorView(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { retryFocus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = Color.White, fontSize = 22.sp, modifier = Modifier.widthIn(max = 720.dp))
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(onClick = onRetry, modifier = Modifier.focusRequester(retryFocus)) { Text("再試行") }
                OutlinedButton(onClick = onBack) { Text("戻る") }
            }
        }
    }
}
