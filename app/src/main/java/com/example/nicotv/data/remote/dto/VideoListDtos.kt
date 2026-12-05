package com.example.nicotv.data.remote.dto

import com.example.nicotv.data.model.Mylist
import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.model.UploaderProfile
import com.example.nicotv.data.model.UserProfile
import com.example.nicotv.data.model.VideoSummary
import kotlinx.serialization.Serializable

@Serializable
data class OwnerDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val name: String? = null,
    val iconUrl: String? = null,
)

/** "essential video" object shared by ranking / search / history / mylist / watch-later. */
@Serializable
data class VideoItemDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val title: String? = null,
    val registeredAt: String? = null,
    val count: CountDto? = null,
    val thumbnail: ThumbnailDto? = null,
    val duration: Int? = null,
    val shortDescription: String? = null,
    val isPaymentRequired: Boolean? = null,
    val playbackPosition: Double? = null,
    val owner: OwnerDto? = null,
)

fun VideoItemDto.toSummary(): VideoSummary? {
    val vid = id?.takeIf { it.isNotBlank() } ?: return null
    return VideoSummary(
        id = vid,
        title = title.orEmpty(),
        thumbnailUrl = thumbnail.best(),
        durationSec = duration ?: 0,
        viewCount = count?.view ?: 0,
        commentCount = count?.comment ?: 0,
        mylistCount = count?.mylist ?: 0,
        likeCount = count?.like ?: 0,
        registeredAt = registeredAt,
        ownerId = owner?.id,
        ownerName = owner?.name,
        ownerIconUrl = owner?.iconUrl,
        shortDescription = shortDescription,
        isPaymentRequired = isPaymentRequired ?: false,
        playbackPositionSec = playbackPosition,
    )
}

// ---- ranking: { meta, data: { items: [...], hasNext } } ----
@Serializable
data class RankingResponse(val data: RankingDataDto? = null)

@Serializable
data class RankingDataDto(
    val items: List<VideoItemDto> = emptyList(),
    val hasNext: Boolean? = null,
)

// ---- search: { meta, data: { items, totalCount, hasNext } } ----
@Serializable
data class SearchResponse(val data: SearchDataDto? = null)

@Serializable
data class SearchDataDto(
    val items: List<VideoItemDto> = emptyList(),
    val totalCount: Int? = null,
    val hasNext: Boolean? = null,
)

// ---- me: { data: { user: { id, nickname, isPremium, icons: {small, large} } } } ----
@Serializable
data class MeResponse(val data: MeDataDto? = null)

@Serializable
data class MeDataDto(
    val user: MeUserDto? = null,
    // Defensive: if the payload is ever flattened, also accept the fields at data level.
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val nickname: String? = null,
    val isPremium: Boolean? = null,
    val icons: IconsDto? = null,
)

@Serializable
data class MeUserDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val nickname: String? = null,
    val isPremium: Boolean? = null,
    val icons: IconsDto? = null,
    // Only filled by GET /v1/users/{id} (public profile), not by /users/me.
    val description: String? = null,
    val strippedDescription: String? = null,
    val followerCount: Long? = null,
)

@Serializable
data class IconsDto(val small: String? = null, val large: String? = null)

fun MeDataDto.toProfile(): UserProfile? {
    val uid = user?.id ?: id ?: return null
    return UserProfile(
        id = uid,
        nickname = user?.nickname ?: nickname ?: "",
        isPremium = user?.isPremium ?: isPremium ?: false,
        iconUrl = (user?.icons ?: icons)?.let { it.large ?: it.small },
    )
}

/** GET /v1/users/{id}: same envelope as /users/me, plus description / followerCount. Null if no id. */
fun MeDataDto.toUploaderProfile(): UploaderProfile? {
    val u = user ?: return null
    val uid = u.id ?: return null
    return UploaderProfile(
        type = OwnerType.User,
        id = uid,
        name = u.nickname.orEmpty(),
        iconUrl = u.icons?.let { it.large ?: it.small },
        description = u.strippedDescription?.trim()
            ?: u.description?.let { stripTags(it) }.orEmpty(),
        followerCount = u.followerCount,
    )
}

private fun stripTags(html: String): String =
    html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]*>"), "").trim()

// ---- user videos (v3): data: { totalCount, items: [{ series, essential: {...video...} }] } ----
@Serializable
data class UserVideosResponse(val data: UserVideosDataDto? = null)

@Serializable
data class UserVideosDataDto(
    val totalCount: Int? = null,
    val items: List<EssentialWrapperDto> = emptyList(),
)

@Serializable
data class EssentialWrapperDto(val essential: VideoItemDto? = null)

// ---- watch history (v2): data: { items: [{itemId, viewedAt, video}], nextCursor } ----
@Serializable
data class HistoryResponse(val data: HistoryDataDto? = null)

@Serializable
data class HistoryDataDto(
    val items: List<WrappedVideoDto> = emptyList(),
    val nextCursor: String? = null,
)

/** {itemId, watchId, video:{...}} wrapper used by history / mylist items / watch-later items. */
@Serializable
data class WrappedVideoDto(
    val video: VideoItemDto? = null,
)

// ---- mylists list: data: { totalCount, hasNext, mylists: [...] } ----
@Serializable
data class MylistsResponse(val data: MylistsDataDto? = null)

@Serializable
data class MylistsDataDto(
    val totalCount: Int? = null,
    val hasNext: Boolean? = null,
    val mylists: List<MylistDto> = emptyList(),
)

@Serializable
data class MylistDto(
    @Serializable(with = FlexStringSerializer::class) val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val isPublic: Boolean? = null,
    val itemsCount: Int? = null,
    val sampleItems: List<WrappedVideoDto> = emptyList(),
)

fun MylistDto.toModel(): Mylist? {
    val mid = id?.takeIf { it.isNotBlank() } ?: return null
    return Mylist(
        id = mid,
        name = name.orEmpty(),
        description = description.orEmpty(),
        itemsCount = itemsCount ?: 0,
        isPublic = isPublic ?: false,
        thumbnailUrl = sampleItems.firstNotNullOfOrNull { it.video?.thumbnail.best() },
    )
}

// ---- mylist items: data: { mylist: { items:[{itemId,watchId,video}], totalItemCount, hasNext } } ----
@Serializable
data class MylistItemsResponse(val data: MylistItemsDataDto? = null)

@Serializable
data class MylistItemsDataDto(val mylist: MylistDetailDto? = null)

@Serializable
data class MylistDetailDto(
    val items: List<WrappedVideoDto> = emptyList(),
    val totalItemCount: Int? = null,
    val hasNext: Boolean? = null,
)

// ---- watch later: data: { watchLater: { items, totalCount, hasNext } } ----
@Serializable
data class WatchLaterResponse(val data: WatchLaterDataDto? = null)

@Serializable
data class WatchLaterDataDto(val watchLater: WatchLaterDto? = null)

@Serializable
data class WatchLaterDto(
    val items: List<WrappedVideoDto> = emptyList(),
    val totalCount: Int? = null,
    val hasNext: Boolean? = null,
)
