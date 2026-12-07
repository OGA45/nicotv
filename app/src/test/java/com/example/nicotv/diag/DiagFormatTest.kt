package com.example.nicotv.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class DiagFormatTest {
    private val jst = TimeZone.getTimeZone("Asia/Tokyo")
    // 2026-12-07T15:15:22.769+09:00
    private val t = 1_796_624_122_769L

    @Test fun timestampHasMillisAndOffset() {
        assertEquals("2026-12-07T15:15:22.769+09:00", DiagFormat.timestamp(t, jst))
        assertEquals("2026-12-07T06:15:22.769+00:00", DiagFormat.timestamp(t, TimeZone.getTimeZone("UTC")))
        assertEquals("2026-12-07T00:45:22.769-05:30", DiagFormat.timestamp(t, TimeZone.getTimeZone("GMT-05:30")))
    }

    @Test fun lineFormat() {
        val line = DiagFormat.line(t, jst, 1234, "VIDEO_PREPARE", listOf("video" to "sm9", "quality" to "720p", "resume_ms" to 0L, "skip" to null))
        assertEquals("2026-12-07T15:15:22.769+09:00 pid=1234 VIDEO_PREPARE video=sm9 quality=720p resume_ms=0", line)
    }

    @Test fun titlesWithSpacesAreQuotedAndJapaneseStaysReadable() {
        val line = DiagFormat.line(t, jst, 1, "VIDEO_WATCH_OK", listOf("title" to "【初音ミク】 テスト = \"曲\""))
        assertTrue(line, line.endsWith("""title="【初音ミク】 テスト = \"曲\"""""))
    }

    @Test fun newlinesAndControlCharactersNeverBreakTheLine() {
        val nasty = "a\nb\r\nc\td\u0000e\u001bf\u2028g\u0085h\\i"
        val line = DiagFormat.line(t, jst, 1, "X", listOf("title" to nasty))
        assertFalse(line.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u0085' || it == '\u0000' || it == '\u001b' })
        assertEquals("""title="a\nb\r\nc\td\u0000e\u001bf\u2028g\u0085h\\i"""", line.substringAfter(" X "))
    }

    @Test fun ideographicSpaceTriggersQuoting() {
        assertEquals("\"a\u3000b\"", DiagFormat.value("a\u3000b"))
    }

    @Test fun emptyAndPlainValues() {
        assertEquals("\"\"", DiagFormat.value(""))
        assertEquals("OMX.MTK.VIDEO.DECODER.AVC", DiagFormat.value("OMX.MTK.VIDEO.DECODER.AVC"))
        assertEquals("1280x720", DiagFormat.value("1280x720"))
    }

    @Test fun urlsAreRedacted() {
        val v = DiagFormat.value("failed https://delivery.domand.nicovideo.jp/a.m3u8?token=SECRET&x=1 and wss://a.live2.nicovideo.jp/ws?audience_token=ZZ end")
        assertFalse(v, v.contains("SECRET") || v.contains("ZZ") || v.contains("nicovideo"))
        assertTrue(v, v.contains("<url>"))
    }

    @Test fun longValuesAreCut() {
        val v = DiagFormat.value("x".repeat(500))
        assertEquals(DiagFormat.MAX_VALUE_LEN + 1, v.length)
        assertTrue(v.endsWith("…"))
    }

    @Test fun cutNeverSplitsASurrogatePair() {
        val s = "a".repeat(DiagFormat.MAX_VALUE_LEN - 1) + "\uD83C\uDFB5" + "tail" // emoji straddles the limit
        val v = DiagFormat.value(s)
        assertFalse(v.any { Character.isHighSurrogate(it) && !v.contains("\uD83C\uDFB5") })
        assertTrue(v.endsWith("…"))
    }

    @Test fun eventAndKeyNamesAreSanitized() {
        assertEquals("A_B_C", DiagFormat.token("A B\nC"))
        assertEquals("_", DiagFormat.token(""))
        val line = DiagFormat.line(t, jst, 1, "EV ENT", listOf("k=ey\n" to "v"))
        assertEquals(1, line.lines().size)
        assertTrue(line, line.contains(" EV_ENT k_ey_=v"))
    }

    @Test fun trimLevelNames() {
        assertEquals("UI_HIDDEN", DiagNames.trimLevel(20))
        assertEquals("COMPLETE", DiagNames.trimLevel(80))
        assertEquals("7", DiagNames.trimLevel(7))
    }
}
