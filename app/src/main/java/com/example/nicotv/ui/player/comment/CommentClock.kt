package com.example.nicotv.ui.player.comment

import kotlin.math.abs

/** Pure time smoothing for the comment overlay (kept out of the composable so it can be unit-tested). */
internal object CommentClock {
    /** Differences above this are treated as a seek / loop restart and followed immediately. */
    const val SNAP_THRESHOLD_MS = 250.0

    /**
     * Next smoothed time. [smooth] is the previous smoothed time, [actual] the raw player position, [dtMs] the wall
     * time since the previous frame. The raw position moves in coarse steps, so we normally advance by
     * `dt * speed` and converge slowly towards [actual]; any jump larger than [SNAP_THRESHOLD_MS] in either direction
     * (seek, or the end -> 0 jump when looping) snaps straight to [actual].
     */
    fun step(smooth: Double, actual: Double, dtMs: Double, speed: Float): Double {
        val predicted = smooth + dtMs * speed
        val err = actual - predicted
        return if (abs(err) > SNAP_THRESHOLD_MS) actual else predicted + err * 0.1
    }
}
