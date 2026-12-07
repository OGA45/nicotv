package com.example.nicotv.ui.live.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nicotv.data.auth.AuthRepository
import com.example.nicotv.data.live.LiveCategory
import com.example.nicotv.data.live.LiveProgramRepository
import com.example.nicotv.data.live.LiveSearchKind
import kotlinx.coroutines.launch

enum class LiveTab(val label: String, val needsLogin: Boolean) {
    Follow("フォロー中", true),
    Popular("人気", false),
    Category("カテゴリ", false),
    Search("検索", false),
    Timeshift("タイムシフト", true),
}

/**
 * State of the ニコ生 home. Only the selected tab loads, and only when it is shown ([ensureLoaded]): no prefetching,
 * no timers. Loaded tabs are kept, so switching back is free until they are older than [PagedPrograms.STALE_MS].
 */
class LiveHomeViewModel(
    private val repo: LiveProgramRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    /** Null until the login state is known (a stored session is verified first, so the default tab is right). */
    var tab by mutableStateOf<LiveTab?>(null); private set
    var category by mutableStateOf(LiveCategory.General); private set
    var searchInput by mutableStateOf("")
    var searchKind by mutableStateOf(LiveSearchKind.OnAir); private set

    private val follow = PagedPrograms(viewModelScope) { repo.followed(it) }
    private val popular = PagedPrograms(viewModelScope) { repo.popular() }
    private val timeshift = PagedPrograms(viewModelScope) { repo.timeshiftReservations() }
    // Snapshot state: the screen must recompose when a new list replaces the old one (a plain var left the
    // search tab on its idle text after the search had run).
    private var categoryPaged by mutableStateOf(newCategoryPaged(category))
    private var searchPaged by mutableStateOf<PagedPrograms?>(null)
    var activeKeyword by mutableStateOf(""); private set

    init {
        viewModelScope.launch {
            // フォロー中 is the default only when logged in.
            tab = if (auth.ensureChecked()) LiveTab.Follow else LiveTab.Popular
        }
    }

    val isLoggedIn: Boolean get() = auth.isLoggedIn

    fun select(t: LiveTab) {
        if (t == tab) return
        // One request stream at a time: stop what the tab we leave may still be loading.
        pagedFor(tab)?.cancel()
        tab = t
    }

    private fun newCategoryPaged(c: LiveCategory) = PagedPrograms(viewModelScope) { repo.category(c, it) }

    fun selectCategory(c: LiveCategory) {
        if (c == category) return
        categoryPaged.cancel()
        category = c
        categoryPaged = newCategoryPaged(c)
    }

    fun selectSearchKind(k: LiveSearchKind) {
        if (k == searchKind) return
        searchKind = k
        if (searchPaged != null) startSearch()
    }

    fun submitSearch() {
        val q = searchInput.trim()
        if (q.isEmpty()) return
        searchInput = q
        activeKeyword = q
        startSearch()
    }

    private fun startSearch() {
        searchPaged?.cancel()
        val q = activeKeyword
        val k = searchKind
        searchPaged = PagedPrograms(viewModelScope) { repo.search(q, k, it) }.also { it.refreshIfNeeded() }
    }

    /** The list a tab shows now; null for the search tab before the first search. */
    fun pagedFor(t: LiveTab?): PagedPrograms? = when (t) {
        LiveTab.Follow -> follow
        LiveTab.Popular -> popular
        LiveTab.Category -> categoryPaged
        LiveTab.Search -> searchPaged
        LiveTab.Timeshift -> timeshift
        null -> null
    }

    /** Called when a tab's content is shown (logged-in tabs: only after the login gate let it through). */
    fun ensureLoaded(t: LiveTab) {
        if (t.needsLogin && !auth.isLoggedIn) return
        pagedFor(t)?.refreshIfNeeded()
    }

    override fun onCleared() {
        listOfNotNull(follow, popular, timeshift, categoryPaged, searchPaged).forEach { it.cancel() }
    }
}
