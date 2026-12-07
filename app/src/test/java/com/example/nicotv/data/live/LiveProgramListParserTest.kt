package com.example.nicotv.data.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ランキング HTML (sanitized real page, 確認済み), recent / search (shapes from real guest answers, 確認済み), and the
 * follow / timeshift-reservation shapes (NOT verified with a login: the JSON here follows the official JS and
 * NiconicoToolkit, so these tests only prove the tolerant mapping, not the real answer).
 */
class LiveProgramListParserTest {
    private val now = 1_796_520_000_000L

    private val rankingHtml = javaClass.getResource("/live/ranking_page.html")!!.readText()

    @Test
    fun rankingParsesOfficialThenUserPrograms() {
        val items = LiveProgramListParser.parseRanking(rankingHtml)!!
        assertEquals(listOf("lv900000001", "lv900000002", "lv900000003", "lv900000004", "lv900000005"), items.map { it.id })
        val ch = items[0]
        assertEquals("サンプル番組 1", ch.title)
        assertEquals("サンプルチャンネル 1", ch.providerName) // the channel name beats the generic supplier
        assertEquals(LiveProgramState.ON_AIR, ch.state)
        assertEquals(1_796_500_000_000L, ch.beginMs)
        assertEquals(3730L, ch.watchCount)
        assertEquals(9989L, ch.commentCount)
        assertTrue(ch.thumbnailUrl!!.startsWith("https://"))
        val user = items[2]
        assertEquals("サンプル配信者 3", user.providerName)
    }

    @Test
    fun rankingWithoutEmbeddedDataOrRankingIsUnrecognised() {
        assertNull(LiveProgramListParser.parseRanking("<html><body>maintenance</body></html>"))
        assertNull(LiveProgramListParser.parseRanking("""<script id="embedded-data" data-props="{&quot;site&quot;:{}}"></script>"""))
    }

    @Test
    fun recentItemsUseMillisecondsAndProgramProvider() {
        val body = """{"meta":{"statusCode":200,"errorCode":"OK","totalCount":150},"data":[
          {"id":"lv900000010","title":"T","listingThumbnail":"https://x/y.jpg","providerType":"community","liveCycle":"ON_AIR",
           "beginAt":1796519000000,"endAt":1796525000000,"isFollowerOnly":false,
           "programProvider":{"id":"1","name":"配信者","icon":"https://i/1.jpg"},
           "statistics":{"watchCount":12,"commentCount":3},"timeshift":{"isPlayable":false,"isReservable":true},"isPayProgram":false}]}"""
        val page = LiveProgramListParser.parseRecent(body, pageIndex = 0)!!
        assertEquals(1, page.items.size)
        val p = page.items[0]
        assertEquals("lv900000010", p.id)
        assertEquals("配信者", p.providerName)
        assertEquals(1_796_519_000_000L, p.beginMs)
        assertEquals(LiveProgramState.ON_AIR, p.state)
        assertTrue(page.hasNext) // 70 < 150
        assertTrue(LiveProgramListParser.parseRecent(body, pageIndex = 1)!!.hasNext) // 140 < 150
        assertFalse(LiveProgramListParser.parseRecent(body, pageIndex = 2)!!.hasNext)
        assertNull(LiveProgramListParser.parseRecent("""{"meta":{}}""", 0))
    }

    @Test
    fun searchItemsUseSecondsAndStatus() {
        val body = """{"meta":{"statusCode":200,"errorCode":"OK"},"data":{"totalCount":81,"programs":[
          {"nicoliveProgramId":"lv900000020","title":"終わった番組","listingThumbnail":"https://x/t.jpg","status":"ENDED",
           "beginTime":1796526241,"endTime":1796526243,"openTime":null,
           "timeshift":{"isPlayable":true,"isReservable":true},
           "supplier":{"name":"誰か","programProviderId":"5","icons":{"uri150x150":"https://i/5.jpg"}},
           "statistics":{"watchCount":0,"commentCount":0,"timeshiftReservationCount":null}},
          {"nicoliveProgramId":"lv900000021","title":"予定","status":"RELEASED","beginTime":1796600000,"supplier":{"name":"A"}}]}}"""
        val page = LiveProgramListParser.parseSearch(body, page = 1)!!
        assertEquals(listOf(LiveProgramState.ENDED, LiveProgramState.SCHEDULED), page.items.map { it.state })
        assertEquals(1_796_526_241_000L, page.items[0].beginMs)
        assertNull(page.items[1].thumbnailUrl)
        assertTrue(page.hasNext)                                   // 1*40 < 81
        assertTrue(LiveProgramListParser.parseSearch(body, 2)!!.hasNext)  // 80 < 81
        assertFalse(LiveProgramListParser.parseSearch(body, 3)!!.hasNext)
    }

    @Test
    fun pageLimitAnswerIsRecognised() {
        assertTrue(LiveProgramListParser.isPageLimit("""{"meta":{"statusCode":400,"errorCode":"PAGE_LIMIT_EXCEEDED"}}"""))
        assertFalse(LiveProgramListParser.isPageLimit("not json"))
    }

    @Test
    fun invalidIdsAreDropped() {
        val body = """{"meta":{},"data":[{"id":"lv1","title":"ok","liveCycle":"ON_AIR"},{"title":"no id"},{"id":"x/../y","title":"bad"}]}"""
        assertEquals(listOf("lv1"), LiveProgramListParser.parseRecent(body, 0)!!.items.map { it.id })
    }

    @Test
    fun notifyBoxMapsElapsedTimeAndIds() {
        val body = """{"meta":{"status":200},"data":{"total_page":2,"notifybox_content":[
          {"id":"lv900000030","title":"フォロー中の番組","thumbnail_url":"https://t/1.jpg","thumbnail_link_url":"https://live.nicovideo.jp/watch/lv900000030?ref=x",
           "community_name":"コミュ","elapsed_time":3725,"provider_type":"community"},
          {"id":"900000031","title":"数字だけの ID","thumbnail_url":"","community_name":"B","elapsed_time":-300}]}}"""
        val page = LiveProgramListParser.parseNotifyBox(body, page = 1, nowMs = now)!!
        assertEquals(listOf("lv900000030", "lv900000031"), page.items.map { it.id })
        val a = page.items[0]
        assertEquals("コミュ", a.providerName)
        assertEquals(LiveProgramState.ON_AIR, a.state)
        assertEquals(3725L, a.elapsedSec)
        assertEquals(now - 3_725_000, a.beginMs)
        assertEquals(LiveProgramState.SCHEDULED, page.items[1].state)
        assertNull(page.items[1].thumbnailUrl)
        assertTrue(page.hasNext)
        assertFalse(LiveProgramListParser.parseNotifyBox(body, 2, now)!!.hasNext)
        assertNull(LiveProgramListParser.parseNotifyBox("""{"data":{"other":[]}}""", 1, now))
        assertEquals(0, LiveProgramListParser.parseNotifyBox("""{"data":{"notifybox_content":[]}}""", 1, now)!!.items.size)
    }

    @Test
    fun followFindsTheFirstArrayOfObjects() {
        val inData = """{"meta":{},"data":{"programs":[{"id":"lv900000040","title":"A","liveCycle":"ON_AIR"}]}}"""
        assertEquals(listOf("lv900000040"), LiveProgramListParser.parseFollow(inData)!!.items.map { it.id })
        val direct = """{"meta":{},"data":[{"nicoliveProgramId":"lv900000041","title":"B","status":"ON_AIR"}]}"""
        assertEquals(listOf("lv900000041"), LiveProgramListParser.parseFollow(direct)!!.items.map { it.id })
        assertNull(LiveProgramListParser.parseFollow("""{"meta":{},"data":{"count":3}}"""))
        assertNull(LiveProgramListParser.parseFollow("<html>"))
    }

    private fun reservationsHtml(json: String): String {
        val esc = json.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
        return """<html><body><script id="embedded-data" data-props="$esc"></script></body></html>"""
    }

    @Test
    fun timeshiftReservationsShowTheStateOfEachItem() {
        val json = """{"site":{},"reservations":{"reservations":[
          {"id":"lv900000050","isActive":true,"program":{"title":"視聴できる","schedule":{"status":"ENDED","beginTime":"2026-12-05T21:00:00+09:00"}},
           "programProvider":{"name":"配信者A"},"thumbnail":{"huge":{"s1280x720":"https://t/a.jpg"}},
           "timeshiftSetting":{"status":"OPENED","endTime":"2026-12-10T23:59:00+09:00"},"timeshiftTicket":{"expireTime":"2026-12-10T23:59:00+09:00"}},
          {"id":"lv900000051","isActive":true,"program":{"title":"期限切れ","schedule":{"status":"ENDED","beginTime":"2026-11-01T21:00:00+09:00"}},
           "timeshiftSetting":{"status":"ENDED"}},
          {"id":"lv900000052","program":{"title":"まだ放送前","schedule":{"status":"RELEASED","beginTime":"2026-12-20T21:00:00+09:00"}}}]}}"""
        val items = LiveProgramListParser.parseTimeshiftReservations(reservationsHtml(json), now)!!
        assertEquals(3, items.size)
        assertEquals("視聴できる", items[0].title)
        assertEquals("配信者A", items[0].providerName)
        assertEquals("https://t/a.jpg", items[0].thumbnailUrl)
        assertEquals(LiveProgramState.ENDED, items[0].state)
        assertEquals(LiveTime.parseIso("2026-12-05T21:00:00+09:00"), items[0].beginMs)
        assertEquals("視聴可 ・ 12月10日(木) 23:59 まで", items[0].note)
        assertEquals("視聴期限切れ", items[1].note)
        assertEquals(LiveProgramState.SCHEDULED, items[2].state)
        assertNull(items[2].note)
    }

    @Test
    fun timeshiftReservationIdIsNeverTakenFromANumericReservationId() {
        val json = """{"reservations":{"reservations":[{"id":"12345","program":{"title":"x"}}]}}"""
        assertEquals(0, LiveProgramListParser.parseTimeshiftReservations(reservationsHtml(json), now)!!.size)
    }

    @Test
    fun timeshiftGuestAnswerIsAnEmptyListAndOtherPagesAreUnrecognised() {
        assertEquals(0, LiveProgramListParser.parseTimeshiftReservations(reservationsHtml("""{"reservations":{"reservations":[]}}"""), now)!!.size)
        assertNull(LiveProgramListParser.parseTimeshiftReservations(reservationsHtml("""{"site":{}}"""), now))
        assertNotNull(LiveProgramListParser.embeddedData(rankingHtml))
    }

    @Test
    fun timeAcceptsSecondsMillisAndIso() {
        fun t(s: String) = LiveProgramListParser.timeMs(kotlinx.serialization.json.JsonPrimitive(s))
        assertEquals(1_796_526_241_000L, LiveProgramListParser.timeMs(kotlinx.serialization.json.JsonPrimitive(1_796_526_241L)))
        assertEquals(1_796_526_241_000L, LiveProgramListParser.timeMs(kotlinx.serialization.json.JsonPrimitive(1_796_526_241_000L)))
        assertEquals(1_796_526_241_000L, t("1796526241"))
        assertNull(t("soon"))
        assertNull(LiveProgramListParser.timeMs(null))
    }

    @Test
    fun reservationThumbnailTriesKnownFieldsThenAnyImageLikeUrl() {
        fun thumb(item: String) = LiveProgramListParser.parseTimeshiftReservations(
            reservationsHtml("""{"reservations":{"reservations":[$item]}}"""), now,
        )!!.single().thumbnailUrl
        assertEquals("https://t/a.jpg", thumb("""{"id":"lv900000060","program":{"title":"x","thumbnail":{"small":"https://t/a.jpg"}}}"""))
        assertEquals("https://t/b.jpg", thumb("""{"id":"lv900000061","program":{"title":"x"},"thumbnailUrl":"https://t/b.jpg"}"""))
        // Unknown place, but the key path says screenshot; the provider icon next to it is never used.
        assertEquals(
            "https://t/c.jpg",
            thumb("""{"id":"lv900000062","programProvider":{"icons":{"uri150x150":"https://i/icon.jpg"}},"program":{"title":"x","media":{"screenshotUrl":"//t/c.jpg"}}}"""),
        )
        assertNull(thumb("""{"id":"lv900000063","program":{"title":"x"},"programProvider":{"icons":{"uri150x150":"https://i/icon.jpg"}}}"""))
    }

    @Test
    fun reservationKeyTreeHasKeysOnly() {
        val tree = LiveProgramListParser.reservationKeyTree(
            reservationsHtml("""{"reservations":{"reservations":[{"id":"lv1","program":{"title":"SECRET","schedule":{"status":"ENDED","x":{"deep":1}}},"tags":[{"a":1}]}]}}"""),
        )!!
        assertEquals("id,program{title,schedule{status,x{…}}},tags[{a}]", tree)
        assertFalse(tree.contains("SECRET"))
        assertNull(LiveProgramListParser.reservationKeyTree(reservationsHtml("""{"reservations":{"reservations":[]}}""")))
    }
}
