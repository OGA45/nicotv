package com.example.nicotv.ui.player.comment

import com.example.nicotv.data.model.Comment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Loop playback: the player position jumps from the end back to 0 (REPEAT_MODE_ONE, AUTO_TRANSITION). */
class CommentClockTest {
    private fun c(vpos: Long, body: String, vararg cmd: String) =
        Comment(no = vpos, vposMs = vpos, body = body, commands = cmd.toList(), score = 0, nicoruCount = 0, fork = "main")

    @Test fun followsNormalPlaybackSmoothly() {
        // 16ms frame, raw position 5ms behind the prediction (10016): advances by dt and closes 10% of the gap.
        assertEquals(10_015.5, CommentClock.step(10_000.0, 10_011.0, 16.0, 1f), 0.001)
        assertEquals(10_032.0, CommentClock.step(10_000.0, 10_032.0, 16.0, 2f), 0.001)
    }

    @Test fun snapsBackToZeroWhenLooping() {
        // Last frame of pass 1 at ~end of a 60s video, next raw position is ~0.
        assertEquals(40.0, CommentClock.step(59_990.0, 40.0, 16.0, 1f), 0.0)
        // Also for fast playback speed.
        assertEquals(0.0, CommentClock.step(59_990.0, 0.0, 16.0, 2f), 0.0)
    }

    @Test fun snapsOnBackwardAndForwardSeeks() {
        assertEquals(1_000.0, CommentClock.step(30_000.0, 1_000.0, 16.0, 1f), 0.0)
        assertEquals(30_000.0, CommentClock.step(1_000.0, 30_000.0, 16.0, 1f), 0.0)
    }

    /** What CommentRenderer.draw draws at time t: binary-search window then linear scan. */
    private fun visibleLikeRenderer(l: CommentLayout, t: Long): List<Int> {
        val out = ArrayList<Int>()
        var i = l.lowerBound(t - l.maxDurationMs)
        while (i < l.count) {
            if (l.start[i] > t) break
            if (l.end[i] > t) out += i
            i++
        }
        return out
    }

    @Test fun commentsRenderAgainFromTheTopOnTheSecondPass() {
        val list = listOf(
            c(0, "first"), c(500, "second", "ue"), c(3_000, "third"), c(20_000, "mid"), c(59_000, "last", "shita"),
        )
        val l = CommentLayoutBuilder.build(list, 1920, 1080, 1f, { it.length * 50f }, -93f, 24f)
        val brute = { t: Long -> (0 until l.count).filter { l.start[it] <= t && t < l.end[it] } }

        val firstPass = visibleLikeRenderer(l, 600)
        assertTrue(firstPass.isNotEmpty())
        // End of the video, then the loop jumps back: same state as the first time at that position.
        assertEquals(brute(59_900), visibleLikeRenderer(l, 59_900))
        assertEquals(firstPass, visibleLikeRenderer(l, 600))
        // Positions are a pure function of t: identical x on the second pass.
        for (i in firstPass) assertEquals(l.xAt(i, 600), l.xAt(i, 600), 0f)
        // Sweep with a wrap in the middle: the renderer window always equals a brute-force filter.
        for (t in listOf(0L, 500L, 1_000L, 59_999L, 60_000L, 0L, 250L, 3_500L)) {
            assertEquals("t=$t", brute(t), visibleLikeRenderer(l, t))
        }
    }
}
