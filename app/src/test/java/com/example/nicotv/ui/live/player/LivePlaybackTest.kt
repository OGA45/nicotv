package com.example.nicotv.ui.live.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlaybackTest {
    /** Real live media playlist (2026-12-06, at a key rotation), hosts / ids / tokens / IVs replaced. */
    private val llhls = javaClass.getResource("/live/llhls_media.m3u8")!!.readText()

    @Test fun llHlsBecomesPlainHls() {
        val plain = LlHlsFilter.toPlainHls(llhls)
        val lines = plain.lines().filter { it.isNotEmpty() }
        assertTrue(lines.none { it.startsWith("#EXT-X-PART") || it.startsWith("#EXT-X-PRELOAD-HINT") || it.startsWith("#EXT-X-RENDITION-REPORT") })
        assertFalse(plain.contains("CAN-BLOCK-RELOAD") || plain.contains("PART-HOLD-BACK"))
        assertTrue(lines.none { it.startsWith("#EXT-X-SERVER-CONTROL") }) // nothing left in it
        // Complete segments and their tags stay, in order.
        assertEquals(listOf("11097", "11098", "11099"), lines.filter { !it.startsWith("#") }.map { it.substringAfterLast('/').substringBefore('.') })
        assertEquals(3, lines.count { it.startsWith("#EXTINF") })
        assertEquals(lines.first { it.startsWith("#EXT-X-MAP") }, llhls.lines().first { it.startsWith("#EXT-X-MAP") })
        // The playlist ends with the last complete segment: the new key and the PDT of the unfinished segment go.
        assertTrue(lines.last().contains("/11099.cmfv"))
        assertFalse(plain.contains("new-key"))
        assertTrue(plain.contains("old-key"))
        assertEquals("#EXTM3U", lines.first())
    }

    @Test fun keepsOtherServerControlAttributesAndEndList() {
        val p = "#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,HOLD-BACK=9.0,CAN-SKIP-UNTIL=18.0\n" +
            "#EXTINF:3.0,\na.cmfv\n#EXT-X-ENDLIST\n"
        val plain = LlHlsFilter.toPlainHls(p)
        assertTrue(plain.contains("#EXT-X-SERVER-CONTROL:HOLD-BACK=9.0\n"))
        assertTrue(plain.trimEnd().endsWith("#EXT-X-ENDLIST"))
    }

    @Test fun multivariantPlaylistsAreUntouched() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nmedia.m3u8?x=1\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z"
        assertEquals(master, LlHlsFilter.toPlainHls(master))
    }

    @Test fun recoveryBudgetIsBounded() {
        val b = RecoveryBudget(max = 3, windowMs = 300_000)
        assertTrue(b.tryUse(0))
        assertTrue(b.tryUse(10_000))
        assertTrue(b.tryUse(20_000))
        assertFalse(b.tryUse(30_000))
        assertFalse(b.tryUse(299_999))
        assertTrue(b.tryUse(300_000)) // the first one left the window
        assertFalse(b.tryUse(300_001))
        b.reset()
        assertTrue(b.tryUse(300_002))
    }
}
