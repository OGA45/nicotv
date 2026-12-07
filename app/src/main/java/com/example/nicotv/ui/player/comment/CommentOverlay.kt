package com.example.nicotv.ui.player.comment

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.Player
import com.example.nicotv.data.model.Comment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "NicoComments"

/**
 * Where the overlay's clock comes from. Implementations must not allocate (called every frame); a fun interface with
 * a primitive return avoids the boxing a `() -> Long` lambda would cost.
 */
interface CommentTimeSource {
    /** Current time on the comments' vpos clock, ms. */
    fun positionMs(): Long

    /** Playback speed (the smoothing predicts with it). */
    fun speed(): Float = 1f
}

/** The video player's clock: vpos == player position. */
private class PlayerTimeSource(private val player: Player) : CommentTimeSource {
    override fun positionMs(): Long = player.currentPosition
    override fun speed(): Float = player.playbackParameters.speed
}

/**
 * Single Canvas layer of scrolling comments over the video. Never focusable.
 *
 * Time source: [player]'s currentPosition, sampled once per frame inside a `withFrameNanos` loop and gently smoothed
 * (the raw position is updated in coarse steps). The loop runs only while [running] (playing, on screen, comments ON);
 * otherwise the overlay is redrawn once per [positionKey] change (pause, seek) at the exact player position.
 */
@Composable
fun CommentOverlay(
    player: Player,
    comments: List<Comment>?,
    settings: CommentSettings,
    running: Boolean,
    positionKey: Any?,
    modifier: Modifier = Modifier,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var layout by remember { mutableStateOf<CommentLayout?>(null) }
    val timeSource = remember(player) { PlayerTimeSource(player) }

    LaunchedEffect(comments, size, settings.scale) {
        if (comments == null || size.width == 0 || size.height == 0) return@LaunchedEffect
        val t0 = SystemClock.elapsedRealtime()
        val built = withContext(Dispatchers.Default) {
            val p = CommentFont.newPaint().apply { textSize = 100f }
            val fm = p.fontMetrics
            CommentLayoutBuilder.build(
                comments, size.width, size.height, settings.scale,
                measure = { p.measureText(it) }, ascentPer100 = fm.ascent, descentPer100 = fm.descent,
            )
        }
        Log.i(
            TAG,
            "layout ${size.width}x${size.height} scale=${settings.scale}: ${comments.size} comments -> " +
                "${built.count} placed, ${built.dropped} dropped in ${SystemClock.elapsedRealtime() - t0}ms",
        )
        layout = built
    }

    CommentCanvas(layout, timeSource, settings, running, positionKey, modifier.onSizeChanged { size = it })
}

/**
 * Overlay for a growing comment list (live / timeshift). Each new [stream] snapshot is laid out incrementally
 * ([CommentLayoutBuilder.extend]): only the new comments are measured and placed, comments already on screen keep
 * their lane and their recorded RenderNode, and comments that have left the screen are dropped (bounded memory).
 * A new [CommentStream.generation], size or scale rebuilds from the snapshot. [timeSource] is the vpos clock.
 */
@Composable
fun CommentOverlay(
    stream: CommentStream?,
    timeSource: CommentTimeSource,
    settings: CommentSettings,
    running: Boolean,
    positionKey: Any?,
    modifier: Modifier = Modifier,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var layout by remember { mutableStateOf<CommentLayout?>(null) }
    val currentStream by rememberUpdatedState(stream)
    val currentScale by rememberUpdatedState(settings.scale)
    val currentTimeSource by rememberUpdatedState(timeSource)

    // One long-lived collector, one layout pass at a time: snapshots arriving meanwhile are conflated into the latest
    // (each pass takes everything new since the last one), so work never piles up on a slow device. Keying an effect on
    // the snapshot instead would cancel the coroutine but not the CPU work inside withContext.
    LaunchedEffect(Unit) {
        val state = IncrementalState()
        snapshotFlow { Triple(currentStream, size, currentScale) }
            .conflate()
            .collect { (stream, sz, scale) ->
                if (stream == null || sz.width == 0 || sz.height == 0) return@collect
                val current = layout
                val full = current == null || state.generation != stream.generation || state.size != sz ||
                    state.scale != scale
                val added = if (full) stream.recent else stream.newSince(state.consumed)
                if (!full && added.isEmpty()) return@collect
                // Keep a little history so a comment that just left is not re-added by a late snapshot.
                val dropBefore = currentTimeSource.positionMs() - 2_000
                val built = withContext(Dispatchers.Default) {
                    val p = CommentFont.newPaint().apply { textSize = 100f }
                    val fm = p.fontMetrics
                    CommentLayoutBuilder.extend(
                        if (full) CommentLayout.EMPTY else current!!, added, dropBefore, sz.width, sz.height, scale,
                        measure = { p.measureText(it) }, ascentPer100 = fm.ascent, descentPer100 = fm.descent,
                    )
                }
                state.generation = stream.generation
                state.size = sz
                state.scale = scale
                state.consumed = stream.total
                layout = built
            }
    }

    CommentCanvas(layout, timeSource, settings, running, positionKey, modifier.onSizeChanged { size = it })
}

private class IncrementalState {
    var generation = -1
    var size = IntSize.Zero
    var scale = 0f
    var consumed = 0L
}

/** The frame loop + Canvas shared by both overlays. */
@Composable
private fun CommentCanvas(
    currentLayout: CommentLayout?,
    timeSource: CommentTimeSource,
    settings: CommentSettings,
    running: Boolean,
    positionKey: Any?,
    modifier: Modifier,
) {
    val renderer = remember { CommentRenderer() }
    DisposableEffect(renderer) { onDispose { renderer.release() } }

    val timeMs = remember { mutableLongStateOf(0L) }
    val enabled = settings.enabled
    // Drop cached display lists while comments are hidden.
    LaunchedEffect(enabled) { if (!enabled) renderer.release() }

    val hasLayout = currentLayout != null
    val unstuff = rememberBufferUnstuffer(active = enabled && running && hasLayout)

    // Keyed on whether there is a layout (not on the instance): streamed layouts change several times per second and
    // restarting the loop would reset the clock smoothing each time.
    LaunchedEffect(enabled, hasLayout, running, positionKey) {
        if (!enabled || !hasLayout) return@LaunchedEffect
        var smooth = timeSource.positionMs().toDouble()
        timeMs.longValue = smooth.toLong()
        if (!running) return@LaunchedEffect
        var lastFrameNs = 0L
        while (isActive) {
            withFrameNanos { frameNs ->
                val actual = timeSource.positionMs().toDouble()
                smooth = if (lastFrameNs == 0L) {
                    actual
                } else {
                    // Snaps on discontinuities (seek, loop end -> 0), otherwise converges slowly to hide the
                    // coarse position steps.
                    CommentClock.step(smooth, actual, (frameNs - lastFrameNs) / 1_000_000.0, timeSource.speed())
                }
                lastFrameNs = frameNs
                // Skipping one invalidation lets a stuffed BufferQueue drain (see rememberBufferUnstuffer).
                if (!unstuff.getAndSet(false)) timeMs.longValue = smooth.toLong()
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        if (enabled && currentLayout != null && currentLayout.count > 0) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    // Own RenderNode: per-frame invalidation re-records only this layer, not the controls.
                    .graphicsLayer(),
            ) {
                val t = timeMs.longValue
                drawIntoCanvas { renderer.draw(it.nativeCanvas, currentLayout, t, settings.opacity) }
            }
        }
    }
}

/**
 * On this TV the display pipeline sometimes gets "stuffed" (typically after a seek / rebuffer): the app stays one
 * buffer ahead and the RenderThread blocks ~13ms in dequeueBuffer every frame. Frames still arrive every vsync, but
 * each frame carries an extra vsync of latency and gfxinfo reports almost every frame as janky. Watching FrameMetrics,
 * when many consecutive frames are long because the render thread was blocked, we skip exactly one invalidation so
 * the queue drains (at most once every few seconds, so a genuinely overloaded GPU is not made worse).
 */
@Composable
private fun rememberBufferUnstuffer(active: Boolean): AtomicBoolean {
    val flag = remember { AtomicBoolean(false) }
    val view = LocalView.current
    DisposableEffect(view, active) {
        val window = view.context.findActivity()?.window
        if (!active || window == null || Build.VERSION.SDK_INT < 24) return@DisposableEffect onDispose { }
        val thread = HandlerThread("comment-frame-metrics").apply { start() }
        var longFrames = 0
        var lastSkipAt = 0L
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
            val renderThread = m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
            longFrames = if (total > 16_700_000L && renderThread > 8_000_000L) longFrames + 1 else 0
            val now = SystemClock.uptimeMillis()
            if (longFrames >= 20 && now - lastSkipAt > 2_000) {
                lastSkipAt = now
                longFrames = 0
                flag.set(true)
                Log.d(TAG, "render thread blocked for 20 frames; skipping one frame to drain the BufferQueue")
            }
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        onDispose {
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
        }
    }
    return flag
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
