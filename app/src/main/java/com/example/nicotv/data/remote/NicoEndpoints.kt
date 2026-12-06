package com.example.nicotv.data.remote

import com.example.nicotv.data.model.SearchQuery
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Every URL, header name/value and tunable constant for the (unofficial) niconico APIs lives here.
 * When niconico changes something, this file (plus the DTOs) is the only place that should need edits.
 *
 * Verified live against the guest endpoints on 2026-12-05. Login-only endpoints were confirmed from source:
 *  - yt-dlp  yt_dlp/extractor/niconico.py (master): /v2/mylists/{id} -> data.mylist.items[].video;
 *    X-Frontend-ID: 6, X-Frontend-Version: 0.
 *  - kongyo2/niconicojs src/{history,mylists,account-public,users}.ts:
 *      GET /v2/users/me/watch/history?selectContentType=long&limit=N&cursor=C
 *            -> data.items[{itemId,viewedAt,video}], data.nextCursor
 *         (yt-dlp's /v1/users/me/watch/history?page&pageSize now returns 404 NOT_FOUND; the /v2 path answers
 *          401 UNAUTHORIZED for guests, i.e. it exists.)
 *      GET /v1/users/me/mylists?sampleItemCount=N&page&pageSize -> data.{totalCount,hasNext,mylists[]}
 *      GET /v1/users/me/mylists/{id}?pageSize&page -> data.mylist.{name,items[{itemId,watchId,video}],totalItemCount,hasNext}
 *      GET /v1/users/me/watch-later?pageSize&page -> data.watchLater.{items[{itemId,watchId,video}],totalCount,hasNext}
 *      GET /v1/users/{id|me} -> data.user.{id,nickname,isPremium,icons}   (shape checked live with /v1/users/4)
 *  - tor4kichi/Hohoema (nvapi usage) for general nvapi conventions.
 */
object NicoEndpoints {
    const val WWW_BASE = "https://www.nicovideo.jp"
    const val NVAPI_BASE = "https://nvapi.nicovideo.jp"
    const val ORIGIN = "https://www.nicovideo.jp"

    /** Cookie names / domain. */
    const val COOKIE_USER_SESSION = "user_session"
    const val COOKIE_DOMAIN = "nicovideo.jp"
    const val COOKIE_DOMAND_BID = "domand_bid"

    const val LOGIN_URL = "https://account.nicovideo.jp/login?site=niconico"

    // ---- headers ----
    const val HEADER_FRONTEND_ID = "X-Frontend-Id"
    const val HEADER_FRONTEND_VERSION = "X-Frontend-Version"
    const val FRONTEND_ID = "6"
    const val FRONTEND_VERSION = "0"
    const val HEADER_ACCESS_RIGHT_KEY = "X-Access-Right-Key"
    const val HEADER_REQUEST_WITH = "X-Request-With"

    const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"
    const val ACCEPT_LANGUAGE = "ja-JP,ja;q=0.9"

    /**
     * Hosts that get X-Frontend-Id/Version: the JSON APIs (www.nicovideo.jp/api, nvapi, nvcomment).
     * NOT the HLS delivery/asset hosts (*.domand.nicovideo.jp) nor image CDNs.
     */
    fun isApiHost(host: String): Boolean {
        val h = host.lowercase()
        val inNico = h == "nicovideo.jp" || h.endsWith(".nicovideo.jp")
        return inNico && !h.endsWith(".domand.nicovideo.jp")
    }

    // ---- URLs ----
    fun watchUrl(videoId: String, loggedIn: Boolean, actionTrackId: String): HttpUrl {
        val path = if (loggedIn) "v3" else "v3_guest"
        return "$WWW_BASE/api/watch/$path/".toHttpUrl().newBuilder()
            .addPathSegment(videoId)
            .addQueryParameter("actionTrackId", actionTrackId)
            .build()
    }

    fun accessRightsHlsUrl(videoId: String, actionTrackId: String): HttpUrl =
        "$NVAPI_BASE/v1/watch/".toHttpUrl().newBuilder()
            .addPathSegment(videoId)
            .addPathSegments("access-rights/hls")
            .addQueryParameter("actionTrackId", actionTrackId)
            .build()

    fun rankingUrl(genre: String, term: String): HttpUrl =
        "$NVAPI_BASE/v1/ranking/genre/".toHttpUrl().newBuilder()
            .addPathSegment(genre)
            .addQueryParameter("term", term)
            .addQueryParameter("_frontendId", FRONTEND_ID)
            .build()

    /** `keyword=` or `tag=` (exact tag match) depending on [query]; the response shape is the same. */
    fun searchUrl(query: SearchQuery, sortKey: String, sortOrder: String, page: Int, pageSize: Int): HttpUrl =
        "$NVAPI_BASE/v2/search/video".toHttpUrl().newBuilder()
            .addQueryParameter(query.param, query.text)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("sortKey", sortKey)
            .addQueryParameter("sortOrder", sortOrder)
            .build()

    /** `server` comes from watch data (data.comment.nvComment.server). */
    fun commentThreadsUrl(server: String): HttpUrl =
        (server.trimEnd('/') + "/v1/threads").toHttpUrl()

    fun meUrl(): HttpUrl = "$NVAPI_BASE/v1/users/me".toHttpUrl()

    fun watchHistoryUrl(limit: Int, cursor: String?): HttpUrl =
        "$NVAPI_BASE/v2/users/me/watch/history".toHttpUrl().newBuilder()
            .addQueryParameter("selectContentType", "long")
            .addQueryParameter("limit", limit.toString())
            .apply { if (!cursor.isNullOrEmpty()) addQueryParameter("cursor", cursor) }
            .build()

    fun mylistsUrl(sampleItemCount: Int): HttpUrl =
        "$NVAPI_BASE/v1/users/me/mylists".toHttpUrl().newBuilder()
            .addQueryParameter("sampleItemCount", sampleItemCount.toString())
            .build()

    fun mylistItemsUrl(mylistId: String, page: Int, pageSize: Int): HttpUrl =
        "$NVAPI_BASE/v1/users/me/mylists/".toHttpUrl().newBuilder()
            .addPathSegment(mylistId)
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("page", page.toString())
            .build()

    fun watchLaterUrl(page: Int, pageSize: Int): HttpUrl =
        "$NVAPI_BASE/v1/users/me/watch-later".toHttpUrl().newBuilder()
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("page", page.toString())
            .build()

    /** Public profile of a user (guest OK). Same envelope as [meUrl]: data.user.{id,nickname,icons,strippedDescription,followerCount}. */
    fun userProfileUrl(userId: String): HttpUrl =
        "$NVAPI_BASE/v1/users/".toHttpUrl().newBuilder().addPathSegment(userId).build()

    /**
     * A user's uploads (guest OK). Verified 2026-12-05: data.{totalCount, items[{series, essential}]} (no hasNext:
     * derive it from totalCount), pageSize up to 100, page past the end -> 200 with empty items, unknown user ->
     * totalCount 0. sortKey: registeredAt | viewCount | commentCount (also likes/mylistCount ...), sortOrder desc.
     * yt-dlp still uses /v2/ (same shape, slightly different totalCount); /v3/ is what the web client calls.
     */
    fun userVideosUrl(userId: String, sortKey: String, page: Int, pageSize: Int): HttpUrl =
        "$NVAPI_BASE/v3/users/".toHttpUrl().newBuilder()
            .addPathSegment(userId)
            .addPathSegment("videos")
            .addQueryParameter("sortKey", sortKey)
            .addQueryParameter("sortOrder", "desc")
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("page", page.toString())
            .build()

    const val CHANNEL_BASE = "https://ch.nicovideo.jp"

    /** Channel listings are fixed at 20 per page on ch.nicovideo.jp. */
    const val CHANNEL_PAGE_SIZE = 20

    /**
     * A channel's video list. There is NO nvapi endpoint for guests (GET /v1/channels/{id}/videos answers 401,
     * /v2 and /v3 404), so this is the HTML list page that yt-dlp also scrapes (see ChannelPageParser).
     * `ch2650288` redirects to the channel's slug URL (OkHttp follows it). `sort`: f (new) | v (views) | r (comments),
     * `order=d` descending; a page past the end is a 404.
     */
    fun channelVideosUrl(channelId: String, sort: String, page: Int): HttpUrl =
        CHANNEL_BASE.toHttpUrl().newBuilder()
            .addPathSegment(channelId)
            .addPathSegment("video")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("order", "d")
            .build()

    /** Ranking genres (from GET /v2/genres on 2026-12-05) plus "all". key to Japanese label. */
    val RANKING_GENRES: List<Pair<String, String>> = listOf(
        "all" to "総合",
        "entertainment" to "エンターテイメント",
        "radio" to "ラジオ",
        "music_sound" to "音楽・サウンド",
        "dance" to "ダンス",
        "animal" to "動物",
        "nature" to "自然",
        "cooking" to "料理",
        "traveling_outdoor" to "旅行・アウトドア",
        "vehicle" to "乗り物",
        "sports" to "スポーツ",
        "society_politics_news" to "社会・政治・時事",
        "technology_craft" to "技術・工作",
        "commentary_lecture" to "解説・講座",
        "anime" to "アニメ",
        "game" to "ゲーム",
        "other" to "その他",
    )

}
