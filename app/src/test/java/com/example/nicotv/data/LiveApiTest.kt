package com.example.nicotv.data

import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.NicoEndpoints
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Hits the real niconico guest endpoints (sequentially, minimal). Only runs with
 *   ./gradlew testDebugUnitTest -PliveApi=true        (or env NICOTV_LIVE_API=true)
 * so plain `./gradlew test` never touches the network. Uses the real repositories on a bare
 * NicoApi + in-memory CookieStore, mirroring AppContainer's client setup.
 */
class LiveApiTest {

    private lateinit var cookies: CookieStore
    private lateinit var api: NicoApi
    private lateinit var videos: com.example.nicotv.data.repo.VideoRepository

    @Before
    fun setUp() {
        assumeTrue("live API tests disabled (use -PliveApi=true)", System.getProperty("nicotv.liveApi") == "true")
        cookies = CookieStore(null)
        val client = OkHttpClient.Builder()
            .cookieJar(cookies)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder().header("User-Agent", NicoEndpoints.USER_AGENT)
                if (NicoEndpoints.isApiHost(req.url.host)) {
                    b.header(NicoEndpoints.HEADER_FRONTEND_ID, NicoEndpoints.FRONTEND_ID)
                    b.header(NicoEndpoints.HEADER_FRONTEND_VERSION, NicoEndpoints.FRONTEND_VERSION)
                }
                chain.proceed(b.build())
            }
            .build()
        api = NicoApi(client)
        val auth = com.example.nicotv.data.auth.AuthRepository(api, cookies)
        videos = com.example.nicotv.data.repo.VideoRepository(api, auth)
    }

    @Test
    fun guestFlow() = runBlocking {
        // 1. ranking all / 24h
        val ranking = videos.ranking("all", com.example.nicotv.data.model.RankingTerm.Day)
        println("ranking: ${ranking.size} items, first=${ranking.firstOrNull()}")
        assertTrue(ranking.size >= 10)
        assertTrue(ranking.all { it.id.isNotBlank() && it.title.isNotBlank() })
        assertNotNull(ranking.first().thumbnailUrl)
        assertTrue(ranking.first().viewCount > 0)
        Thread.sleep(500)

        // 2. search
        val search = videos.search("初音ミク")
        println("search: total=${search.totalCount} hasNext=${search.hasNext} items=${search.items.size} first=${search.items.firstOrNull()?.title}")
        assertTrue(search.items.isNotEmpty())
        assertTrue((search.totalCount ?: 0) > 1000)
        Thread.sleep(500)

        // 3. watch v3_guest sm9
        val watch = videos.watch("sm9")
        println("watch: ${watch.videoId} '${watch.title}' owner=${watch.owner?.name} dur=${watch.durationSec}s views=${watch.viewCount}")
        println("  qualities=${watch.videoQualities.map { it.id + (if (it.isAvailable) "" else "(x)") }} default=${watch.defaultVideoQualityId} audios=${watch.audioQualities.map { it.id }}")
        println("  tags=${watch.tags.take(5)} commentServer=${watch.commentServer}")
        assertEquals("sm9", watch.videoId)
        assertTrue(watch.title.isNotBlank())
        assertNotNull(watch.defaultVideoQualityId)
        assertTrue(watch.watchTrackId.isNotBlank())
        Thread.sleep(500)

        // 4. access-rights -> master m3u8
        val master = videos.createHlsUrl(watch)
        println("master: $master")
        assertTrue(master.startsWith("https://"))
        assertNotNull("domand_bid cookie should be set by access-rights",
            cookies.loadForRequest(master.toHttpUrl()).firstOrNull { it.name == NicoEndpoints.COOKIE_DOMAND_BID })
        val masterText = api.getText(master)
        assertTrue(masterText.startsWith("#EXTM3U"))
        val masterUrl = master.toHttpUrl()

        // 5. pick a media playlist from the master (video variant first), fetch it, find the AES key URI
        val mediaUri = Regex("""URI="([^"]+)"""").findAll(masterText).map { it.groupValues[1] }
            .firstOrNull { !it.contains("key", ignoreCase = true) }
            ?: masterText.lines().first { it.isNotBlank() && !it.startsWith("#") }
        val mediaUrl = masterUrl.resolve(mediaUri)!!
        println("media playlist: $mediaUrl")
        Thread.sleep(300)
        val mediaText = api.getText(mediaUrl.toString())
        val keyUri = Regex("""#EXT-X-KEY:[^\n]*URI="([^"]+)"""").find(mediaText)?.groupValues?.get(1)
        println("key uri: $keyUri")
        assertNotNull("media playlist should have EXT-X-KEY", keyUri)
        Thread.sleep(300)
        val key = api.getBytes(mediaUrl.resolve(keyUri!!)!!.toString())
        assertEquals("AES-128 key must be 16 bytes", 16, key.size)
        Thread.sleep(500)

        // 6. comments
        val comments = videos.comments(watch)
        println("comments: ${comments.size}, first=${comments.firstOrNull()}")
        assertTrue(comments.isNotEmpty())
        assertTrue(comments.zipWithNext().all { (a, b) -> a.vposMs <= b.vposMs })
        Thread.sleep(500)

        // 7. error mapping: deleted video -> Japanese message
        try {
            videos.watch("sm1")
            throw AssertionError("sm1 should not be watchable")
        } catch (e: com.example.nicotv.data.model.NicoException.VideoUnavailable) {
            println("sm1 -> ${e.reasonCode}: ${e.message}")
            assertTrue(e.message!!.isNotBlank())
        }
    }
}
