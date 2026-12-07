package com.example.nicotv.ui.live.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.live.LiveCategory
import com.example.nicotv.data.live.LiveSearchKind
import com.example.nicotv.ui.components.Chip
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.SearchBox
import com.example.nicotv.ui.library.LoginGate

/**
 * ニコニコ生放送 home: tab chips (フォロー中 / 人気 / カテゴリ / 検索 / タイムシフト) over a program grid. Choosing a
 * program opens the player route (`onProgramClick(lv…)`).
 */
@Composable
fun LiveHomeScreen(onProgramClick: (String) -> Unit, onLogin: () -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val vm: LiveHomeViewModel = viewModel { LiveHomeViewModel(container.liveProgramRepository, container.authRepository) }
    val tab = vm.tab
    if (tab == null) {
        LoadingBox()
        return
    }
    // On entry (and when coming back from the player) the grid takes focus once it has items: the card that was
    // focused last, or the first one. Once the user moved around the chips / search box, a finished load must not
    // steal focus from them.
    var interacted by remember { mutableStateOf(false) }
    val autoFocus = !interacted

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            items(LiveTab.entries.toList(), key = { it.name }) { t ->
                Chip(t.label, selected = t == tab, onClick = { interacted = true; vm.select(t) })
            }
        }
        when (tab) {
            LiveTab.Follow -> LoginTab(vm, tab, onLogin, onProgramClick, autoFocus, "フォロー中のユーザー・チャンネルの放送中の番組はありません")
            LiveTab.Timeshift -> LoginTab(vm, tab, onLogin, onProgramClick, autoFocus, "タイムシフト予約した番組はありません")
            LiveTab.Popular -> TabBody(vm, tab, onProgramClick, autoFocus, "放送中の番組が見つかりませんでした")
            LiveTab.Category -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 4.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    items(LiveCategory.entries.toList(), key = { it.name }) { c ->
                        Chip(c.label, selected = c == vm.category, onClick = { interacted = true; vm.selectCategory(c) })
                    }
                }
                // Re-created per category so the grid starts at the top and the right list is loaded.
                androidx.compose.runtime.key(vm.category) {
                    TabBody(vm, tab, onProgramClick, autoFocus, "このカテゴリで放送中の番組はありません")
                }
            }
            LiveTab.Search -> SearchTab(vm, onProgramClick, autoFocus, onInteract = { interacted = true })
        }
    }
}

@Composable
private fun LoginTab(
    vm: LiveHomeViewModel,
    tab: LiveTab,
    onLogin: () -> Unit,
    onProgramClick: (String) -> Unit,
    autoFocus: Boolean,
    emptyText: String,
) {
    // requestFocus = false: the login button must not pull focus off the tab chips.
    LoginGate(onLogin, requestFocus = false) { TabBody(vm, tab, onProgramClick, autoFocus, emptyText) }
}

/** Loads the tab's list when it is shown (only if missing or stale) and displays it. */
@Composable
private fun TabBody(vm: LiveHomeViewModel, tab: LiveTab, onProgramClick: (String) -> Unit, autoFocus: Boolean, emptyText: String) {
    val paged = vm.pagedFor(tab)
    LaunchedEffect(tab, vm.category) { vm.ensureLoaded(tab) }
    if (paged == null) {
        LoadingBox()
        return
    }
    PagedProgramContent(paged, onProgramClick = { onProgramClick(it.id) }, emptyText = emptyText, autoFocus = autoFocus)
}

@Composable
private fun SearchTab(vm: LiveHomeViewModel, onProgramClick: (String) -> Unit, autoFocus: Boolean, onInteract: () -> Unit) {
    val boxRequester = remember { FocusRequester() }
    // After a submit the first result takes focus once it arrives (none: the box keeps it).
    var focusResults by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(
            value = vm.searchInput,
            onValueChange = { vm.searchInput = it },
            onSearch = {
                onInteract()
                vm.submitSearch()
                focusResults = true
                // Move focus from the text field (keyboard just hidden) to the box itself, so it never ends up
                // on an invisible editing field.
                runCatching { boxRequester.requestFocus() }
            },
            placeholder = "ニコ生を検索（決定ボタンで入力）",
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp).focusRequester(boxRequester),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
        ) {
            LiveSearchKind.entries.forEach { k ->
                Chip(k.label, selected = k == vm.searchKind, onClick = { onInteract(); focusResults = false; vm.selectSearchKind(k) })
            }
        }
        val paged = vm.pagedFor(LiveTab.Search)
        if (paged == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("キーワードを入力して検索", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            PagedProgramContent(
                paged,
                onProgramClick = { onProgramClick(it.id) },
                emptyText = "「${vm.activeKeyword}」に一致する番組は見つかりませんでした",
                autoFocus = autoFocus || focusResults,
            )
        }
    }
}
