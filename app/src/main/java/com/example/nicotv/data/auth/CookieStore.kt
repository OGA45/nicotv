package com.example.nicotv.data.auth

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
    /** Asynchronous write (used for every cookie change). */
    fun save(blob: String?)
    /** Synchronous write (account switches / logins). Returns false when it did not reach the disk. */
    fun saveNow(blob: String?): Boolean {
        save(blob)
        return true
    }
}

/** One cookie jar stored under [key] of a [KeyValueStore] (e.g. `cookies_acct_<localId>` in `nicotv_cookies`). */
class KeyCookiePersistence(private val kv: KeyValueStore, val key: String) : CookiePersistence {
    override fun load(): String? = kv.get(key)
    override fun save(blob: String?) = kv.apply(key, blob)
    override fun saveNow(blob: String?): Boolean = kv.commit(key, blob)
}

/**
 * Persistent OkHttp CookieJar. Domain/path/secure matching is delegated to OkHttp's [Cookie.matches], so a
 * `domand_bid` set by nvapi.nicovideo.jp with `Domain=nicovideo.jp` is sent to
 * delivery.domand.nicovideo.jp / asset.domand.nicovideo.jp, and `user_session` is never sent outside nicovideo.jp.
 * Pass `persistence = null` for a purely in-memory jar (unit tests, login verification, the logged-out guest jar).
 *
 * Accounts: the app keeps ONE instance (the shared OkHttpClient, Media3 and Coil all hold it) and points it at the
 * active account's jar with [switchTo]. [resolveInitial], if given, picks the initial persistence on first access
 * (it runs the account metadata load / migration, so it happens on the preload thread, not on the main thread).
 */
class CookieStore(
    private var persistence: CookiePersistence? = null,
    private var resolveInitial: (() -> CookiePersistence?)? = null,
) : CookieJar {

    private val lock = Any()
    private val cookies = ArrayList<Cookie>()
    /** Cookies handed to us outside Set-Cookie (live `stream.cookies` -> dlive_bid). Memory only, never persisted. */
    private val sessionCookies = ArrayList<Cookie>()

    private var loaded = false

    /**
     * Incremented by every [switchTo] (to an account or to the guest jar). [CookieGenerationGuard] drops the
     * Set-Cookie of a response whose request started under an older generation, so it can not land in the jar of
     * the account switched in meanwhile.
     */
    @Volatile
    var generation: Long = 0L
        private set

    /**
     * Loads persisted cookies on first access (called under [lock]). Every accessor goes through this, so a request
     * can never observe the jar before the persisted cookies are in. [preload] triggers it off the main thread.
     */
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        resolveInitial?.let { resolve ->
            resolveInitial = null
            persistence = try {
                resolve()
            } catch (_: Exception) {
                null // never touch storage we could not resolve: run as a guest jar this time
            }
        }
        persistence?.load()?.let { cookies += decodeBlob(it) }
    }

    /** Forces the persisted cookies to load now (call from a background thread at startup). */
    fun preload() = synchronized(lock) { ensureLoaded() }

    /**
     * Atomically points this jar at another account's storage ([target], or null for the memory-only guest jar).
     * Clears the in-memory cookies and the session cookies, then loads [target]'s cookies; or, when [replaceWith]
     * is given, replaces [target]'s stored jar with that blob (written synchronously, under the lock, so no response
     * can persist the old cookies in between).
     */
    fun switchTo(target: CookiePersistence?, replaceWith: String? = null): Boolean = synchronized(lock) {
        generation++
        loaded = true
        resolveInitial = null
        persistence = target
        cookies.clear()
        sessionCookies.clear()
        if (replaceWith != null) {
            cookies += decodeBlob(replaceWith)
            target?.saveNow(encode()) ?: true
        } else {
            target?.load()?.let { cookies += decodeBlob(it) }
            true
        }
    }

    /** The persistent cookies as a storage blob (null when empty). Used to copy a verified login into an account. */
    fun exportBlob(): String? = synchronized(lock) {
        ensureLoaded()
        cookies.removeAll { it.isExpired() }
        encode()
    }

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
        persistence?.save(encode())
    }

    private fun encode(): String? =
        if (cookies.isEmpty()) null else NicoJson.encodeToString(cookies.map(StoredCookie::from))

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

        private fun Cookie.isExpired(now: Long = System.currentTimeMillis()): Boolean = expiresAt <= now

        /** Valid, unexpired, header-safe cookies of a stored blob (empty for a corrupt blob). */
        private fun decodeBlob(blob: String, now: Long = System.currentTimeMillis()): List<Cookie> = try {
            NicoJson.decodeFromString<List<StoredCookie>>(blob).mapNotNull { s ->
                s.toCookie()?.takeIf { !it.isExpired(now) && isHeaderSafe(it.name) && isHeaderSafe(it.value) }
            }
        } catch (_: Exception) {
            emptyList() // Corrupt blob: start empty.
        }

        /** The unexpired `user_session` value of a stored jar blob, or null (no I/O). */
        fun userSessionOf(blob: String?, now: Long = System.currentTimeMillis()): String? =
            blob?.let { b -> decodeBlob(b, now).firstOrNull { it.name == NicoEndpoints.COOKIE_USER_SESSION }?.value }

        /** True when a stored jar blob holds an unexpired `user_session` (no I/O). */
        fun blobHasUserSession(blob: String?, now: Long = System.currentTimeMillis()): Boolean =
            userSessionOf(blob, now) != null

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
