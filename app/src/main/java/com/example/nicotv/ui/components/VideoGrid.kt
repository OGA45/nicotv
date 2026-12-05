package com.example.nicotv.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.example.nicotv.data.model.VideoSummary

/**
 * Grid of [VideoCard]s. Restores focus to the last focused card when the screen is re-entered (e.g. after the
 * player) via a saveable index. Calls [onEndReached] when focus gets within two rows of the end.
 */
@Composable
fun VideoGrid(
    items: List<VideoSummary>,
    onVideoClick: (VideoSummary) -> Unit,
    onEndReached: () -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = 4,
    autoFocus: Boolean = true,
    footer: (@Composable () -> Unit)? = null,
) {
    val state = rememberLazyGridState()
    var lastIndex by rememberSaveable { mutableIntStateOf(0) }
    val target = remember { lastIndex }
    val focusIdx = target.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    var done by remember { mutableStateOf(!autoFocus) }
    LaunchedEffect(items.isNotEmpty()) {
        if (!done && items.isNotEmpty()) {
            state.scrollToItem(focusIdx)
            withFrameNanos { }
            runCatching { requester.requestFocus() }
            done = true
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp, start = 12.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(items, key = { _, v -> v.id }) { i, v ->
            VideoCard(
                video = v,
                onClick = { onVideoClick(v) },
                modifier = if (i == focusIdx) Modifier.focusRequester(requester) else Modifier,
                onFocused = {
                    lastIndex = i
                    if (i >= items.size - columns * 2) onEndReached()
                },
            )
        }
        if (footer != null) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { footer() }
            }
        }
    }
}

/** Standard screen body for a [PagedVideos]: loading / error+retry / empty / grid. */
@Composable
fun PagedVideoContent(
    paged: PagedVideos,
    onVideoClick: (VideoSummary) -> Unit,
    emptyText: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val items = paged.items
    when {
        items.isEmpty() && paged.error != null -> ErrorBox(paged.error!!, paged::retry, modifier)
        items.isEmpty() && !paged.loadedOnce -> LoadingBox(modifier)
        items.isEmpty() -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(emptyText) }
        else -> VideoGrid(
            items = items,
            onVideoClick = onVideoClick,
            onEndReached = paged::loadMore,
            modifier = modifier,
            autoFocus = autoFocus,
            footer = when {
                paged.error != null -> {
                    { MessageBox(paged.error!!, "再試行", paged::retry, Modifier.fillMaxWidth(), requestFocus = false) }
                }
                paged.loading -> {
                    { Text("読み込み中…") }
                }
                else -> null
            },
        )
    }
}
