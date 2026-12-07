package com.example.nicotv.data.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Hand-written NDGR protobuf decoder. The hex fixtures were produced by an independent encoder (Python, wire format by
 * hand) following the n-air-app/nicolive-comment-protobuf field numbers; no real user data (ids, names) is in them.
 */
class NdgrProtoTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /**
     * ChunkedMessage { meta{id "m1", at 1796518800.5}, message{chat{content "わこつ", name "x", vpos 621314,
     * account_status 1, raw_user_id 12345, hashed_user_id "hash", modifier{ue, big, full_color(255,0,128), mincho,
     * translucent}, no 5361}} } + unknown fixed32 / fixed64 fields at the top level.
     */
    private val chatMessage = hex(
        "0a120a026d31120c0890e7d2d8061080cab5ee0112360a340a09e3828fe38193e381a41201781882f625200128b9603204686173683a1208" +
            "021002220808ff0110001880012801300140f1294d01020304510000000000000000",
    )

    /** ChunkedMessage { state{statistics{viewers 2927, comments 5359, ad 61800, gift 3350}} } */
    private val stateMessage = hex("220f0a0d08ef1610ef2918e8e20320961a")

    /** Length-delimited view stream: backward, previous, segment, next(1796518829). */
    private val viewStream = hex(
        "7812760a08088de7d2d806100012340a3268747470733a2f2f6d706e2e6c6976652e6e69636f766964656f2e6a702f646174612f6261636b" +
            "776172642f76342f4242421a340a3268747470733a2f2f6d706e2e6c6976652e6e69636f766964656f2e6a702f646174612f736e61707368" +
            "6f742f76342f535353491a470a08088de7d2d80610001208089de7d2d80610001a3168747470733a2f2f6d706e2e6c6976652e6e69636f76" +
            "6964656f2e6a702f646174612f7365676d656e742f76342f505050490a470a08089de7d2d8061000120808ade7d2d80610001a3168747470" +
            "733a2f2f6d706e2e6c6976652e6e69636f766964656f2e6a702f646174612f7365676d656e742f76342f41414108220608ade7d2d806",
    )

    @Test fun decodesChatWithModifierAndSkipsUnknownFields() {
        val m = NdgrProto.decodeMessage(chatMessage)
        assertEquals("m1", m.id)
        assertEquals(1_796_518_800_500L, m.atMs)
        val c = m.chat!!
        assertEquals("わこつ", c.content)
        assertEquals(621_314, c.vpos)
        assertEquals(5361, c.no)
        assertEquals(2, c.position)
        assertEquals(2, c.size)
        assertNull(c.namedColor)
        assertEquals(0xFF0080, c.fullColor)
        assertEquals(1, c.font)
        assertEquals(1, c.opacity)
        assertNull(m.statistics)
        assertEquals(listOf("ue", "big", "#ff0080", "mincho", "_live"), NdgrProto.commandsOf(c))
        val comment = NdgrProto.toComment(c, vposMs = 6_213_140)
        assertEquals("わこつ", comment.body)
        assertEquals(6_213_140L, comment.vposMs)
        assertEquals(5361L, comment.no)
    }

    @Test fun decodesStatistics() {
        val m = NdgrProto.decodeMessage(stateMessage)
        assertNull(m.chat)
        assertEquals(NdgrStatistics(2927, 5359), m.statistics)
    }

    @Test fun decodesViewEntriesFromDelimitedStream() {
        val entries = ArrayList<NdgrEntry>()
        var idle = 0
        NdgrProto.readDelimited(ByteArrayInputStream(viewStream), onIdle = { idle++ }) { entries += NdgrProto.decodeEntry(it); true }
        assertEquals(4, entries.size)
        val back = entries[0] as NdgrEntry.Backward
        assertEquals(1_796_518_797_000L, back.untilMs)
        assertTrue(back.segmentUri!!.endsWith("/backward/v4/BBB"))
        assertTrue(back.snapshotUri!!.endsWith("/snapshot/v4/SSS"))
        val prev = entries[1] as NdgrEntry.Segment
        assertTrue(prev.previous)
        val seg = entries[2] as NdgrEntry.Segment
        assertFalse(seg.previous)
        assertEquals(1_796_518_813_000L, seg.fromMs)
        assertEquals(1_796_518_829_000L, seg.untilMs)
        assertTrue(seg.uri.endsWith("/segment/v4/AAA"))
        assertEquals(NdgrEntry.Next(1_796_518_829L), entries[3])
        assertTrue(idle >= 1)
    }

    @Test fun namedColorsAndDefaults() {
        val plain = NdgrChat("a", 0, 1, 0, 0, namedColor = null, fullColor = null, font = 0, opacity = 0)
        assertEquals(emptyList<String>(), NdgrProto.commandsOf(plain))
        assertEquals(listOf("shita", "small", "red2"), NdgrProto.commandsOf(plain.copy(position = 1, size = 1, namedColor = 11)))
        // white (0) is the default; out-of-range enums are ignored
        assertEquals(emptyList<String>(), NdgrProto.commandsOf(plain.copy(namedColor = 0)))
        assertEquals(emptyList<String>(), NdgrProto.commandsOf(plain.copy(namedColor = 99, position = 7)))
    }

    @Test fun packedSegmentAndRoundTripWithTestEncoder() {
        val chat = pb { msg(1) { str(1, "abc"); int(3, 150); int(8, 7) } }
        val message = pb { msg(1) { str(1, "id-1") }; bytes(2, chat) }
        val packed = pb { bytes(1, message); bytes(1, message); msg(2) { str(1, "https://next") } }
        val (msgs, next) = NdgrProto.decodePackedSegment(packed)
        assertEquals(2, msgs.size)
        assertEquals("abc", msgs[0].chat!!.content)
        assertEquals(150, msgs[0].chat!!.vpos)
        assertEquals("https://next", next)
    }

    @Test(expected = NdgrFormatException::class)
    fun truncatedInputThrows() {
        NdgrProto.decodeMessage(chatMessage.copyOfRange(0, 30))
    }

    @Test(expected = NdgrFormatException::class)
    fun absurdLengthPrefixThrows() {
        // varint length 0x7fffffff: rejected before allocating
        NdgrProto.readDelimited(ByteArrayInputStream(byteArrayOf(-1, -1, -1, -1, 7))) { true }
    }

    // ---- tiny independent encoder for extra cases ----
    private class Pb {
        val out = ByteArrayOutputStream()
        fun varint(v0: Long) {
            var v = v0
            while (true) {
                if (v and 0x7fL.inv() == 0L) { out.write(v.toInt()); return }
                out.write(((v and 0x7f) or 0x80).toInt()); v = v ushr 7
            }
        }
        fun int(f: Int, v: Long) { varint((f shl 3).toLong()); varint(v) }
        fun bytes(f: Int, b: ByteArray) { varint(((f shl 3) or 2).toLong()); varint(b.size.toLong()); out.write(b) }
        fun str(f: Int, s: String) = bytes(f, s.toByteArray())
        fun msg(f: Int, block: Pb.() -> Unit) = bytes(f, Pb().apply(block).out.toByteArray())
    }
    private fun pb(block: Pb.() -> Unit) = Pb().apply(block).out.toByteArray()
}
