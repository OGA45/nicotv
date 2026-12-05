package com.example.nicotv.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.BorderStroke
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.Owner
import com.example.nicotv.data.model.WatchData
import com.example.nicotv.data.repo.VideoRepository
import com.example.nicotv.data.repo.isNavigable
import com.example.nicotv.ui.components.Avatar
import com.example.nicotv.ui.components.ErrorBox
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.Thumbnail
import com.example.nicotv.ui.components.formatCount
import com.example.nicotv.ui.components.stripHtml
import kotlinx.coroutines.launch

sealed interface DetailState {
    data object Loading : DetailState
    data class Ready(val data: WatchData, val description: String) : DetailState
    data class Unavailable(val message: String) : DetailState
    data class Error(val message: String) : DetailState
}

class DetailViewModel(private val repo: VideoRepository, private val videoId: String) : ViewModel() {
    var state by mutableStateOf<DetailState>(DetailState.Loading); private set

    init { load() }

    fun load() {
        state = DetailState.Loading
        viewModelScope.launch {
            state = try {
                val d = repo.watch(videoId)
                DetailState.Ready(d, stripHtml(d.descriptionHtml))
            } catch (e: NicoException.VideoUnavailable) {
                DetailState.Unavailable(e.message ?: "この動画は再生できません")
            } catch (e: NicoException) {
                DetailState.Error(e.message ?: "読み込みに失敗しました")
            }
        }
    }
}

@Composable
fun DetailScreen(videoId: String, onPlay: () -> Unit, onOpenUploader: (Owner) -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val vm: DetailViewModel = viewModel(key = "detail/$videoId") { DetailViewModel(container.videoRepository, videoId) }
    when (val s = vm.state) {
        DetailState.Loading -> LoadingBox()
        is DetailState.Error -> ErrorBox(s.message, vm::load)
        is DetailState.Unavailable -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(s.message, color = MaterialTheme.colorScheme.error)
        }
        is DetailState.Ready -> DetailContent(s.data, s.description, onPlay, onOpenUploader)
    }
}

@Composable
private fun DetailContent(d: WatchData, description: String, onPlay: () -> Unit, onOpenUploader: (Owner) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Thumbnail(d.thumbnailUrl, Modifier.width(360.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(d.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            d.owner?.let { UploaderButton(it, onClick = { onOpenUploader(it) }) }
            Text(
                "再生 ${formatCount(d.viewCount)}  コメント ${formatCount(d.commentCount)}  マイリスト ${formatCount(d.mylistCount)}  いいね ${formatCount(d.likeCount)}",
                fontSize = 13.sp,
                color = cs.onSurfaceVariant,
            )
            val date = d.registeredAt?.takeIf { it.length >= 10 }?.substring(0, 10)?.replace('-', '/')
            Text("投稿日 ${date ?: ""}  長さ ${com.example.nicotv.data.model.formatDuration(d.durationSec)}", fontSize = 13.sp, color = cs.onSurfaceVariant)
            Button(onClick = onPlay, modifier = Modifier.focusRequester(fr)) {
                Text("再生", fontSize = 20.sp, modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp))
            }
            if (d.tags.isNotEmpty()) {
                Text("タグ: " + d.tags.take(12).joinToString("  "), fontSize = 12.sp, color = cs.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(description, fontSize = 13.sp, maxLines = 8, overflow = TextOverflow.Ellipsis, color = cs.onSurface)
        }
    }
}

/** Avatar + name; opens the uploader page. Not clickable (plain text) when the uploader has no usable id. */
@Composable
private fun UploaderButton(owner: Owner, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (!owner.isNavigable()) {
        if (owner.name.isNotBlank()) Text(owner.name, color = cs.secondary)
        return
    }
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = cs.surface,
            contentColor = cs.secondary,
            focusedContainerColor = cs.surfaceVariant,
            focusedContentColor = cs.onSurface,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, cs.primary))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Row(
            Modifier.padding(start = 6.dp, end = 16.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Avatar(owner.iconUrl, 28.dp)
            Text(owner.name.ifBlank { "投稿者" }, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
