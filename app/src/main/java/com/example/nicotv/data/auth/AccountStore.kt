package com.example.nicotv.data.auth

import android.content.Context
import android.util.Log
import com.example.nicotv.data.model.AuthState
import com.example.nicotv.data.remote.dto.NicoJson
import com.example.nicotv.diag.Diag
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.UUID

/** Tiny string key/value storage (SharedPreferences in the app, a map in unit tests). */
interface KeyValueStore {
    fun get(key: String): String?
    fun keys(): Set<String>
    /** Synchronous write; null removes. Returns false when it did not reach the disk. */
    fun commit(key: String, value: String?): Boolean
    /** Asynchronous write (visible at once, on disk soon); null removes. */
    fun apply(key: String, value: String?)
}

/** SharedPreferences file [name]; opened lazily, so construction does no I/O. */
class PrefsKeyValueStore(context: Context, private val name: String) : KeyValueStore {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(name, Context.MODE_PRIVATE) }
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun keys(): Set<String> = prefs.all.keys.toSet()
    override fun commit(key: String, value: String?): Boolean =
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit()
    override fun apply(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}

/**
 * One niconico account stored on this TV. [localId] is generated locally (storage never depends on the network);
 * the profile fields are a cache of the last successful /users/me ("" / false / null while unknown).
 * [needsLogin]: the session was rejected (or is gone); the account stays in the list until the user logs in again.
 */
@Serializable
data class Account(
    val localId: String,
    val userId: String = "",
    val nickname: String = "",
    val isPremium: Boolean = false,
    val iconUrl: String? = null,
    val needsLogin: Boolean = false,
) {
    fun toLoggedIn() = AuthState.LoggedIn(userId = userId, nickname = nickname, isPremium = isPremium, iconUrl = iconUrl)
}

/** The account list and the active account (null = logged out: memory-only guest jar). */
@Serializable
data class AccountList(
    val accounts: List<Account> = emptyList(),
    val activeId: String? = null,
) {
    val active: Account? get() = accounts.firstOrNull { it.localId == activeId }
}

/**
 * Account metadata ([metaKv], key [META_KEY], JSON [AccountList]) and the per-account cookie jars ([jarKv], key
 * `cookies_acct_<localId>`). Metadata is the source of truth: a jar key that no account references is garbage
 * (left by a crash between writing a jar and writing the metadata) and is deleted at the next load.
 *
 * [load] also migrates the single-account storage of older versions (see [migrateLegacy]). Every method does disk
 * I/O: call it off the main thread. Thread-safe.
 */
class AccountStore(
    private val metaKv: KeyValueStore,
    private val jarKv: KeyValueStore,
    private val newId: () -> String = { UUID.randomUUID().toString().replace("-", "").take(16) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var cached: AccountList? = null

    /** The account list (loaded and migrated on the first call, then cached). Never throws. */
    fun load(): AccountList = synchronized(lock) {
        cached ?: (
            try {
                loadLocked()
            } catch (e: Exception) {
                // Should not happen (no write throws). Run as a guest without touching anything stored.
                log("account metadata load failed: ${e.javaClass.simpleName}")
                AccountList()
            }
        ).also { cached = it }
    }

    /** Applies [transform] to the list and commits it. Returns the new list (kept in memory even if the write failed). */
    fun update(transform: (AccountList) -> AccountList): AccountList = synchronized(lock) {
        val next = transform(load())
        if (!metaKv.commit(META_KEY, NicoJson.encodeToString(next))) log("account metadata write failed")
        cached = next
        next
    }

    fun newLocalId(): String = synchronized(lock) {
        val taken = load().accounts.mapTo(HashSet()) { it.localId }
        var id: String
        do id = newId() while (id in taken || id == LEGACY_ID)
        id
    }

    /** The cookie storage of account [localId]. */
    fun jar(localId: String): CookiePersistence = KeyCookiePersistence(jarKv, jarKey(localId))

    fun deleteJar(localId: String) {
        if (!jarKv.commit(jarKey(localId), null)) log("cookie jar delete failed")
    }

    private fun loadLocked(): AccountList {
        val raw = metaKv.get(META_KEY)
        val parsed = raw?.let { decodeOrNull(it) }
        val list = when {
            parsed != null -> parsed
            raw != null -> recoverFromJars() ?: migrateLegacy()
            // No metadata and nothing to migrate, but account jars on disk (metadata lost): adopt them.
            else -> migrateLegacy()?.let { migrated -> if (migrated.accounts.isEmpty()) recoverFromJars() ?: migrated else migrated }
        } ?: return AccountList() // a migration write failed: legacy data untouched, retried at the next start
        val metaStored = metaKv.get(META_KEY) != null
        var result = list
        val legacy = jarKv.get(LEGACY_KEY)
        if (legacy != null) {
            val session = CookieStore.userSessionOf(legacy, now())
            when {
                // No session at all: nothing worth keeping.
                session == null -> removeLegacyJar()
                // (Unreachable: with a session, migrateLegacy wrote metadata or failed.) Keep it for the next start.
                !metaStored -> Unit
                // Step 3 of the migration, and the convergence after a crash: an account already holds this session.
                list.accounts.any { CookieStore.userSessionOf(jarKv.get(jarKey(it.localId)), now()) == session } ->
                    removeLegacyJar()
                // A newer session written by an older version (downgrade, login, upgrade again): import it.
                else -> result = reimportLegacy(list, legacy)
            }
        }
        if (metaStored) deleteOrphanJars(result)
        return result
    }

    private fun removeLegacyJar() {
        if (!jarKv.commit(LEGACY_KEY, null)) log("migration: legacy jar removal failed")
    }

    /**
     * Metadata exists, yet `cookies_v1` holds a live session no account has: an older version was installed over
     * this one and logged in. Imports it as the active [LEGACY_ID] account, with an unknown profile (refresh fills
     * it in; a duplicate of another stored user is merged then). Order: 1. metadata (commit), 2. jar (commit),
     * 3. remove `cookies_v1` (commit). A crash before 3 repeats the import at the next start (no jar holds the
     * session yet, or `cookies_v1` is still there and gets matched). With no room for another account, `cookies_v1`
     * is kept for a later start. Returns the list in effect.
     */
    private fun reimportLegacy(list: AccountList, legacy: String): AccountList {
        val exists = list.accounts.any { it.localId == LEGACY_ID }
        if (!exists && list.accounts.size >= MAX_ACCOUNTS) return list.also { log("legacy session kept: no room") }
        val account = Account(LEGACY_ID)
        val next = AccountList(
            if (exists) list.accounts.map { if (it.localId == LEGACY_ID) account else it } else list.accounts + account,
            activeId = LEGACY_ID,
        )
        if (!metaKv.commit(META_KEY, NicoJson.encodeToString(next))) return list.also { log("re-import: metadata write failed") }
        if (!jarKv.commit(jarKey(LEGACY_ID), legacy)) {
            log("re-import: jar write failed")
            return next // cookies_v1 stays: the next start retries
        }
        Diag.log("ACCOUNT_MIGRATED")
        removeLegacyJar()
        return next
    }

    /**
     * Single-account storage (`cookies_v1`) of older versions -> one account, without any network:
     * 1. copy the blob to the account's own key (commit), 2. write the metadata with it active (commit),
     * 3. only then remove `cookies_v1` (commit, done by the caller). A crash at any point converges at the next
     * start: before 2 the copy is redone (same id, same key); after 2 only the leftover legacy key is removed.
     * Returns the (possibly empty, unpersisted) list, or null when a write failed.
     */
    private fun migrateLegacy(): AccountList? {
        val legacy = jarKv.get(LEGACY_KEY)
        if (!CookieStore.blobHasUserSession(legacy, now())) return AccountList()
        if (!jarKv.commit(jarKey(LEGACY_ID), legacy)) return null.also { log("migration: jar copy failed") }
        val list = AccountList(listOf(Account(LEGACY_ID)), activeId = LEGACY_ID)
        if (!metaKv.commit(META_KEY, NicoJson.encodeToString(list))) return null.also { log("migration: metadata write failed") }
        Diag.log("ACCOUNT_MIGRATED")
        return list
    }

    /**
     * Unreadable or missing metadata: rebuild it from the jars on disk instead of dropping them. Null when there are
     * none.
     */
    private fun recoverFromJars(): AccountList? {
        val ids = jarKv.keys().filter { it.startsWith(JAR_PREFIX) }.map { it.removePrefix(JAR_PREFIX) }.sorted()
        if (ids.isEmpty()) return null
        val accounts = ids.take(MAX_ACCOUNTS).map { id ->
            Account(id, needsLogin = !CookieStore.blobHasUserSession(jarKv.get(jarKey(id)), now()))
        }
        val active = accounts.firstOrNull { it.localId == LEGACY_ID && !it.needsLogin } ?: accounts.firstOrNull { !it.needsLogin }
        val list = AccountList(accounts, active?.localId)
        metaKv.commit(META_KEY, NicoJson.encodeToString(list))
        log("account metadata unreadable or missing: rebuilt from ${accounts.size} jar(s)")
        return list
    }

    private fun deleteOrphanJars(list: AccountList) {
        val ids = list.accounts.mapTo(HashSet()) { it.localId }
        jarKv.keys().filter { it.startsWith(JAR_PREFIX) && it.removePrefix(JAR_PREFIX) !in ids }
            .forEach { jarKv.commit(it, null) }
    }

    private fun decodeOrNull(raw: String): AccountList? = try {
        NicoJson.decodeFromString<AccountList>(raw)
    } catch (_: Exception) {
        null
    }

    private fun log(msg: String) {
        try {
            Log.w(TAG, msg)
        } catch (_: RuntimeException) {
            // JVM unit tests: android.util.Log is not mocked
        }
    }

    companion object {
        const val MAX_ACCOUNTS = 8

        /** SharedPreferences files. */
        const val META_PREFS = "nicotv_accounts"
        const val COOKIE_PREFS = "nicotv_cookies"

        /** Account metadata key in [META_PREFS]. */
        const val META_KEY = "accounts_v1"
        /** Per-account jar keys in [COOKIE_PREFS]: `cookies_acct_<localId>`. */
        const val JAR_PREFIX = "cookies_acct_"
        /** The single jar of versions before multi-account support (in [COOKIE_PREFS]). */
        const val LEGACY_KEY = "cookies_v1"
        /** localId of the account migrated from [LEGACY_KEY] (fixed, so a re-run after a crash reuses the same key). */
        const val LEGACY_ID = "legacy"

        fun jarKey(localId: String) = JAR_PREFIX + localId

        private const val TAG = "NicoAccounts"
    }
}
