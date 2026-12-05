package com.example.nicotv.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.SearchSort
import com.example.nicotv.ui.components.Chip
import com.example.nicotv.ui.components.PagedVideoContent

@Composable
fun SearchScreen(onVideoClick: (String) -> Unit) {
    val ctx = LocalContext.current
    val container = (ctx.applicationContext as NicoTvApp).container
    val vm: SearchViewModel = viewModel { SearchViewModel(container.videoRepository, SearchHistory(ctx)) }
    val boxRequester = remember { FocusRequester() }
    // Results already present on entry means we came back from Detail: let the grid take focus again.
    val gridAutoFocus = remember { vm.results?.items?.isNotEmpty() == true }
    LaunchedEffect(Unit) { if (vm.results == null) runCatching { boxRequester.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        SearchBox(
            value = vm.input,
            onValueChange = { vm.input = it },
            onSearch = { vm.submit() },
            modifier = Modifier.padding(horizontal = 12.dp).focusRequester(boxRequester),
        )
        val results = vm.results
        if (results == null) {
            HistoryList(vm)
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                items(SearchSort.entries.toList(), key = { it.name }) { s ->
                    Chip(s.label, selected = s == vm.sort, onClick = { vm.changeSort(s) })
                }
            }
            PagedVideoContent(
                paged = results,
                onVideoClick = { onVideoClick(it.id) },
                emptyText = "「${vm.input}」に一致する動画は見つかりませんでした",
                autoFocus = gridAutoFocus,
            )
        }
    }
}

@Composable
private fun HistoryList(vm: SearchViewModel) {
    if (vm.history.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("キーワードを入力して検索", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(top = 16.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "title") { Text("検索履歴", style = MaterialTheme.typography.titleMedium) }
        items(vm.history, key = { it }) { kw ->
            Chip(kw, selected = false, onClick = { vm.submit(kw) })
        }
        item(key = "clear") {
            Button(onClick = vm::clearHistory) { Text("履歴を消去") }
        }
    }
}

/** tv-material has no TextField: a focusable Surface wraps a BasicTextField; D-pad center focuses it and opens the IME. */
@Composable
private fun SearchBox(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val inner = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Surface(
        onClick = {
            inner.requestFocus()
            keyboard?.show()
        },
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = cs.surface,
            focusedContainerColor = cs.surfaceVariant,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, cs.primary))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, contentDescription = null)
            Box(Modifier.padding(start = 12.dp).fillMaxWidth()) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(color = cs.onSurface, fontSize = 18.sp),
                    cursorBrush = SolidColor(cs.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        onSearch()
                    }),
                    modifier = Modifier.fillMaxWidth().focusRequester(inner),
                )
                if (value.isEmpty()) {
                    Text("動画を検索（決定ボタンで入力）", color = cs.onSurfaceVariant, fontSize = 18.sp)
                }
            }
        }
    }
}
