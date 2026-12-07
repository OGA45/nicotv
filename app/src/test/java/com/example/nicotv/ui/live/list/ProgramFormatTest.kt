package com.example.nicotv.ui.live.list

import com.example.nicotv.data.live.LiveProgramState
import com.example.nicotv.data.live.LiveProgramSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgramFormatTest {
    private fun p(state: LiveProgramState, begin: Long? = null, elapsed: Long? = null, note: String? = null) =
        LiveProgramSummary("lv1", "t", null, null, state, begin, null, null, elapsedSec = elapsed, note = note)

    @Test
    fun badges() {
        assertEquals("LIVE", programBadge(LiveProgramState.ON_AIR))
        assertEquals("TS", programBadge(LiveProgramState.ENDED))
        assertEquals("予定", programBadge(LiveProgramState.SCHEDULED))
        assertNull(programBadge(LiveProgramState.UNKNOWN))
    }

    @Test
    fun elapsed() {
        assertEquals("開始直後", elapsedText(30))
        assertEquals("経過 5分", elapsedText(5 * 60 + 59))
        assertEquals("経過 1時間23分", elapsedText(3600 + 23 * 60))
        assertEquals("開始直後", elapsedText(-10))
    }

    @Test
    fun timeLine() {
        val begin = 1_796_526_241_000L // 2026-12-06 12:04 JST
        assertEquals("経過 10分", programTimeText(p(LiveProgramState.ON_AIR, begin), begin + 10 * 60_000))
        assertEquals("経過 1時間0分", programTimeText(p(LiveProgramState.ON_AIR, begin, elapsed = 3600), 0))
        assertEquals("12月6日(日) 12:04 放送", programTimeText(p(LiveProgramState.ENDED, begin), 0))
        assertEquals("12月6日(日) 12:04 開始予定", programTimeText(p(LiveProgramState.SCHEDULED, begin), 0))
        assertEquals("", programTimeText(p(LiveProgramState.UNKNOWN), 0))
        assertEquals("視聴可", programTimeText(p(LiveProgramState.ENDED, begin, note = "視聴可"), 0))
    }
}
