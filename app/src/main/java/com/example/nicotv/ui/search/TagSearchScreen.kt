package com.example.nicotv.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.SearchQuery
import com.example.nicotv.data.model.SearchSort
import com.example.nicotv.data.repo.VideoRepository
import com.example.nicotv.ui.components.Chip
import com.example.nicotv.ui.components.PagedVideoContent
import com.example.nicotv.ui.components.PagedVideos
import com.example.nicotv.ui.components.formatCount

/** Exact-tag search results. Not part of the keyword search history. */
class TagSearchViewModel(private val repo: VideoRepository, val tag: String) : ViewModel() {
    var sort by mutableStateOf(SearchSort.Relevance); private set
    var totalCount by mutableStateOf<Int?>(null); private set

    val paged = PagedVideos(viewModelScope) { page, _ ->
        repo.search(SearchQuery.Tag(tag), sort, page).also { if (page == 1) totalCount = it.totalCount }
    }

    init { paged.refresh() }

    fun changeSort(s: SearchSort) {
        if (s == sort) return
        sort = s
        paged.refresh()
    }

    override fun onCleared() { paged.cancel() }
}

@Composable
fun TagSearchScreen(tag: String, onVideoClick: (String) -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val vm: TagSearchViewModel = viewModel(key = "tag/$tag") { TagSearchViewModel(container.videoRepository, tag) }
    val paged = vm.paged
    val firstChip = remember { FocusRequester() }
    // Videos already present on entry means we came back from Detail: let the grid take focus again.
    val entryHadVideos = remember { paged.items.isNotEmpty() }
    var sortTouched by remember { mutableStateOf(false) }

    // No videos (or load failure with nothing shown): the first sort chip takes initial focus.
    val empty = paged.loadedOnce && paged.items.isEmpty() && paged.error == null
    LaunchedEffect(empty) { if (empty) runCatching { firstChip.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "タグ: ${vm.tag}",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            vm.totalCount?.let {
                Text("動画 ${formatCount(it.toLong())}本", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SearchSort.entries.forEachIndexed { i, s ->
                Chip(
                    s.label,
                    selected = s == vm.sort,
                    onClick = { sortTouched = true; vm.changeSort(s) },
                    modifier = if (i == 0) Modifier.focusRequester(firstChip) else Modifier,
                )
            }
        }
        PagedVideoContent(
            paged = paged,
            onVideoClick = { onVideoClick(it.id) },
            emptyText = "タグ「${vm.tag}」の動画は見つかりませんでした",
            // After a sort change the focus stays on the chips.
            autoFocus = entryHadVideos || !sortTouched,
        )
    }
}
