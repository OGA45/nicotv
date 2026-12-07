package com.example.nicotv.ui.settings

import android.webkit.CookieManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.example.nicotv.diag.LogSnapshotter
import com.example.nicotv.ui.components.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(onLogin: () -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val auth by container.authRepository.state.collectAsState()
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { container.authRepository.ensureChecked() }
    LaunchedEffect(auth) { runCatching { fr.requestFocus() } }
    val cs = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
        DiagnosticsSection(container.logSnapshots)
        Text("バージョン ${BuildConfig.VERSION_NAME}", color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp))
    }
}

/** 「診断」: save the system log on demand (needs READ_LOGS, granted from a PC; see README 診断ログ). */
@Composable
private fun DiagnosticsSection(snapshots: LogSnapshotter) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf<String?>(null) }
    val folder = remember { snapshots.dir?.path }
    LaunchedEffect(Unit) { last = withContext(Dispatchers.IO) { snapshots.latest()?.let(::formatTime) } }

    Text("診断", modifier = Modifier.padding(top = 24.dp))
    Button(
        enabled = !busy,
        onClick = {
            busy = true
            result = "保存しています…"
            scope.launch {
                val r = snapshots.captureNow("manual")
                result = when (r) {
                    is LogSnapshotter.Result.Saved -> "保存しました（${r.file.name}）"
                    LogSnapshotter.Result.NoPermission -> "ログを読む許可がありません（PC から許可が必要です）"
                    LogSnapshotter.Result.Skipped -> "ほかの保存が実行中です"
                    is LogSnapshotter.Result.Failed -> "保存できませんでした（${r.message}）"
                }
                last = withContext(Dispatchers.IO) { snapshots.latest()?.let(::formatTime) }
                busy = false
            }
        },
    ) { Text("今のログを保存") }
    result?.let { Text(it) }
    Text("保存先: ${folder ?: "（外部ストレージがありません）"}", color = cs.onSurfaceVariant)
    Text("最後の保存: ${last ?: "なし"}", color = cs.onSurfaceVariant)
}

private fun formatTime(f: java.io.File): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(f.lastModified()))
