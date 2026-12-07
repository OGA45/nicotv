package com.example.nicotv.ui.live.list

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.example.nicotv.data.live.LiveProgramSummary
import com.example.nicotv.ui.components.ErrorBox
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.MessageBox

/**
 * Grid of [ProgramCard]s (same layout as VideoGrid). With [autoFocus] it focuses [initialIndex] once items exist, so
 * Back from the player lands on the card that was selected. [onFocusedIndex] reports focus; [onEndReached] fires when
 * focus gets within two rows of the end.
 */
@Composable
fun ProgramGrid(
    items: List<LiveProgramSummary>,
    initialIndex: Int,
    onProgramClick: (LiveProgramSummary) -> Unit,
    onFocusedIndex: (Int) -> Unit,
    onEndReached: () -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = 4,
    autoFocus: Boolean = true,
    footer: (@Composable () -> Unit)? = null,
) {
    val state = rememberLazyGridState()
    val focusIdx = remember { initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)) }
    val requester = remember { FocusRequester() }
    var done by remember { mutableStateOf(!autoFocus) }
    // Elapsed times are computed against the moment the list was shown; they are not refreshed by a timer.
    val nowMs = remember(items.size) { System.currentTimeMillis() }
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
        itemsIndexed(items, key = { _, p -> p.id }) { i, p ->
            ProgramCard(
                program = p,
                nowMs = nowMs,
                onClick = { onProgramClick(p) },
                modifier = if (i == focusIdx) Modifier.focusRequester(requester) else Modifier,
                onFocused = {
                    onFocusedIndex(i)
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

/** Screen body for a [PagedPrograms]: loading / error + retry / empty / grid. */
@Composable
fun PagedProgramContent(
    paged: PagedPrograms,
    onProgramClick: (LiveProgramSummary) -> Unit,
    emptyText: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val items = paged.items
    when {
        items.isEmpty() && paged.error != null -> ErrorBox(paged.error!!, paged::retry, modifier, requestFocus = autoFocus)
        items.isEmpty() && !paged.loadedOnce -> LoadingBox(modifier)
        items.isEmpty() -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(emptyText) }
        else -> ProgramGrid(
            items = items,
            initialIndex = paged.lastFocusIndex,
            onProgramClick = onProgramClick,
            onFocusedIndex = { paged.lastFocusIndex = it },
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
