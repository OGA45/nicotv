package com.example.nicotv.ui.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Text
import com.example.nicotv.BuildConfig
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.remote.NicoEndpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Primary login: the real niconico login page inside a WebView (Cloudflare Turnstile needs a real browser engine).
 * After each navigation the WebView cookie jar is inspected for `user_session`; when present it is handed to
 * [com.example.nicotv.data.auth.AuthRepository.login].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginScreen(onLoggedIn: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as NicoTvApp).container
    val scope = rememberCoroutineScope()
    val currentOnLoggedIn by rememberUpdatedState(onLoggedIn)
    val currentOnBack by rememberUpdatedState(onBack)

    var status by remember { mutableStateOf("ログインページを読み込み中…") }
    var error by remember { mutableStateOf<String?>(null) }
    var cursorOn by remember { mutableStateOf(true) }
    var finished by remember { mutableStateOf(false) }

    val frame = remember {
        try {
            val wv = WebView(context)
            CursorWebFrame(context, wv)
        } catch (e: Throwable) {
            null // WebView package missing / disabled
        }
    }

    if (frame == null) {
        Box(Modifier.fillMaxSize().background(Color(0xFF101014)), contentAlignment = Alignment.Center) {
            Text("WebView を利用できません。「スマホ/PCからログイン情報を送る」を使用してください。", color = Color.White, fontSize = 22.sp)
        }
        BackHandler { currentOnBack() }
        return
    }
    val webView = frame.webView

    // Debounce / dedupe for login attempts. Touched only from the main thread.
    val state = remember { AttemptState() }

    fun checkCookies() {
        if (finished || state.busy) return
        val candidates = extractUserSessionCandidates()
            .filter { it !in state.failedValues }
        val value = candidates.firstOrNull() ?: return
        state.busy = true
        status = "ログインを確認しています…"
        scope.launch {
            try {
                container.authRepository.login(value)
                finished = true
                error = null
                status = "ログインしました"
                currentOnLoggedIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NicoException) {
                // Only a rejected session (or one there is no room for) is remembered as bad; network errors may
                // retry on the next page event.
                if (e is NicoException.Unauthorized || e is NicoException.AccountLimit) state.failedValues += value
                error = "ログインの確認に失敗しました: ${e.message}"
                status = "ページ上でログインをやり直してください"
            } finally {
                state.busy = false
            }
        }
    }

    val checkCookiesState by rememberUpdatedState(::checkCookies)

    DisposableEffect(frame) {
        configureWebView(webView)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!finished) status = "読み込み中…"
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!finished && !state.busy) status = "操作してログインしてください"
                checkCookiesState()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                checkCookiesState()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Keep http(s) inside the WebView; swallow app deep links (intent://, nico://, ...).
                val scheme = request.url.scheme?.lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                if (request.isForMainFrame) {
                    error = "ページを読み込めません (${err.description})。ネットワークを確認して戻って再試行してください"
                }
            }
        }
        frame.onModeChanged = { cursorOn = it }
        webView.requestFocus()
        onDispose {
            frame.onModeChanged = null
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }

    // Start from a clean cookie jar so a stale/deleted session can't confuse detection, then load the login page.
    LaunchedEffect(frame) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        suspendCancellableCoroutine<Unit> { cont ->
            cm.removeAllCookies { if (cont.isActive) cont.resumeWith(Result.success(Unit)) }
        }
        webView.loadUrl(NicoEndpoints.LOGIN_URL)
        // Make sure the embedded view (not a Compose node) owns key focus.
        repeat(3) {
            frame.requestWebFocus()
            kotlinx.coroutines.delay(300)
        }
    }

    BackHandler {
        val now = android.os.SystemClock.uptimeMillis()
        val doubleBack = now - state.lastBackAt < 1000
        state.lastBackAt = now
        // The login SPA / Turnstile may push history entries: on the login page, or on a quick second Back,
        // leave instead of walking the WebView history.
        val onLoginPage = webView.url?.contains("account.nicovideo.jp/login") == true
        if (webView.canGoBack() && !onLoginPage && !doubleBack) webView.goBack() else currentOnBack()
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF101014))) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF1C1C24)).padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (cursorOn) "カーソル操作: 方向キーで移動 / 決定でクリック / 決定長押しかメニューで切替"
                else "フォーカス操作: 方向キーで移動 / 決定長押しかメニューでカーソル操作に切替",
                color = Color(0xFFCCCCDD),
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            Text(error ?: status, color = if (error != null) Color(0xFFFF8A80) else Color(0xFF9FD4FF), fontSize = 15.sp, modifier = Modifier.weight(1f))
        }
        AndroidView(
            factory = { frame },
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
    }
}

private class AttemptState {
    var busy = false
    var lastBackAt = 0L
    val failedValues = HashSet<String>()
}

/** Reads `user_session` candidates from the WebView cookie jar (host-only and domain variants), best first. */
private fun extractUserSessionCandidates(): List<String> {
    val cm = CookieManager.getInstance()
    val urls = listOf(
        "https://www.nicovideo.jp",
        "https://nicovideo.jp",
        "https://account.nicovideo.jp",
    )
    val out = LinkedHashSet<String>()
    for (u in urls) {
        val header = try { cm.getCookie(u) } catch (_: Exception) { null } ?: continue
        for (part in header.split(';')) {
            val kv = part.trim()
            val eq = kv.indexOf('=')
            if (eq <= 0) continue
            if (kv.substring(0, eq) != NicoEndpoints.COOKIE_USER_SESSION) continue
            val v = kv.substring(eq + 1).trim().trim('"')
            if (isPlausibleSession(v)) out += v
        }
    }
    return out.toList()
}

private fun isPlausibleSession(v: String): Boolean =
    v.length >= 8 && !v.equals("deleted", ignoreCase = true) && !v.equals("guest", ignoreCase = true)

@SuppressLint("SetJavaScriptEnabled")
private fun configureWebView(webView: WebView) {
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        javaScriptCanOpenWindowsAutomatically = true
        setSupportMultipleWindows(false)
        mediaPlaybackRequiresUserGesture = true
        setSupportZoom(false)
        builtInZoomControls = false
        cacheMode = WebSettings.LOAD_DEFAULT
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Look like regular Chrome: drop the WebView markers ("; wv" and "Version/4.0") that bot checks key on.
        userAgentString = userAgentString
            .replace("; wv", "")
            .replace(Regex("""\s?Version/\d+(\.\d+)*"""), "")
    }
    webView.setBackgroundColor(android.graphics.Color.WHITE)
    webView.isFocusable = true
    webView.isFocusableInTouchMode = true
    if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
}
