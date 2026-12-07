package com.example.nicotv.ui.live.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.ByteArrayInputStream

/**
 * Turns the live LL-HLS media playlists into plain HLS (full 3-s segments only).
 *
 * Why: the AES-128 key rotates about every 48 s, and the new `EXT-X-KEY` line only appears once the new segment has
 * started. Until then, the `EXT-X-PRELOAD-HINT` for that segment's first part sits under the old key and IV, so Media3
 * preloads it with the wrong key → garbage → `ParserException: Skipping atom with length > 2147483647` (seen on the TV
 * after ~40 s). Complete segments are always listed below their key. Dropping parts, hints and blocking reloads makes
 * Media3 load only complete segments, polling the playlist every target duration.
 */
object LlHlsFilter {
    private val DROPPED_TAGS = listOf(
        "#EXT-X-PART:", "#EXT-X-PART-INF", "#EXT-X-PRELOAD-HINT", "#EXT-X-RENDITION-REPORT", "#EXT-X-SKIP",
    )
    /** SERVER-CONTROL attributes that only make sense with parts / blocking reloads / delta updates. */
    private val DROPPED_CONTROL = setOf("PART-HOLD-BACK", "CAN-BLOCK-RELOAD", "CAN-SKIP-UNTIL", "CAN-SKIP-DATERANGES")
    /** Per-segment tags; after the last segment URI they belong to the unfinished segment and are dropped. */
    private val SEGMENT_TAGS = listOf(
        "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-KEY", "#EXT-X-MAP", "#EXT-X-BITRATE", "#EXT-X-GAP",
        "#EXT-X-DISCONTINUITY:", // not DISCONTINUITY-SEQUENCE
    )

    fun toPlainHls(playlist: String): String {
        val lines = playlist.lines()
        // Multivariant playlists have no segments and nothing to filter.
        if (lines.none { it.startsWith("#EXTINF") || it.startsWith("#EXT-X-TARGETDURATION") }) return playlist
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            when {
                DROPPED_TAGS.any { line.startsWith(it) } -> Unit
                line.startsWith("#EXT-X-SERVER-CONTROL:") -> serverControl(line)?.let { out += it }
                else -> out += line
            }
        }
        // Trailing blank lines / tags of the segment still being written (ENDLIST and others stay).
        var end = out.size
        while (end > 0) {
            val l = out[end - 1].trim()
            if (l.isEmpty() || SEGMENT_TAGS.any { l.startsWith(it) } || l == "#EXT-X-DISCONTINUITY") end-- else break
        }
        return out.subList(0, end).joinToString("\n", postfix = "\n")
    }

    private fun serverControl(line: String): String? {
        val kept = line.substringAfter(':').split(',')
            .filter { attr -> attr.isNotBlank() && attr.substringBefore('=').trim() !in DROPPED_CONTROL }
        return if (kept.isEmpty()) null else "#EXT-X-SERVER-CONTROL:" + kept.joinToString(",")
    }
}

/** [HlsPlaylistParserFactory] for the live source only (timeshift playlists are plain HLS already). */
@UnstableApi
class PlainHlsPlaylistParserFactory : HlsPlaylistParserFactory {
    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> = wrap(HlsPlaylistParser())

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> = wrap(HlsPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

    private fun wrap(inner: HlsPlaylistParser) = ParsingLoadable.Parser { uri, input ->
        // Live media playlists are a few KB (~20 s window).
        val plain = LlHlsFilter.toPlainHls(input.readBytes().toString(Charsets.UTF_8))
        inner.parse(uri, ByteArrayInputStream(plain.toByteArray(Charsets.UTF_8)))
    }
}

/**
 * Automatic recoveries from mid-stream player errors: at most [max] within [windowMs], so a stream that keeps failing
 * ends on the error screen instead of looping.
 */
class RecoveryBudget(private val max: Int = 3, private val windowMs: Long = 5 * 60_000L) {
    private val times = ArrayDeque<Long>()

    /** Records and allows a recovery at [nowMs], or returns false when the budget is used up. */
    fun tryUse(nowMs: Long): Boolean {
        while (times.isNotEmpty() && nowMs - times.first() >= windowMs) times.removeFirst()
        if (times.size >= max) return false
        times.addLast(nowMs)
        return true
    }

    fun reset() = times.clear()
}
