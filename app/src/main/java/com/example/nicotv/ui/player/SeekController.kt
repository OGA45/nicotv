package com.example.nicotv.ui.player

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * D-pad scrubbing: Left/Right move a pending target (shown in the UI) by 10s, accelerating with key repeat (long
 * press) or quick successive taps; the actual seek is committed after a short idle so a long scrub costs one HLS seek.
 */
@Stable
class SeekController(private val player: Player, private val scope: CoroutineScope) {
    /** Pending target while scrubbing, null otherwise. */
    var targetMs by mutableStateOf<Long?>(null)
        private set
    /** Signed total of the current scrub (for the "+30秒" label). */
    var deltaMs by mutableStateOf(0L)
        private set

    private var commitJob: Job? = null
    private var lastTapAt = 0L
    private var lastDir = 0
    private var tapStreak = 0
    private var lastRepeatAppliedAt = 0L

    fun seekBy(dir: Int, repeatCount: Int) {
        val now = SystemClock.uptimeMillis()
        if (repeatCount == 0) {
            tapStreak = if (dir == lastDir && now - lastTapAt < 800) tapStreak + 1 else 0
            lastTapAt = now
        } else {
            // Remotes repeat at 10-30 Hz; apply at most ~8 steps per second.
            if (now - lastRepeatAppliedAt < 120) return
        }
        lastRepeatAppliedAt = now
        lastDir = dir
        val accel = if (repeatCount > 0) 1 + repeatCount / 6 else 1 + tapStreak / 3
        val durationMs = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        // Cap the step to ~1/20 of the video so short videos stay controllable.
        val maxStep = maxOf(STEP_MS, minOf(60_000L, durationMs / 20))
        val step = minOf(STEP_MS * accel.coerceAtMost(6), maxStep)
        val base = targetMs ?: player.currentPosition
        val upper = if (durationMs == Long.MAX_VALUE) Long.MAX_VALUE else (durationMs - 1_000).coerceAtLeast(0)
        val next = (base + dir * step).coerceIn(0L, upper)
        if (targetMs == null) deltaMs = 0
        deltaMs += next - base
        targetMs = next
        commitJob?.cancel()
        commitJob = scope.launch {
            delay(COMMIT_DELAY_MS)
            commit()
        }
    }

    /** Commits a pending scrub now (e.g. Center pressed while scrubbing). Returns true if there was one. */
    fun commit(): Boolean {
        commitJob?.cancel()
        val t = targetMs ?: return false
        player.seekTo(t)
        targetMs = null
        deltaMs = 0
        return true
    }

    fun cancel() {
        commitJob?.cancel()
        targetMs = null
        deltaMs = 0
    }

    private companion object {
        const val STEP_MS = 10_000L
        const val COMMIT_DELAY_MS = 600L
    }
}
