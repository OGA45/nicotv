package com.example.nicotv.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.VideoSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Observable paged list. [fetch] gets (1-based page, cursor of the previous page). Owned by a ViewModel. */
class PagedVideos(
    private val scope: CoroutineScope,
    private val fetch: suspend (page: Int, cursor: String?) -> Page<VideoSummary>,
) {
    var items by mutableStateOf<List<VideoSummary>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var hasNext by mutableStateOf(false); private set
    var loadedOnce by mutableStateOf(false); private set

    private var page = 1
    private var cursor: String? = null
    private var job: Job? = null
    private var generation = 0

    fun refresh() {
        job?.cancel()
        items = emptyList(); page = 1; cursor = null; hasNext = false; loadedOnce = false; error = null
        launchLoad()
    }

    fun loadMore() {
        if (loading || !hasNext || error != null) return
        launchLoad()
    }

    fun retry() {
        if (loading) return
        error = null
        launchLoad()
    }

    fun cancel() { job?.cancel() }

    private fun launchLoad() {
        val gen = ++generation
        loading = true
        job = scope.launch {
            try {
                val p = fetch(page, cursor)
                items = (items + p.items).distinctBy { it.id }
                hasNext = p.hasNext
                cursor = p.nextCursor
                page++
                loadedOnce = true
            } catch (e: NicoException) {
                error = e.message ?: "読み込みに失敗しました"
            } finally {
                if (gen == generation) loading = false
            }
        }
    }
}
