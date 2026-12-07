package com.example.nicotv.data.auth

import android.content.Context
import com.example.nicotv.data.remote.NicoEndpoints
import com.example.nicotv.data.remote.dto.NicoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Backing storage for [CookieStore] (a single string blob). Kept tiny so the store is testable on the JVM. */
interface CookiePersistence {
    fun load(): String?
    fun save(blob: String?)
}

/** SharedPreferences-backed persistence (synchronous reads at startup, async writes). */
class PrefsCookiePersistence(context: Context) : CookiePersistence {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences("nicotv_cookies", Context.MODE_PRIVATE) }
    override fun load(): String? = prefs.getString(KEY, null)
    override fun save(blob: String?) {
        prefs.edit().apply { if (blob == null) remove(KEY) else putString(KEY, blob) }.apply()
    }

    private companion object { const val KEY = "cookies_v1" }
}

/**
 * Persistent OkHttp CookieJar. Domain/path/secure matching is delegated to OkHttp's [Cookie.matches], so a
 * `domand_bid` set by nvapi.nicovideo.jp with `Domain=nicovideo.jp` is sent to
 * delivery.domand.nicovideo.jp / asset.domand.nicovideo.jp, and `user_session` is never sent outside nicovideo.jp.
 * Pass `persistence = null` for a purely in-memory jar (unit tests).
 */
class CookieStore(private val persistence: CookiePersistence? = null) : CookieJar {

    private val lock = Any()
    private val cookies = ArrayList<Cookie>()
    /** Cookies handed to us outside Set-Cookie (live `stream.cookies` -> dlive_bid). Memory only, never persisted. */
    private val sessionCookies = ArrayList<Cookie>()

    private var loaded = false

    /**
     * Loads persisted cookies on first access (called under [lock]). Every accessor goes through this, so a request
     * can never observe the jar before the persisted cookies are in. [preload] triggers it off the main thread.
     */
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        persistence?.load()?.let { blob ->
            try {
                NicoJson.decodeFromString<List<StoredCookie>>(blob).forEach { s ->
                    s.toCookie()?.takeIf { !it.isExpired() && isHeaderSafe(it.name) && isHeaderSafe(it.value) }?.let(cookies::add)
                }
            } catch (_: Exception) {
                // Corrupt blob: start empty.
            }
        }
    }

    /** Forces the persisted cookies to load now (call from a background thread at startup). */
    fun preload() = synchronized(lock) { ensureLoaded() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
        ensureLoaded()
            cookies.forEach { add(it) }
            persist()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        ensureLoaded()
        val before = this.cookies.size
        this.cookies.removeAll { it.isExpired() }
        if (this.cookies.size != before) persist()
        sessionCookies.removeAll { it.isExpired() }
        val sent = this.cookies.filter { it.matches(url) }
        if (sessionCookies.isEmpty()) {
            sent
        } else {
            // A session cookie replaces a persisted one with the same name and domain (e.g. an old dlive_bid that
            // arrived via Set-Cookie): never send both.
            sent.filter { p -> sessionCookies.none { it.name == p.name && it.domain == p.domain } } +
                sessionCookies.filter { it.matches(url) }
        }
    }

    /**
     * Adds cookies that arrive outside an HTTP response, e.g. `dlive_bid` from the live WebSocket `stream` message
     * (needed for the live HLS AES key). Kept in memory only (a new one comes with every stream), not persisted.
     * Only header-safe cookies for nicovideo.jp (or its subdomains) are accepted; returns how many were added.
     */
    fun addSessionCookies(cookies: List<Cookie>): Int = synchronized(lock) {
        ensureLoaded()
        var added = 0
        for (c in cookies) {
            val d = c.domain.lowercase()
            val nico = d == NicoEndpoints.COOKIE_DOMAIN || d.endsWith("." + NicoEndpoints.COOKIE_DOMAIN)
            if (!nico || !isHeaderSafe(c.name) || !isHeaderSafe(c.value) || c.isExpired()) continue
            sessionCookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            sessionCookies.add(c)
            added++
        }
        added
    }

    /** Current `user_session` value or null. */
    fun getUserSession(): String? = synchronized(lock) {
        ensureLoaded()
        cookies.firstOrNull { it.name == NicoEndpoints.COOKIE_USER_SESSION && !it.isExpired() }?.value
    }

    fun hasUserSession(): Boolean = getUserSession() != null

    /**
     * Injects a `user_session` obtained elsewhere (WebView CookieManager / LAN paste page).
     * Accepts either the bare value or a "user_session=...; ..." cookie string.
     */
    fun setUserSession(value: String) {
        val v = extractUserSession(value) ?: throw IllegalArgumentException("invalid user_session")
        synchronized(lock) {
        ensureLoaded()
            val cookie = Cookie.Builder()
                .name(NicoEndpoints.COOKIE_USER_SESSION)
                .value(v)
                .domain(NicoEndpoints.COOKIE_DOMAIN)
                .path("/")
                .secure()
                .httpOnly()
                .expiresAt(System.currentTimeMillis() + SESSION_LIFETIME_MS)
                .build()
            add(cookie)
            persist()
        }
    }

    /** Removes only `user_session` (and its `user_session_secure` sibling), keeping e.g. nicosid. */
    fun clearUserSession() {
        synchronized(lock) {
        ensureLoaded()
            cookies.removeAll { it.name == NicoEndpoints.COOKIE_USER_SESSION || it.name == "user_session_secure" }
            persist()
        }
    }

    /** Removes every cookie (logout). */
    fun clear() {
        synchronized(lock) {
        ensureLoaded()
            cookies.clear()
            sessionCookies.clear()
            persist()
        }
    }

    private fun add(c: Cookie) {
        cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
        if (!c.isExpired()) cookies.add(c)
    }

    private fun persist() {
        val p = persistence ?: return
        if (cookies.isEmpty()) {
            p.save(null)
        } else {
            p.save(NicoJson.encodeToString(cookies.map(StoredCookie::from)))
        }
    }

    private fun Cookie.isExpired(): Boolean = expiresAt <= System.currentTimeMillis()

    @Serializable
    private data class StoredCookie(
        val name: String,
        val value: String,
        val expiresAt: Long,
        val domain: String,
        val path: String,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
    ) {
        fun toCookie(): Cookie? = try {
            Cookie.Builder().name(name).value(value).expiresAt(expiresAt).path(path)
                .apply {
                    if (hostOnly) hostOnlyDomain(domain) else domain(domain)
                    if (secure) secure()
                    if (httpOnly) httpOnly()
                }.build()
        } catch (_: IllegalArgumentException) {
            null
        }

        companion object {
            fun from(c: Cookie) =
                StoredCookie(c.name, c.value, c.expiresAt, c.domain, c.path, c.secure, c.httpOnly, c.hostOnly)
        }
    }

    companion object {
        /** niconico's user_session is valid for ~30 days; we keep it long and let /users/me decide. */
        private const val SESSION_LIFETIME_MS = 180L * 24 * 3600 * 1000

        private val SESSION_RE = Regex("""^[A-Za-z0-9_\-]{8,512}$""")
        private val USER_SESSION_RE = Regex("""(?:^|[;,\s])user_session=([^;\s]+)""")

        /** True when [s] can be put in a Cookie header (printable ASCII only; OkHttp throws otherwise). */
        internal fun isHeaderSafe(s: String): Boolean = s.all { it in '\u0021'..'\u007e' }

        /**
         * Accepts "abc", "user_session=abc", "a=b; user_session=abc; c=d". Returns null unless the result looks
         * like a real session value, so garbage never reaches the Cookie header.
         */
        fun extractUserSession(input: String): String? {
            val t = input.trim().removePrefix("Cookie:").trim()
            val v = (USER_SESSION_RE.find(t)?.groupValues?.get(1) ?: t).trim().trim('"')
            return v.takeIf { SESSION_RE.matches(it) }
        }
    }
}
