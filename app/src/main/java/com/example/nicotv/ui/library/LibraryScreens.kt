package com.example.nicotv.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.Mylist
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.repo.UserRepository
import com.example.nicotv.ui.components.ErrorBox
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.PagedVideoContent
import com.example.nicotv.ui.components.PagedVideos
import com.example.nicotv.ui.components.ScreenTitle
import com.example.nicotv.ui.components.Thumbnail
import kotlinx.coroutines.launch

private class PagedViewModel(fetch: suspend (Int, String?) -> Page<VideoSummary>) : ViewModel() {
    val paged = PagedVideos(viewModelScope, fetch)
    init { paged.refresh() }
}

@Composable
private fun userRepo(): UserRepository =
    (LocalContext.current.applicationContext as NicoTvApp).container.userRepository

/** The ViewModel is only created once logged in (inside [LoginGate]). */
@Composable
private fun PagedLibraryBody(
    key: String,
    emptyText: String,
    onVideoClick: (String) -> Unit,
    fetch: suspend (Int, String?) -> Page<VideoSummary>,
) {
    val vm: PagedViewModel = viewModel(key = key) { PagedViewModel(fetch) }
    PagedVideoContent(vm.paged, onVideoClick = { onVideoClick(it.id) }, emptyText = emptyText)
}

@Composable
fun HistoryScreen(onVideoClick: (String) -> Unit, onLogin: () -> Unit) {
    val repo = userRepo()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("視聴履歴", Modifier.padding(start = 12.dp))
        LoginGate(onLogin) {
            PagedLibraryBody("history", "視聴履歴はありません", onVideoClick) { _, cursor -> repo.watchHistory(cursor) }
        }
    }
}

@Composable
fun WatchLaterScreen(onVideoClick: (String) -> Unit, onLogin: () -> Unit) {
    val repo = userRepo()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("あとで見る", Modifier.padding(start = 12.dp))
        LoginGate(onLogin) {
            PagedLibraryBody("watchLater", "あとで見るに動画はありません", onVideoClick) { page, _ -> repo.watchLater(page) }
        }
    }
}

@Composable
fun MylistItemsScreen(mylistId: String, onVideoClick: (String) -> Unit) {
    val repo = userRepo()
    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        ScreenTitle("マイリスト", Modifier.padding(start = 12.dp))
        PagedLibraryBody("mylist/$mylistId", "このマイリストは空です", onVideoClick) { page, _ ->
            repo.mylistItems(mylistId, page)
        }
    }
}

// ---- mylist index ----

private class MylistsViewModel(private val repo: UserRepository) : ViewModel() {
    var lists by mutableStateOf<List<Mylist>?>(null); private set
    var error by mutableStateOf<String?>(null); private set

    init { load() }

    fun load() {
        error = null
        viewModelScope.launch {
            try {
                lists = repo.mylists()
            } catch (e: NicoException) {
                error = e.message
            }
        }
    }
}

@Composable
fun MylistsScreen(onMylistClick: (String) -> Unit, onLogin: () -> Unit) {
    val repo = userRepo()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("マイリスト", Modifier.padding(start = 12.dp))
        LoginGate(onLogin) {
            val vm: MylistsViewModel = viewModel { MylistsViewModel(repo) }
            val lists = vm.lists
            when {
                vm.error != null && lists == null -> ErrorBox(vm.error!!, vm::load)
                lists == null -> LoadingBox()
                lists.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("マイリストはありません") }
                else -> MylistGrid(lists, onMylistClick)
            }
        }
    }
}

@Composable
private fun MylistGrid(lists: List<Mylist>, onClick: (String) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        state = rememberLazyGridState(),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(lists.size, key = { lists[it].id }) { i ->
            val m = lists[i]
            val cs = MaterialTheme.colorScheme
            Card(
                onClick = { onClick(m.id) },
                modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                shape = CardDefaults.shape(RoundedCornerShape(8.dp)),
                colors = CardDefaults.colors(containerColor = cs.surface, focusedContainerColor = cs.surfaceVariant),
                border = CardDefaults.border(focusedBorder = Border(BorderStroke(3.dp, cs.primary), shape = RoundedCornerShape(8.dp))),
                scale = CardDefaults.scale(focusedScale = 1.05f),
            ) {
                Thumbnail(m.thumbnailUrl, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                Column(Modifier.padding(8.dp)) {
                    Text(m.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${m.itemsCount}件" + if (m.isPublic) "" else "  非公開",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
