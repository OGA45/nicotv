package com.example.nicotv

import android.content.Context
import com.example.nicotv.data.auth.AccountStore
import com.example.nicotv.data.auth.AuthRepository
import com.example.nicotv.data.auth.CookieGenerationGuard
import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.auth.PrefsKeyValueStore
import com.example.nicotv.data.live.LiveEndpoints
import com.example.nicotv.data.live.LiveProgramRepository
import com.example.nicotv.data.live.LiveRepository
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.NicoEndpoints
import com.example.nicotv.data.remote.dto.toProfile
import com.example.nicotv.data.repo.UserRepository
import com.example.nicotv.data.repo.VideoRepository
import com.example.nicotv.diag.Diag
import com.example.nicotv.diag.DiagPaths
import com.example.nicotv.diag.Journal
import com.example.nicotv.diag.LogSnapshotter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Hand-written DI root. Get it from any composable with
 * `(LocalContext.current.applicationContext as NicoTvApp).container`.
 */
class AppContainer(context: Context) {

    /** Process-wide scope for work that must outlive screens (e.g. startup auth refresh). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Playback diagnostics journal on external app storage (see docs/DESIGN.md, `diag/`). Installed as [Diag.sink]. */
    val journal = Journal(dirProvider = { DiagPaths.dir(context) }, pid = android.os.Process.myPid()).also { Diag.sink = it }

    /** System-log snapshots (`logcat -d` into the diag folder; needs READ_LOGS granted from a PC). */
    val logSnapshots = LogSnapshotter(context)

    /** Accounts on this TV: metadata in `nicotv_accounts`, one cookie jar per account in `nicotv_cookies`. */
    val accountStore = AccountStore(
        metaKv = PrefsKeyValueStore(context, AccountStore.META_PREFS),
        jarKv = PrefsKeyValueStore(context, AccountStore.COOKIE_PREFS),
    )

    /**
     * THE cookie jar (user_session, domand_bid, nicosid, ...), pointed at the active account's storage (memory-only
     * guest jar when logged out). AuthRepository switches it between accounts.
     */
    val cookieStore = CookieStore(resolveInitial = { accountStore.load().activeId?.let(accountStore::jar) }).also { store ->
        // Load the account list (first start of this version: migrate) and the cookies off the main thread; any early
        // access just blocks on the same lock.
        appScope.launch(Dispatchers.IO) { store.preload() }
    }

    /**
     * THE shared client: cookie jar + browser User-Agent + X-Frontend-Id/Version on nicovideo.jp API hosts.
     * Reuse it for Media3 (`OkHttpDataSource.Factory(container.okHttpClient)`) and Coil (already wired in NicoTvApp).
     * Derive variants with `okHttpClient.newBuilder()` (shares pool/dispatcher/cookies).
     */
    val okHttpClient: OkHttpClient by lazy { buildClient() }

    private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieStore)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(NicoHeadersInterceptor)
        // Set-Cookie of a request that started before an account switch never reaches the new account's jar.
        .addInterceptor(cookieGuard.tagger)
        .addNetworkInterceptor(cookieGuard.guard)
        .build()

    private val cookieGuard by lazy { CookieGenerationGuard(cookieStore) }

    val api by lazy { NicoApi(okHttpClient) }

    val authRepository by lazy {
        AuthRepository(
            cookieStore = cookieStore,
            accountStore = accountStore,
            // /users/me with a given jar (login verification uses a temporary one, never the active account's).
            fetchProfile = { jar -> NicoApi(okHttpClient.newBuilder().cookieJar(jar).build()).me().data?.toProfile() },
            scope = appScope,
        )
    }
    val videoRepository by lazy { VideoRepository(api, authRepository) }
    val uploaderRepository by lazy { com.example.nicotv.data.repo.UploaderRepository(api) }
    val userRepository by lazy { UserRepository(api, onUnauthorized = authRepository::onUnauthorized) }
    /** ニコニコ生放送 (watch page, WebSocket / NDGR clients derived from [okHttpClient]). */
    val liveRepository by lazy { LiveRepository(okHttpClient) }
    /** ニコ生 program lists (人気 / カテゴリ / 検索 / フォロー中 / タイムシフト予約). */
    val liveProgramRepository by lazy { LiveProgramRepository(okHttpClient, onUnauthorized = authRepository::onUnauthorized) }

    private object NicoHeadersInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val req = chain.request()
            val b = req.newBuilder()
            if (req.header("User-Agent") == null) b.header("User-Agent", NicoEndpoints.USER_AGENT)
            // Live hosts use frontend id 9 (set per request where needed), never the video site's 6.
            if (NicoEndpoints.isApiHost(req.url.host) && !LiveEndpoints.isLiveHost(req.url.host)) {
                if (req.header(NicoEndpoints.HEADER_FRONTEND_ID) == null) {
                    b.header(NicoEndpoints.HEADER_FRONTEND_ID, NicoEndpoints.FRONTEND_ID)
                }
                if (req.header(NicoEndpoints.HEADER_FRONTEND_VERSION) == null) {
                    b.header(NicoEndpoints.HEADER_FRONTEND_VERSION, NicoEndpoints.FRONTEND_VERSION)
                }
                if (req.header("Accept-Language") == null) {
                    b.header("Accept-Language", NicoEndpoints.ACCEPT_LANGUAGE)
                }
            }
            return chain.proceed(b.build())
        }
    }
}
