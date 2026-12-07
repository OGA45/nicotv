package com.example.nicotv.data.live

import com.example.nicotv.data.live.LiveSocketMachine.Effect
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WebSocket message parsing (samples from docs/LIVE.md §2.2, tokens replaced) and the session state machine. */
class LiveProtocolTest {
    private val stream = """{"type":"stream","data":{"uri":"https://livedelivery.dlive.nicovideo.jp/hlsbid/playlists/x/y/multivariant/variant.m3u8?Policy=p&Signature=s","syncUri":"https://livedelivery.dlive.nicovideo.jp/sync","quality":"abr","availableQualities":["abr","super_high","1.5Mbps480p30fps","480kbps288p30fps","audio_high","audio_only"],"protocol":"hls","latency":null,"cookies":[{"name":"dlive_bid","value":"dummy-bid","domain":"nicovideo.jp","path":"/","secure":true,"expires":"Sat, 06 Dec 2036 02:43:38 GMT"}]}}"""
    private val messageServer = """{"type":"messageServer","data":{"viewUri":"https://mpn.live.nicovideo.jp/api/view/v4/TOKEN","vposBaseTime":"2026-12-06T10:00:00+09:00"}}"""

    @Test fun parsesServerMessages() {
        val s = LiveProtocol.parse(stream) as LiveServerMessage.Stream
        assertTrue(s.uri.startsWith("https://livedelivery.dlive.nicovideo.jp/"))
        assertEquals("abr", s.quality)
        assertEquals(6, s.availableQualities.size)
        assertEquals(StreamCookie("dlive_bid", "dummy-bid", "nicovideo.jp", "/", true), s.cookies.single())
        val cookie = s.cookies.single().toOkHttp()!!
        assertEquals("nicovideo.jp", cookie.domain)
        assertTrue(cookie.secure)

        val m = LiveProtocol.parse(messageServer) as LiveServerMessage.MessageServer
        assertEquals("https://mpn.live.nicovideo.jp/api/view/v4/TOKEN", m.viewUri)
        assertEquals(1_796_518_800_000L, m.vposBaseTimeMs)

        assertEquals(LiveServerMessage.Seat(30), LiveProtocol.parse("""{"type":"seat","data":{"keepIntervalSec":30}}"""))
        assertEquals(LiveServerMessage.Ping, LiveProtocol.parse("""{"type":"ping"}"""))
        assertEquals(
            LiveServerMessage.Statistics(2933, 5357),
            LiveProtocol.parse("""{"type":"statistics","data":{"viewers":2933,"comments":5357,"adPoints":61800,"giftPoints":3350}}"""),
        )
        assertEquals(
            LiveServerMessage.ServerTime(1_796_521_322_689L),
            LiveProtocol.parse("""{"type":"serverTime","data":{"currentMs":"2026-12-06T10:42:02.689+09:00"}}"""),
        )
        assertEquals(
            LiveServerMessage.Schedule(1_796_518_800_000L, 1_796_531_400_000L),
            LiveProtocol.parse("""{"type":"schedule","data":{"begin":"2026-12-06T10:00:00+09:00","end":"2026-12-06T13:30:00+09:00"}}"""),
        )
        assertEquals(LiveServerMessage.Disconnect("END_PROGRAM"), LiveProtocol.parse("""{"type":"disconnect","data":{"reason":"END_PROGRAM"}}"""))
        assertEquals(LiveServerMessage.Reconnect("tok", 10), LiveProtocol.parse("""{"type":"reconnect","data":{"audienceToken":"tok","waitTimeSec":10}}"""))
        assertEquals(LiveServerMessage.Error("CONNECT_ERROR"), LiveProtocol.parse("""{"type":"error","data":{"body":{"code":"CONNECT_ERROR"}}}"""))
        assertEquals(LiveServerMessage.Error("NOT_ON_AIR"), LiveProtocol.parse("""{"type":"error","data":{"code":"NOT_ON_AIR"}}"""))
        assertEquals(LiveServerMessage.Other("akashicMessageServer"), LiveProtocol.parse("""{"type":"akashicMessageServer","data":{}}"""))
        // Garbage and non-https URIs are not trusted.
        assertNull(LiveProtocol.parse("not json"))
        assertNull(LiveProtocol.parse("""{"data":{}}"""))
        assertEquals(LiveServerMessage.Other("stream"), LiveProtocol.parse("""{"type":"stream","data":{"uri":"http://x"}}"""))
    }

    @Test fun outgoingMessagesMatchTheOfficialShape() {
        val start = LiveJson.parseToJsonElement(LiveProtocol.startWatching("super_high", reconnect = false)).jsonObject
        assertEquals("startWatching", start["type"]!!.jsonPrimitive.content)
        val data = start["data"]!!.jsonObject
        val st = data["stream"]!!.jsonObject
        assertEquals("super_high", st["quality"]!!.jsonPrimitive.content)
        assertEquals("hls", st["protocol"]!!.jsonPrimitive.content)
        assertEquals("high", st["latency"]!!.jsonPrimitive.content)
        assertEquals("single_cookie", st["accessRightMethod"]!!.jsonPrimitive.content)
        assertEquals("false", st["chasePlay"]!!.jsonPrimitive.content)
        assertEquals("webSocket", data["room"]!!.jsonObject["protocol"]!!.jsonPrimitive.content)
        assertEquals("false", data["reconnect"]!!.jsonPrimitive.content)
        val change = LiveJson.parseToJsonElement(LiveProtocol.changeStream("normal")).jsonObject
        assertEquals("changeStream", change["type"]!!.jsonPrimitive.content)
        assertEquals("normal", change["data"]!!.jsonObject["quality"]!!.jsonPrimitive.content)
    }

    @Test fun normalSessionFlow() {
        val m = LiveSocketMachine("super_high")
        val open = m.onOpen().one<Effect.Send>()
        assertTrue(open.text.contains("\"startWatching\"") && open.text.contains("\"reconnect\":false"))
        assertEquals(listOf(Effect.KeepSeatEvery(30_000)), m.onText("""{"type":"seat","data":{"keepIntervalSec":30}}"""))
        assertEquals(listOf(Effect.Send(LiveProtocol.PONG)), m.onText("""{"type":"ping"}"""))
        val delivered = m.onText(stream).one<Effect.Deliver>()
        assertTrue(delivered.message is LiveServerMessage.Stream)
        assertEquals("abr", m.quality) // the server's answer wins
        assertTrue((m.onText(messageServer).one<Effect.Deliver>()).message is LiveServerMessage.MessageServer)
        assertEquals(emptyList<Effect>(), m.onText("""{"type":"akashicMessageServer","data":{}}"""))
        assertEquals(emptyList<Effect>(), m.onText("garbage"))
        // keepSeat interval is clamped to something sane.
        assertEquals(listOf(Effect.KeepSeatEvery(10_000)), m.onText("""{"type":"seat","data":{"keepIntervalSec":0}}"""))
        val changed = m.changeStream("normal")
        assertTrue(changed.one<Effect.Send>().text.contains("\"changeStream\""))
        assertEquals(Effect.StartStreamTimer(LiveSocketMachine.STREAM_TIMEOUT_MS), changed.one<Effect.StartStreamTimer>())
        assertEquals("normal", m.quality)
    }

    @Test fun changeStreamWaitsForTheFirstStreamOfAConnection() {
        val m = LiveSocketMachine("abr")
        // Not connected: only the quality startWatching will ask for changes.
        assertEquals(emptyList<Effect>(), m.changeStream("high"))
        assertTrue(m.onOpen().one<Effect.Send>().text.contains("\"high\""))
        // Connected but no stream yet: held back, sent once the stream arrives.
        assertEquals(emptyList<Effect>(), m.changeStream("super_high"))
        val onStream = m.onText(stream.replace("\"abr\"", "\"high\""))
        assertTrue(onStream.any { it is Effect.Deliver })
        assertTrue(onStream.one<Effect.Send>().text.contains("\"super_high\""))
        assertEquals("super_high", m.quality)
        // After a reconnect the held-back state starts over: nothing is sent before the new stream.
        m.onConnectionLost()
        assertEquals(emptyList<Effect>(), m.changeStream("normal"))
        assertTrue(m.onOpen().one<Effect.Send>().text.contains("\"normal\""))
        assertEquals(emptyList<Effect>(), m.changeStream("low"))
        m.onConnectionLost()
        // A change requested between startWatching and the stream survives the reconnect.
        assertTrue(m.onOpen().one<Effect.Send>().text.contains("\"low\""))
    }

    @Test fun refusedChangeStreamRevertsAndContinues() {
        val m = LiveSocketMachine("abr")
        m.onOpen()
        m.onText(stream)
        m.changeStream("super_high")
        val refused = m.onText("""{"type":"error","data":{"code":"INVALID_STREAM_QUALITY"}}""")
        assertTrue(refused.none { it is Effect.Stop })
        assertTrue(refused.contains(Effect.CancelStreamTimer))
        assertTrue(refused.any { it is Effect.ChangeRejected })
        assertEquals("abr", m.quality)
        // Still alive; no stream is awaited any more, so the timer cannot stop it.
        assertEquals(listOf(Effect.Send(LiveProtocol.PONG)), m.onText("""{"type":"ping"}"""))
        assertEquals(emptyList<Effect>(), m.onStreamTimeout())
        // An error that is not the answer to a change still stops.
        assertTrue(m.onText("""{"type":"error","data":{"code":"NO_PERMISSION"}}""").any { it is Effect.Stop })
    }

    @Test fun streamTimeoutStopsOnlyWhileAStreamIsAwaited() {
        val m = LiveSocketMachine("abr")
        assertEquals(emptyList<Effect>(), m.onStreamTimeout()) // not connected
        assertTrue(m.onOpen().any { it is Effect.StartStreamTimer })
        val stop = m.onStreamTimeout().one<Effect.Stop>()
        assertEquals("映像を取得できませんでした", stop.message)
        assertTrue(stop.retryable)

        val n = LiveSocketMachine("abr")
        n.onOpen()
        assertTrue(n.onText(stream).contains(Effect.CancelStreamTimer))
        assertEquals(emptyList<Effect>(), n.onStreamTimeout()) // a late timer after the stream does nothing
        n.changeStream("high") // e.g. the 401/403 refresh path
        assertTrue(n.onStreamTimeout().any { it is Effect.Stop })
        // A lost connection cancels the wait (the reconnect's startWatching starts a new one).
        val k = LiveSocketMachine("abr")
        k.onOpen()
        assertTrue(k.onConnectionLost().contains(Effect.CancelStreamTimer))
        assertEquals(emptyList<Effect>(), k.onStreamTimeout())
    }

    @Test fun failuresBackOffThenStopWithRetry() {
        val m = LiveSocketMachine("abr")
        m.onOpen()
        val delays = (1..3).map { (m.onConnectionLost().one<Effect.Reconnect>()) }
        assertEquals(listOf(2_000L, 5_000L, 10_000L), delays.map { it.delayMs })
        assertTrue(delays.all { it.refetchUrl && it.audienceToken == null })
        // A reconnect announces itself in startWatching.
        assertTrue((m.onOpen().one<Effect.Send>()).text.contains("\"reconnect\":true"))
        val stop = m.onConnectionLost().one<Effect.Stop>()
        assertTrue(stop.retryable)
        // Stopped: nothing more happens.
        assertEquals(emptyList<Effect>(), m.onText("""{"type":"ping"}"""))
        assertEquals(emptyList<Effect>(), m.onConnectionLost())
        assertEquals(emptyList<Effect>(), m.onOpen())
    }

    @Test fun aStreamResetsTheFailureCount() {
        val m = LiveSocketMachine("abr")
        m.onConnectionLost()
        m.onConnectionLost()
        m.onText(stream)
        assertEquals(0, m.failures)
        assertEquals(2_000L, (m.onConnectionLost().one<Effect.Reconnect>()).delayMs)
    }

    @Test fun serverRequestedReconnectUsesTheNewToken() {
        val m = LiveSocketMachine("abr", random = { 0.5 })
        val r = m.onText("""{"type":"reconnect","data":{"audienceToken":"NEW","waitTimeSec":10}}""").one<Effect.Reconnect>()
        assertEquals(11_000L, r.delayMs)
        assertEquals("NEW", r.audienceToken)
        assertEquals(false, r.refetchUrl)
        assertEquals(0, m.failures)
        // Short waits are raised to 3 s.
        val q = LiveSocketMachine("abr", random = { 0.0 })
        assertEquals(3_000L, (q.onText("""{"type":"reconnect","data":{"waitTimeSec":0}}""").one<Effect.Reconnect>()).delayMs)
    }

    @Test fun disconnectsAndErrors() {
        val end = LiveSocketMachine("abr").onText("""{"type":"disconnect","data":{"reason":"END_PROGRAM"}}""").one<Effect.Stop>()
        assertEquals("番組が終了しました", end.message)
        assertEquals(false, end.retryable)
        val takeover = LiveSocketMachine("abr").onText("""{"type":"disconnect","data":{"reason":"TAKEOVER"}}""").one<Effect.Stop>()
        assertTrue(takeover.message.contains("別の場所"))
        assertTrue(takeover.retryable)
        // PING_TIMEOUT only means the connection broke: reconnect.
        assertTrue(LiveSocketMachine("abr").onText("""{"type":"disconnect","data":{"reason":"PING_TIMEOUT"}}""").any { it is Effect.Reconnect })
        val err = LiveSocketMachine("abr").onText("""{"type":"error","data":{"code":"NO_PERMISSION"}}""").one<Effect.Stop>()
        assertEquals("この番組を視聴する権限がありません", err.message)
        assertTrue(LiveProtocol.disconnectMessage("SOMETHING_NEW").contains("SOMETHING_NEW"))
    }

    private inline fun <reified T : Effect> List<Effect>.one(): T = filterIsInstance<T>().single()
}
