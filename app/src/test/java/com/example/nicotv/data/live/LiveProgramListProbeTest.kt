package com.example.nicotv.data.live

import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.remote.NicoEndpoints
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * LiveProgramRepository against the real service, guest only, one request at a time with a pause between them.
 * Skipped unless  ./gradlew --offline testDebugUnitTest -PliveApi=true --tests '*LiveProgramListProbe*' --rerun
 * The logged-in lists (follow / timeshift reservations) are checked only for their guest 401 answer.
 */
class LiveProgramListProbeTest {
    @Test
    fun guestLists() = runBlocking {
        assumeTrue("live API tests disabled (use -PliveApi=true)", System.getProperty("nicotv.liveApi") == "true")
        val client = OkHttpClient.Builder()
            .cookieJar(CookieStore(null))
            .connectTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", NicoEndpoints.USER_AGENT).build()) }
            .build()
        var unauthorized = 0
        val repo = LiveProgramRepository(client, onUnauthorized = { unauthorized++ })
        suspend fun pause() = kotlinx.coroutines.delay(1500)

        val popular = repo.popular(); println("popular: ${popular.items.size} first=${popular.items.firstOrNull()}")
        assertTrue(popular.items.isNotEmpty()); pause()
        val game1 = repo.category(LiveCategory.Game, 1); println("game p1: ${game1.items.size} hasNext=${game1.hasNext}")
        assertTrue(game1.items.isNotEmpty()); pause()
        val game2 = repo.category(LiveCategory.Game, 2); println("game p2: ${game2.items.size} overlap=${game2.items.map { it.id }.intersect(game1.items.map { it.id }.toSet()).size}"); pause()
        val onair = repo.search("ゲーム", LiveSearchKind.OnAir, 1); println("search onair: ${onair.items.size} hasNext=${onair.hasNext} first=${onair.items.firstOrNull()}")
        assertTrue(onair.items.isNotEmpty()); pause()
        val ts = repo.search("ゲーム", LiveSearchKind.Timeshift, 1); println("search ts: ${ts.items.size} first=${ts.items.firstOrNull()}")
        assertTrue(ts.items.isNotEmpty()); pause()
        for (call in listOf<suspend () -> Unit>({ repo.followed(1) }, { repo.timeshiftReservations() })) {
            try { call(); println("logged-in list answered for a guest?!") } catch (e: LiveException) { println("guest: ${e.message}") }
            pause()
        }
        println("onUnauthorized called $unauthorized times")
    }
}
