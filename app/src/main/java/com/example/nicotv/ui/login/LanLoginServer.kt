package com.example.nicotv.ui.login

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * Result of a submission: [errorMessage] == null means success.
 */
internal class SubmitResult(val errorMessage: String?)

/**
 * Tiny single-purpose HTTP/1.1 server. Serves a paste form at `/<token>` only (everything else is 404) and accepts a
 * urlencoded POST with a `cookie` field. Never logs request contents.
 *
 * [onSubmit] validates/logs in (suspending). [onSuccess] is invoked after the success response was flushed.
 */
internal class LanLoginServer(
    private val onSubmit: suspend (String) -> SubmitResult,
    private val onSuccess: () -> Unit,
) {
    val token: String = randomToken()

    @Volatile
    var port: Int = -1
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private val active = AtomicInteger(0)
    private val failures = AtomicInteger(0)
    private val submitLock = kotlinx.coroutines.sync.Mutex()

    @Volatile
    private var done = false

    /** Binds the first free port in 8080, 8081..8090. Returns the port, or -1 if none was free. */
    fun start(): Int {
        for (p in listOf(8080) + (8081..8090)) {
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(p)) // wildcard: all interfaces
                serverSocket = ss
                port = p
                scope.launch { acceptLoop(ss) }
                return p
            } catch (_: Exception) {
                runCatching { ss.close() }
                // try next port
            }
        }
        return -1
    }

    fun stop() {
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        scope.cancel()
    }

    private suspend fun acceptLoop(ss: ServerSocket) {
        while (scope.isActive && !ss.isClosed) {
            val s = try { ss.accept() } catch (_: Exception) { return }
            if (active.incrementAndGet() > MAX_CONNECTIONS) {
                active.decrementAndGet()
                try { s.close() } catch (_: Exception) {}
                continue
            }
            scope.launch {
                try {
                    handle(s)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // malformed / dropped connection: ignore
                } finally {
                    active.decrementAndGet()
                    try { s.close() } catch (_: Exception) {}
                }
            }
        }
    }

    private suspend fun handle(s: Socket) {
        s.soTimeout = 10_000
        val input = s.getInputStream().buffered()
        val out = s.getOutputStream()

        val head = readHead(input) ?: return respondText(out, 400, "Bad Request")
        val lines = head.split("\r\n")
        val reqLine = lines.firstOrNull()?.split(' ') ?: return respondText(out, 400, "Bad Request")
        if (reqLine.size < 3) return respondText(out, 400, "Bad Request")
        val method = reqLine[0].uppercase()
        val path = reqLine[1].substringBefore('?').substringBefore('#')

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val l = lines[i]
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
        }

        if (path != "/$token" && path != "/$token/") return respondText(out, 404, "Not Found")
        if (done) return respondText(out, 404, "Not Found")

        when (method) {
            "GET", "HEAD" -> respondHtml(out, 200, formPage(null), headOnly = method == "HEAD")
            "POST" -> {
                val len = headers["content-length"]?.toIntOrNull()
                if (len == null || len < 0) return respondText(out, 411, "Length Required")
                if (len > MAX_BODY) return respondText(out, 413, "Payload Too Large")
                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                    out.flush()
                }
                val body = readBody(input, len) ?: return respondText(out, 400, "Bad Request")
                val ctype = headers["content-type"].orEmpty().lowercase()
                if (!ctype.startsWith("application/x-www-form-urlencoded")) {
                    return respondText(out, 415, "Unsupported Media Type")
                }
                val value = parseForm(String(body, Charsets.UTF_8))["cookie"].orEmpty().trim()
                if (value.isEmpty()) {
                    return respondHtml(out, 400, formPage("入力が空です。user_session の値を貼り付けてください。"))
                }
                if (failures.get() >= MAX_FAILURES) {
                    return respondText(out, 429, "Too Many Requests")
                }
                val result = submitLock.withLockCompat { onSubmit(value) }
                if (result.errorMessage == null) {
                    done = true
                    respondHtml(out, 200, resultPage(true, "ログインしました。テレビの画面に戻ってください。"))
                    onSuccess()
                } else {
                    failures.incrementAndGet()
                    respondHtml(out, 200, formPage("ログインに失敗しました: ${result.errorMessage}"))
                }
            }
            else -> respondText(out, 405, "Method Not Allowed")
        }
    }

    private suspend fun <T> kotlinx.coroutines.sync.Mutex.withLockCompat(block: suspend () -> T): T {
        lock()
        try { return block() } finally { unlock() }
    }

    // ---- HTTP helpers ----

    /** Reads up to the blank line ending the headers (cap [MAX_HEAD]). Returns null on EOF/oversize. */
    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var matched = 0 // progress through \r\n\r\n
        while (buf.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return String(buf.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r\n\r\n")
        }
        return null
    }

    private fun readBody(input: InputStream, len: Int): ByteArray? {
        val data = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(data, off, len - off)
            if (n < 0) return null
            off += n
        }
        return data
    }

    private fun parseForm(body: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            try {
                m[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            } catch (_: IllegalArgumentException) {
                // skip bad escape
            }
        }
        return m
    }

    private fun respondText(out: OutputStream, status: Int, text: String) {
        write(out, status, "text/plain; charset=utf-8", text.toByteArray(), false)
    }

    private fun respondHtml(out: OutputStream, status: Int, html: String, headOnly: Boolean = false) {
        write(out, status, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8), headOnly)
    }

    private fun write(out: OutputStream, status: Int, type: String, body: ByteArray, headOnly: Boolean) {
        val reason = when (status) {
            100 -> "Continue"
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            411 -> "Length Required"
            413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n" +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly) out.write(body)
        out.flush()
    }

    // ---- pages ----

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun formPage(message: String?): String = """<!DOCTYPE html>
<html lang="ja"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>NicoTV ログイン</title>
<style>
body{font-family:sans-serif;margin:0;padding:16px;background:#101014;color:#eee;line-height:1.6}
h1{font-size:1.3em}h2{font-size:1.05em;margin-top:1.4em}
textarea{width:100%;box-sizing:border-box;height:8em;font-size:16px;padding:8px;border-radius:6px;border:1px solid #666;background:#1c1c24;color:#fff}
button{margin-top:12px;width:100%;padding:14px;font-size:18px;border:0;border-radius:8px;background:#ff3366;color:#fff}
.msg{background:#4a1d1d;padding:10px;border-radius:6px}
code{background:#2a2a33;padding:1px 4px;border-radius:3px}
ol{padding-left:1.3em}.note{color:#bbb;font-size:.9em}
</style></head><body>
<h1>NicoTV ログイン情報の送信</h1>
${if (message != null) "<p class=\"msg\">${esc(message)}</p>" else ""}
<p>ニコニコ動画にログイン済みのブラウザから <code>user_session</code> Cookie の値をコピーして、下に貼り付けてください。</p>
<h2>PC の Chrome での取り出し方（おすすめ）</h2>
<ol>
<li>https://www.nicovideo.jp を開き、ログインしておく</li>
<li><code>F12</code> で開発者ツールを開く</li>
<li>「Application」タブ → 「Cookies」 → <code>https://www.nicovideo.jp</code></li>
<li><code>user_session</code> の行の「Value」をダブルクリックしてコピー</li>
</ol>
<p class="note">スマホのブラウザでは Cookie の値を見るのが難しいため、PC を推奨します。<code>user_session=...</code> の形式でも、値だけでも構いません。</p>
<form method="post" accept-charset="utf-8">
<textarea name="cookie" placeholder="user_session の値" autocomplete="off" autocapitalize="off" spellcheck="false"></textarea>
<button type="submit">送信してログイン</button>
</form>
<p class="note">この値はあなたのアカウントにログインできる秘密情報です。同じ Wi-Fi 内のテレビにのみ送信されます。</p>
</body></html>"""

    private fun resultPage(ok: Boolean, text: String): String = """<!DOCTYPE html>
<html lang="ja"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>NicoTV</title>
<style>body{font-family:sans-serif;margin:0;padding:24px;background:#101014;color:#eee}</style></head>
<body><h1>${if (ok) "完了" else "失敗"}</h1><p>${esc(text)}</p></body></html>"""

    companion object {
        private const val MAX_HEAD = 16 * 1024
        private const val MAX_BODY = 32 * 1024
        private const val MAX_CONNECTIONS = 8
        private const val MAX_FAILURES = 10

        private fun randomToken(): String {
            val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
            val r = SecureRandom()
            return buildString { repeat(12) { append(alphabet[r.nextInt(alphabet.length)]) } }
        }

        /** First non-loopback IPv4 site-local address (prefers wlan or eth interfaces), or null when offline. */
        fun findLanIpv4(): String? {
            val found = ArrayList<Pair<String, String>>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.inetAddresses.toList()) {
                        if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                            found += ni.name to (a.hostAddress ?: continue)
                        }
                    }
                }
            } catch (_: Exception) {
                return null
            }
            return (found.firstOrNull { it.first.startsWith("wlan") || it.first.startsWith("eth") } ?: found.firstOrNull())
                ?.second
        }
    }
}
