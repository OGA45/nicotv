package com.example.nicotv.data.live

import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * URLs and headers for ニコニコ生放送 (live.nicovideo.jp). See docs/LIVE.md for what is verified (確認済み) and what
 * is only read from other clients (未確認). Kept apart from NicoEndpoints because live uses another frontend id (9)
 * and must not get the video site's X-Frontend-Id: 6 (see [isLiveHost]).
 */
object LiveEndpoints {
    const val ORIGIN = "https://live.nicovideo.jp"
    const val REFERER = "https://live.nicovideo.jp/"
    const val FRONTEND_ID = "9"

    /** Watch page: its HTML carries `<script id="embedded-data" data-props="…">` (確認済み). */
    fun watchPageUrl(programId: String): String = "$ORIGIN/watch/$programId"

    /**
     * `site.relive.webSocketUrl` + `frontend_id=9` (the official player and yt-dlp both add it). The URL embeds an
     * audience token valid for ~24 h; it is re-read from the watch page for every new connection.
     */
    fun webSocketUrl(raw: String): String =
        if (Regex("[?&]frontend_id=").containsMatchIn(raw)) raw
        else raw + (if ('?' in raw) "&" else "?") + "frontend_id=$FRONTEND_ID"

    /** Replaces the audience_token of a WebSocket URL (server `reconnect` message). */
    fun withAudienceToken(url: String, token: String): String {
        val re = Regex("([?&]audience_token=)[^&]*")
        return if (re.containsMatchIn(url)) re.replace(url) { it.groupValues[1] + token }
        else url + (if ('?' in url) "&" else "?") + "audience_token=$token"
    }

    /**
     * Timeshift reservation (login required, 未確認 beyond the guest 401/403 answers):
     * POST = reserve, PATCH = start watching (uses the viewing right), DELETE = cancel (not used).
     */
    fun timeshiftReservationUrl(programId: String): String =
        "https://live2.nicovideo.jp/api/v2/programs/$programId/timeshift/reservation"

    // ---- program lists (docs/LIVE.md §5) ----

    /** 人気: the HTML's `embedded-data` carries `ranking.*` (確認済み; there is no JSON API). */
    const val RANKING_URL = "$ORIGIN/ranking"

    /** カテゴリ (確認済み): `tab` is a [LiveCategory.tab]; 70 items per request. `offset` is the 0-based PAGE index, not an item offset. */
    fun recentUrl(tab: String, offset: Int, sortOrder: String = "recentDesc"): String =
        "$ORIGIN/front/api/pages/recent/v1/programs".toHttpUrl().newBuilder()
            .addQueryParameter("tab", tab)
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("sortOrder", sortOrder)
            .build().toString()

    /** 検索 (確認済み): 40 items per page, `page` is 1-based. `past` + `timeshiftIsAvailable` = viewable timeshifts. */
    fun searchUrl(keyword: String, kind: LiveSearchKind, page: Int, sortOrder: String = "recentDesc"): String =
        "$ORIGIN/front/api/pages/search/v1/programs".toHttpUrl().newBuilder()
            .addQueryParameter("keyword", keyword)
            .addQueryParameter("status", if (kind == LiveSearchKind.OnAir) "onair" else "past")
            .addQueryParameter("sortOrder", sortOrder)
            .addQueryParameter("page", page.toString())
            .apply { if (kind == LiveSearchKind.Timeshift) addQueryParameter("timeshiftIsAvailable", "true") }
            .build().toString()

    /**
     * フォロー中 (login required, 未確認): the call behind the official follow-notification panel
     * (`fetchNotifyContent`, rows=100 in the official JS). Guests get 401.
     */
    fun notifyBoxUrl(page: Int, rows: Int = 100): String =
        "https://papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=$page&rows=$rows"

    /** フォロー中, fallback (login required, 未確認 shape; the endpoint exists: guests get 401). */
    const val FOLLOW_URL = "$ORIGIN/front/api/pages/follow/v1/programs"

    /** タイムシフト予約 (login required): HTML with `embedded-data.reservations.reservations[]`. Guests get 401. */
    const val TIMESHIFT_RESERVATIONS_URL = "$ORIGIN/embed/timeshift-reservations"

    /** `lv123`, or a community / channel id that redirects to its current program. */
    private val PROGRAM_ID = Regex("^(lv|co|ch)[0-9]{1,15}$")
    fun isValidProgramId(id: String): Boolean = PROGRAM_ID.matches(id)

    /**
     * Live hosts (watch page, WebSocket, NDGR comments, HLS delivery, reservation API). The shared client's
     * interceptor must not add the video site's X-Frontend-Id / X-Frontend-Version to these.
     */
    fun isLiveHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "live.nicovideo.jp" || h.endsWith(".live.nicovideo.jp") ||
            h == "live2.nicovideo.jp" || h.endsWith(".live2.nicovideo.jp") ||
            h.endsWith(".dlive.nicovideo.jp")
    }
}
