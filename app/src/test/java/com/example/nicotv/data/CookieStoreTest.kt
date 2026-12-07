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

    @Test
    fun liveStreamCookieIsSentToDeliveryHostsButNeverPersisted() {
        val p = MemPersistence()
        val store = CookieStore(p)
        store.setUserSession("user_session_123_abc")
        val blobBefore = p.blob
        val bid = Cookie.Builder().name("dlive_bid").value("bid123").domain("nicovideo.jp").path("/").secure().build()
        val foreign = Cookie.Builder().name("x").value("y").domain("example.com").path("/").build()
        assertEquals(1, store.addSessionCookies(listOf(bid, foreign)))
        val key = "https://livedelivery.dlive.nicovideo.jp/hlsbid/keys/abc".toHttpUrl()
        assertEquals(listOf("user_session", "dlive_bid"), store.loadForRequest(key).map { it.name })
        assertTrue(store.loadForRequest("https://example.com/".toHttpUrl()).isEmpty())
        assertEquals(blobBefore, p.blob)
        // A newer one replaces the old value.
        store.addSessionCookies(listOf(Cookie.Builder().name("dlive_bid").value("bid456").domain("nicovideo.jp").path("/").secure().build()))
        assertEquals("bid456", store.loadForRequest(key).first { it.name == "dlive_bid" }.value)
        // Not restored after a restart; cleared by logout.
        assertTrue(CookieStore(p).loadForRequest(key).none { it.name == "dlive_bid" })
        store.clear()
        assertTrue(store.loadForRequest(key).isEmpty())
    }

    @Test
    fun sessionCookieShadowsAPersistedOneWithTheSameNameAndDomain() {
        val store = CookieStore()
        val live2 = "https://live2.nicovideo.jp/watch/lv1".toHttpUrl()
        // An old dlive_bid that came in through Set-Cookie (lives in the persisted list).
        val stale = Cookie.parse(live2, "dlive_bid=old; Domain=nicovideo.jp; Path=/; Secure; Max-Age=3600")!!
        val other = Cookie.parse(live2, "nicosid=1; Domain=nicovideo.jp; Path=/; Max-Age=3600")!!
        store.saveFromResponse(live2, listOf(stale, other))
        store.addSessionCookies(listOf(Cookie.Builder().name("dlive_bid").value("new").domain("nicovideo.jp").path("/").secure().build()))
        val key = "https://livedelivery.dlive.nicovideo.jp/hlsbid/keys/abc".toHttpUrl()
        val sent = store.loadForRequest(key)
        assertEquals(listOf("new"), sent.filter { it.name == "dlive_bid" }.map { it.value })
        assertTrue(sent.any { it.name == "nicosid" })
    }
}
