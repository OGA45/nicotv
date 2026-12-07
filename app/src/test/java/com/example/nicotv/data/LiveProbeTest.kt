package com.example.nicotv.data

import com.example.nicotv.data.remote.NicoEndpoints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Research probe for ニコニコ生放送 (live.nicovideo.jp). See docs/LIVE.md for the findings.
 * Guest only, sequential, and each WebSocket seat is held for at most ~90 s, then closed with 1000.
 *
 *   source ~/Android/env.sh
 *   ./gradlew --offline testDebugUnitTest -PliveApi=true --tests '*LiveProbe*'
 *   NICOTV_LIVE_LV=lv123 ./gradlew ... --rerun   # probe a specific ON_AIR program instead of the ranking's first one
 *   NICOTV_TS_LV=lv123   ./gradlew ... --rerun --tests '*LiveProbeTest.timeshiftSession'   # an ENDED program with timeshift
 *   NICOTV_QUALITY=super_high ... --tests '*LiveProbeTest.guestQualities'                  # what a guest gets instead
 * (`--rerun` matters: env vars are not task inputs, so Gradle would otherwise reuse the last result.)
 *
 * Tests: watchPageEmbeddedData, webSocketHlsAndComments (seat + LL-HLS + changeStream + NDGR live), withoutKeepSeat (90 s),
 * sameTokenTwoSockets, timeshiftSession (VOD HLS + NDGR ?at=<time>), guestQualities.
 *
 * Skipped unless -PliveApi=true (same gate as LiveApiTest). It asserts only the protocol facts the app
 * depends on; the rest is printed (tokens and URLs truncated) so the output can be compared with LIVE.md.
 *
 * Contains a minimal, hand-written protobuf reader for the NDGR comment streams
 * (schema: github.com/n-air-app/nicolive-comment-protobuf, MIT). It is the shape the app can reuse.
 */
class LiveProbeTest {

    private lateinit var jar: MemoryCookieJar
    private lateinit var client: OkHttpClient
    /** Same client without cookies, to check which HLS requests need them. */
    private lateinit var bareClient: OkHttpClient
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        assumeTrue("live API tests disabled (use -PliveApi=true)", System.getProperty("nicotv.liveApi") == "true")
        jar = MemoryCookieJar()
        val base = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS) // NDGR view/segment are long-polls (<= ~32 s)
            .pingInterval(0, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", NicoEndpoints.USER_AGENT).build())
            }
            .build()
        client = base.newBuilder().cookieJar(jar).build()
        bareClient = base
    }

    // ------------------------------------------------------------------------------------------
    // 1. Watch page -> embedded-data
    // ------------------------------------------------------------------------------------------

    @Test
    fun watchPageEmbeddedData() {
        val lv = pickOnAirProgram()
        val props = fetchEmbeddedData(lv)
        val program = props.obj("program")!!
        println("program.status=${program.str("status")} providerType=${program.str("providerType")} title=${program.str("title")}")
        println("  begin=${program.long("beginTime")} end=${program.long("endTime")} vposBaseTime=${program.long("vposBaseTime")} maxQuality=${program.obj("stream")?.str("maxQuality")}")
        println("  thumbnail.huge keys=${program.obj("thumbnail")?.obj("huge")?.keys}")
        val relive = props.obj("site")!!.obj("relive")!!
        val ws = relive.str("webSocketUrl")
        println("  site.relive.webSocketUrl=${redact(ws)} frontendId=${props.obj("site")?.get("frontendId")}")
        println("  userProgramWatch=${props.obj("userProgramWatch")?.let { o -> o.keys.filter { it != "regionName" }.associateWith { o[it] } }}")
        println("  programWatch=${props["programWatch"]} programTimeshift=${props["programTimeshift"]}")
        println("  user.isLoggedIn=${props.obj("user")?.get("isLoggedIn")} player.streamAllocationType=${props.obj("player")?.str("streamAllocationType")}")
        assertTrue("guest should get a websocket url for an ON_AIR public program", !ws.isNullOrBlank())
        assertTrue(ws!!.startsWith("wss://") && "audience_token=" in ws)
    }

    // ------------------------------------------------------------------------------------------
    // 2. WebSocket session + HLS + NDGR comments (one seat, <= ~75 s)
    // ------------------------------------------------------------------------------------------

    @Test
    fun webSocketHlsAndComments() {
        val lv = pickOnAirProgram()
        val props = fetchEmbeddedData(lv)
        val program = props.obj("program")!!
        val vposBaseTimeMs = program.long("vposBaseTime")!! * 1000
        val wsUrl = props.obj("site")!!.obj("relive")!!.str("webSocketUrl")!!
        Thread.sleep(500)

        val session = ProbeSocket(wsUrl + "&frontend_id=9")
        session.send(startWatching(quality = "abr", latency = "high"))
        val t0 = System.currentTimeMillis()
        val seenTypes = linkedMapOf<String, Int>()
        var keepIntervalMs = 30_000L
        var nextKeepSeatAt = Long.MAX_VALUE
        var streamCount = 0
        var changedStream = false
        var viewUri: String? = null
        val worker = WorkerThread()
        val chats = mutableListOf<NdgrChat>()

        try {
            while (System.currentTimeMillis() - t0 < 75_000) {
                val now = System.currentTimeMillis()
                if (now >= nextKeepSeatAt) {
                    session.send("""{"type":"keepSeat"}""")
                    log(t0, "-> keepSeat")
                    nextKeepSeatAt = now + keepIntervalMs
                }
                val ev = session.poll(500) ?: run {
                    if (worker.isDone && changedStream && System.currentTimeMillis() - t0 > 40_000) return@run "STOP"
                    null
                }
                if (ev == "STOP") break
                if (ev == null) continue
                if (ev.startsWith("#CLOSED") || ev.startsWith("#FAILURE")) { log(t0, ev); break }
                val msg = json.parseToJsonElement(ev).jsonObject
                val type = msg.str("type") ?: "?"
                seenTypes[type] = (seenTypes[type] ?: 0) + 1
                val data = msg.obj("data")
                when (type) {
                    "ping" -> {
                        session.send("""{"type":"pong"}"""); log(t0, "<- ping  -> pong")
                    }
                    "seat" -> {
                        keepIntervalMs = (data?.long("keepIntervalSec") ?: 30) * 1000
                        nextKeepSeatAt = System.currentTimeMillis() + keepIntervalMs
                        log(t0, "<- seat $data")
                    }
                    "stream" -> {
                        streamCount++
                        val uri = data!!.str("uri")!!
                        val cookies = data["cookies"]?.jsonArray ?: JsonArray(emptyList())
                        log(t0, "<- stream #$streamCount uri=${redact(uri)} quality=${data.str("quality")} " +
                            "availableQualities=${data["availableQualities"]} protocol=${data.str("protocol")} latency=${data["latency"]} " +
                            "cookies=${cookies.map { c -> c.jsonObject.let { "${it.str("name")}@${it.str("domain")}${it.str("path")} secure=${it["secure"]} expires=${it["expires"]}" } }} " +
                            "otherKeys=${data.keys - setOf("uri", "cookies", "availableQualities", "quality", "protocol", "latency")}")
                        cookies.forEach { jar.addFromStreamMessage(it.jsonObject) }
                        data.str("syncUri")?.takeIf { streamCount == 1 }?.let { sync ->
                            worker.submit {
                                client.newCall(Request.Builder().url(sync).build()).execute().use { r ->
                                    println("syncUri ${redact(sync)} -> HTTP ${r.code} ${r.header("Content-Type")} ${r.body.string().take(300)}")
                                }
                            }
                        }
                        val label = if (streamCount == 1) "initial(abr/high)" else "after changeStream(super_low/low)"
                        worker.submit { probeHls(uri, label) }
                        if (!changedStream) {
                            worker.submit {
                                Thread.sleep(500)
                                val change = """{"type":"changeStream","data":{"quality":"super_low","protocol":"hls","latency":"low","accessRightMethod":"single_cookie","chasePlay":false}}"""
                                session.send(change); log(t0, "-> $change")
                            }
                            changedStream = true
                        }
                    }
                    "messageServer" -> {
                        log(t0, "<- messageServer viewUri=${redact(data?.str("viewUri"))} vposBaseTime=${data?.str("vposBaseTime")} hashedUserId=${data?.str("hashedUserId")?.take(4)}… keys=${data?.keys}")
                        viewUri = data?.str("viewUri")
                        worker.submit { probeNdgr(viewUri!!, vposBaseTimeMs, chats) }
                    }
                    "disconnect", "error", "reconnect" -> log(t0, "<- $type $data")
                    else -> log(t0, "<- $type ${redactJson(data.toString()).take(300)}")
                }
            }
        } finally {
            session.close()
            worker.join(45_000)
        }
        println("message types seen: $seenTypes")
        println("chats decoded: ${chats.size}")
        assertTrue("seat must arrive", "seat" in seenTypes)
        assertTrue("stream must arrive", streamCount >= 1)
        assertNotNull("messageServer must arrive", viewUri)
        assertTrue("changeStream should yield a second stream message", streamCount >= 2)
    }

    // ------------------------------------------------------------------------------------------
    // 3. What if we never send keepSeat? (pong only; <= 90 s)
    // ------------------------------------------------------------------------------------------

    @Test
    fun withoutKeepSeat() {
        val lv = pickOnAirProgram()
        val wsUrl = fetchEmbeddedData(lv).obj("site")!!.obj("relive")!!.str("webSocketUrl")!!
        Thread.sleep(500)
        val session = ProbeSocket(wsUrl + "&frontend_id=9")
        session.send(startWatching(quality = "super_low", latency = "high", commentable = false))
        val t0 = System.currentTimeMillis()
        try {
            while (System.currentTimeMillis() - t0 < 90_000) {
                val ev = session.poll(1000) ?: continue
                if (ev.startsWith("#")) { log(t0, ev); break }
                val msg = json.parseToJsonElement(ev).jsonObject
                when (val type = msg.str("type")) {
                    "ping" -> { session.send("""{"type":"pong"}"""); log(t0, "<- ping -> pong (no keepSeat)") }
                    "seat", "disconnect", "error", "reconnect" -> log(t0, "<- $type ${msg["data"]}")
                    "stream" -> log(t0, "<- stream (uri omitted)")
                    else -> log(t0, "<- $type")
                }
                if (msg.str("type") == "disconnect") break
            }
        } finally {
            session.close()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 4. Same audience token on two sockets (guest analogue of "two viewers, one account"). <= 30 s
    // ------------------------------------------------------------------------------------------

    @Test
    fun sameTokenTwoSockets() {
        val lv = pickOnAirProgram()
        val wsUrl = fetchEmbeddedData(lv).obj("site")!!.obj("relive")!!.str("webSocketUrl")!!
        Thread.sleep(500)
        val t0 = System.currentTimeMillis()
        val a = ProbeSocket(wsUrl + "&frontend_id=9")
        a.send(startWatching(quality = "super_low", latency = "high", commentable = false))
        drain(a, "A", t0, 4_000)
        val b = ProbeSocket(wsUrl + "&frontend_id=9")
        b.send(startWatching(quality = "super_low", latency = "high", commentable = false))
        try {
            val end = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < end) {
                drain(a, "A", t0, 500)
                drain(b, "B", t0, 500)
            }
        } finally {
            a.close(); b.close()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 5. Timeshift (ENDED program whose watch page gives a .../timeshift WebSocket URL). <= ~60 s
    //    NICOTV_LIVE_LV must name such a program (e.g. a channel program with needReservation=false).
    // ------------------------------------------------------------------------------------------

    @Test
    fun timeshiftSession() {
        val lv = System.getenv("NICOTV_TS_LV")
        assumeTrue("set NICOTV_TS_LV=lv… (an ENDED program with a timeshift webSocketUrl)", lv != null)
        val props = fetchEmbeddedData(lv!!)
        val program = props.obj("program")!!
        val beginMs = program.long("beginTime")!! * 1000
        val endMs = program.long("endTime")!! * 1000
        val vposBaseTimeMs = program.long("vposBaseTime")!! * 1000
        println("status=${program.str("status")} begin=${Instant.ofEpochMilli(beginMs)} end=${Instant.ofEpochMilli(endMs)} vposBase=${Instant.ofEpochMilli(vposBaseTimeMs)}")
        println("programTimeshift=${props["programTimeshift"]} programTimeshiftWatch=${props["programTimeshiftWatch"]} userProgramTimeshiftWatch=${props["userProgramTimeshiftWatch"]} userProgramWatch.canWatch=${props.obj("userProgramWatch")?.get("canWatch")}")
        val wsUrl = props.obj("site")!!.obj("relive")!!.str("webSocketUrl")
        println("webSocketUrl=${redact(wsUrl)}")
        assumeTrue("no timeshift websocket for this program as guest", !wsUrl.isNullOrBlank())
        Thread.sleep(500)

        val session = ProbeSocket(wsUrl + "&frontend_id=9")
        session.send(startWatching(quality = "abr", latency = "high"))
        val t0 = System.currentTimeMillis()
        val worker = WorkerThread()
        val chats = mutableListOf<NdgrChat>()
        var gotStream = false
        try {
            while (System.currentTimeMillis() - t0 < 60_000) {
                val ev = session.poll(500)
                if (ev == null) { if (gotStream && worker.isDone && System.currentTimeMillis() - t0 > 15_000) break else continue }
                if (ev.startsWith("#")) { log(t0, ev); break }
                val msg = json.parseToJsonElement(ev).jsonObject
                val type = msg.str("type")
                val data = msg.obj("data")
                when (type) {
                    "ping" -> { session.send("""{"type":"pong"}"""); session.send("""{"type":"keepSeat"}"""); log(t0, "<- ping -> pong+keepSeat") }
                    "stream" -> {
                        gotStream = true
                        val uri = data!!.str("uri")!!
                        log(t0, "<- stream uri=${redact(uri)} quality=${data.str("quality")} availableQualities=${data["availableQualities"]} keys=${data.keys}")
                        data["cookies"]?.jsonArray?.forEach { jar.addFromStreamMessage(it.jsonObject) }
                        worker.submit { probeTimeshiftHls(uri) }
                    }
                    "messageServer" -> {
                        log(t0, "<- messageServer keys=${data?.keys} vposBaseTime=${data?.str("vposBaseTime")}")
                        val view = data!!.str("viewUri")!!
                        // Timeshift: ask the view API for the comments at "program position 60 s".
                        val atSec = (vposBaseTimeMs + 60_000) / 1000
                        worker.submit { probeNdgrAt(view, atSec, vposBaseTimeMs, chats) }
                    }
                    "disconnect", "error", "reconnect", "seat", "schedule", "serverTime", "eventState" -> log(t0, "<- $type $data")
                    else -> log(t0, "<- $type ${redactJson(data.toString()).take(200)}")
                }
            }
        } finally {
            session.close()
            worker.join(40_000)
        }
        println("timeshift chats decoded: ${chats.size}")
        assertTrue(gotStream)
    }

    private fun probeTimeshiftHls(masterUrl: String) {
        println("---- timeshift HLS ----")
        println("signed-URL policy: ${cloudFrontPolicySummary(masterUrl)}")
        for (start in listOf(null, "600.00")) {
            val url = if (start == null) masterUrl else "$masterUrl&start=$start"
            val master = getText(url)
            val variant = master.lines().first { it.isNotBlank() && !it.startsWith("#") }
            val mediaUrl = url.toHttpUrl().resolve(variant)!!
            val media = getText(mediaUrl.toString()).lines().filter { it.isNotBlank() }
            val extinf = media.filter { it.startsWith("#EXTINF") }.map { it.substringAfter(":").substringBefore(",").toDouble() }
            val pdts = media.filter { it.startsWith("#EXT-X-PROGRAM-DATE-TIME") }
            println("start=$start: master variants=${master.lines().count { it.startsWith("#EXT-X-STREAM-INF") }} " +
                "variant has start param=${"start=" in variant} media lines=${media.size} segments=${extinf.size} total=${"%.1f".format(extinf.sum())}s " +
                "ENDLIST=${media.any { it.startsWith("#EXT-X-ENDLIST") }} PLAYLIST-TYPE=${media.firstOrNull { it.startsWith("#EXT-X-PLAYLIST-TYPE") }} " +
                "PART-INF=${media.any { it.startsWith("#EXT-X-PART-INF") }} firstPDT=${pdts.firstOrNull()} lastPDT=${pdts.lastOrNull()} pdtCount=${pdts.size}")
            media.filter { it.startsWith("#EXT-X-") && !it.startsWith("#EXT-X-PROGRAM-DATE-TIME") && !it.startsWith("#EXT-X-PART:") }
                .distinctBy { it.substringBefore(":") }.forEach { println("   | " + redactLine(it)) }
            Thread.sleep(300)
        }
    }

    private fun probeNdgrAt(viewUri: String, atSec: Long, vposBaseTimeMs: Long, chats: MutableList<NdgrChat>) {
        println("---- timeshift NDGR view?at=$atSec (= vposBase+60s) ----")
        val started = System.currentTimeMillis()
        val entries = mutableListOf<NdgrEntry>()
        ndgrGet("$viewUri?at=$atSec") { input ->
            readDelimitedStream(input) { bytes ->
                val e = decodeEntry(bytes); entries += e
                println("  +${System.currentTimeMillis() - started}ms $e")
                entries.size < 12
            }
        }
        println("  view closed/stopped after ${System.currentTimeMillis() - started} ms, ${entries.size} entries")
        entries.filterIsInstance<NdgrEntry.Segment>().firstOrNull()?.let { seg ->
            val t = System.currentTimeMillis()
            var n = 0
            ndgrGet(seg.uri) { input ->
                readDelimitedStream(input) { bytes ->
                    val m = decodeMessage(bytes)
                    m.chat?.let { c ->
                        chats += c
                        if (n++ < 6) println("    chat vposMs=${c.vpos * 10L} (program+${(vposBaseTimeMs + c.vpos * 10L - vposBaseTimeMs) / 1000}s) meta.at=${Instant.ofEpochMilli(m.atMs)} $c")
                    }
                    true
                }
            }
            println("  timeshift segment fetched in ${System.currentTimeMillis() - t} ms (not a long-poll if fast), chats=${chats.size}")
        }
        entries.filterIsInstance<NdgrEntry.Backward>().firstOrNull()?.segmentUri?.let { uri ->
            val packed = client.newCall(ndgrRequest(uri)).execute().use { it.body.bytes() }
            val (msgs, next) = decodePackedSegment(packed)
            val c = msgs.mapNotNull { it.chat }
            println("  backward: ${msgs.size} messages, chats vpos range=${c.minOfOrNull { it.vpos }}..${c.maxOfOrNull { it.vpos }}, next=${next != null}")
        }
    }

    // ------------------------------------------------------------------------------------------
    // 6. Just the quality list a guest gets (seat held ~2 s). Compare with program.stream.maxQuality and
    //    player.streamAllocationType (premiumHigh | allHigh | single).
    // ------------------------------------------------------------------------------------------

    @Test
    fun guestQualities() {
        val lv = pickOnAirProgram()
        val props = fetchEmbeddedData(lv)
        println("maxQuality=${props.obj("program")?.obj("stream")?.str("maxQuality")} streamAllocationType=${props.obj("player")?.str("streamAllocationType")}")
        val ws = props.obj("site")!!.obj("relive")!!.str("webSocketUrl")!!
        Thread.sleep(500)
        val s = ProbeSocket(ws + "&frontend_id=9")
        val requested = System.getenv("NICOTV_QUALITY") ?: "abr" // e.g. super_high to see what a guest gets instead
        s.send(startWatching(quality = requested, latency = "high", commentable = false))
        try {
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end) {
                val ev = s.poll(200) ?: continue
                if (ev.startsWith("#")) { println(ev); break }
                val msg = json.parseToJsonElement(ev).jsonObject
                if (msg.str("type") in setOf("error", "disconnect")) { println("requested=$requested -> $ev"); break }
                if (msg.str("type") == "stream") { println("requested=$requested guest stream: quality=${msg.obj("data")?.str("quality")} availableQualities=${msg.obj("data")?.get("availableQualities")}"); break }
            }
        } finally { s.close() }
    }

    private fun drain(s: ProbeSocket, name: String, t0: Long, ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            val ev = s.poll(100) ?: continue
            if (ev.startsWith("#")) { log(t0, "$name $ev"); return }
            val msg = json.parseToJsonElement(ev).jsonObject
            val type = msg.str("type")
            if (type == "ping") s.send("""{"type":"pong"}""")
            log(t0, "$name <- $type ${if (type in setOf("seat", "disconnect", "error", "reconnect")) msg["data"] else ""}")
        }
    }

    // ------------------------------------------------------------------------------------------
    // HLS probe
    // ------------------------------------------------------------------------------------------

    private fun probeHls(masterUrl: String, label: String) {
        println("---- HLS [$label] ----")
        println("signed-URL policy of master: ${cloudFrontPolicySummary(masterUrl)}")
        val noCookie = bareClient.newCall(Request.Builder().url(masterUrl).build()).execute().use { it.code }
        println("master without cookies -> HTTP $noCookie")
        val master = getText(masterUrl)
        println(master.lines().filter { it.isNotBlank() }.joinToString("\n") { "  | " + redactLine(it) })
        val base = masterUrl.toHttpUrl()
        val variants = master.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        val mediaUrl = base.resolve(variants.first())!!
        val media = getText(mediaUrl.toString())
        val lines = media.lines().filter { it.isNotBlank() }
        println("media playlist (${lines.size} lines), head:")
        lines.take(14).forEach { println("  | " + redactLine(it)) }
        println("  | …")
        lines.takeLast(3).forEach { println("  | " + redactLine(it)) }
        val segs = lines.filter { !it.startsWith("#") }
        val extinf = lines.filter { it.startsWith("#EXTINF") }.map { it.substringAfter(":").substringBefore(",").toDouble() }
        val pdts = lines.filter { it.startsWith("#EXT-X-PROGRAM-DATE-TIME") }.map { java.time.OffsetDateTime.parse(it.substringAfter(":").let(::fixIsoOffset)).toInstant().toEpochMilli() }
        println("segments=${segs.size} extinf(min/max)=${extinf.minOrNull()}/${extinf.maxOrNull()} pdtCount=${pdts.size}")
        if (pdts.isNotEmpty() && extinf.isNotEmpty()) {
            val liveEdge = pdts.last() + (extinf.last() * 1000).toLong()
            println("wall clock - (last PDT + last EXTINF) = ${System.currentTimeMillis() - liveEdge} ms (live-edge lag of the playlist itself)")
        }
        lines.firstOrNull { it.startsWith("#EXT-X-KEY") && "AES-128" in it }?.let { key ->
            val uri = Regex("URI=\"([^\"]+)\"").find(key)?.groupValues?.get(1)
            if (uri != null) {
                val keyUrl = mediaUrl.resolve(uri)!!
                val c1 = bareClient.newCall(Request.Builder().url(keyUrl).build()).execute().use { it.code }
                val c2 = client.newCall(Request.Builder().url(keyUrl).build()).execute().use { "${it.code} ${it.body.bytes().size} bytes" }
                println("key ${redact(keyUrl.toString())}: without cookies -> $c1, with -> $c2")
            }
        }
        lines.firstOrNull { it.startsWith("#EXT-X-MAP") }?.let { println("init segment: ${redactLine(it)}") }
        val segUrl = mediaUrl.resolve(segs.last())!!
        val segNoCookie = bareClient.newCall(Request.Builder().url(segUrl).build()).execute().use { it.code }
        client.newCall(Request.Builder().url(segUrl).build()).execute().use { r ->
            val head = r.body.byteStream().readNBytesCompat(16)
            println("segment ${redact(segUrl.toString())}: HTTP ${r.code} (without cookies: $segNoCookie) content-type=${r.header("Content-Type")} " +
                "length=${r.header("Content-Length")} first bytes=${head.joinToString(" ") { "%02x".format(it) }} " +
                "(0x47=MPEG-TS sync, ....ftyp/styp/moof = fMP4)")
        }
    }

    // ------------------------------------------------------------------------------------------
    // NDGR probe: view?at=now -> next.at -> view?at=<next> -> segment -> ChunkedMessage
    // ------------------------------------------------------------------------------------------

    private fun probeNdgr(viewUri: String, vposBaseTimeMs: Long, chats: MutableList<NdgrChat>) {
        println("---- NDGR ----")
        var at = "now"
        var backwardDone = false
        var segmentsFetched = 0
        val deadline = System.currentTimeMillis() + 50_000
        while (segmentsFetched < 1 && System.currentTimeMillis() < deadline) {
            val started = System.currentTimeMillis()
            val entries = mutableListOf<NdgrEntry>()
            ndgrGet("$viewUri?at=$at") { input ->
                readDelimitedStream(input) { bytes ->
                    val e = decodeEntry(bytes)
                    entries += e
                    println("  view(at=$at) +${System.currentTimeMillis() - started}ms: $e")
                    // Once we have a live segment, fetch it now (it is a long-poll that streams until `until`).
                    if (e is NdgrEntry.Segment && !e.previous && at != "now" && segmentsFetched < 1) {
                        segmentsFetched++
                        fetchSegment(e.uri, vposBaseTimeMs, chats)
                    }
                    true
                }
            }
            println("  view(at=$at) closed after ${System.currentTimeMillis() - started} ms with ${entries.size} entries")
            if (!backwardDone) {
                entries.filterIsInstance<NdgrEntry.Backward>().firstOrNull()?.segmentUri?.let { uri ->
                    backwardDone = true
                    val packed = client.newCall(ndgrRequest(uri)).execute().use { it.body.bytes() }
                    val msgs = decodePackedSegment(packed)
                    println("  backward PackedSegment: ${packed.size} bytes, ${msgs.first.size} messages, next=${msgs.second?.let(::redact)}")
                    msgs.first.mapNotNull { it.chat }.takeLast(3).forEach { println("    past chat: $it") }
                }
            }
            val next = entries.filterIsInstance<NdgrEntry.Next>().lastOrNull() ?: break
            at = next.at.toString()
        }
    }

    private fun fetchSegment(uri: String, vposBaseTimeMs: Long, chats: MutableList<NdgrChat>) {
        val started = System.currentTimeMillis()
        var printed = 0
        ndgrGet(uri) { input ->
            readDelimitedStream(input) { bytes ->
                val m = decodeMessage(bytes)
                val recv = System.currentTimeMillis()
                when {
                    m.chat != null -> {
                        chats += m.chat
                        if (printed++ < 12) {
                            val vposWall = vposBaseTimeMs + m.chat.vpos * 10L
                            println("    chat recvAt-meta.at=${recv - m.atMs}ms meta.at-(vposBase+vpos*10)=${m.atMs - vposWall}ms ${m.chat}")
                        }
                    }
                    m.kind != "chat" && printed < 20 -> { printed++; println("    ${m.kind} ${m.detail}") }
                }
                true
            }
        }
        println("  segment stream closed after ${System.currentTimeMillis() - started} ms (${chats.size} chats so far)")
    }

    private fun ndgrRequest(url: String) = Request.Builder().url(url)
        .header("Origin", "https://live.nicovideo.jp")
        .header("Referer", "https://live.nicovideo.jp/")
        .header("Accept", "*/*")
        .build()

    private fun ndgrGet(url: String, body: (InputStream) -> Unit) {
        client.newCall(ndgrRequest(url)).execute().use { r ->
            if (!r.isSuccessful) { println("  NDGR ${redact(url)} -> HTTP ${r.code}"); return }
            body(r.body.byteStream())
        }
    }

    // ------------------------------------------------------------------------------------------
    // Minimal protobuf decoding (wire format only; field numbers from nicolive-comment-protobuf)
    // ------------------------------------------------------------------------------------------

    sealed interface NdgrEntry {
        data class Segment(val fromMs: Long, val untilMs: Long, val uri: String, val previous: Boolean = false) : NdgrEntry {
            override fun toString() = "${if (previous) "previous" else "segment"}(from=${Instant.ofEpochMilli(fromMs)}, until=${Instant.ofEpochMilli(untilMs)}, uri=${redact(uri)})"
        }
        data class Backward(val untilMs: Long, val segmentUri: String?, val snapshotUri: String?) : NdgrEntry {
            override fun toString() = "backward(until=${Instant.ofEpochMilli(untilMs)}, segment=${segmentUri?.let(::redact)}, snapshot=${snapshotUri?.let(::redact)})"
        }
        data class Next(val at: Long) : NdgrEntry
        data class Unknown(val field: Int) : NdgrEntry
    }

    data class NdgrChat(
        val no: Int, val vpos: Int, val content: String,
        val position: Int, val size: Int, val namedColor: Int?, val fullColor: Int?, val font: Int, val opacity: Int,
        val premium: Boolean, val anonymous: Boolean,
    ) {
        override fun toString() = "no=$no vpos=$vpos pos=${listOf("naka", "shita", "ue").getOrElse(position) { "$position" }} " +
            "size=${listOf("medium", "small", "big").getOrElse(size) { "$size" }} color=${fullColor?.let { "#%06x".format(it) } ?: namedColor} " +
            "font=$font opacity=$opacity premium=$premium 184=$anonymous text='${content.take(40)}'"
    }

    data class NdgrMessage(val id: String, val atMs: Long, val kind: String, val chat: NdgrChat?, val detail: String)

    class Pb(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
        fun more() = pos < end
        fun varint(): Long {
            var shift = 0; var r = 0L
            while (true) {
                val x = b[pos++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return r
                shift += 7
            }
        }
        fun tag(): Pair<Int, Int> { val t = varint().toInt(); return (t ushr 3) to (t and 7) }
        fun bytes(): ByteArray { val n = varint().toInt(); val r = b.copyOfRange(pos, pos + n); pos += n; return r }
        fun string() = String(bytes(), Charsets.UTF_8)
        fun sub(): Pb { val n = varint().toInt(); val r = Pb(b, pos, pos + n); pos += n; return r }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint(); 1 -> pos += 8; 2 -> { val n = varint().toInt(); pos += n }; 5 -> pos += 4
                else -> error("bad wire type $wire")
            }
        }
    }

    /** google.protobuf.Timestamp {1: seconds, 2: nanos} -> epoch ms */
    private fun timestampMs(p: Pb): Long {
        var s = 0L; var n = 0L
        while (p.more()) { val (f, w) = p.tag(); when (f) { 1 -> s = p.varint(); 2 -> n = p.varint(); else -> p.skip(w) } }
        return s * 1000 + n / 1_000_000
    }

    private fun firstString(p: Pb, field: Int): String? {
        var r: String? = null
        while (p.more()) { val (f, w) = p.tag(); if (f == field && w == 2) r = p.string() else p.skip(w) }
        return r
    }

    /** ChunkedEntry: 1 segment, 2 backward, 3 previous, 4 next */
    private fun decodeEntry(bytes: ByteArray): NdgrEntry {
        val p = Pb(bytes)
        while (p.more()) {
            val (f, w) = p.tag()
            when (f) {
                1, 3 -> {
                    val s = p.sub(); var from = 0L; var until = 0L; var uri = ""
                    while (s.more()) { val (g, x) = s.tag(); when (g) { 1 -> from = timestampMs(s.sub()); 2 -> until = timestampMs(s.sub()); 3 -> uri = s.string(); else -> s.skip(x) } }
                    return NdgrEntry.Segment(from, until, uri, previous = f == 3)
                }
                2 -> {
                    val s = p.sub(); var until = 0L; var seg: String? = null; var snap: String? = null
                    while (s.more()) { val (g, x) = s.tag(); when (g) { 1 -> until = timestampMs(s.sub()); 2 -> seg = firstString(s.sub(), 1); 3 -> snap = firstString(s.sub(), 1); else -> s.skip(x) } }
                    return NdgrEntry.Backward(until, seg, snap)
                }
                4 -> {
                    val s = p.sub(); var at = 0L
                    while (s.more()) { val (g, x) = s.tag(); if (g == 1) at = s.varint() else s.skip(x) }
                    return NdgrEntry.Next(at)
                }
                else -> { p.skip(w); return NdgrEntry.Unknown(f) }
            }
        }
        return NdgrEntry.Unknown(0)
    }

    /** ChunkedMessage: 1 meta{1 id, 2 at, 3 origin}, 2 message(NicoliveMessage), 4 state(NicoliveState), 5 signal */
    private fun decodeMessage(bytes: ByteArray): NdgrMessage {
        val p = Pb(bytes)
        var id = ""; var at = 0L; var kind = "empty"; var chat: NdgrChat? = null; var detail = ""
        while (p.more()) {
            val (f, w) = p.tag()
            when (f) {
                1 -> { val m = p.sub(); while (m.more()) { val (g, x) = m.tag(); when (g) { 1 -> id = m.string(); 2 -> at = timestampMs(m.sub()); else -> m.skip(x) } } }
                2 -> {
                    val m = p.sub()
                    while (m.more()) {
                        val (g, x) = m.tag()
                        when (g) {
                            1 -> { kind = "chat"; chat = decodeChat(m.sub()) }
                            20 -> { kind = "overflowed_chat"; detail = decodeChat(m.sub()).toString() }
                            7 -> { kind = "simple_notification"; detail = decodeFirstStringAnyField(m.sub()) }
                            23 -> { kind = "simple_notification_v2"; m.skip(x) }
                            8 -> { kind = "gift"; m.skip(x) }
                            9 -> { kind = "nicoad"; m.skip(x) }
                            else -> { kind = "message#$g"; m.skip(x) }
                        }
                    }
                }
                4 -> {
                    val s = p.sub(); val fields = mutableListOf<Int>()
                    while (s.more()) {
                        val (g, x) = s.tag(); fields += g
                        if (g == 1) { // Statistics {1 viewers, 2 comments, 3 ad_points, 4 gift_points, 6 timeshift_reservations}
                            val st = s.sub(); val vals = mutableMapOf<Int, Long>()
                            while (st.more()) { val (h, y) = st.tag(); if (y == 0) vals[h] = st.varint() else st.skip(y) }
                            detail += "statistics(viewers=${vals[1]}, comments=${vals[2]}, adPoints=${vals[3]}, giftPoints=${vals[4]}) "
                        } else s.skip(x)
                    }
                    kind = "state"; detail += "fields=$fields"
                }
                5 -> { kind = "signal"; detail = "signal=${p.varint()} (0=Flushed)" }
                else -> p.skip(w)
            }
        }
        return NdgrMessage(id, at, kind, chat, detail)
    }

    private fun decodeFirstStringAnyField(p: Pb): String {
        while (p.more()) { val (f, w) = p.tag(); if (w == 2) return "#$f '${p.string().take(40)}'" else p.skip(w) }
        return ""
    }

    /** Chat: 1 content, 2 name, 3 vpos, 4 account_status, 5 raw_user_id, 6 hashed_user_id, 7 modifier, 8 no */
    private fun decodeChat(p: Pb): NdgrChat {
        var content = ""; var vpos = 0; var no = 0; var premium = false; var rawUserId = 0L
        var pos = 0; var size = 0; var named: Int? = null; var full: Int? = null; var font = 0; var opacity = 0
        while (p.more()) {
            val (f, w) = p.tag()
            when (f) {
                1 -> content = p.string()
                3 -> vpos = p.varint().toInt()
                4 -> premium = p.varint() == 1L
                5 -> rawUserId = p.varint()
                8 -> no = p.varint().toInt()
                7 -> {
                    val m = p.sub()
                    while (m.more()) {
                        val (g, x) = m.tag()
                        when (g) {
                            1 -> pos = m.varint().toInt(); 2 -> size = m.varint().toInt()
                            3 -> named = m.varint().toInt()
                            4 -> { val c = m.sub(); var r = 0; var gg = 0; var bb = 0
                                while (c.more()) { val (h, y) = c.tag(); when (h) { 1 -> r = c.varint().toInt(); 2 -> gg = c.varint().toInt(); 3 -> bb = c.varint().toInt(); else -> c.skip(y) } }
                                full = (r shl 16) or (gg shl 8) or bb }
                            5 -> font = m.varint().toInt(); 6 -> opacity = m.varint().toInt()
                            else -> m.skip(x)
                        }
                    }
                }
                else -> p.skip(w) // 2 name, 6 hashed_user_id: not printed (privacy)
            }
        }
        return NdgrChat(no, vpos, content, pos, size, named, full, font, opacity, premium, anonymous = rawUserId == 0L)
    }

    /** PackedSegment (backward API, plain protobuf, not length-delimited): 1 messages[], 2 next{1 uri}, 3 snapshot{1 uri} */
    private fun decodePackedSegment(bytes: ByteArray): Pair<List<NdgrMessage>, String?> {
        val p = Pb(bytes); val msgs = mutableListOf<NdgrMessage>(); var next: String? = null
        while (p.more()) {
            val (f, w) = p.tag()
            when (f) { 1 -> msgs += decodeMessage(p.bytes()); 2 -> next = firstString(p.sub(), 1); else -> p.skip(w) }
        }
        return msgs to next
    }

    /** NDGR view/segment bodies are length-delimited protobuf streams: varint(len) + message, repeated. */
    private fun readDelimitedStream(input: InputStream, onMessage: (ByteArray) -> Boolean) {
        while (true) {
            var shift = 0; var len = 0L
            while (true) {
                val x = input.read()
                if (x < 0) return
                len = len or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) break
                shift += 7
            }
            val buf = input.readNBytesCompat(len.toInt())
            if (buf.size < len) return
            if (!onMessage(buf)) return
        }
    }

    // ------------------------------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------------------------------

    private fun startWatching(quality: String, latency: String, commentable: Boolean = true) =
        """{"type":"startWatching","data":{"stream":{"quality":"$quality","protocol":"hls","latency":"$latency","accessRightMethod":"single_cookie","chasePlay":false},"room":{"protocol":"webSocket","commentable":$commentable},"reconnect":false}}"""

    /** ON_AIR, free, not follower-only, from the ranking page (official/channel first). Env NICOTV_LIVE_LV overrides. */
    private fun pickOnAirProgram(): String {
        System.getenv("NICOTV_LIVE_LV")?.takeIf { it.startsWith("lv") }?.let { return it }
        val html = getText("https://live.nicovideo.jp/ranking")
        // The ranking page (like the watch page) carries <script id="embedded-data" data-props="…">; `ranking` is top level.
        // (The top page instead uses <script id="DAT-csr-data" data-value="…"> with everything under `props`.)
        val raw = Regex("""<script id="embedded-data" data-props="([^"]*)"""").find(html)!!.groupValues[1]
        val ranking = json.parseToJsonElement(unescapeHtml(raw)).jsonObject.obj("ranking")!!
        val candidates = (ranking["officialAndChannelPrograms"]!!.jsonArray + ranking["userPrograms"]!!.jsonArray)
            .map { it.jsonObject.obj("value")!! }
            .filter { it.str("status") == "ON_AIR" && it["payment"]?.jsonPrimitive?.booleanOrNull != true && it["isFollowerOnly"]?.jsonPrimitive?.booleanOrNull != true }
        val lv = candidates.first().str("nicoliveProgramId")!!
        println("picked $lv '${candidates.first().str("title")}' (${candidates.first().str("providerType")})")
        Thread.sleep(500)
        return lv
    }

    private fun fetchEmbeddedData(lv: String): JsonObject {
        val html = getText("https://live.nicovideo.jp/watch/$lv")
        val raw = Regex("""<script id="embedded-data" data-props="([^"]*)"""").find(html)!!.groupValues[1]
        return json.parseToJsonElement(unescapeHtml(raw)).jsonObject
    }

    private fun getText(url: String): String = client.newCall(Request.Builder().url(url).header("Accept-Language", "ja").build()).execute().use { r ->
        check(r.isSuccessful) { "GET ${redact(url)} -> HTTP ${r.code}" }
        r.body.string()
    }

    private class ProbeSocket(url: String) {
        val events = LinkedBlockingQueue<String>()
        private val closed = AtomicBoolean(false)
        private val ws: WebSocket
        init {
            val c = OkHttpClient.Builder().readTimeout(0, TimeUnit.SECONDS).build()
            ws = c.newWebSocket(
                Request.Builder().url(url)
                    .header("Origin", "https://live.nicovideo.jp")
                    .header("User-Agent", NicoEndpoints.USER_AGENT)
                    .build(),
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) { events.put(text) }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { events.put("#CLOSED code=$code reason=$reason"); webSocket.close(1000, null) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (!closed.get()) events.put("#FAILURE $t http=${response?.code}") }
                })
        }
        fun send(text: String) = ws.send(text)
        fun poll(ms: Long): String? = events.poll(ms, TimeUnit.MILLISECONDS)
        fun close() { closed.set(true); ws.close(1000, "bye") }
    }

    /** Runs HLS / NDGR probes off the WebSocket loop so keepSeat / pong timing stays honest. */
    private class WorkerThread {
        private val q = LinkedBlockingQueue<() -> Unit>()
        @Volatile private var busy = false
        private val t = Thread {
            while (true) {
                val job = try { q.poll(200, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { return@Thread } ?: continue
                busy = true
                try { job() } catch (e: InterruptedException) { return@Thread } catch (e: Throwable) { println("worker error: $e") } finally { busy = false }
            }
        }.apply { isDaemon = true; start() }
        fun submit(job: () -> Unit) = q.put(job)
        val isDone get() = !busy && q.isEmpty()
        fun join(ms: Long) { val end = System.currentTimeMillis() + ms; while (!isDone && System.currentTimeMillis() < end) Thread.sleep(200); t.interrupt() }
    }

    class MemoryCookieJar : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { c -> this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }; this.cookies += c }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl) = cookies.filter { it.matches(url) }
        /** `stream.cookies[]` = {name, value, domain, path, secure, expires?...} -> an OkHttp cookie (what Media3's OkHttp source will send). */
        fun addFromStreamMessage(o: JsonObject) {
            val domain = o.str("domain")!!.trimStart('.')
            val b = Cookie.Builder().name(o.str("name")!!).value(o.str("value")!!).domain(domain).path(o.str("path") ?: "/")
            if (o["secure"]?.jsonPrimitive?.booleanOrNull == true) b.secure()
            saveFromResponse("https://$domain/".toHttpUrl(), listOf(b.build()))
        }
    }

    companion object {
        private fun log(t0: Long, s: String) = println("[%6.1fs] %s".format((System.currentTimeMillis() - t0) / 1000.0, s))

        /** Keep scheme/host, shorten every path segment and query value longer than 12 chars. */
        fun redact(url: String?): String {
            if (url == null) return "null"
            val m = Regex("^([a-z]+://[^/?]+)([^?]*)(\\?.*)?$").find(url) ?: return url.take(24) + "…"
            val path = m.groupValues[2].split('/').joinToString("/") { if (it.length > 12) it.take(6) + "…" else it }
            val q = m.groupValues[3].removePrefix("?").takeIf { it.isNotEmpty() }?.split('&')?.joinToString("&", "?") {
                val k = it.substringBefore('='); val v = it.substringAfter('=', "")
                if (v.length > 12) "$k=${v.take(6)}…" else it
            } ?: ""
            return m.groupValues[1] + path + q
        }

        /** CloudFront canned/custom policy (base64 with -_~) -> its DateLessThan, i.e. how long the signed URL lives. */
        fun cloudFrontPolicySummary(url: String): String {
            val policy = url.toHttpUrl().queryParameter("Policy") ?: return "no Policy param"
            val decoded = String(java.util.Base64.getDecoder().decode(policy.replace('-', '+').replace('_', '=').replace('~', '/')))
            val until = Regex("\"AWS:EpochTime\"\\s*:\\s*(\\d+)").findAll(decoded).map { it.groupValues[1].toLong() }.toList()
            return "epochTimes=$until (now=${System.currentTimeMillis() / 1000}) resource=${Regex("\"Resource\"\\s*:\\s*\"([^\"]+)\"").find(decoded)?.groupValues?.get(1)?.let(::redact)}"
        }

        /** Redact every URL inside a JSON string (e.g. akashicMessageServer.viewUri). */
        fun redactJson(s: String): String = s.replace(Regex("(wss?|https?)://[^\"\\s]+")) { redact(it.value) }

        private fun redactLine(line: String): String =
            if (line.startsWith("#")) line.replace(Regex("URI=\"([^\"]+)\"")) { "URI=\"${redact(it.groupValues[1])}\"" } else redact(line)

        private fun fixIsoOffset(s: String) = s.replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")

        private fun unescapeHtml(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

        private fun InputStream.readNBytesCompat(n: Int): ByteArray {
            val out = ByteArrayOutputStream(n.coerceAtMost(1 shl 20)); val buf = ByteArray(8192); var left = n
            while (left > 0) { val r = read(buf, 0, minOf(buf.size, left)); if (r < 0) break; out.write(buf, 0, r); left -= r }
            return out.toByteArray()
        }

        private fun JsonObject.obj(k: String): JsonObject? = (this[k] as? JsonObject)
        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
        @Suppress("unused") private fun JsonElement.o() = jsonObject
    }
}
