package com.example.nicotv.data

import com.example.nicotv.data.auth.CookiePersistence
import com.example.nicotv.data.auth.CookieStore
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline tests (no network). */
class CookieStoreTest {
    private class MemPersistence : CookiePersistence {
        var blob: String? = null
        override fun load() = blob
        override fun save(blob: String?) { this.blob = blob }
    }

    @Test
    fun domainCookieFromNvapiIsSentToDomandHosts() {
        val store = CookieStore()
        val nvapi = "https://nvapi.nicovideo.jp/v1/watch/sm9/access-rights/hls".toHttpUrl()
        val c = Cookie.parse(nvapi, "domand_bid=abc; Domain=nicovideo.jp; Path=/; Secure; Max-Age=3600")!!
        store.saveFromResponse(nvapi, listOf(c))
        val sent = store.loadForRequest("https://asset.domand.nicovideo.jp/x/key".toHttpUrl())
        assertEquals(listOf("domand_bid"), sent.map { it.name })
        assertTrue(store.loadForRequest("https://example.com/".toHttpUrl()).isEmpty())
    }

    @Test
    fun userSessionPersistsInjectsAndClears() {
        val p = MemPersistence()
        val a = CookieStore(p)
        a.setUserSession("user_session=user_session_123_abc; other=1")
        assertEquals("user_session_123_abc", a.getUserSession())
        val b = CookieStore(p) // "restart"
        assertEquals("user_session_123_abc", b.getUserSession())
        assertEquals(1, b.loadForRequest("https://nvapi.nicovideo.jp/v1/users/me".toHttpUrl()).size)
        assertTrue(b.loadForRequest("https://evil.example.com/".toHttpUrl()).isEmpty())
        b.clear()
        assertNull(b.getUserSession())
        assertNull(p.blob)
    }
}
