package com.example.nicotv.data.auth

import com.example.nicotv.data.model.AuthState
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.UserProfile
import com.example.nicotv.diag.Diag
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CookieJar

/**
 * Login state and the accounts stored on this TV (see docs/DESIGN.md「アカウント」).
 *
 * The state starts as LoggedOut and is corrected by [refresh] (called once at app startup by NicoTvApp). Login itself
 * happens elsewhere (WebView / LAN page); those flows hand the `user_session` value to [login], which adds or updates
 * an account and makes it active. The single shared [cookieStore] is switched between the accounts' jars.
 *
 * [fetchProfile] is GET /v1/users/me sent with the given cookie jar: it returns the profile (null for a 200 with an
 * unrecognisable body) or throws [NicoException] (Unauthorized = the session was rejected).
 */
class AuthRepository(
    private val cookieStore: CookieStore,
    private val accountStore: AccountStore,
    private val fetchProfile: suspend (CookieJar) -> UserProfile?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.LoggedOut)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _accounts = MutableStateFlow<AccountList?>(null)
    /** The stored accounts and the active one; null until loaded (right after startup). */
    val accounts: StateFlow<AccountList?> = _accounts.asStateFlow()

    /** Guards account / jar changes. Held only for local work (disk), never across a network call. */
    private val mutex = Mutex()
    /** Serialises the /users/me checks of [refresh] (one request at a time). */
    private val refreshMutex = Mutex()

    val isLoggedIn: Boolean get() = _state.value is AuthState.LoggedIn

    /** Loads (and on the first start of this version, migrates) the account list. */
    suspend fun loadAccounts(): AccountList = locked { current() }

    /**
     * Verifies [userSession] (bare value or a full "user_session=..." cookie string) with GET /v1/users/me, using a
     * temporary jar: the active account is untouched until the session is known to be good. Then adds the account
     * (or, for a user already stored, replaces its jar) and makes it active. Throws NicoException on failure
     * (Unauthorized = invalid/expired session, AccountLimit = no room for another account).
     */
    suspend fun login(userSession: String) {
        val v = CookieStore.extractUserSession(userSession) ?: throw NicoException.Unauthorized()
        val temp = CookieStore().apply { setUserSession(v) }
        val profile = fetchProfile(temp)
        val verified = temp.exportBlob()
        locked {
            val list = current()
            val userId = profile?.id.orEmpty()
            // An empty user id (unrecognisable 200) can not be matched: it counts as a new account.
            val existing = userId.takeIf { it.isNotEmpty() }?.let { u -> list.accounts.firstOrNull { it.userId == u } }
            if (existing == null && list.accounts.size >= AccountStore.MAX_ACCOUNTS) {
                throw NicoException.AccountLimit(AccountStore.MAX_ACCOUNTS)
            }
            val id = existing?.localId ?: accountStore.newLocalId()
            // Jar first, then metadata: a crash in between leaves an unreferenced jar that the next load deletes.
            cookieStore.switchTo(accountStore.jar(id), replaceWith = verified)
            val account = Account(
                localId = id,
                userId = userId,
                nickname = profile?.nickname.orEmpty(),
                isPremium = profile?.isPremium ?: false,
                iconUrl = profile?.iconUrl,
            )
            publish(accountStore.update { l ->
                val accounts = if (existing != null) l.accounts.map { if (it.localId == id) account else it } else l.accounts + account
                AccountList(accounts, activeId = id)
            })
            _state.value = account.toLoggedIn()
            Diag.log(if (existing == null) "ACCOUNT_ADD" else "ACCOUNT_RELOGIN")
        }
    }

    /**
     * Makes account [localId] active: publishes LoggedIn from the cached profile at once (LoggedOut if it needs a new
     * login), then re-verifies it in the background. Returns false when nothing changed (unknown or already active).
     */
    suspend fun switchTo(localId: String): Boolean {
        val changed = locked {
            val list = current()
            val account = list.accounts.firstOrNull { it.localId == localId }
            if (account == null || list.activeId == localId) return@locked false
            publish(accountStore.update { it.copy(activeId = localId) })
            cookieStore.switchTo(accountStore.jar(localId))
            _state.value = if (account.needsLogin) AuthState.LoggedOut else account.toLoggedIn()
            Diag.log("ACCOUNT_SWITCH")
            true
        }
        if (changed) scope.launch { refresh() }
        return changed
    }

    /** Logs account [localId] out of this TV: deletes its jar and metadata. The active one leaves a guest jar. */
    suspend fun remove(localId: String) {
        locked {
            val list = current()
            if (list.accounts.none { it.localId == localId }) return@locked
            val wasActive = list.activeId == localId
            if (wasActive) cookieStore.switchTo(null)
            publish(accountStore.update { l ->
                AccountList(l.accounts.filterNot { it.localId == localId }, if (wasActive) null else l.activeId)
            })
            accountStore.deleteJar(localId)
            if (wasActive) _state.value = AuthState.LoggedOut
            Diag.log("ACCOUNT_REMOVE")
        }
    }

    /**
     * Re-validates the active account's session. Never throws. Success refreshes the cached profile; a 401 for the
     * session that is still current drops it and marks the account [Account.needsLogin] (-> LoggedOut); a network
     * error keeps the previous state (stays LoggedOut at cold start, so call again when the network is back).
     * An answer that arrives after a switch / login changed the active session is ignored.
     */
    suspend fun refresh() = refreshMutex.withLock {
        val (id, sent) = locked {
            val list = current()
            list.activeId to list.activeId?.let { cookieStore.getUserSession() }
        }
        if (id == null) {
            locked { if (current().activeId == null) _state.value = AuthState.LoggedOut }
            return@withLock
        }
        if (sent == null) {
            locked { if (isCurrent(id, null)) expire(id) }
            return@withLock
        }
        val profile = try {
            // Only the session under test is sent, so the answer is about exactly that session.
            fetchProfile(CookieStore().apply { setUserSession(sent) })
        } catch (_: NicoException.Unauthorized) {
            locked { if (isCurrent(id, sent)) expire(id) }
            return@withLock
        } catch (_: NicoException) {
            return@withLock // network / parse / server hiccup: keep session and state; the next check retries
        }
        locked {
            if (!isCurrent(id, sent)) return@locked
            val account = updateProfile(id, profile)
            _state.value = account.toLoggedIn()
        }
    }

    /** Refreshes when not LoggedIn but a session is stored, then returns [isLoggedIn]. */
    suspend fun ensureChecked(): Boolean {
        if (!isLoggedIn && cookieStore.hasUserSession()) refresh()
        return isLoggedIn
    }

    /**
     * Called when an authenticated request got 401 mid-use. Does not clear anything by itself: the request may have
     * been made under a previous account. Re-verifies the current session instead; only a rejected one is dropped.
     */
    fun onUnauthorized() {
        scope.launch { refresh() }
    }

    // ---- internals (all run under [mutex] on [io]) ----

    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(io) { block() } }

    private fun current(): AccountList = accountStore.load().also(::publish)

    private fun publish(list: AccountList) {
        _accounts.value = list
    }

    /** True when [id] is still active and the jar still holds [session]. */
    private fun isCurrent(id: String, session: String?): Boolean =
        current().activeId == id && cookieStore.getUserSession() == session

    /** The active account's session is really gone: drop it, keep the account (needs a new login), LoggedOut. */
    private fun expire(id: String) {
        cookieStore.clearUserSession()
        if (current().accounts.any { it.localId == id && !it.needsLogin }) {
            publish(accountStore.update { l -> l.copy(accounts = l.accounts.map { if (it.localId == id) it.copy(needsLogin = true) else it }) })
            Diag.log("ACCOUNT_EXPIRED")
        }
        _state.value = AuthState.LoggedOut
    }

    /**
     * Stores the profile of a verified account. A null profile (200 with an unrecognisable body) keeps the cached
     * fields. If another stored account turns out to be the same user (e.g. the migrated account, whose id was
     * unknown, was also added by a fresh login), that duplicate is removed.
     */
    private fun updateProfile(id: String, profile: UserProfile?): Account {
        val old = current().accounts.first { it.localId == id }
        val updated = if (profile == null) {
            old.copy(needsLogin = false)
        } else {
            old.copy(
                userId = profile.id.ifEmpty { old.userId },
                nickname = profile.nickname,
                isPremium = profile.isPremium,
                iconUrl = profile.iconUrl,
                needsLogin = false,
            )
        }
        val duplicates = if (updated.userId.isEmpty()) emptyList() else
            current().accounts.filter { it.localId != id && it.userId == updated.userId }.map { it.localId }
        if (updated != old || duplicates.isNotEmpty()) {
            publish(accountStore.update { l ->
                l.copy(accounts = l.accounts.filterNot { it.localId in duplicates }.map { if (it.localId == id) updated else it })
            })
            duplicates.forEach(accountStore::deleteJar)
        }
        return updated
    }
}
