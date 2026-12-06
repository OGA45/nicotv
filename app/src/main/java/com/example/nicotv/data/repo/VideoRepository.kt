package com.example.nicotv.data.repo

import com.example.nicotv.data.auth.AuthRepository
import com.example.nicotv.data.model.Comment
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.RankingTerm
import com.example.nicotv.data.model.SearchQuery
import com.example.nicotv.data.model.SearchSort
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.model.WatchData
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.dto.toSummary
import com.example.nicotv.data.remote.dto.toWatchData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/**
 * Public video access. All methods are `suspend`, main-safe, and throw only [NicoException]
 * (CancellationException aside). Use `e.message` for a Japanese UI string.
 */
class VideoRepository(
    private val api: NicoApi,
    private val auth: AuthRepository,
) {
    /** Ranking for a genre key (see NicoEndpoints.RANKING_GENRES; "all" = overall). */
    suspend fun ranking(genre: String = "all", term: RankingTerm = RankingTerm.Day): List<VideoSummary> =
        api.ranking(genre, term.key).data?.items.orEmpty().mapNotNull { it.toSummary() }

    /** Keyword search, or exact tag search with [SearchQuery.Tag]. */
    suspend fun search(
        query: SearchQuery,
        sort: SearchSort = SearchSort.Relevance,
        page: Int = 1,
        pageSize: Int = 32,
    ): Page<VideoSummary> {
        val d = api.search(query, sort.sortKey, sort.sortOrder, page, pageSize).data
        return Page(
            items = d?.items.orEmpty().mapNotNull { it.toSummary() },
            hasNext = d?.hasNext ?: false,
            totalCount = d?.totalCount,
        )
    }

    /**
     * Watch data via v3 (logged in) or v3_guest. Throws NicoException.VideoUnavailable (with a Japanese message
     * for the reason code) when the video cannot be played.
     */
    suspend fun watch(videoId: String): WatchData {
        val loggedIn = auth.ensureChecked()
        val d = try {
            api.watch(videoId, loggedIn).data
        } catch (e: NicoException.Unauthorized) {
            if (loggedIn) auth.onUnauthorized()
            throw e
        } ?: throw NicoException.Parse(SerializationException("watch: empty data"))
        d.toWatchData(videoId)?.let { return it }
        throw NicoException.VideoUnavailable(d.reasonCode ?: d.okReason ?: "NO_STREAM")
    }

    /**
     * Requests playback rights and returns the master m3u8 URL. Side effect: `domand_bid` lands in the shared
     * cookie jar, which the HLS key request needs (use the shared OkHttpClient for Media3).
     * [videoQualityId] defaults to [WatchData.defaultVideoQualityId] (highest available); the audio is the best
     * available audio track.
     */
    suspend fun createHlsUrl(watch: WatchData, videoQualityId: String? = null): String {
        val videoId = videoQualityId ?: watch.defaultVideoQualityId
            ?: throw NicoException.VideoUnavailable("NO_STREAM")
        val audioId = watch.audioQualities.lastOrNull { it.isAvailable }?.id
            ?: throw NicoException.VideoUnavailable("NO_STREAM")
        return api.accessRightsHls(
            videoId = watch.videoId,
            watchTrackId = watch.watchTrackId,
            accessRightKey = watch.accessRightKey,
            outputs = listOf(listOf(videoId, audioId)),
        )
    }

    /**
     * Comments for the video's main + owner threads (the "easy comment" fork is dropped), sorted by vposMs.
     * The thread key in [watch] expires, so call watch() fresh before comments() when reopening a video.
     * Returns an empty list when the video has no comment server info.
     */
    suspend fun comments(watch: WatchData): List<Comment> {
        val server = watch.commentServer
        val key = watch.commentThreadKey
        val params = watch.commentParams
        if (server.isNullOrBlank() || key.isNullOrBlank() || params == null) return emptyList()
        val threads = api.comments(server, key, params).data?.threads.orEmpty()
        return withContext(Dispatchers.Default) {
            threads.asSequence()
            .filter { it.fork != "easy" }
            .flatMap { t ->
                val fork = t.fork ?: "main"
                t.comments.asSequence().mapNotNull { c ->
                    val body = c.body ?: return@mapNotNull null
                    Comment(
                        no = c.no ?: 0,
                        vposMs = c.vposMs ?: return@mapNotNull null,
                        body = body,
                        commands = c.commands,
                        score = c.score ?: 0,
                        nicoruCount = c.nicoruCount ?: 0,
                        fork = fork,
                    )
                }
            }
            .sortedBy { it.vposMs }
            .toList()
        }
    }
}
