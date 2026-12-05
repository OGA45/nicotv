package com.example.nicotv.ui.settings

import android.webkit.CookieManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.BuildConfig
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.AuthState
import com.example.nicotv.ui.components.ScreenTitle

@Composable
fun SettingsScreen(onLogin: () -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val auth by container.authRepository.state.collectAsState()
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { container.authRepository.ensureChecked() }
    LaunchedEffect(auth) { runCatching { fr.requestFocus() } }
    val cs = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ScreenTitle("設定")
        when (val a = auth) {
            is AuthState.LoggedIn -> {
                Text("ログイン中: ${a.nickname.ifEmpty { a.userId }}")
                Text(if (a.isPremium) "プレミアム会員" else "一般会員", color = cs.onSurfaceVariant)
                Button(
                    onClick = {
                        container.authRepository.logout()
                        runCatching { CookieManager.getInstance().apply { removeAllCookies(null); flush() } }
                    },
                    modifier = Modifier.focusRequester(fr),
                ) { Text("ログアウト") }
            }
            AuthState.LoggedOut -> {
                Text("ログインしていません", color = cs.onSurfaceVariant)
                Button(onClick = onLogin, modifier = Modifier.focusRequester(fr)) { Text("ログイン") }
            }
        }
        Text("バージョン ${BuildConfig.VERSION_NAME}", color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp))
    }
}
