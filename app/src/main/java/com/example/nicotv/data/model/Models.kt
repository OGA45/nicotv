package com.example.nicotv.data.model

import kotlinx.serialization.json.JsonObject

/** One page of results. [nextCursor] is only used by cursor-paged endpoints (watch history). */
data class Page<T>(
    val items: List<T>,
    val hasNext: Boolean,
    val totalCount: Int? = null,
    val nextCursor: String? = null,
)

/** A video as shown in lists (ranking / search / history / mylist / watch-later). */
data class VideoSummary(
    val id: String,
    val title: String,
    /** Best available thumbnail URL for a ~16:9 card (may be null). */
    val thumbnailUrl: String?,
    val durationSec: Int,
    val viewCount: Long,
    val commentCount: Long,
    val mylistCount: Long,
    val likeCount: Long,
    /** ISO-8601 with offset, e.g. 2026-12-04T18:01:32+09:00 (null if unknown). */
    val registeredAt: String?,
    val ownerId: String?,
    val ownerName: String?,
    val ownerIconUrl: String?,
    val shortDescription: String?,
    val isPaymentRequired: Boolean = false,
    /** Resume position in seconds from watch history, if provided. */
    val playbackPositionSec: Double? = null,
) {
    /** "2026/12/04" style date, or "". */
    val registeredDateText: String
        get() = registeredAt?.takeIf { it.length >= 10 }?.substring(0, 10)?.replace('-', '/') ?: ""

    /** "3:09" or "1:02:03". */
    val durationText: String get() = formatDuration(durationSec)
}

fun formatDuration(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

data class Mylist(
    val id: String,
    val name: String,
    val description: String,
    val itemsCount: Int,
    val isPublic: Boolean,
    /** Thumbnail of the first sample item, if any. */
    val thumbnailUrl: String?,
)

data class UserProfile(
    val id: String,
    val nickname: String,
    val isPremium: Boolean,
    val iconUrl: String?,
)

enum class OwnerType(val routeKey: String) {
    User("user"),
    Channel("channel");

    companion object {
        fun fromRouteKey(key: String?): OwnerType = entries.firstOrNull { it.routeKey == key } ?: User
    }
}

/** The uploader of a video: a user (numeric id) or a channel (`ch123...`). */
data class Owner(
    val id: String?,
    val name: String,
    val iconUrl: String?,
    val type: OwnerType = OwnerType.User,
)

/** Header data of an uploader page. Counts are null when the source does not provide them. */
data class UploaderProfile(
    val type: OwnerType,
    val id: String,
    val name: String,
    val iconUrl: String?,
    /** Plain text (no HTML). */
    val description: String,
    val followerCount: Long? = null,
    val videoCount: Int? = null,
)

/** One page of an uploader's videos; [profile] is only filled when the source returns it for free (channels). */
data class UploaderVideos(val page: Page<VideoSummary>, val profile: UploaderProfile? = null)

/** Sort orders of the uploader page. Keys: nvapi v3 users videos sortKey / ch.nicovideo.jp `sort` parameter. */
enum class UploaderSort(val userSortKey: String, val channelSortKey: String, val label: String) {
    Newest("registeredAt", "f", "新しい順"),
    MostViewed("viewCount", "v", "再生数順"),
    MostCommented("commentCount", "r", "コメント数順"),
}

/** One selectable video quality (from watch data media.domand.videos). */
data class VideoQuality(
    val id: String,            // e.g. "video-h264-720p"
    val label: String,         // e.g. "720p"
    val width: Int,
    val height: Int,
    val bitRate: Int,
    val qualityLevel: Int,
    val isAvailable: Boolean,
)

data class AudioQuality(
    val id: String,            // e.g. "audio-aac-192kbps"
    val bitRate: Int,
    val qualityLevel: Int,
    val isAvailable: Boolean,
)

/** Result of the watch API for a playable video. Pass it to VideoRepository.createHlsUrl / comments. */
data class WatchData(
    val videoId: String,
    val title: String,
    /** Raw description; contains HTML (strip it in the UI). */
    val descriptionHtml: String,
    val thumbnailUrl: String?,
    val durationSec: Int,
    val viewCount: Long,
    val commentCount: Long,
    val mylistCount: Long,
    val likeCount: Long,
    val registeredAt: String?,
    val owner: Owner?,
    val tags: List<String>,
    /** All qualities, ordered by qualityLevel ascending (low to high). Includes isAvailable == false ones. */
    val videoQualities: List<VideoQuality>,
    val audioQualities: List<AudioQuality>,
    /** Highest isAvailable video quality id; null if none. This is what createHlsUrl uses by default. */
    val defaultVideoQualityId: String?,
    // --- internals needed for access-rights & comments (treat as opaque) ---
    val accessRightKey: String,
    val watchTrackId: String,
    val commentServer: String?,
    val commentThreadKey: String?,
    val commentParams: JsonObject?,
) {
    val availableVideoQualities: List<VideoQuality> get() = videoQualities.filter { it.isAvailable }
}

/**
 * One comment. [commands] are the raw mail commands: "184", "ue", "shita", "naka", "big", "small", "red",
 * "#RRGGBB", ... [fork] is "main" | "owner" | "easy".
 */
data class Comment(
    val no: Long,
    val vposMs: Long,
    val body: String,
    val commands: List<String>,
    val score: Int,
    val nicoruCount: Int,
    val fork: String,
)

enum class RankingTerm(val key: String) {
    Hour("hour"),
    Day("24h"),
    Week("week"),
    Month("month"),
    Total("total"),
}

enum class SearchSort(val sortKey: String, val sortOrder: String, val label: String) {
    Relevance("hot", "none", "人気順"),
    Newest("registeredAt", "desc", "投稿が新しい順"),
    MostViewed("viewCount", "desc", "再生数が多い順"),
    MostCommented("commentCount", "desc", "コメントが多い順"),
}

/** What `/v2/search/video` looks up: a free-text keyword, or an exact tag. */
sealed interface SearchQuery {
    val text: String
    /** Query parameter name on the wire. */
    val param: String

    data class Keyword(override val text: String) : SearchQuery {
        override val param get() = "keyword"
    }

    data class Tag(override val text: String) : SearchQuery {
        override val param get() = "tag"
    }
}

sealed interface AuthState {
    data object LoggedOut : AuthState
    data class LoggedIn(
        val userId: String,
        val nickname: String,
        val isPremium: Boolean,
        val iconUrl: String? = null,
    ) : AuthState
}
