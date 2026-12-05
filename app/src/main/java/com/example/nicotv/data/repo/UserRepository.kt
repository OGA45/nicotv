package com.example.nicotv.data.repo

import com.example.nicotv.data.model.Mylist
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.UserProfile
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.dto.WrappedVideoDto
import com.example.nicotv.data.remote.dto.toModel
import com.example.nicotv.data.remote.dto.toProfile
import com.example.nicotv.data.remote.dto.toSummary
import kotlinx.serialization.SerializationException

/**
 * Login-required data. Every method throws NicoException.Unauthorized when not logged in / session expired
 * (UI: show "ログインしてください" and link to LoginScreen). See NicoEndpoints for the sources of these shapes.
 */
class UserRepository(
    private val api: NicoApi,
    private val onUnauthorized: () -> Unit = {},
) {
    private suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: NicoException.Unauthorized) {
        onUnauthorized()
        throw e
    }


    suspend fun me(): UserProfile = guard {
        api.me().data?.toProfile() ?: throw NicoException.Parse(SerializationException("users/me: no user"))
    }

    /** Cursor paged: pass the previous page's [Page.nextCursor] to get the next page (null for the first). */
    suspend fun watchHistory(cursor: String? = null, limit: Int = 50): Page<VideoSummary> = guard {
        val d = api.watchHistory(limit, cursor).data
        val next = d?.nextCursor?.takeIf { it.isNotEmpty() }
        Page(
            items = d?.items.orEmpty().toSummaries(),
            hasNext = next != null,
            nextCursor = next,
        )
    }

    suspend fun mylists(): List<Mylist> = guard {
        api.mylists(sampleItemCount = 1).data?.mylists.orEmpty().mapNotNull { it.toModel() }
    }

    suspend fun mylistItems(mylistId: String, page: Int = 1, pageSize: Int = 100): Page<VideoSummary> = guard {
        val m = api.mylistItems(mylistId, page, pageSize).data?.mylist
        Page(
            items = m?.items.orEmpty().toSummaries(),
            hasNext = m?.hasNext ?: false,
            totalCount = m?.totalItemCount,
        )
    }

    suspend fun watchLater(page: Int = 1, pageSize: Int = 100): Page<VideoSummary> = guard {
        val w = api.watchLater(page, pageSize).data?.watchLater
        Page(
            items = w?.items.orEmpty().toSummaries(),
            hasNext = w?.hasNext ?: false,
            totalCount = w?.totalCount,
        )
    }

    /** Skips deleted/invisible entries that come without an id. */
    private fun List<WrappedVideoDto>.toSummaries(): List<VideoSummary> =
        mapNotNull { it.video?.toSummary() }
}
