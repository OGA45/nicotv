package com.example.nicotv.data

import com.example.nicotv.data.auth.CookieGenerationGuard
import com.example.nicotv.data.auth.CookiePersistence
import com.example.nicotv.data.auth.CookieStore
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A response to a request sent before an account switch must not put its Set-Cookie into the new account's jar. */
class CookieGenerationGuardTest {
    private class Mem : CookiePersistence {
        var blob: String? = null
        override fun load() = blob
        override fun save(blob: String?) { this.blob = blob }
    }

    /** Loopback server: answers every request with `Set-Cookie: domand_bid=x` (no network involved). */
    private lateinit var server: ServerSocket

    @Before
    fun start() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                s.use { sock ->
                    val input = sock.getInputStream().bufferedReader()
                    while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break }
                    sock.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nSet-Cookie: domand_bid=x; Path=/; Max-Age=3600\r\n" +
                            "Content-Length: 2\r\nConnection: close\r\n\r\nok").toByteArray(),
                    )
                    sock.getOutputStream().flush()
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    private val url get() = "http://127.0.0.1:${server.localPort}/key".toHttpUrl()

    /** The shared-client setup of AppContainer, plus an optional network interceptor that runs inside the guard. */
    private fun client(store: CookieStore, guarded: Boolean, during: (() -> Unit)? = null): OkHttpClient {
        val guard = CookieGenerationGuard(store)
        return OkHttpClient.Builder().cookieJar(store).apply {
            if (guarded) {
                addInterceptor(guard.tagger)
                addNetworkInterceptor(guard.guard)
            }
            if (during != null) addNetworkInterceptor(Interceptor { chain -> chain.proceed(chain.request()).also { during() } })
        }.build()
    }

    private fun call(c: OkHttpClient) = c.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }

    @Test
    fun staleOnlyWhenTheGenerationMoved() {
        assertFalse(CookieGenerationGuard.isStale(null, 3))
        assertFalse(CookieGenerationGuard.isStale(3, 3))
        assertTrue(CookieGenerationGuard.isStale(2, 3))
    }

    @Test
    fun switchIncrementsTheGeneration() {
        val store = CookieStore()
        val g = store.generation
        store.switchTo(Mem())
        store.switchTo(null)
        assertEquals(g + 2, store.generation)
    }

    @Test
    fun setCookieIsKeptWhenNoSwitchHappened() {
        val store = CookieStore()
        val a = Mem()
        store.switchTo(a)
        assertEquals("ok", call(client(store, guarded = true)))
        assertEquals(listOf("domand_bid"), store.loadForRequest(url).map { it.name })
        assertTrue(a.blob!!.contains("domand_bid"))
    }

    @Test
    fun setCookieOfARequestFromBeforeASwitchIsDropped() {
        val store = CookieStore()
        val a = Mem()
        val b = Mem()
        store.switchTo(a)
        // The switch happens while the response is on its way back.
        assertEquals("ok", call(client(store, guarded = true) { store.switchTo(b) }))
        assertTrue(store.loadForRequest(url).isEmpty())
        assertEquals(null, a.blob)
        assertEquals(null, b.blob)
    }

    @Test
    fun withoutTheGuardTheOldResponseLandsInTheNewJar() {
        val store = CookieStore()
        val b = Mem()
        store.switchTo(Mem())
        call(client(store, guarded = false) { store.switchTo(b) })
        assertTrue(b.blob!!.contains("domand_bid")) // the bug the guard prevents
    }
}
