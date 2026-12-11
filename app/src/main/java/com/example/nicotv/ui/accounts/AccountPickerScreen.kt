package com.example.nicotv.ui.accounts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.auth.Account
import com.example.nicotv.ui.components.Avatar
import kotlinx.coroutines.launch

/**
 * 起動時の「アカウントの選択画面」 (full screen, no drawer). Shows nothing until the account list is loaded (off the
 * main thread), then either the picker, or, with no account stored, calls [onNoAccounts] to go straight to home.
 * Choosing an account calls [onHome] (after switching, if needed); a row that needs a new login, and
 * 「アカウントを追加」, call [onLogin].
 */
@Composable
fun AccountPickerScreen(onHome: () -> Unit, onLogin: () -> Unit, onNoAccounts: () -> Unit) {
    val auth = (LocalContext.current.applicationContext as NicoTvApp).container.authRepository
    val list by auth.accounts.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { auth.loadAccounts() }

    val l = list ?: return // loading: an empty screen, no spinner (it is quick)
    if (l.accounts.isEmpty()) {
        LaunchedEffect(Unit) { onNoAccounts() }
        return
    }

    val focusIndex = l.accounts.indexOfFirst { it.localId == l.activeId }.coerceAtLeast(0)
    val initial = remember { FocusRequester() }
    val rowState = rememberLazyListState()
    // The row may be wider than the screen: bring the card into composition before focusing it.
    LaunchedEffect(Unit) {
        rowState.scrollToItem(focusIndex)
        runCatching { initial.requestFocus() }
    }

    Column(
        Modifier.fillMaxSize().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "アカウントを選んでください",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Box(Modifier.height(40.dp))
        LazyRow(
            state = rowState,
            modifier = Modifier.fillMaxWidth(),
            // Centred while it fits; scrolls when it does not.
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 48.dp, vertical = 16.dp),
        ) {
            itemsIndexed(l.accounts, key = { _, a -> a.localId }) { i, a ->
                AccountCard(
                    account = a,
                    onClick = {
                        when {
                            busy -> Unit
                            a.needsLogin -> onLogin()
                            a.localId == l.activeId -> onHome()
                            else -> {
                                busy = true
                                scope.launch {
                                    try {
                                        // false only when there is nothing to switch (already active / gone): go home either way.
                                        auth.switchTo(a.localId)
                                        onHome()
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        }
                    },
                    modifier = if (i == focusIndex) Modifier.focusRequester(initial) else Modifier,
                )
            }
            item(key = "add") {
                CardSurface(onClick = { if (!busy) onLogin() }, modifier = Modifier) {
                    Box(
                        Modifier.size(120.dp).clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(64.dp))
                    }
                    Box(Modifier.height(16.dp))
                    Text("アカウントを追加", fontSize = 22.sp, maxLines = 1, textAlign = TextAlign.Center)
                    // Same height as the other cards' second line.
                    Text(" ", fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun AccountCard(account: Account, onClick: () -> Unit, modifier: Modifier) {
    CardSurface(onClick = onClick, modifier = modifier) {
        Avatar(account.iconUrl, size = 120.dp)
        Box(Modifier.height(16.dp))
        Text(
            account.nickname.ifEmpty { "確認中…" },
            fontSize = 22.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (account.needsLogin) {
            Text("再ログインが必要", fontSize = 16.sp, color = Color(0xFFFFB74D))
        } else {
            Text(if (account.isPremium) "プレミアム会員" else "一般会員", fontSize = 16.sp, color = Color(0xFF9A9AA8))
        }
    }
}

/** A focusable card; the focus look matches AccountsScreen's rows (primary border, lighter container, slight zoom). */
@Composable
private fun CardSurface(onClick: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.width(220.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(16.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = cs.surface,
            contentColor = cs.onSurface,
            focusedContainerColor = cs.surfaceVariant,
            focusedContentColor = cs.onSurface,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, cs.primary))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}
