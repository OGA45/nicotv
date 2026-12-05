package com.example.nicotv.data.repo

import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Owner
import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.UploaderProfile
import com.example.nicotv.data.model.UploaderSort
import com.example.nicotv.data.model.UploaderVideos
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.remote.ChannelPageParser
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.NicoEndpoints
import com.example.nicotv.data.remote.dto.toSummary
import com.example.nicotv.data.remote.dto.toUploaderProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/**
 * Uploader pages (user or channel). Guest access works for both. Throws only [NicoException].
 * Users: nvapi JSON. Channels: no guest JSON API exists, so the ch.nicovideo.jp list page is parsed
 * (20 videos per page, see NicoEndpoints.channelVideosUrl).
 */
class UploaderRepository(private val api: NicoApi) {

    suspend fun userProfile(userId: String): UploaderProfile =
        api.userProfile(userId).data?.toUploaderProfile()
            ?: throw NicoException.Parse(SerializationException("users/$userId: no user"))

    /** hasNext is derived from totalCount (the endpoint has no hasNext field). */
    suspend fun userVideos(
        userId: String,
        sort: UploaderSort = UploaderSort.Newest,
        page: Int = 1,
        pageSize: Int = USER_PAGE_SIZE,
    ): Page<VideoSummary> {
        val d = api.userVideos(userId, sort.userSortKey, page, pageSize).data
        val total = d?.totalCount ?: 0
        return Page(
            items = d?.items.orEmpty().mapNotNull { it.essential?.toSummary() },
            hasNext = page * pageSize < total,
            totalCount = total,
        )
    }

    /** One list page of a channel plus the channel header parsed from the same HTML. */
    suspend fun channelVideos(
        channelId: String,
        sort: UploaderSort = UploaderSort.Newest,
        page: Int = 1,
    ): UploaderVideos {
        val html = api.channelVideosHtml(channelId, sort.channelSortKey, page)
        val r = withContext(Dispatchers.Default) { ChannelPageParser.parse(html, channelId) }
        val total = r.profile.videoCount
        return UploaderVideos(
            page = Page(
                items = r.items,
                hasNext = total != null && page * NicoEndpoints.CHANNEL_PAGE_SIZE < total,
                totalCount = total,
            ),
            profile = r.profile,
        )
    }

    companion object {
        const val USER_PAGE_SIZE = 32
    }
}

fun Owner.isNavigable(): Boolean = !id.isNullOrBlank() && (type == OwnerType.Channel || id.all { it.isDigit() })
