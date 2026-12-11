package com.example.nicotv.ui.nav

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.Icon
import androidx.tv.material3.NavigationDrawer
import androidx.tv.material3.NavigationDrawerItem
import androidx.tv.material3.NavigationDrawerScope
import androidx.tv.material3.Text
import androidx.tv.material3.rememberDrawerState
import androidx.navigation.NavController
import com.example.nicotv.NicoTvApp
import com.example.nicotv.ui.components.Avatar

private data class Section(val route: String, val label: String, val icon: ImageVector)

private val sections = listOf(
    Section(Routes.HOME, "ホーム", Icons.Default.Home),
    Section(Routes.SEARCH, "検索", Icons.Default.Search),
    Section(Routes.LIVE_HOME, "ニコ生", Icons.Default.LiveTv),
    Section(Routes.HISTORY, "視聴履歴", Icons.Default.History),
    Section(Routes.MYLISTS, "マイリスト", Icons.Default.Bookmarks),
    Section(Routes.WATCH_LATER, "あとで見る", Icons.Default.Schedule),
    Section(Routes.SETTINGS, "設定", Icons.Default.Settings),
)

/**
 * Left drawer around a main section, with the current account on top (opens 「アカウント」). Back: content
 * focused -> focus the drawer; drawer focused -> go home, or finish the activity when already on home.
 */
@Composable
fun MainScaffold(selected: String, nav: NavController, content: @Composable () -> Unit) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val selectedRequester = remember { FocusRequester() }
    val activity = LocalContext.current as? Activity

    BackHandler {
        if (drawerState.currentValue == DrawerValue.Open) {
            if (selected != Routes.HOME) navigateToSection(nav, Routes.HOME) else activity?.finish()
        } else {
            runCatching { selectedRequester.requestFocus() }
        }
    }

    NavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            Column(
                Modifier.fillMaxHeight().padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                AccountItem(
                    selected = selected == Routes.ACCOUNTS,
                    onClick = { if (selected != Routes.ACCOUNTS) navigateToSection(nav, Routes.ACCOUNTS) },
                    modifier = if (selected == Routes.ACCOUNTS) Modifier.focusRequester(selectedRequester) else Modifier,
                )
                sections.forEach { s ->
                    NavigationDrawerItem(
                        selected = s.route == selected,
                        onClick = { if (s.route != selected) navigateToSection(nav, s.route) },
                        leadingContent = { Icon(s.icon, contentDescription = null) },
                        modifier = if (s.route == selected) Modifier.focusRequester(selectedRequester) else Modifier,
                    ) { Text(s.label) }
                }
            }
        },
    ) {
        Box(Modifier.padding(start = 12.dp, end = 24.dp, top = 20.dp)) { content() }
    }
}

/** The current account at the top of the drawer (avatar + name, or 「ログイン」 when logged out); opens 「アカウント」. */
@Composable
private fun NavigationDrawerScope.AccountItem(selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val accounts by container.authRepository.accounts.collectAsState()
    val active = accounts?.active
    NavigationDrawerItem(
        selected = selected,
        onClick = onClick,
        leadingContent = {
            if (active?.iconUrl != null) {
                Avatar(active.iconUrl, size = 24.dp)
            } else {
                Icon(if (active != null) Icons.Default.AccountCircle else Icons.Default.Person, contentDescription = null)
            }
        },
        modifier = modifier,
    ) {
        Text(active?.let { it.nickname.ifEmpty { "確認中…" } } ?: "ログイン", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun navigateToSection(nav: NavController, route: String) {
    nav.navigate(route) {
        popUpTo(Routes.HOME)
        launchSingleTop = true
    }
}
