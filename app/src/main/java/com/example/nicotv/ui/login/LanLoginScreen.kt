package com.example.nicotv.ui.login

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.nicotv.NicoTvApp
import com.example.nicotv.data.model.NicoException
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** LAN fallback: the TV serves a paste form; the phone/PC posts the `user_session` value to it. */
@Composable
fun LanLoginScreen(onLoggedIn: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as NicoTvApp).container
    val currentOnLoggedIn by rememberUpdatedState(onLoggedIn)
    val currentOnBack by rememberUpdatedState(onBack)

    var url by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf<ImageBitmap?>(null) }
    var message by remember { mutableStateOf("サーバーを起動しています…") }
    var isError by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runServer(
            container = container,
            setUrl = { u, bmp -> url = u; qr = bmp },
            setStatus = { m, err -> message = m; isError = err },
            markDone = { done = true },
            onLoggedIn = { currentOnLoggedIn() },
        )
    }

    BackHandler { currentOnBack() }

    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { backFocus.requestFocus() }

    // Layout budget at 960x540dp: padding 32 top/bottom -> 476 tall, 32 sides -> 896 wide.
    // Height: title 32sp (~40) + 12 gap + row (weight) + 12 gap + button (~48) -> row >= ~360.
    // Left: QR box 260 (fits). Right column: 896 - 260 - 32 gap = ~600 wide, scrollable as a safety net.
    // Right content: URL 22sp wrapped (<= ~3 lines = ~90) + status (~28) + 3 short steps (~3 x 28) + hint (~44)
    // + gaps (~60) = ~310 < 360, so everything is visible without scrolling.
    Box(Modifier.fillMaxSize().background(Color(0xFF101014)).padding(32.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("スマホ/PCからログイン情報を送る", color = Color.White, fontSize = 28.sp)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Box(
                    Modifier.size(260.dp).clip(RoundedCornerShape(12.dp)).background(Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = qr
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "QRコード",
                            filterQuality = FilterQuality.None,
                            modifier = Modifier.size(244.dp),
                        )
                    } else {
                        Text("…", color = Color.Black, fontSize = 40.sp)
                    }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(url ?: "", color = Color(0xFF9FD4FF), fontSize = 22.sp)
                    Text(
                        message,
                        color = when {
                            isError -> Color(0xFFFF8A80)
                            done -> Color(0xFF9CFFB0)
                            else -> Color(0xFFDDDDEE)
                        },
                        fontSize = 18.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("1. スマホ/PCをテレビと同じWi-Fi(LAN)に接続", color = Color(0xFFDDDDEE), fontSize = 18.sp)
                    Text("2. QRコードを読み取る、または上のURLをブラウザで開く", color = Color(0xFFDDDDEE), fontSize = 18.sp)
                    Text("3. user_session Cookie を貼り付けて送信", color = Color(0xFFDDDDEE), fontSize = 18.sp)
                    Text("(PCのChrome: F12 → Application → Cookies → nicovideo.jp)", color = Color(0xFF9999AA), fontSize = 15.sp)
                }
            }
            Button(onClick = { currentOnBack() }, modifier = Modifier.focusRequester(backFocus)) {
                Text("戻る", fontSize = 18.sp)
            }
        }
    }
}

/**
 * Starts the server, publishes URL/QR/status and suspends until cancelled (screen disposed), then stops the server.
 * Runs on the main dispatcher (LaunchedEffect); server I/O happens on Dispatchers.IO inside the server.
 */
private suspend fun runServer(
    container: com.example.nicotv.AppContainer,
    setUrl: (String?, ImageBitmap?) -> Unit,
    setStatus: (String, Boolean) -> Unit,
    markDone: () -> Unit,
    onLoggedIn: () -> Unit,
): Unit = coroutineScope {
    val uiScope = this
    val server = LanLoginServer(
        onSubmit = { value ->
            try {
                container.authRepository.login(value)
                SubmitResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NicoException) {
                SubmitResult(e.message ?: "認証に失敗しました")
            }
        },
        onSuccess = {
            // Runs on a server thread after the success page was flushed: hop to main, update UI, then stop the server.
            uiScope.launch {
                setStatus("ログインしました", false)
                markDone()
                onLoggedIn()
            }
        },
    )
    try {
        val port = withContext(Dispatchers.IO) { server.start() }
        val ip = withContext(Dispatchers.IO) { LanLoginServer.findLanIpv4() }
        when {
            port < 0 -> setStatus("サーバーを起動できません（ポート 8080-8090 が使用中）", true)
            ip == null -> setStatus("LAN の IP アドレスを取得できません。Wi-Fi/有線に接続してください", true)
            else -> {
                val u = "http://$ip:$port/${server.token}"
                val bmp = withContext(Dispatchers.Default) { makeQr(u) }
                setUrl(u, bmp)
                setStatus("ログイン情報の送信を待っています…", false)
            }
        }
        awaitCancellation()
    } finally {
        server.stop()
    }
}

private fun makeQr(text: String): ImageBitmap {
    val hints = mapOf(
        EncodeHintType.MARGIN to 2,
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val scale = 16
    val w = m.width * scale
    val h = m.height * scale
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val my = y / scale
        for (x in 0 until w) {
            pixels[y * w + x] = if (m.get(x / scale, my)) AColor.BLACK else AColor.WHITE
        }
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    return bmp.asImageBitmap()
}
