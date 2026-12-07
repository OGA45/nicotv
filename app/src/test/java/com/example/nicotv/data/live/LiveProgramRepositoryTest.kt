package com.example.nicotv.data.live

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Request / fallback logic against canned answers (no network): which URL is asked, in which order, and how failures read. */
class LiveProgramRepositoryTest {
    private class Canned(val code: Int, val body: String)

    private val requested = ArrayList<String>()
    private var unauthorized = 0

    private fun repo(answer: (String) -> Canned): LiveProgramRepository {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val url = chain.request().url.toString()
            requested += url
            val c = answer(url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(c.code).message("x")
                .body(c.body.toResponseBody(null)).build()
        }).build()
        return LiveProgramRepository(client, onUnauthorized = { unauthorized++ }, now = { 1_796_520_000_000L })
    }

    private fun failure(block: suspend () -> Unit): String {
        try { runBlocking { block() } } catch (e: LiveException) { return e.message.orEmpty() }
        fail("expected LiveException")
        return ""
    }

    private val notify = """{"data":{"notifybox_content":[{"id":"lv900000001","title":"t","elapsed_time":10}]}}"""

    @Test
    fun followedUsesTheNotifyBoxFirstAndNothingElse() {
        val r = repo { Canned(200, notify) }
        val page = runBlocking { r.followed(1) }
        assertEquals(listOf("lv900000001"), page.items.map { it.id })
        assertEquals(1, requested.size)
        assertTrue(requested[0].startsWith("https://papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=1&rows=100"))
    }

    @Test
    fun followedFallsBackToTheFrontApiWhenTheNotifyBoxIsUnusable() {
        val r = repo { url ->
            if ("notifybox" in url) Canned(200, """{"data":{"unexpected":true}}""")
            else Canned(200, """{"meta":{},"data":[{"id":"lv900000002","title":"x","liveCycle":"ON_AIR"}]}""")
        }
        val page = runBlocking { r.followed(1) }
        assertEquals(listOf("lv900000002"), page.items.map { it.id })
        assertEquals(2, requested.size)
        assertEquals("https://live.nicovideo.jp/front/api/pages/follow/v1/programs", requested[1])
    }

    @Test
    fun followedUnauthorizedStopsAtOnceAndReportsTheSession() {
        val r = repo { Canned(401, """{"meta":{"status":404,"errorCode":"NOT_FOUND"}}""") }
        assertTrue(failure { r.followed(1) }.contains("ログイン"))
        assertEquals(1, requested.size)
        assertEquals(1, unauthorized)
    }

    @Test
    fun unusableAnswersEverywhereGiveTheStandardMessage() {
        val r = repo { Canned(200, "<html>maintenance</html>") }
        assertEquals("一覧を読み込めませんでした", failure { r.followed(1) })
        assertEquals("一覧を読み込めませんでした", failure { r.timeshiftReservations() })
        assertEquals("一覧を読み込めませんでした", failure { r.popular() })
    }

    @Test
    fun httpErrorsCarryTheStatus() {
        val r = repo { Canned(503, "") }
        assertEquals("一覧を読み込めませんでした（HTTP 503）", failure { r.category(LiveCategory.Game, 1) })
    }

    @Test
    fun categoryOffsetIsThePageIndexAndGameTabIsLive() {
        val r = repo { Canned(200, """{"meta":{"totalCount":300},"data":[]}""") }
        runBlocking { r.category(LiveCategory.Game, 3) }
        assertTrue(requested[0].contains("tab=live"))
        assertTrue(requested[0].contains("offset=2&") || requested[0].contains("offset=2"))
    }

    @Test
    fun searchPageLimitEndsTheListQuietly() {
        val r = repo { Canned(400, """{"meta":{"statusCode":400,"errorCode":"PAGE_LIMIT_EXCEEDED"}}""") }
        val page = runBlocking { r.search("ゲーム", LiveSearchKind.OnAir, 999) }
        assertTrue(page.items.isEmpty())
        assertEquals(false, page.hasNext)
    }

    @Test
    fun searchUrlsForBothKinds() {
        val onair = LiveEndpoints.searchUrl("a b", LiveSearchKind.OnAir, 2)
        assertTrue(onair.contains("keyword=a%20b") || onair.contains("keyword=a+b"))
        assertTrue(onair.contains("status=onair") && onair.contains("page=2") && !onair.contains("timeshiftIsAvailable"))
        val ts = LiveEndpoints.searchUrl("x", LiveSearchKind.Timeshift, 1)
        assertTrue(ts.contains("status=past") && ts.contains("timeshiftIsAvailable=true"))
    }

    @Test
    fun listHostsAreLiveHosts() {
        listOf(LiveEndpoints.RANKING_URL, LiveEndpoints.FOLLOW_URL, LiveEndpoints.TIMESHIFT_RESERVATIONS_URL, LiveEndpoints.notifyBoxUrl(1))
            .forEach { assertTrue(it, LiveEndpoints.isLiveHost(java.net.URI(it).host)) }
    }
}
