package com.example.nicotv.ui.player.comment

import androidx.compose.runtime.Immutable
import com.example.nicotv.data.model.Comment

/**
 * Immutable snapshot of a growing comment list (live / timeshift), for [CommentOverlay]'s incremental layout.
 *
 * [recent] holds the last appended comments (bounded); its last element has absolute index `total - 1`. A consumer
 * remembers how many it has consumed and takes only the rest ([newSince]), so a missed snapshot loses nothing as long
 * as fewer than `recent.size` comments arrived meanwhile. A new [generation] (after a seek) means "start over".
 */
@Immutable
class CommentStream(val generation: Int, val total: Long, val recent: List<Comment>) {
    /** Comments with absolute index >= [consumed] that are still in [recent]. */
    fun newSince(consumed: Long): List<Comment> {
        val firstIndex = total - recent.size
        val from = (consumed - firstIndex).coerceIn(0L, recent.size.toLong()).toInt()
        return if (from == 0) recent else recent.subList(from, recent.size)
    }

    companion object {
        val EMPTY = CommentStream(0, 0, emptyList())
    }
}

/**
 * Producer side of [CommentStream]: a bounded window of the latest comments. Not thread-safe (use from Main).
 * Memory stays bounded on long live sessions: only the last [capacity] comments are kept, and the overlay itself drops
 * comments that are off screen.
 */
class CommentFeed(private val capacity: Int = 1_000) {
    private val items = ArrayDeque<Comment>()
    private var generation = 0
    private var total = 0L

    fun append(list: List<Comment>): CommentStream {
        for (c in list) {
            items.addLast(c)
            if (items.size > capacity) items.removeFirst()
        }
        total += list.size
        return snapshot()
    }

    /** Forget everything (seek): consumers rebuild from scratch. */
    fun reset(): CommentStream {
        items.clear()
        generation++
        total = 0
        return snapshot()
    }

    fun snapshot(): CommentStream = CommentStream(generation, total, items.toList())
}
