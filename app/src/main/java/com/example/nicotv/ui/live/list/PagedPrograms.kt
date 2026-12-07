package com.example.nicotv.ui.live.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.nicotv.data.live.LiveProgramPage
import com.example.nicotv.data.live.LiveProgramRepository
import com.example.nicotv.data.live.LiveProgramSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Observable paged program list (the counterpart of PagedVideos). [fetch] gets the 1-based page. Requests run one at
 * a time; nothing is requested until [refresh] / [loadMore]. Owned by a ViewModel.
 */
class PagedPrograms(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: suspend (page: Int) -> LiveProgramPage,
) {
    var items by mutableStateOf<List<LiveProgramSummary>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var hasNext by mutableStateOf(false); private set
    var loadedOnce by mutableStateOf(false); private set

    /** Focused card index, kept so that Back from the player returns to the same card. */
    var lastFocusIndex = 0

    private var page = 1
    private var job: Job? = null
    private var generation = 0
    private var loadedAtMs = 0L

    fun refresh() {
        job?.cancel()
        items = emptyList(); page = 1; hasNext = false; loadedOnce = false; error = null; lastFocusIndex = 0
        launchLoad()
    }

    /**
     * Loads when nothing was loaded yet (or the first load failed or was cancelled), or when the list is older than
     * [staleMs] (live lists go stale). Does nothing while a request is running.
     */
    fun refreshIfNeeded(staleMs: Long = STALE_MS) {
        if (loading) return
        val stale = loadedOnce && now() - loadedAtMs > staleMs
        if (!loadedOnce || stale) refresh()
    }

    fun loadMore() {
        if (loading || !hasNext || error != null) return
        launchLoad()
    }

    fun retry() {
        if (loading) return
        if (!loadedOnce && items.isEmpty()) refresh() else { error = null; launchLoad() }
    }

    fun cancel() { job?.cancel() }

    private fun launchLoad() {
        val gen = ++generation
        loading = true
        error = null
        job = scope.launch {
            try {
                val p = fetch(page)
                items = (items + p.items).distinctBy { it.id }
                hasNext = p.hasNext && p.items.isNotEmpty()
                page++
                loadedOnce = true
                loadedAtMs = now()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? java.io.IOException)?.message ?: LiveProgramRepository.LOAD_FAILED
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    companion object {
        /** A tab selected again after this long is reloaded (no timer, no auto refresh). */
        const val STALE_MS = 5 * 60 * 1000L
    }
}
