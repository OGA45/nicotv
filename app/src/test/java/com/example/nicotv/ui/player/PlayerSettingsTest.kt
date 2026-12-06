package com.example.nicotv.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerSettingsTest {
    @Test fun repeatModeFollowsLoopSetting() {
        assertEquals(Player.REPEAT_MODE_ONE, repeatModeFor(true))
        assertEquals(Player.REPEAT_MODE_OFF, repeatModeFor(false))
    }

    @Test fun statusLineShowsLoopOnlyWhenOn() {
        assertEquals("1080p  ·  コメント ON", playerStatusLine("1080p", true, false))
        assertEquals("1080p  ·  コメント ON  ·  ループ", playerStatusLine("1080p", true, true))
        assertEquals("コメント OFF  ·  ループ", playerStatusLine(null, false, true))
        assertEquals("720p  ·  コメント OFF", playerStatusLine("720p", false, false))
    }
}
