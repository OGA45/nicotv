package com.example.nicotv.data.live

enum class LiveProgramState {
    /** Broadcasting now: badge 「LIVE」. */
    ON_AIR,

    /** Ended (timeshift): badge 「TS」. */
    ENDED,

    /** Reserved / not started yet: badge 「予定」. */
    SCHEDULED,
    UNKNOWN,
}

/** One program in any list (ranking, category, search, followed, timeshift reservations). Every field but the id is optional upstream. */
data class LiveProgramSummary(
    val id: String,
    val title: String,
    val thumbnailUrl: String?,
    val providerName: String?,
    val state: LiveProgramState,
    val beginMs: Long?,
    val watchCount: Long?,
    val commentCount: Long?,
    /** Seconds since the start, when the list gives it instead of a begin time (followed programs). */
    val elapsedSec: Long? = null,
    /** Timeshift reservations only: e.g. "視聴可 ・ 12月10日(木) 23:59 まで". Shown instead of the start time. */
    val note: String? = null,
)

/** One page of a program list. [hasNext] tells the pager whether another request is worthwhile. */
data class LiveProgramPage(val items: List<LiveProgramSummary>, val hasNext: Boolean)

/** `tab=` values of the recent (category) list, in display order. Note the game tab is `live` (確認済み). */
enum class LiveCategory(val tab: String, val label: String) {
    General("common", "一般"),
    Try("try", "やってみた"),
    Game("live", "ゲーム"),
    Request("req", "動画紹介"),
    Face("face", "顔出し"),
    Totu("totu", "凸待ち"),
    VTuber("vtuber", "VTuber"),
}

/** The two program statuses of the keyword search the app offers. */
enum class LiveSearchKind(val label: String) {
    OnAir("放送中"),
    Timeshift("タイムシフト"),
}
