package com.example.nicotv.ui.accounts

import android.webkit.CookieManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.auth.Account
import com.example.nicotv.data.auth.AccountStore
import com.example.nicotv.ui.components.Avatar
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.MessageBox
import com.example.nicotv.ui.components.ScreenTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 「アカウント」: the accounts stored on this TV. Selecting a row switches to it ([onSwitched] then restarts at home),
 * a row that needs a new login opens [onLogin]. Each row has its own 「ログアウト」 (with a confirmation, because
 * getting the account back means logging in again). Initial focus: the active account's row, never a ログアウト.
 */
@Composable
fun AccountsScreen(onLogin: () -> Unit, onSwitched: () -> Unit) {
    val auth = (LocalContext.current.applicationContext as NicoTvApp).container.authRepository
    val list by auth.accounts.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Account?>(null) }
    LaunchedEffect(Unit) { auth.loadAccounts() }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("アカウント")
        val l = list
        when {
            l == null -> LoadingBox()
            l.accounts.isEmpty() -> MessageBox("ログインしていません", "ログイン", onLogin)
            else -> {
                val initial = remember { FocusRequester() }
                val focusId = l.active?.localId ?: l.accounts.first().localId
                // Again after a removal, so focus never stays on a row that is gone.
                LaunchedEffect(l.accounts.map { it.localId }) { runCatching { initial.requestFocus() } }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    l.accounts.forEach { a ->
                        AccountRow(
                            account = a,
                            active = a.localId == l.activeId,
                            onClick = {
                                when {
                                    busy -> Unit
                                    a.needsLogin -> onLogin()
                                    a.localId != l.activeId -> {
                                        busy = true
                                        scope.launch {
                                            try {
                                                if (auth.switchTo(a.localId)) onSwitched()
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    }
                                }
                            },
                            onLogout = { confirm = a },
                            modifier = if (a.localId == focusId) Modifier.focusRequester(initial) else Modifier,
                        )
                    }
                    Button(onClick = onLogin, modifier = Modifier.padding(top = 8.dp)) { Text("アカウントを追加") }
                    if (l.accounts.size >= AccountStore.MAX_ACCOUNTS) {
                        Text(
                            "登録できるのは ${AccountStore.MAX_ACCOUNTS} 件までです（登録済みのアカウントのログインし直しはできます）",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    confirm?.let { a ->
        LogoutDialog(
            name = a.nickname.ifEmpty { "このアカウント" },
            onConfirm = {
                confirm = null
                scope.launch {
                    auth.remove(a.localId)
                    // Also forget the WebView login, so the next 「このテレビでログイン」 starts clean.
                    runCatching { CookieManager.getInstance().apply { removeAllCookies(null); flush() } }
                }
            },
            onCancel = { confirm = null },
        )
    }
}

@Composable
private fun AccountRow(account: Account, active: Boolean, onClick: () -> Unit, onLogout: () -> Unit, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(
            onClick = onClick,
            // Weighted, so the ログアウト button is measured first and keeps its one-line width.
            modifier = modifier.weight(1f, fill = false).widthIn(min = 560.dp, max = 760.dp),
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = cs.surface,
                contentColor = cs.onSurface,
                focusedContainerColor = cs.surfaceVariant,
                focusedContentColor = cs.onSurface,
            ),
            border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, cs.primary))),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        ) {
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(account.iconUrl, size = 56.dp)
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(account.nickname.ifEmpty { "確認中…" }, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (account.isPremium) "プレミアム会員" else "一般会員", fontSize = 16.sp, color = Color(0xFF9A9AA8))
                }
                val status = when {
                    account.needsLogin -> "再ログインが必要"
                    active -> "使用中"
                    else -> null
                }
                status?.let {
                    Spacer(Modifier.width(16.dp))
                    Text(it, fontSize = 16.sp, color = if (account.needsLogin) Color(0xFFFFB74D) else Color(0xFF81C784))
                }
            }
        }
        OutlinedButton(onClick = onLogout) { Text("ログアウト", maxLines = 1, softWrap = false) }
    }
}

/** 「<名前> をこのテレビからログアウトしますか？」 キャンセル has the initial focus. */
@Composable
private fun LogoutDialog(name: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel) {
        // Inside the dialog's own composition; its window may not be attached yet, so retry briefly.
        val cancelFocus = remember { FocusRequester() }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            repeat(20) {
                if (focused) return@LaunchedEffect
                runCatching { cancelFocus.requestFocus() }
                delay(50)
            }
        }
        Column(
            Modifier
                .widthIn(max = 760.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1E2126))
                .padding(36.dp),
        ) {
            Text("$name をこのテレビからログアウトしますか？", style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(16.dp))
            Text(
                "もう一度使うには、ログインし直す必要があります。",
                color = Color(0xFFDDDDDD),
                fontSize = 18.sp,
            )
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.focusRequester(cancelFocus).onFocusChanged { if (it.isFocused) focused = true },
                ) { Text("キャンセル") }
                Button(onClick = onConfirm) { Text("ログアウト") }
            }
        }
    }
}
