package com.example.nicotv.data

import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.NicoEndpoints
import com.example.nicotv.data.remote.dto.toProfile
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

    /** Guest only: no accounts are ever stored. */
    private class MemKv : com.example.nicotv.data.auth.KeyValueStore {
        private val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun keys() = map.keys.toSet()
        override fun commit(key: String, value: String?): Boolean { apply(key, value); return true }
        override fun apply(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }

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
        val auth = com.example.nicotv.data.auth.AuthRepository(
            cookieStore = cookies,
            accountStore = com.example.nicotv.data.auth.AccountStore(MemKv(), MemKv()),
            fetchProfile = { jar -> NicoApi(client.newBuilder().cookieJar(jar).build()).me().data?.toProfile() },
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
        )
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
        val search = videos.search(com.example.nicotv.data.model.SearchQuery.Keyword("初音ミク"))
        println("search: total=${search.totalCount} hasNext=${search.hasNext} items=${search.items.size} first=${search.items.firstOrNull()?.title}")
        assertTrue(search.items.isNotEmpty())
        assertTrue((search.totalCount ?: 0) > 1000)
        Thread.sleep(500)

        // 2b. exact tag search (same response shape)
        val byTag = videos.search(com.example.nicotv.data.model.SearchQuery.Tag("VOCALOID"), pageSize = 8)
        println("tag search: total=${byTag.totalCount} items=${byTag.items.size}")
        assertTrue(byTag.items.isNotEmpty())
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

    @Test
    fun uploaderPages() = runBlocking {
        val uploaders = com.example.nicotv.data.repo.UploaderRepository(api)

        // Pick a real user and a real channel from today's rankings (sequential requests).
        val all = api.ranking("all", "24h").data!!.items
        val user = all.mapNotNull { it.owner }.first { it.id?.all(Char::isDigit) == true }
        Thread.sleep(500)
        val anime = api.ranking("anime", "24h").data!!.items
        val channel = anime.mapNotNull { it.owner }.first { it.id?.startsWith("ch") == true }
        println("user=${user.id} ${user.name} channel=${channel.id} ${channel.name}")
        Thread.sleep(500)

        // channel video -> watch data carries `channel` instead of `owner`
        val cv = anime.first { it.owner?.id == channel.id }
        val watch = videos.watch(cv.id!!)
        println("watch ${cv.id}: owner=${watch.owner}")
        assertEquals(com.example.nicotv.data.model.OwnerType.Channel, watch.owner?.type)
        assertEquals(channel.id, watch.owner?.id)
        Thread.sleep(500)

        // user profile
        val profile = uploaders.userProfile(user.id!!)
        println("profile: $profile")
        assertEquals(user.id, profile.id)
        assertTrue(profile.name.isNotBlank())
        Thread.sleep(500)

        // user videos: newest first, 2nd page, and another sort
        val p1 = uploaders.userVideos(user.id!!, com.example.nicotv.data.model.UploaderSort.Newest, 1, 10)
        println("user videos: total=${p1.totalCount} hasNext=${p1.hasNext} first=${p1.items.firstOrNull()?.title}")
        assertTrue(p1.items.isNotEmpty())
        assertTrue((p1.totalCount ?: 0) >= p1.items.size)
        assertTrue(p1.items.zipWithNext().all { (a, b) -> (a.registeredAt ?: "") >= (b.registeredAt ?: "") })
        assertTrue(p1.items.all { it.ownerId == user.id })
        Thread.sleep(500)
        val p2 = uploaders.userVideos(user.id!!, com.example.nicotv.data.model.UploaderSort.MostViewed, 2, 10)
        assertTrue(p2.items.zipWithNext().all { (a, b) -> a.viewCount >= b.viewCount })
        Thread.sleep(500)

        // channel videos (HTML list page; ch id redirects to the slug URL)
        val c1 = uploaders.channelVideos(channel.id!!, com.example.nicotv.data.model.UploaderSort.Newest, 1)
        println("channel: ${c1.profile} items=${c1.page.items.size} total=${c1.page.totalCount} hasNext=${c1.page.hasNext} first=${c1.page.items.firstOrNull()}")
        assertEquals(channel.name, c1.profile?.name)
        assertTrue(c1.page.items.isNotEmpty())
        assertTrue(c1.page.items.any { it.id == cv.id })
        assertTrue(c1.page.items.all { it.thumbnailUrl != null && it.title.isNotBlank() })
    }
}
