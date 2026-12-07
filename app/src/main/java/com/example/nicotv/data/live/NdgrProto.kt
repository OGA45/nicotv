package com.example.nicotv.data.live

import com.example.nicotv.data.model.Comment
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/*
 * Minimal hand-written protobuf decoding for the NDGR comment streams (docs/LIVE.md §4.2).
 * Field numbers from github.com/n-air-app/nicolive-comment-protobuf (MIT License, Copyright (c) 2024 n-air-app).
 * Only the wire format is used (varint / length-delimited / skip); unknown fields are skipped, so schema additions
 * do not break decoding. Malformed input throws [NdgrFormatException].
 */

class NdgrFormatException(message: String) : IOException(message)

/** ChunkedEntry (view API). */
sealed interface NdgrEntry {
    data class Segment(val fromMs: Long, val untilMs: Long, val uri: String, val previous: Boolean) : NdgrEntry
    data class Backward(val untilMs: Long, val segmentUri: String?, val snapshotUri: String?) : NdgrEntry
    /** `ReadyForNext.at` (epoch seconds) for the next `?at=`. */
    data class Next(val at: Long) : NdgrEntry
    data class Unknown(val field: Int) : NdgrEntry
}

data class NdgrChat(
    val content: String,
    /** 1/100 s from vposBaseTime. */
    val vpos: Int,
    val no: Int,
    /** 0 naka, 1 shita, 2 ue */
    val position: Int,
    /** 0 medium, 1 small, 2 big */
    val size: Int,
    /** ColorName 0..19, or null. */
    val namedColor: Int?,
    /** 0xRRGGBB, or null. */
    val fullColor: Int?,
    /** 0 defont, 1 mincho, 2 gothic */
    val font: Int,
    /** 0 normal, 1 translucent */
    val opacity: Int,
)

data class NdgrStatistics(val viewers: Long?, val comments: Long?)

/** ChunkedMessage: what the app reads of it. */
data class NdgrMessage(
    val id: String,
    val atMs: Long,
    val chat: NdgrChat?,
    val statistics: NdgrStatistics?,
)

/** Protobuf wire reader over [b] in `[pos, end)`. */
internal class PbReader(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
    fun more() = pos < end

    fun varint(): Long {
        var shift = 0
        var r = 0L
        while (true) {
            if (pos >= end) throw NdgrFormatException("truncated varint")
            val x = b[pos++].toInt() and 0xff
            r = r or ((x and 0x7f).toLong() shl shift)
            if (x and 0x80 == 0) return r
            shift += 7
            if (shift >= 64) throw NdgrFormatException("varint too long")
        }
    }

    /** (field number, wire type) */
    fun tag(): Long = varint()

    private fun len(): Int {
        val n = varint()
        if (n < 0 || n > end - pos) throw NdgrFormatException("bad length $n")
        return n.toInt()
    }

    fun string(): String {
        val n = len()
        val s = String(b, pos, n, Charsets.UTF_8)
        pos += n
        return s
    }

    fun bytes(): ByteArray {
        val n = len()
        val r = b.copyOfRange(pos, pos + n)
        pos += n
        return r
    }

    fun sub(): PbReader {
        val n = len()
        val r = PbReader(b, pos, pos + n)
        pos += n
        return r
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> advance(8)
            2 -> advance(len())
            5 -> advance(4)
            else -> throw NdgrFormatException("bad wire type $wire")
        }
    }

    private fun advance(n: Int) {
        if (n > end - pos) throw NdgrFormatException("truncated field")
        pos += n
    }
}

private inline fun PbReader.fields(block: (field: Int, wire: Int) -> Unit) {
    while (more()) {
        val t = tag()
        block((t ushr 3).toInt(), (t and 7).toInt())
    }
}

object NdgrProto {
    /** Upper bound for one length-delimited message (real ones are < 10 KB; PackedSegment is not delimited). */
    private const val MAX_MESSAGE_BYTES = 4 shl 20

    /** google.protobuf.Timestamp {1 seconds, 2 nanos} -> epoch ms */
    private fun timestampMs(p: PbReader): Long {
        var s = 0L
        var n = 0L
        p.fields { f, w -> when (f) { 1 -> s = p.varint(); 2 -> n = p.varint(); else -> p.skip(w) } }
        return s * 1000 + n / 1_000_000
    }

    private fun firstString(p: PbReader, field: Int): String? {
        var r: String? = null
        p.fields { f, w -> if (f == field && w == 2) r = p.string() else p.skip(w) }
        return r
    }

    /** ChunkedEntry: 1 segment, 2 backward, 3 previous, 4 next */
    fun decodeEntry(bytes: ByteArray): NdgrEntry {
        val p = PbReader(bytes)
        var result: NdgrEntry = NdgrEntry.Unknown(0)
        p.fields { f, w ->
            result = when {
                (f == 1 || f == 3) && w == 2 -> {
                    val s = p.sub()
                    var from = 0L
                    var until = 0L
                    var uri = ""
                    s.fields { g, x ->
                        when (g) {
                            1 -> from = timestampMs(s.sub())
                            2 -> until = timestampMs(s.sub())
                            3 -> uri = s.string()
                            else -> s.skip(x)
                        }
                    }
                    NdgrEntry.Segment(from, until, uri, previous = f == 3)
                }
                f == 2 && w == 2 -> {
                    val s = p.sub()
                    var until = 0L
                    var seg: String? = null
                    var snap: String? = null
                    s.fields { g, x ->
                        when (g) {
                            1 -> until = timestampMs(s.sub())
                            2 -> seg = firstString(s.sub(), 1)
                            3 -> snap = firstString(s.sub(), 1)
                            else -> s.skip(x)
                        }
                    }
                    NdgrEntry.Backward(until, seg, snap)
                }
                f == 4 && w == 2 -> {
                    val s = p.sub()
                    var at = 0L
                    s.fields { g, x -> if (g == 1) at = s.varint() else s.skip(x) }
                    NdgrEntry.Next(at)
                }
                else -> {
                    p.skip(w)
                    NdgrEntry.Unknown(f)
                }
            }
        }
        return result
    }

    /** ChunkedMessage: 1 meta{1 id, 2 at}, 2 message(NicoliveMessage{1 chat}), 4 state(NicoliveState{1 statistics}) */
    fun decodeMessage(bytes: ByteArray): NdgrMessage {
        val p = PbReader(bytes)
        var id = ""
        var at = 0L
        var chat: NdgrChat? = null
        var stats: NdgrStatistics? = null
        p.fields { f, w ->
            when {
                f == 1 && w == 2 -> {
                    val m = p.sub()
                    m.fields { g, x -> when (g) { 1 -> id = m.string(); 2 -> at = timestampMs(m.sub()); else -> m.skip(x) } }
                }
                f == 2 && w == 2 -> {
                    val m = p.sub()
                    // 1 = chat. 20 = overflowed_chat is not shown (NDGRClient's note); gifts, nicoad, … are ignored.
                    m.fields { g, x -> if (g == 1 && x == 2) chat = decodeChat(m.sub()) else m.skip(x) }
                }
                f == 4 && w == 2 -> {
                    val s = p.sub()
                    s.fields { g, x ->
                        if (g == 1 && x == 2) {
                            val st = s.sub()
                            var viewers: Long? = null
                            var comments: Long? = null
                            st.fields { h, y -> when (h) { 1 -> viewers = st.varint(); 2 -> comments = st.varint(); else -> st.skip(y) } }
                            stats = NdgrStatistics(viewers, comments)
                        } else {
                            s.skip(x)
                        }
                    }
                }
                else -> p.skip(w)
            }
        }
        return NdgrMessage(id, at, chat, stats)
    }

    /** Chat: 1 content, 3 vpos, 7 modifier, 8 no. Name / user ids (2, 5, 6) are skipped on purpose. */
    internal fun decodeChat(p: PbReader): NdgrChat {
        var content = ""
        var vpos = 0
        var no = 0
        var pos = 0
        var size = 0
        var named: Int? = null
        var full: Int? = null
        var font = 0
        var opacity = 0
        p.fields { f, w ->
            when {
                f == 1 && w == 2 -> content = p.string()
                f == 3 && w == 0 -> vpos = p.varint().toInt()
                f == 8 && w == 0 -> no = p.varint().toInt()
                f == 7 && w == 2 -> {
                    val m = p.sub()
                    m.fields { g, x ->
                        when {
                            g == 1 && x == 0 -> pos = m.varint().toInt()
                            g == 2 && x == 0 -> size = m.varint().toInt()
                            g == 3 && x == 0 -> named = m.varint().toInt()
                            g == 4 && x == 2 -> {
                                val c = m.sub()
                                var r = 0
                                var gg = 0
                                var bb = 0
                                c.fields { h, y ->
                                    when (h) {
                                        1 -> r = c.varint().toInt()
                                        2 -> gg = c.varint().toInt()
                                        3 -> bb = c.varint().toInt()
                                        else -> c.skip(y)
                                    }
                                }
                                full = ((r and 0xff) shl 16) or ((gg and 0xff) shl 8) or (bb and 0xff)
                            }
                            g == 5 && x == 0 -> font = m.varint().toInt()
                            g == 6 && x == 0 -> opacity = m.varint().toInt()
                            else -> m.skip(x)
                        }
                    }
                }
                else -> p.skip(w)
            }
        }
        return NdgrChat(content, vpos, no, pos, size, named, full, font, opacity)
    }

    /** PackedSegment (backward API; one plain message): 1 messages[], 2 next{1 uri} */
    fun decodePackedSegment(bytes: ByteArray): Pair<List<NdgrMessage>, String?> {
        val p = PbReader(bytes)
        val msgs = ArrayList<NdgrMessage>()
        var next: String? = null
        p.fields { f, w ->
            when {
                f == 1 && w == 2 -> msgs += decodeMessage(p.bytes())
                f == 2 && w == 2 -> next = firstString(p.sub(), 1)
                else -> p.skip(w)
            }
        }
        return msgs to next
    }

    /**
     * Reads a length-delimited stream (varint length + message, repeated) until EOF or [onMessage] returns false.
     * [onIdle] is called whenever no further bytes are buffered (a natural point to flush a batch).
     */
    fun readDelimited(input: InputStream, onIdle: () -> Unit = {}, onMessage: (ByteArray) -> Boolean) {
        val buf = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            var shift = 0
            var len = 0L
            while (true) {
                val x = input.read()
                if (x < 0) {
                    onIdle()
                    return
                }
                len = len or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) break
                shift += 7
                if (shift >= 35) throw NdgrFormatException("bad length prefix")
            }
            if (len > MAX_MESSAGE_BYTES) throw NdgrFormatException("message too large ($len)")
            buf.reset()
            var left = len.toInt()
            while (left > 0) {
                val r = input.read(chunk, 0, minOf(chunk.size, left))
                if (r < 0) throw NdgrFormatException("truncated message")
                buf.write(chunk, 0, r)
                left -= r
            }
            if (!onMessage(buf.toByteArray())) return
            if (input.available() == 0) onIdle()
        }
    }

    private val COLOR_NAMES = arrayOf(
        "white", "red", "pink", "orange", "yellow", "green", "cyan", "blue", "purple", "black",
        "white2", "red2", "pink2", "orange2", "yellow2", "green2", "cyan2", "blue2", "purple2", "black2",
    )

    /** Chat.Modifier -> the mail commands the overlay already understands (ue/shita, big/small, color, _live). */
    fun commandsOf(c: NdgrChat): List<String> {
        val out = ArrayList<String>(4)
        when (c.position) { 1 -> out += "shita"; 2 -> out += "ue" }
        when (c.size) { 1 -> out += "small"; 2 -> out += "big" }
        when {
            c.fullColor != null -> out += "#%06x".format(c.fullColor and 0xFFFFFF)
            c.namedColor != null && c.namedColor in COLOR_NAMES.indices && c.namedColor != 0 -> out += COLOR_NAMES[c.namedColor]
        }
        when (c.font) { 1 -> out += "mincho"; 2 -> out += "gothic" }
        if (c.opacity == 1) out += "_live"
        return out
    }

    fun toComment(c: NdgrChat, vposMs: Long): Comment =
        Comment(no = c.no.toLong(), vposMs = vposMs, body = c.content, commands = commandsOf(c), score = 0, nicoruCount = 0, fork = "main")
}
