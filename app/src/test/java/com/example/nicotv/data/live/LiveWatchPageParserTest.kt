package com.example.nicotv.data.live

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** embedded-data -> LiveWatchInfo and every pre-play state, from a sanitized fixture (test resources live/). */
class LiveWatchPageParserTest {
    private val now = 1_796_520_000_000L // during the fixture program

    private val base: JsonObject = LiveJson.parseToJsonElement(
        javaClass.getResource("/live/embedded_onair.json")!!.readText(),
    ).jsonObject

    /** The watch page wraps the JSON HTML-escaped in a data attribute. */
    private fun html(json: JsonObject): String {
        val escaped = json.toString().replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
        return """<html><head></head><body><script id="embedded-data" data-props="$escaped"></script></body></html>"""
    }

    /** Copy of [o] with [value] at the dotted [path] (objects are created as needed). */
    private fun JsonObject.with(path: String, value: JsonElement): JsonObject {
        val keys = path.split('.')
        fun set(o: JsonObject, i: Int): JsonObject {
            val m = o.toMutableMap()
            m[keys[i]] = if (i == keys.lastIndex) value else set(o[keys[i]] as? JsonObject ?: JsonObject(emptyMap()), i + 1)
            return JsonObject(m)
        }
        return set(this, 0)
    }
    private fun JsonObject.with(path: String, v: String?) = with(path, v?.let(::JsonPrimitive) ?: JsonNull)
    private fun JsonObject.with(path: String, v: Boolean) = with(path, JsonPrimitive(v))
    private fun JsonObject.with(path: String, v: Long) = with(path, JsonPrimitive(v))

    private fun parse(o: JsonObject) = LiveWatchPageParser.parse(html(o), "lv0")

    @Test fun mapsOnAirProgram() {
        val i = parse(base)
        assertEquals("lv900000001", i.programId)
        assertEquals("テスト番組 <b>&</b> \"引用\"", i.title)
        assertEquals("テストチャンネル", i.providerName)
        assertEquals(LiveStatus.ON_AIR, i.status)
        assertEquals(1_796_518_800_000L, i.beginTimeMs)
        assertEquals(1_796_518_200_000L, i.vposBaseTimeMs)
        assertEquals(1_796_624_400_000L, i.endTimeMs)
        assertTrue(i.webSocketUrl!!.startsWith("wss://a.live2.nicovideo.jp/wsapi/v2/watch/1000?audience_token="))
        assertFalse(i.isLoggedIn)
        assertFalse(i.isTimeshift)
        assertEquals("premiumHigh", i.streamAllocationType)
        assertEquals(LiveAvailability.Playable, i.availability(now))
    }

    @Test fun missingFieldsDoNotCrash() {
        val i = LiveWatchPageParser.parse(html(JsonObject(emptyMap())), "lv123")
        assertEquals("lv123", i.programId)
        assertEquals("lv123", i.title)
        assertEquals(LiveStatus.UNKNOWN, i.status)
        assertNull(i.webSocketUrl)
        assertNull(i.vposBaseTimeMs)
        assertTrue(i.availability(now) is LiveAvailability.Unavailable)
        // Wrong types read as missing.
        val odd = parse(base.with("program.beginTime", "soon").with("site.relive.webSocketUrl", JsonPrimitive(5)))
        assertNull(odd.beginTimeMs)
        assertNull(odd.webSocketUrl)
    }

    @Test(expected = LiveException::class)
    fun pageWithoutEmbeddedDataThrows() {
        LiveWatchPageParser.parse("<html>メンテナンス中</html>", "lv1")
    }

    @Test fun notStarted() {
        val a = parse(base.with("program.status", "RELEASED").with("site.relive.webSocketUrl", "")).availability(now)
        assertTrue(a is LiveAvailability.NotStarted)
        assertEquals(1_796_518_800_000L, (a as LiveAvailability.NotStarted).beginTimeMs)
        assertTrue(a.message.startsWith("放送開始前です"))
    }

    private val ended = base.with("program.status", "ENDED").with("site.relive.webSocketUrl", "")
        .with("programTimeshift.publication.status", "Open")

    @Test fun endedWithoutTimeshift() {
        assertEquals(LiveAvailability.NoTimeshift, parse(ended.with("programTimeshift", JsonNull)).availability(now))
    }

    @Test fun timeshiftNotPublishedYetAndExpired() {
        assertEquals(
            LiveAvailability.TimeshiftNotPublished,
            parse(ended.with("programTimeshift.publication.status", "Before")).availability(now),
        )
        val expired = parse(ended.with("programTimeshift.publication.expireTime", 1_796_519_000L)).availability(now)
        assertTrue(expired is LiveAvailability.TimeshiftExpired)
    }

    @Test fun timeshiftNeedsReservation() {
        val needs = ended.with("programTimeshiftWatch.condition.needReservation", true)
            .with("userProgramTimeshiftWatch.status", "NoPermission")
        val guest = parse(needs).availability(now)
        assertTrue(guest is LiveAvailability.NeedsReservation && !guest.canReserve)
        assertTrue(guest.message.contains("ログイン"))
        val user = parse(needs.with("user.isLoggedIn", true)).availability(now)
        assertTrue(user is LiveAvailability.NeedsReservation && user.canReserve)
        val reserved = parse(needs.with("user.isLoggedIn", true).with("userProgramReservation.isReserved", true)).availability(now)
        assertTrue(reserved is LiveAvailability.ReservedNotStarted)
    }

    @Test fun playableTimeshift() {
        val i = parse(
            ended.with(
                "site.relive.webSocketUrl",
                "wss://a.live2.nicovideo.jp/wsapi/v2/watch/1000/timeshift?audience_token=anonymous-user-dummy",
            ),
        )
        assertTrue(i.isTimeshift)
        assertEquals(LiveAvailability.Playable, i.availability(now))
    }

    @Test fun paidLoginMemberFollowerRegion() {
        val blocked = base.with("site.relive.webSocketUrl", "")
        assertEquals(
            LiveAvailability.Paid,
            parse(blocked.with("programWatch.condition.payment", "Ticket").with("userProgramWatch.canWatch", false)).availability(now),
        )
        // A ticket holder is not "paid-blocked" (then it is whatever else applies).
        assertFalse(
            parse(blocked.with("programWatch.condition.payment", "Ticket").with("userProgramWatch.payment.hasTicket", true))
                .availability(now) is LiveAvailability.Paid,
        )
        assertEquals(LiveAvailability.LoginRequired, parse(blocked.with("programWatch.condition.needLogin", true)).availability(now))
        assertEquals(
            LiveAvailability.MemberOnly,
            parse(blocked.with("socialGroup.isPayChannel", true).with("userProgramWatch.canWatch", false)).availability(now),
        )
        assertEquals(LiveAvailability.FollowerOnly, parse(blocked.with("program.isFollowerOnly", true)).availability(now))
        assertEquals(
            LiveAvailability.RegionRestricted,
            parse(blocked.with("userProgramWatch.isCountryRestrictionTarget", true)).availability(now),
        )
        // Logged in: needLogin alone is not a blocker.
        assertFalse(
            parse(blocked.with("programWatch.condition.needLogin", true).with("user.isLoggedIn", true))
                .availability(now) is LiveAvailability.LoginRequired,
        )
    }

    @Test fun endpointsAndIds() {
        assertEquals("wss://x/watch/1?audience_token=a&frontend_id=9", LiveEndpoints.webSocketUrl("wss://x/watch/1?audience_token=a"))
        assertEquals("wss://x/watch/1?frontend_id=9", LiveEndpoints.webSocketUrl("wss://x/watch/1?frontend_id=9"))
        assertEquals(
            "wss://x/watch/1?audience_token=NEW&frontend_id=9",
            LiveEndpoints.withAudienceToken("wss://x/watch/1?audience_token=old_1_2&frontend_id=9", "NEW"),
        )
        assertTrue(LiveEndpoints.isValidProgramId("lv351955910"))
        assertFalse(LiveEndpoints.isValidProgramId("lv1/../x"))
        assertFalse(LiveEndpoints.isValidProgramId("sm9"))
        assertTrue(LiveEndpoints.isLiveHost("livedelivery.dlive.nicovideo.jp"))
        assertTrue(LiveEndpoints.isLiveHost("mpn.live.nicovideo.jp"))
        assertTrue(LiveEndpoints.isLiveHost("a.live2.nicovideo.jp"))
        assertFalse(LiveEndpoints.isLiveHost("nvapi.nicovideo.jp"))
    }

    @Test fun reservationAnswers() {
        assertEquals(LiveActionResult.Done, LiveRepository.reservationResult("POST", 200, """{"meta":{"status":200}}""", "x"))
        assertEquals(
            LiveActionResult.Done,
            LiveRepository.reservationResult("POST", 400, """{"meta":{"status":400,"errorCode":"DUPLICATED"}}""", "x"),
        )
        val guest = LiveRepository.reservationResult("POST", 401, """{"meta":{"status":401,"errorCode":"NOT_LOGGED_IN"}}""", "予約できませんでした")
        assertEquals(LiveActionResult.Failed("予約できませんでした：ログインが必要です（NOT_LOGGED_IN）"), guest)
        val forbidden = LiveRepository.reservationResult("PATCH", 403, """{"meta":{"status":403,"errorCode":"FORBIDDEN"}}""", "視聴を開始できませんでした")
        assertEquals(LiveActionResult.Failed("視聴を開始できませんでした：この操作は許可されていません（FORBIDDEN）"), forbidden)
        val custom = LiveRepository.reservationResult("POST", 400, """{"meta":{"errorCode":"OVER_LIMIT","errorMessage":"上限です"}}""", "予約できませんでした")
        assertEquals(LiveActionResult.Failed("予約できませんでした（上限です / OVER_LIMIT）"), custom)
        assertEquals(LiveActionResult.Failed("予約できませんでした（HTTP 500）"), LiveRepository.reservationResult("POST", 500, "<html>", "予約できませんでした"))
        // A redirect (expired login) or a 200 that is not the API's JSON is never success.
        assertTrue(LiveRepository.reservationResult("POST", 302, "", "x") is LiveActionResult.Failed)
        assertTrue(LiveRepository.reservationResult("POST", 200, "<html>login</html>", "x") is LiveActionResult.Failed)
        assertTrue(LiveRepository.reservationResult("PATCH", 200, """{"data":{}}""", "x") is LiveActionResult.Failed)
        assertTrue(LiveRepository.reservationResult("PATCH", 200, """{"meta":{"status":403}}""", "x") is LiveActionResult.Failed)
    }

    @Test fun isoTimesAndJstFormat() {
        assertEquals(1_796_518_800_000L, LiveTime.parseIso("2026-12-06T10:00:00+09:00"))
        assertEquals(1_796_518_800_000L, LiveTime.parseIso("2026-12-06T01:00:00Z"))
        assertEquals(1_796_518_800_123L, LiveTime.parseIso("2026-12-06T01:00:00.123Z"))
        assertEquals(1_796_518_800_000L, LiveTime.parseIso("2026-12-06T10:00:00+0900"))
        assertNull(LiveTime.parseIso("yesterday"))
        assertEquals("12月6日(日) 10:00", LiveTime.formatJst(1_796_518_800_000L))
        assertEquals(0L, LiveTime.daysFromCivil(1970, 1, 1))
    }

    @Test fun qualities() {
        val guest = listOf("abr", "super_high", "1.5Mbps480p30fps", "480kbps288p30fps", "audio_high", "audio_only")
        assertEquals("super_high", LiveQualities.best(guest))
        assertEquals("normal", LiveQualities.best(listOf("abr", "normal", "low", "super_low", "audio_high")))
        assertEquals("8Mbps1080p60fps", LiveQualities.best(listOf("abr", "super_high", "8Mbps1080p60fps", "6Mbps1080p30fps")))
        assertEquals("abr", LiveQualities.best(listOf("abr", "audio_only")))
        assertEquals("自動", LiveQualities.label("abr"))
        assertEquals("480p30（1.5Mbps）", LiveQualities.label("1.5Mbps480p30fps"))
    }
}
