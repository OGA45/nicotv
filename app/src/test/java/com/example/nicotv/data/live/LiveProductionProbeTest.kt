package com.example.nicotv.data.live

import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.remote.NicoEndpoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The production live classes (LiveRepository, LiveWatchSession, NdgrClient, CookieStore session cookies) against the
 * real service. Guest only, sequential, one seat held for at most ~35 s and closed. Skipped unless
 *   ./gradlew --offline testDebugUnitTest -PliveApi=true --tests '*LiveProductionProbe*' --rerun
 * NICOTV_LIVE_LV / NICOTV_TS_LV pick the programs (else the ranking's first free ON_AIR one / a search result).
 */
class LiveProductionProbeTest {
    private lateinit var cookies: CookieStore
    private lateinit var repo: LiveRepository
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        assumeTrue("live API tests disabled (use -PliveApi=true)", System.getProperty("nicotv.liveApi") == "true")
        cookies = CookieStore(null)
        // Same shape as AppContainer's shared client (cookie jar + browser UA; no X-Frontend-Id on live hosts).
        client = OkHttpClient.Builder()
            .cookieJar(cookies)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", NicoEndpoints.USER_AGENT).build()) }
            .build()
        repo = LiveRepository(client)
    }

    @Test
    fun liveSessionStreamAndComments() = runBlocking {
        val lv = System.getenv("NICOTV_LIVE_LV") ?: pickOnAir()
        val info = repo.watchInfo(lv)
        println("watchInfo: status=${info.status} provider=${info.providerType} vposBase=${info.vposBaseTimeMs} availability=${info.availability(System.currentTimeMillis())::class.simpleName}")
        assertEquals(LiveAvailability.Playable, info.availability(System.currentTimeMillis()))

        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        val streams = ConcurrentLinkedQueue<LiveServerMessage.Stream>()
        val chats = AtomicInteger()
        var view: String? = null
        var stopped: String? = null
        lateinit var session: LiveWatchSession
        session = LiveWatchSession(repo.webSocketClient, scope, refreshUrl = { repo.watchInfo(lv).webSocketUrl!! }, listener = object : LiveWatchSession.Listener {
            override fun onMessage(message: LiveServerMessage) {
                when (message) {
                    is LiveServerMessage.Stream -> {
                        println("stream quality=${message.quality} available=${message.availableQualities} cookies=${message.cookies.map { it.name }}")
                        cookies.addSessionCookies(message.cookies.mapNotNull { it.toOkHttp() })
                        streams += message
                        if (streams.size == 1) {
                            LiveQualities.best(message.availableQualities)?.let { session.changeStream(it) }
                        }
                    }
                    is LiveServerMessage.MessageServer -> if (view == null) {
                        view = message.viewUri
                        println("messageServer vposBase=${message.vposBaseTimeMs}")
                        scope.launch {
                            withTimeoutOrNull(22_000) {
                                repo.ndgr.runLive(message.viewUri) { b -> chats.addAndGet(b.chats.size) }
                            }
                        }
                    }
                    is LiveServerMessage.Statistics -> println("statistics $message")
                    else -> Unit
                }
            }
            override fun onStopped(message: String, retryable: Boolean) { stopped = message }
        })
        scope.launch { session.start(info.webSocketUrl!!, LiveQualities.INITIAL) }
        try {
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 30_000 && stopped == null) Thread.sleep(500)
        } finally {
            scope.launch { session.close() }.join()
            scope.cancel()
            executor.shutdown()
        }
        println("streams=${streams.size} chats=${chats.get()} stopped=$stopped")
        assertTrue("stream must arrive", streams.isNotEmpty())
        assertNotNull("messageServer must arrive", view)

        // dlive_bid reached the jar: the AES key of the last stream is readable through it.
        val master = streams.last().uri
        val variant = get(master).lines().first { it.isNotBlank() && !it.startsWith("#") }
        val mediaUrl = master.toHttpUrl().resolve(variant)!!
        val media = get(mediaUrl.toString())
        dumpPlaylist("master", get(master))
        dumpPlaylist("media", media)
        val keyUri = Regex("""#EXT-X-KEY:METHOD=AES-128,URI="([^"]+)"""").find(media)?.groupValues?.get(1)
        if (keyUri != null) {
            val code = client.newCall(Request.Builder().url(mediaUrl.resolve(keyUri)!!).build()).execute().use { it.code }
            println("key via CookieStore -> HTTP $code")
            assertEquals(200, code)
        }
    }

    /**
     * LL-HLS: how parts relate to their segment and to the AES-128 key (one seat, ~10 s). Decrypts a complete segment
     * and its parts with the playlist IV and prints the first box of each.
     */
    @Test
    fun llHlsPartsAndEncryption() = runBlocking {
        val lv = System.getenv("NICOTV_LIVE_LV") ?: pickOnAir()
        val info = repo.watchInfo(lv)
        assumeTrue(info.availability(System.currentTimeMillis()) == LiveAvailability.Playable)
        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        var stream: LiveServerMessage.Stream? = null
        val session = LiveWatchSession(repo.webSocketClient, scope, refreshUrl = { repo.watchInfo(lv).webSocketUrl!! }, listener = object : LiveWatchSession.Listener {
            override fun onMessage(message: LiveServerMessage) {
                if (message is LiveServerMessage.Stream && stream == null) {
                    cookies.addSessionCookies(message.cookies.mapNotNull { it.toOkHttp() })
                    stream = message
                }
            }
            override fun onStopped(message: String, retryable: Boolean) { println("stopped: $message") }
        })
        scope.launch { session.start(info.webSocketUrl!!, "super_low") }
        try {
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 10_000 && stream == null) Thread.sleep(200)
            val master = stream!!.uri
            val variant = get(master).lines().first { it.isNotBlank() && !it.startsWith("#") }
            val mediaUrl = master.toHttpUrl().resolve(variant)!!
            val media = get(mediaUrl.toString())
            val lines = media.lines()
            // The last full segment that also lists its parts, and the key in effect for it.
            val segIdx = lines.indices.last { i -> !lines[i].startsWith("#") && lines[i].isNotBlank() && lines.getOrNull(i - 2)?.startsWith("#EXT-X-PART") == true }
            val keyLine = lines.subList(0, segIdx).last { it.startsWith("#EXT-X-KEY:METHOD=AES-128") }
            val keyUrl = mediaUrl.resolve(Regex("""URI="([^"]+)"""").find(keyLine)!!.groupValues[1])!!
            val iv = Regex("""IV=0x([0-9A-Fa-f]+)""").find(keyLine)!!.groupValues[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val key = bytes(keyUrl.toString())
            println("key ${key.size} bytes, keyLines=${media.lines().filter { it.startsWith("#EXT-X-KEY") }.map { it.replace(Regex("""\?[^"]*"""), "?…") }}")
            val parts = lines.subList(0, segIdx).takeLastWhile { it.startsWith("#EXT-X-PART") || it.startsWith("#EXTINF") }
                .filter { it.startsWith("#EXT-X-PART") }
                .map { Regex("""URI="([^"]+)"""").find(it)!!.groupValues[1] }
            fun dec(b: ByteArray): ByteArray = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
            }.doFinal(b)
            fun boxes(b: ByteArray): String {
                val out = ArrayList<String>(); var o = 0
                while (o + 8 <= b.size && out.size < 12) {
                    val size = java.nio.ByteBuffer.wrap(b, o, 4).int.toLong() and 0xffffffffL
                    out += String(b, o + 4, 4, Charsets.ISO_8859_1).filter { it in ' '..'~' } + "(" + size + ")"
                    if (size < 8 || o + size > b.size) { out += "<past end ${b.size - o}>"; break }
                    o += size.toInt()
                }
                if (o == b.size) out += "<exact>"
                return out.joinToString(" ")
            }
            val seg = bytes(mediaUrl.resolve(lines[segIdx])!!.toString())
            println("segment ${seg.size} bytes (mod16=${seg.size % 16}); decrypted boxes: ${runCatching { boxes(dec(seg)) }.getOrElse { "FAIL $it" }}")
            val decParts = ArrayList<ByteArray>()
            for ((n, u) in parts.withIndex()) {
                val pb = bytes(mediaUrl.resolve(u)!!.toString())
                val d = runCatching { dec(pb) }
                println("part $n ${pb.size} bytes (mod16=${pb.size % 16}); decrypted boxes: ${d.map { boxes(it) }.getOrElse { "FAIL $it" }}; raw-plaintext? ${boxes(pb)}")
                d.getOrNull()?.let { decParts += it }
            }
            val joined = decParts.fold(ByteArray(0)) { a, b -> a + b }
            println("parts=${parts.size} concat(decrypted parts) == decrypted segment: ${runCatching { joined.contentEquals(dec(seg)) }.getOrNull()}")
            // Key rotation over ~45 s (plain polls every 1.5 s): which key the playlist assigns to each part / segment
            // (the last EXT-X-KEY above it, as HlsPlaylistParser does), and whether that changes between polls.
            val keyOf = HashMap<String, String>()
            var lastKeys = emptyList<String>()
            val t1 = System.currentTimeMillis()
            var polls = 0
            fun clean(l: String) = l.replace(Regex("""\?[^"\s]*"""), "?…").replace(Regex("""https://livedelivery[^"]*/"""), "")
            while (System.currentTimeMillis() - t1 < 45_000) {
                Thread.sleep(1_500)
                val m = get(mediaUrl.toString()).lines(); polls++
                var current = "none"
                val keysHere = ArrayList<String>()
                for (l in m) {
                    if (l.startsWith("#EXT-X-KEY")) { current = Regex("""/([0-9a-f-]{36})\.key""").find(l)?.groupValues?.get(1)?.take(8) ?: "none"; keysHere += current; continue }
                    val uri = when {
                        l.startsWith("#EXT-X-PART:") || l.startsWith("#EXT-X-PRELOAD-HINT") -> Regex("""URI="([^"?]+)""").find(l)?.groupValues?.get(1)
                        l.isNotBlank() && !l.startsWith("#") -> l.substringBefore('?')
                        else -> null
                    }?.substringAfterLast('/') ?: continue
                    val prev = keyOf.put(uri, current)
                    if (prev != null && prev != current) println("poll $polls: $uri was under key $prev, now under $current")
                }
                if (keysHere != lastKeys) {
                    println("poll $polls (t=${(System.currentTimeMillis() - t1) / 1000}s) keys=$keysHere; tail:")
                    m.takeLast(26).forEach { println("   " + clean(it)) }
                    lastKeys = keysHere
                }
            }
            println("polls=$polls; plain HLS view of the last poll:")
            com.example.nicotv.ui.live.player.LlHlsFilter.toPlainHls(get(mediaUrl.toString())).lines().takeLast(8).forEach { println("   " + clean(it)) }
        } finally {
            scope.launch { session.close() }.join()
            scope.cancel()
            executor.shutdown()
        }
    }

    private fun bytes(url: String): ByteArray = client.newCall(Request.Builder().url(url).build()).execute().use {
        check(it.isSuccessful) { "HTTP ${it.code}" }
        it.body.bytes()
    }

    @Test
    fun timeshiftWindowComments() = runBlocking {
        val lv = System.getenv("NICOTV_TS_LV") ?: pickTimeshift() ?: run { assumeTrue("no timeshift found", false); return@runBlocking }
        val info = repo.watchInfo(lv)
        val a = info.availability(System.currentTimeMillis())
        println("timeshift $lv: status=${info.status} isTimeshift=${info.isTimeshift} availability=${a::class.simpleName} ${a.message}")
        assumeTrue("not playable as guest", a == LiveAvailability.Playable)
        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        var server: LiveServerMessage.MessageServer? = null
        var stream: LiveServerMessage.Stream? = null
        val session = LiveWatchSession(repo.webSocketClient, scope, refreshUrl = { repo.watchInfo(lv).webSocketUrl!! }, listener = object : LiveWatchSession.Listener {
            override fun onMessage(message: LiveServerMessage) {
                if (message is LiveServerMessage.MessageServer) server = message
                if (message is LiveServerMessage.Stream) stream = message
            }
            override fun onStopped(message: String, retryable: Boolean) { println("stopped: $message") }
        })
        scope.launch { session.start(info.webSocketUrl!!, "super_low") }
        try {
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 10_000 && (server == null || stream == null)) Thread.sleep(200)
        } finally {
            scope.launch { session.close() }.join()
            scope.cancel()
            executor.shutdown()
        }
        val ms = server
        assertNotNull(ms)
        assertTrue(stream!!.uri.startsWith("https://"))
        val tsMaster = stream!!.uri
        val tsVariant = get(tsMaster).lines().first { it.isNotBlank() && !it.startsWith("#") }
        dumpPlaylist("timeshift media", get(tsMaster.toHttpUrl().resolve(tsVariant)!!.toString()), maxLines = 40)
        val base = ms!!.vposBaseTimeMs ?: info.vposBaseTimeMs!!
        val got = ArrayList<NdgrChat>()
        val next = repo.ndgr.fetchWindow(ms.viewUri, base / 1000 + 60, includePrevious = true, skipUntilMs = 0, NdgrClient.RecentIds()) { got += it.chats }
        println("timeshift window at +60 s: chats=${got.size} next=$next vpos range=${got.minOfOrNull { it.vpos }}..${got.maxOfOrNull { it.vpos }}")
        assertNotNull(next)
    }

    /** Prints a playlist without query strings / tokens (for docs and the filter's test fixture). */
    private fun dumpPlaylist(label: String, text: String, maxLines: Int = 120) {
        println("---- $label playlist ----")
        text.lines().take(maxLines).forEach { println(it.replace(Regex("""\?[^"\s]*"""), "?…")) }
        println("---- end ----")
    }

    private fun get(url: String): String = client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }

    private fun pickOnAir(): String {
        val html = get("https://live.nicovideo.jp/ranking")
        val ranking = LiveWatchPageParser.extractEmbeddedJson(html).obj("ranking")!!
        val all = (ranking["officialAndChannelPrograms"]!!.jsonArray + ranking["userPrograms"]!!.jsonArray)
            .mapNotNull { (it as? JsonObject)?.obj("value") }
        val v = all.first { it.str("status") == "ON_AIR" && it.bool("payment") != true && it.bool("isFollowerOnly") != true }
        Thread.sleep(500)
        return v.str("nicoliveProgramId")!!
    }

    private fun pickTimeshift(): String? {
        val url = "https://live.nicovideo.jp/front/api/pages/search/v1/programs?keyword=%E3%83%8B%E3%83%A5%E3%83%BC%E3%82%B9" +
            "&status=past&sortOrder=recentDesc&page=1&timeshiftIsAvailable=true&providerTypes=official&providerTypes=channel"
        val root = LiveJson.parseToJsonElement(get(url)).jsonObject
        Thread.sleep(500)
        return root.obj("data")?.arr("programs")?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { it.bool("payment") != true }?.str("nicoliveProgramId")
    }
}
