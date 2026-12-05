package com.example.nicotv.ui.player.comment

import com.example.nicotv.data.model.Comment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentLayoutTest {
    private fun c(vpos: Long, body: String, vararg cmd: String, no: Long = vpos) =
        Comment(no = no, vposMs = vpos, body = body, commands = cmd.toList(), score = 0, nicoruCount = 0, fork = "main")

    // 1 char = 50px at font size 100.
    private fun build(list: List<Comment>, w: Int = 1920, h: Int = 1080) =
        CommentLayoutBuilder.build(list, w, h, 1f, { it.length * 50f }, ascentPer100 = -93f, descentPer100 = 24f)

    @Test fun nakaTimingAndPosition() {
        val l = build(listOf(c(5_000, "hello")))
        assertEquals(1, l.count)
        assertEquals(4_000L, l.start[0])
        assertEquals(8_000L, l.end[0])
        assertEquals(1920f, l.xAt(0, 4_000), 0.01f)                 // enters at the right edge
        assertEquals(-l.w[0], l.xAt(0, 8_000), 0.01f)               // leaves at the left edge
        // Pure function of time: same t, same x.
        assertEquals(l.xAt(0, 6_123), l.xAt(0, 6_123), 0f)
    }

    @Test fun simultaneousNakaGetDifferentLanes() {
        val l = build(listOf(c(1_000, "aaaa"), c(1_000, "bbbb"), c(1_100, "cccc")))
        assertEquals(3, l.count)
        val ys = (0 until l.count).map { l.y[it] }.toSet()
        assertEquals(3, ys.size)
    }

    @Test fun fixedCommentsStackAndExpire() {
        val l = build(listOf(c(0, "top1", "ue"), c(500, "top2", "ue"), c(4_000, "top3", "ue"), c(0, "bottom", "shita")))
        val byBody = (0 until l.count).associateBy { l.lines[it][0] }
        assertEquals(0f, l.y[byBody.getValue("top1")], 0.01f)
        assertTrue(l.y[byBody.getValue("top2")] >= l.h[byBody.getValue("top1")] - 0.01f)
        assertEquals(0f, l.y[byBody.getValue("top3")], 0.01f)      // top1 ended at 3s -> lane reused
        val b = byBody.getValue("bottom")
        assertEquals(1080f, l.y[b] + l.h[b], 0.01f)
        assertEquals((1920 - l.w[b]) / 2, l.xAt(b, 1_000), 0.01f)
    }

    @Test fun dropsWhenScreenIsFull() {
        val many = (0 until 200).map { c(1_000, "comment number $it", no = it.toLong()) }
        val l = build(many)
        assertTrue(l.count < 200)
        assertTrue(l.dropped > 0)
        for (i in 0 until l.count) assertTrue(l.y[i] + l.h[i] <= 1080.5f)
    }

    @Test fun parsesCommands() {
        val s = CommentCommands.parse(listOf("184", "shita", "big", "red", "@5"))
        assertEquals(CommentLayout.POS_SHITA, s.pos)
        assertEquals(CommentCommands.SIZE_BIG, s.size)
        assertEquals(0xFFFF0000.toInt(), s.color)
        assertEquals(5_000L, s.durationMs)
        assertEquals(0xFF123456.toInt(), CommentCommands.parse(listOf("#123456")).color)
    }
}
