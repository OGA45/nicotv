package com.example.nicotv.ui.live.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.example.nicotv.ui.player.comment.CommentTimeSource

/**
 * Target live offset (ms behind the live edge). The live source is played as plain HLS ([LlHlsFilter]): only complete
 * 3-s segments, a playlist poll every 3 s, so the newest loadable picture is up to ~6 s old. Three segments plus a
 * little margin keeps a buffer on the weak TV. Media3 still nudges the speed (±3 %) towards it and adds 0.5 s after
 * each rebuffer.
 */
const val LIVE_TARGET_OFFSET_MS = 10_000L

/** Comment / picture clock math (docs/LIVE.md §4.5). Pure, unit-tested. */
object LiveClockMath {
    /** A live comment is shown at least this far ahead of "now" (naka comments then enter at the right edge). */
    const val LEAD_MS = 1_000L
    /** …and at most this far ahead (posters whose picture is far ahead of ours, or a broken vpos). */
    const val MAX_WAIT_MS = 10_000L
    /** Comments this far behind our picture are dropped (they belong to scenes we already showed). */
    const val STALE_MS = 8_000L

    /**
     * Comment clock (ms since vposBaseTime) of the frame on screen.
     * - The HLS window start comes from EXT-X-PROGRAM-DATE-TIME, so `windowStart + position` is the wall-clock time of
     *   the picture, for live and for timeshift (whose first PDT is vposBaseTime) alike.
     * - Without PDT: timeshift falls back to the position (position 0 = vposBaseTime); live estimates from the
     *   (server-corrected) wall clock minus the target offset.
     */
    fun vposNowMs(
        windowStartMs: Long,
        positionMs: Long,
        vposBaseMs: Long,
        isLive: Boolean,
        wallNowMs: Long,
        liveOffsetMs: Long = LIVE_TARGET_OFFSET_MS,
    ): Long = when {
        windowStartMs != C.TIME_UNSET -> windowStartMs + positionMs - vposBaseMs
        isLive -> wallNowMs - liveOffsetMs - vposBaseMs
        else -> positionMs
    }

    /**
     * Live: when to show a comment posted at [vposMs] given our picture at [nowVposMs]. If the poster's picture is
     * ahead of ours we wait until we reach it (max [MAX_WAIT_MS]); if ours is ahead we show it now. Null = stale.
     */
    fun liveDisplayVposMs(vposMs: Long, nowVposMs: Long): Long? =
        if (vposMs < nowVposMs - STALE_MS) null
        else vposMs.coerceIn(nowVposMs + LEAD_MS, nowVposMs + MAX_WAIT_MS)
}

/**
 * [CommentTimeSource] for live / timeshift: [LiveClockMath.vposNowMs] read from the player once per frame.
 * Main thread only; does not allocate (reuses one [Timeline.Window]).
 */
class LiveTimeSource(private val player: Player) : CommentTimeSource {
    var vposBaseMs = 0L
    var isLive = true
    /** serverTime - local clock (only used without PDT). */
    var serverOffsetMs = 0L
    private val window = Timeline.Window()

    private fun windowStartMs(): Long {
        val tl = player.currentTimeline
        if (tl.isEmpty) return C.TIME_UNSET
        val i = player.currentMediaItemIndex
        if (i < 0 || i >= tl.windowCount) return C.TIME_UNSET
        return tl.getWindow(i, window).windowStartTimeMs
    }

    override fun positionMs(): Long = LiveClockMath.vposNowMs(
        windowStartMs(), player.currentPosition, vposBaseMs, isLive, System.currentTimeMillis() + serverOffsetMs,
    )

    override fun speed(): Float = player.playbackParameters.speed
}
