package com.example.nicotv.data.remote.dto

import com.example.nicotv.data.model.AudioQuality
import com.example.nicotv.data.model.Owner
import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.model.VideoQuality
import com.example.nicotv.data.model.WatchData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** GET /api/watch/v3(_guest)/{id}: { meta, data: {...} }. */
@Serializable
data class WatchResponse(val data: WatchDataDto? = null)

@Serializable
data class WatchDataDto(
    val video: WatchVideoDto? = null,
    val media: MediaDto? = null,
    val client: WatchClientDto? = null,
    val comment: WatchCommentDto? = null,
    val owner: WatchOwnerDto? = null,
    val channel: WatchChannelDto? = null,
    val tag: WatchTagDto? = null,
    val okReason: String? = null,
    val reasonCode: String? = null,
)

@Serializable
data class WatchVideoDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val title: String? = null,
    val description: String? = null,
    val count: CountDto? = null,
    val duration: Int? = null,
    val thumbnail: ThumbnailDto? = null,
    val registeredAt: String? = null,
)

@Serializable
data class MediaDto(val domand: DomandDto? = null)

@Serializable
data class DomandDto(
    val videos: List<DomandVideoDto> = emptyList(),
    val audios: List<DomandAudioDto> = emptyList(),
    val accessRightKey: String? = null,
)

@Serializable
data class DomandVideoDto(
    val id: String? = null,
    val isAvailable: Boolean? = null,
    val label: String? = null,
    val bitRate: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val qualityLevel: Int? = null,
)

@Serializable
data class DomandAudioDto(
    val id: String? = null,
    val isAvailable: Boolean? = null,
    val bitRate: Int? = null,
    val qualityLevel: Int? = null,
)

@Serializable
data class WatchClientDto(val watchTrackId: String? = null)

@Serializable
data class WatchCommentDto(val nvComment: NvCommentDto? = null)

@Serializable
data class NvCommentDto(
    val server: String? = null,
    val threadKey: String? = null,
    val params: JsonObject? = null,
)

@Serializable
data class WatchOwnerDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val nickname: String? = null,
    val iconUrl: String? = null,
)

/** `data.channel` of channel videos (`so…` ids); `data.owner` is null for those. */
@Serializable
data class WatchChannelDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val name: String? = null,
    val thumbnail: WatchChannelThumbnailDto? = null,
)

@Serializable
data class WatchChannelThumbnailDto(val url: String? = null, val smallUrl: String? = null)

@Serializable
data class WatchTagDto(val items: List<TagItemDto> = emptyList())

@Serializable
data class TagItemDto(val name: String? = null)

/**
 * Maps to the domain model. Returns null if the response carries no playable stream info; the caller then turns
 * [WatchDataDto.okReason]/[WatchDataDto.reasonCode] into a NicoException.VideoUnavailable.
 */
fun WatchDataDto.toWatchData(requestedId: String): WatchData? {
    val domand = media?.domand ?: return null
    val key = domand.accessRightKey?.takeIf { it.isNotBlank() } ?: return null
    val videos = domand.videos.mapNotNull { v ->
        val id = v.id ?: return@mapNotNull null
        VideoQuality(
            id = id,
            label = v.label ?: id,
            width = v.width ?: 0,
            height = v.height ?: 0,
            bitRate = v.bitRate ?: 0,
            qualityLevel = v.qualityLevel ?: 0,
            isAvailable = v.isAvailable ?: false,
        )
    }.sortedBy { it.qualityLevel }
    val audios = domand.audios.mapNotNull { a ->
        val id = a.id ?: return@mapNotNull null
        AudioQuality(id, a.bitRate ?: 0, a.qualityLevel ?: 0, a.isAvailable ?: false)
    }.sortedBy { it.qualityLevel }
    val v = video
    return WatchData(
        videoId = v?.id ?: requestedId,
        title = v?.title.orEmpty(),
        descriptionHtml = v?.description.orEmpty(),
        thumbnailUrl = v?.thumbnail.best(),
        durationSec = v?.duration ?: 0,
        viewCount = v?.count?.view ?: 0,
        commentCount = v?.count?.comment ?: 0,
        mylistCount = v?.count?.mylist ?: 0,
        likeCount = v?.count?.like ?: 0,
        registeredAt = v?.registeredAt,
        owner = toOwner(),
        tags = tag?.items?.mapNotNull { it.name }.orEmpty(),
        videoQualities = videos,
        audioQualities = audios,
        // `videos` is ascending by qualityLevel: default to the best available quality.
        defaultVideoQualityId = videos.lastOrNull { it.isAvailable }?.id,
        accessRightKey = key,
        watchTrackId = client?.watchTrackId.orEmpty(),
        commentServer = comment?.nvComment?.server,
        commentThreadKey = comment?.nvComment?.threadKey,
        commentParams = comment?.nvComment?.params,
    )
}

/** User uploads carry `owner`, channel videos carry `channel`. Null when neither (or no id) is present. */
private fun WatchDataDto.toOwner(): Owner? {
    owner?.let { return Owner(it.id, it.nickname.orEmpty(), it.iconUrl, OwnerType.User) }
    channel?.let { return Owner(it.id, it.name.orEmpty(), it.thumbnail?.url ?: it.thumbnail?.smallUrl, OwnerType.Channel) }
    return null
}

// ---- access-rights: { meta:{status:201}, data:{ contentUrl, ... } } ----
@Serializable
data class AccessRightsResponse(val data: AccessRightsDataDto? = null)

@Serializable
data class AccessRightsDataDto(val contentUrl: String? = null)

@Serializable
data class AccessRightsRequest(val outputs: List<List<String>>)

// ---- comments: { data: { threads: [{id, fork, commentCount, comments:[...]}] } } ----
@Serializable
data class CommentsRequest(
    val params: JsonObject,
    val threadKey: String,
    val additionals: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class CommentsResponse(val data: CommentsDataDto? = null)

@Serializable
data class CommentsDataDto(val threads: List<CommentThreadDto> = emptyList())

@Serializable
data class CommentThreadDto(
    val fork: String? = null,
    val comments: List<CommentDto> = emptyList(),
)

@Serializable
data class CommentDto(
    val no: Long? = null,
    val vposMs: Long? = null,
    val body: String? = null,
    val commands: List<String> = emptyList(),
    val score: Int? = null,
    val nicoruCount: Int? = null,
)
