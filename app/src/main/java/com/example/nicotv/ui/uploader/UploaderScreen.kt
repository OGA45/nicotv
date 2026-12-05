package com.example.nicotv.ui.uploader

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
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.model.Page
import com.example.nicotv.data.model.UploaderProfile
import com.example.nicotv.data.model.UploaderSort
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.repo.UploaderRepository
import com.example.nicotv.ui.components.Avatar
import com.example.nicotv.ui.components.Chip
import com.example.nicotv.ui.components.ErrorBox
import com.example.nicotv.ui.components.PagedVideoContent
import com.example.nicotv.ui.components.PagedVideos
import com.example.nicotv.ui.components.formatCount
import kotlinx.coroutines.launch

class UploaderViewModel(
    private val repo: UploaderRepository,
    private val type: OwnerType,
    private val id: String,
) : ViewModel() {
    var profile by mutableStateOf<UploaderProfile?>(null); private set
    var videoCount by mutableStateOf<Int?>(null); private set
    var sort by mutableStateOf(UploaderSort.Newest); private set

    /** Set when the profile of a user could not be loaded (then the whole page offers a retry). */
    var profileError by mutableStateOf<String?>(null); private set

    val paged = PagedVideos(viewModelScope) { page, _ -> fetch(page) }

    init { start() }

    private suspend fun fetch(page: Int): Page<VideoSummary> = when (type) {
        OwnerType.User -> repo.userVideos(id, sort, page).also { if (page == 1) videoCount = it.totalCount }
        OwnerType.Channel -> {
            val r = repo.channelVideos(id, sort, page)
            r.profile?.let { profile = it; videoCount = it.videoCount }
            r.page
        }
    }

    /** Requests run one after another: user profile first, then the first page of videos. */
    fun start() {
        profileError = null
        if (type == OwnerType.Channel) {
            paged.refresh()
            return
        }
        viewModelScope.launch {
            try {
                profile = repo.userProfile(id)
                paged.refresh()
            } catch (e: NicoException) {
                profileError = e.message ?: "読み込みに失敗しました"
            }
        }
    }

    fun changeSort(s: UploaderSort) {
        if (s == sort) return
        sort = s
        paged.refresh()
    }

    override fun onCleared() { paged.cancel() }
}

@Composable
fun UploaderScreen(type: OwnerType, id: String, onVideoClick: (String) -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val vm: UploaderViewModel = viewModel(key = "uploader/${type.routeKey}/$id") {
        UploaderViewModel(container.uploaderRepository, type, id)
    }
    val paged = vm.paged
    val firstChip = remember { FocusRequester() }
    // Videos already present on entry means we came back from Detail: let the grid take focus again.
    val entryHadVideos = remember { paged.items.isNotEmpty() }
    var sortTouched by remember { mutableStateOf(false) }

    // No videos: the first sort chip takes initial focus.
    val empty = paged.loadedOnce && paged.items.isEmpty() && paged.error == null
    LaunchedEffect(empty) { if (empty) runCatching { firstChip.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        if (vm.profileError != null) {
            ErrorBox(vm.profileError!!, vm::start)
            return@Column
        }
        Header(vm, firstChip, onSort = { sortTouched = true; vm.changeSort(it) })
        PagedVideoContent(
            paged = paged,
            onVideoClick = { onVideoClick(it.id) },
            emptyText = "公開されている動画がありません",
            // After a sort change the focus stays on the chips.
            autoFocus = entryHadVideos || !sortTouched,
        )
    }
}

@Composable
private fun Header(vm: UploaderViewModel, firstChip: FocusRequester, onSort: (UploaderSort) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val p = vm.profile
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Avatar(p?.iconUrl, 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                p?.name ?: if (p == null && vm.paged.loadedOnce) "投稿者" else "",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val stats = buildList {
                if (p?.type == OwnerType.Channel) add("チャンネル")
                p?.followerCount?.let { add("フォロワー ${formatCount(it)}") }
                vm.videoCount?.let { add("動画 ${formatCount(it.toLong())}本") }
            }
            if (stats.isNotEmpty()) {
                Text(stats.joinToString("  "), fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1)
            }
            if (!p?.description.isNullOrBlank()) {
                Text(p!!.description, fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UploaderSort.entries.forEachIndexed { i, s ->
                Chip(
                    s.label,
                    selected = s == vm.sort,
                    onClick = { onSort(s) },
                    modifier = if (i == 0) Modifier.focusRequester(firstChip) else Modifier,
                )
            }
        }
    }
}
