package com.example.nicotv.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.AuthState
import com.example.nicotv.ui.components.LoadingBox
import com.example.nicotv.ui.components.MessageBox

/**
 * Shows [content] when logged in. When logged out but a stored session cookie exists (startup refresh may not have
 * finished / failed), refreshes once before showing the logged-out message. [requestFocus] false keeps focus where
 * it is (e.g. on a tab chip row above) instead of moving it to the login button.
 */
@Composable
fun LoginGate(onLogin: () -> Unit, requestFocus: Boolean = true, content: @Composable () -> Unit) {
    val container = (LocalContext.current.applicationContext as NicoTvApp).container
    val auth by container.authRepository.state.collectAsState()
    var refreshing by remember {
        mutableStateOf(auth is AuthState.LoggedOut && container.cookieStore.hasUserSession())
    }
    if (refreshing) {
        LaunchedEffect(Unit) {
            container.authRepository.ensureChecked()
            refreshing = false
        }
    }
    when {
        auth is AuthState.LoggedIn -> content()
        refreshing -> LoadingBox()
        else -> MessageBox("この機能を使うにはログインが必要です", "ログイン", onLogin, requestFocus = requestFocus)
    }
}
