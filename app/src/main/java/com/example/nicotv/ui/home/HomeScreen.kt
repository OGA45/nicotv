package com.example.nicotv.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.ui.components.VideoCard

private val CardWidth = 220.dp

@Composable
fun HomeScreen(onVideoClick: (String) -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val vm: HomeViewModel = viewModel { HomeViewModel(container.videoRepository) }
    val rows = vm.rows

    // Last focused card, survives leaving to the player and coming back.
    var lastRow by rememberSaveable { mutableIntStateOf(0) }
    var lastCol by rememberSaveable { mutableIntStateOf(0) }
    val targetRow = remember { if (rows.getOrNull(lastRow)?.status is RowStatus.Loaded) lastRow else 0 }
    val targetCol = remember { if (targetRow == lastRow) lastCol else 0 }

    val columnState = rememberLazyListState()
    val targetStatus = rows[targetRow].status
    val targetReady = targetStatus is RowStatus.Loaded || targetStatus is RowStatus.Error
    var scrolled by remember { mutableStateOf(false) }
    var focusConsumed by remember { mutableStateOf(false) }
    LaunchedEffect(targetReady) {
        if (targetReady && !scrolled) {
            columnState.scrollToItem(targetRow)
            scrolled = true
        }
    }

    LazyColumn(
        state = columnState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        itemsIndexed(rows, key = { i, _ -> i }) { rowIndex, row ->
            val isTarget = rowIndex == targetRow
            HomeRowView(
                row = row,
                restoreCol = if (isTarget) targetCol else -1,
                restoreFocus = isTarget && scrolled && !focusConsumed,
                onFocusRestored = { focusConsumed = true },
                onCardFocused = { c -> lastRow = rowIndex; lastCol = c },
                onVideoClick = onVideoClick,
                onRetry = { vm.retry(rowIndex) },
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun HomeRowView(
    row: HomeRow,
    restoreCol: Int,
    restoreFocus: Boolean,
    onFocusRestored: () -> Unit,
    onCardFocused: (Int) -> Unit,
    onVideoClick: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val rowState = rememberLazyListState()
    val requester = remember { FocusRequester() }
    val status = row.status
    val restoreCol = if (status is RowStatus.Loaded && restoreCol >= 0) {
        restoreCol.coerceAtMost(status.items.lastIndex.coerceAtLeast(0))
    } else {
        restoreCol
    }

    LaunchedEffect(restoreFocus, status is RowStatus.Loaded || status is RowStatus.Error) {
        if (restoreFocus && (status is RowStatus.Loaded || status is RowStatus.Error)) {
            if (status is RowStatus.Loaded && restoreCol > 0) {
                rowState.scrollToItem(restoreCol.coerceAtMost(status.items.lastIndex.coerceAtLeast(0)))
                withFrameNanos { }
            }
            runCatching { requester.requestFocus() }
            onFocusRestored()
        }
    }

    Column {
        Text(
            row.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
        )
        when (status) {
            is RowStatus.Loaded -> {
                val first = remember { FocusRequester() }
                LazyRow(
                    state = rowState,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.focusRestorer { first },
                ) {
                    itemsIndexed(status.items, key = { _, v -> v.id }) { c, v ->
                        var mod: Modifier = Modifier
                        if (c == 0) mod = mod.focusRequester(first)
                        if (restoreCol >= 0 && c == restoreCol) mod = mod.focusRequester(requester)
                        VideoCard(
                            video = v,
                            onClick = { onVideoClick(v.id) },
                            modifier = mod.width(CardWidth),
                            onFocused = { onCardFocused(c) },
                        )
                    }
                }
            }
            is RowStatus.Error -> Row2Message(status.message) {
                Button(onClick = onRetry, modifier = Modifier.focusRequester(requester)) { Text("再試行") }
            }
            else -> Box(Modifier.fillMaxWidth().height(120.dp).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
                Text("読み込み中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Row2Message(message: String, action: @Composable () -> Unit) {
    Column(Modifier.padding(start = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, color = MaterialTheme.colorScheme.error)
        action()
    }
}
