package com.example.nicotv.ui.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nicotv.data.model.SearchQuery
import com.example.nicotv.data.model.SearchSort
import com.example.nicotv.data.repo.VideoRepository
import com.example.nicotv.ui.components.PagedVideos

class SearchViewModel(private val repo: VideoRepository, private val store: SearchHistory) : ViewModel() {
    var input by mutableStateOf("")
    var sort by mutableStateOf(SearchSort.Relevance); private set
    var results by mutableStateOf<PagedVideos?>(null); private set
    var history by mutableStateOf(store.load()); private set
    private var activeQuery = ""

    fun submit(keyword: String = input) {
        val q = keyword.trim()
        if (q.isEmpty()) return
        input = q
        activeQuery = q
        history = store.add(q)
        start()
    }

    fun changeSort(s: SearchSort) {
        if (s == sort) return
        sort = s
        if (results != null) start()
    }

    fun clearHistory() {
        store.clear()
        history = emptyList()
    }

    private fun start() {
        results?.cancel()
        val q = activeQuery
        val s = sort
        results = PagedVideos(viewModelScope) { page, _ -> repo.search(SearchQuery.Keyword(q), s, page) }.also { it.refresh() }
    }

    override fun onCleared() { results?.cancel() }
}
