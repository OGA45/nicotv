package com.example.nicotv.ui.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text

private enum class LoginMode { Chooser, Web, Lan }

/**
 * Login entry point (contract signature, do not change). Offers the WebView login (primary) and the LAN paste
 * fallback. Both call AuthRepository.login(userSession) and then [onLoggedIn].
 */
@Composable
fun LoginScreen(onLoggedIn: () -> Unit, onBack: () -> Unit) {
    var mode by rememberSaveable { mutableStateOf(LoginMode.Chooser) }
    when (mode) {
        LoginMode.Chooser -> Chooser(
            onWeb = { mode = LoginMode.Web },
            onLan = { mode = LoginMode.Lan },
            onBack = onBack,
        )
        LoginMode.Web -> WebLoginScreen(onLoggedIn = onLoggedIn, onBack = { mode = LoginMode.Chooser })
        LoginMode.Lan -> LanLoginScreen(onLoggedIn = onLoggedIn, onBack = { mode = LoginMode.Chooser })
    }
}

@Composable
private fun Chooser(onWeb: () -> Unit, onLan: () -> Unit, onBack: () -> Unit) {
    val currentOnBack by rememberUpdatedState(onBack)
    BackHandler { currentOnBack() }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }

    Box(Modifier.fillMaxSize().background(Color(0xFF101014)), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("ログイン", color = Color.White, fontSize = 40.sp)
            Text("ログイン方法を選んでください", color = Color(0xFFCCCCDD), fontSize = 20.sp)
            Button(onClick = onWeb, modifier = Modifier.width(520.dp).focusRequester(first)) {
                Text("このテレビでログイン", fontSize = 24.sp)
            }
            Button(onClick = onLan, modifier = Modifier.width(520.dp)) {
                Text("スマホ/PCからログイン情報を送る", fontSize = 24.sp)
            }
            Button(onClick = onBack, modifier = Modifier.width(520.dp)) {
                Text("戻る", fontSize = 24.sp)
            }
        }
    }
}
