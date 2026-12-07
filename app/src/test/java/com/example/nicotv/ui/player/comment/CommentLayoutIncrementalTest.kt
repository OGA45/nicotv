package com.example.nicotv.ui.player.comment

import com.example.nicotv.data.model.Comment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** CommentLayoutBuilder.extend (streamed comments) and the CommentFeed / CommentStream snapshots. */
class CommentLayoutIncrementalTest {
    private fun c(vpos: Long, body: String, vararg cmd: String, no: Long = vpos) =
        Comment(no = no, vposMs = vpos, body = body, commands = cmd.toList(), score = 0, nicoruCount = 0, fork = "main")

    private fun build(list: List<Comment>) =
        CommentLayoutBuilder.build(list, 1920, 1080, 1f, { it.length * 50f }, ascentPer100 = -93f, descentPer100 = 24f)

    private fun extend(base: CommentLayout, list: List<Comment>, dropBefore: Long = Long.MIN_VALUE, w: Int = 1920) =
        CommentLayoutBuilder.extend(base, list, dropBefore, w, 1080, 1f, { it.length * 50f }, ascentPer100 = -93f, descentPer100 = 24f)

    private fun sample(n: Int, seed: Int): List<Comment> {
        val r = Random(seed)
        val pos = listOf(arrayOf(), arrayOf("ue"), arrayOf("shita"), arrayOf("big"), arrayOf("small", "red"))
        return (0 until n).map { i ->
            c(r.nextLong(0, 60_000), "comment ${"x".repeat(r.nextInt(1, 30))}", *pos[r.nextInt(pos.size)], no = i.toLong())
        }
    }

    private fun assertSamePlacement(a: CommentLayout, b: CommentLayout) {
        assertEquals(a.count, b.count)
        assertArrayEquals(a.start, b.start)
        assertArrayEquals(a.end, b.end)
        assertArrayEquals(a.y, b.y, 0.001f)
        assertArrayEquals(a.w, b.w, 0.001f)
        assertEquals((0 until a.count).map { a.lines[it].toList() }, (0 until b.count).map { b.lines[it].toList() })
        assertEquals(a.maxDurationMs, b.maxDurationMs)
    }

    @Test fun oneBatchFromEmptyEqualsStaticBuild() {
        for (seed in 1..5) {
            val list = sample(400, seed)
            assertSamePlacement(build(list), extend(CommentLayout.EMPTY, list))
        }
    }

    @Test fun inOrderBatchesEqualStaticBuild() {
        val list = sample(400, 7).sortedBy { it.vposMs }
        var l = CommentLayout.EMPTY
        for (chunk in list.chunked(37)) l = extend(l, chunk)
        assertSamePlacement(build(list), l)
        assertNotNull(l.ids)
        assertEquals(l.count, l.ids!!.toSet().size) // ids are unique
    }

    @Test fun keptCommentsKeepLaneAndIdAndOldOnesAreDropped() {
        val first = extend(CommentLayout.EMPTY, listOf(c(10_000, "aaaa"), c(10_000, "bbbb"), c(2_000, "old")))
        val iA = (0 until first.count).first { first.lines[it][0] == "aaaa" }
        val iB = (0 until first.count).first { first.lines[it][0] == "bbbb" }
        // Now = 9 s: "old" (ended at 6 s) is dropped; a new comment arrives.
        val next = extend(first, listOf(c(10_000, "cccc")), dropBefore = 9_000) // same start: must not share a lane
        assertEquals(3, next.count)
        assertTrue((0 until next.count).none { next.lines[it][0] == "old" })
        val jA = next.indexOfId(first.ids!![iA], first.start[iA])
        val jB = next.indexOfId(first.ids!![iB], first.start[iB])
        assertEquals(first.y[iA], next.y[jA], 0f)
        assertEquals(first.y[iB], next.y[jB], 0f)
        val jC = (0 until next.count).first { next.lines[it][0] == "cccc" }
        // The new one does not overlap either lane.
        for (j in listOf(jA, jB)) assertTrue(next.y[jC] >= next.y[j] + next.h[j] - 0.01f || next.y[jC] + next.h[jC] <= next.y[j] + 0.01f)
        // Sorted by start for the renderer's binary search.
        assertTrue((1 until next.count).all { next.start[it - 1] <= next.start[it] })
    }

    @Test fun anEarlierCommentArrivingLateAvoidsLaterOnes() {
        // A comment scheduled 5 s ahead is placed first, then one that starts now arrives.
        val later = extend(CommentLayout.EMPTY, listOf(c(15_000, "later ue", "ue"), c(15_000, "later naka long text")))
        val l = extend(later, listOf(c(14_000, "now ue", "ue"), c(14_000, "now naka long text too")))
        fun idx(s: String) = (0 until l.count).first { l.lines[it][0] == s }
        // ue comments overlapping in time are stacked, not on top of each other.
        assertTrue(l.y[idx("now ue")] != l.y[idx("later ue")])
        assertTrue(l.y[idx("now naka long text too")] != l.y[idx("later naka long text")])
    }

    @Test fun otherSizeOrStaticBaseIsRebuilt() {
        val a = extend(CommentLayout.EMPTY, listOf(c(1_000, "a")))
        val b = extend(a, listOf(c(1_000, "b")), w = 1280)
        assertEquals(1, b.count) // old layout (1920 wide) discarded
        val static = build(listOf(c(1_000, "a")))
        assertEquals(1, extend(static, listOf(c(1_000, "b"))).count)
    }

    @Test fun capIsEnforcedForStreamedComments() {
        var l = CommentLayout.EMPTY
        repeat(10) { k -> l = extend(l, (0 until 30).map { c(1_000, "c$k-$it", no = (k * 100 + it).toLong()) }) }
        val visible = (0 until l.count).count { l.start[it] <= 1_500 && l.end[it] > 1_500 }
        assertTrue(visible <= CommentLayout.MAX_ON_SCREEN)
        for (i in 0 until l.count) assertTrue(l.y[i] + l.h[i] <= 1080.5f)
    }

    @Test fun feedSnapshotsAreBoundedAndIncremental() {
        val feed = CommentFeed(capacity = 5)
        val s1 = feed.append((1..3).map { c(it * 1000L, "a$it") })
        assertEquals(3L, s1.total)
        assertEquals(3, s1.newSince(0).size)
        val s2 = feed.append((4..8).map { c(it * 1000L, "a$it") })
        assertEquals(8L, s2.total)
        assertEquals(5, s2.recent.size) // bounded
        assertEquals(listOf("a4", "a5", "a6", "a7", "a8"), s2.newSince(3).map { it.body })
        assertEquals(listOf("a8"), s2.newSince(7).map { it.body })
        assertEquals(emptyList<Comment>(), s2.newSince(8))
        // A consumer that fell far behind gets what is left.
        assertEquals(5, s2.newSince(0).size)
        val s3 = feed.reset()
        assertEquals(s2.generation + 1, s3.generation)
        assertEquals(0, s3.recent.size)
    }
}
