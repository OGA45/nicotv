package com.example.nicotv.ui.live.list

import com.example.nicotv.data.live.LiveProgramState
import com.example.nicotv.data.live.LiveProgramSummary
import com.example.nicotv.data.live.LiveTime

/** Badge text of a card: 「LIVE」 on air, 「TS」 ended (timeshift), 「予定」 not started; null when the state is unknown. */
fun programBadge(state: LiveProgramState): String? = when (state) {
    LiveProgramState.ON_AIR -> "LIVE"
    LiveProgramState.ENDED -> "TS"
    LiveProgramState.SCHEDULED -> "予定"
    LiveProgramState.UNKNOWN -> null
}

/** "経過 1時間23分" / "経過 5分" / "開始直後". */
fun elapsedText(sec: Long): String {
    val m = (sec.coerceAtLeast(0) / 60)
    return when {
        m < 1 -> "開始直後"
        m < 60 -> "経過 ${m}分"
        else -> "経過 ${m / 60}時間${m % 60}分"
    }
}

/**
 * Last line of a card: the reservation note (timeshift list), else the elapsed time of a live program, else the start
 * date and time. Empty when the list gave no time at all.
 */
fun programTimeText(p: LiveProgramSummary, nowMs: Long): String {
    p.note?.let { return it }
    if (p.state == LiveProgramState.ON_AIR) {
        val sec = p.elapsedSec ?: p.beginMs?.let { (nowMs - it) / 1000 }
        if (sec != null) return elapsedText(sec)
    }
    val begin = p.beginMs ?: return ""
    val at = LiveTime.formatJst(begin)
    return when (p.state) {
        LiveProgramState.SCHEDULED -> "$at 開始予定"
        LiveProgramState.ENDED -> "$at 放送"
        else -> "$at 開始"
    }
}
