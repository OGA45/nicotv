package com.example.nicotv.ui.live.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** docs/LIVE.md §4.5: picture wall clock from EXT-X-PROGRAM-DATE-TIME minus vposBaseTime. */
class LiveClockTest {
    private val vposBase = 1_796_518_200_000L

    @Test fun liveUsesWindowStartPlusPosition() {
        // Window (sliding playlist) starts at PDT 11:00:00.000, we are 9.5 s into it.
        val windowStart = vposBase + 3_600_000L
        assertEquals(3_609_500L, LiveClockMath.vposNowMs(windowStart, 9_500, vposBase, isLive = true, wallNowMs = 0))
        // The window slides (new playlist): start +3 s, position -3 s -> same picture time.
        assertEquals(3_609_500L, LiveClockMath.vposNowMs(windowStart + 3_000, 6_500, vposBase, isLive = true, wallNowMs = 0))
    }

    @Test fun timeshiftPositionIsVposWhenFirstPdtIsVposBase() {
        assertEquals(60_000L, LiveClockMath.vposNowMs(vposBase, 60_000, vposBase, isLive = false, wallNowMs = 0))
        // A first PDT 2 s after vposBaseTime is honoured.
        assertEquals(62_000L, LiveClockMath.vposNowMs(vposBase + 2_000, 60_000, vposBase, isLive = false, wallNowMs = 0))
        // No PDT: position.
        assertEquals(60_000L, LiveClockMath.vposNowMs(C.TIME_UNSET, 60_000, vposBase, isLive = false, wallNowMs = 0))
    }

    @Test fun liveWithoutPdtEstimatesFromWallClock() {
        val wall = vposBase + 100_000
        assertEquals(100_000L - LIVE_TARGET_OFFSET_MS, LiveClockMath.vposNowMs(C.TIME_UNSET, 123, vposBase, isLive = true, wallNowMs = wall))
    }

    @Test fun liveCommentsWaitForThePictureButNotForever() {
        val now = 600_000L
        // Poster 3 s ahead of our picture: shown when we get there.
        assertEquals(603_000L, LiveClockMath.liveDisplayVposMs(603_000, now))
        // Poster behind us (or barely ahead): shown right away (1 s lead so naka enters at the right edge).
        assertEquals(601_000L, LiveClockMath.liveDisplayVposMs(598_000, now))
        assertEquals(601_000L, LiveClockMath.liveDisplayVposMs(600_500, now))
        // Broken / far-future vpos: capped at 10 s.
        assertEquals(610_000L, LiveClockMath.liveDisplayVposMs(9_999_999, now))
        // Long past: dropped.
        assertNull(LiveClockMath.liveDisplayVposMs(591_000, now))
    }
}
