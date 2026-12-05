package com.example.nicotv.data.auth

import com.example.nicotv.data.model.AuthState
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.remote.NicoApi
import com.example.nicotv.data.remote.dto.toProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Login state holder. The state starts as LoggedOut and is corrected by [refresh] (called once at app startup by
 * NicoTvApp). Login itself happens elsewhere (WebView / LAN page); those flows hand the `user_session` value to
 * [login].
 */
class AuthRepository(
    private val api: NicoApi,
    private val cookieStore: CookieStore,
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.LoggedOut)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val mutex = Mutex()

    val isLoggedIn: Boolean get() = _state.value is AuthState.LoggedIn

    /**
     * Stores [userSession] (bare value or a full "user_session=..." cookie string), then verifies it with
     * GET /v1/users/me. On failure the cookie is removed again and the NicoException is rethrown
     * (Unauthorized = invalid/expired session).
     */
    suspend fun login(userSession: String) = mutex.withLock {
        val v = CookieStore.extractUserSession(userSession)
            ?: throw NicoException.Unauthorized()
        cookieStore.setUserSession(v)
        try {
            _state.value = fetchState()
        } catch (e: NicoException) {
            cookieStore.clearUserSession()
            _state.value = AuthState.LoggedOut
            throw e
        }
    }

    /** Clears all cookies (user_session, domand_bid, ...). The caller (B3/B1) also clears the WebView CookieManager. */
    fun logout() {
        cookieStore.clear()
        _state.value = AuthState.LoggedOut
    }

    /**
     * Re-validates the stored session. Never throws: a 401 drops the session (-> LoggedOut); a network error
     * keeps the previous state (stays LoggedOut at cold start, so call again when the network is back).
     */
    suspend fun refresh() = mutex.withLock {
        val sent = cookieStore.getUserSession()
        if (sent == null) {
            _state.value = AuthState.LoggedOut
            return@withLock
        }
        try {
            _state.value = fetchState()
        } catch (_: NicoException.Unauthorized) {
            // Only drop the session if it is still the one we verified (login() may have replaced it).
            if (cookieStore.getUserSession() == sent) {
                cookieStore.clearUserSession()
                _state.value = AuthState.LoggedOut
            }
        } catch (_: NicoException) {
            // Network / parse / server hiccup: keep session and state; the next check retries.
        }
    }

    /** Refreshes when not LoggedIn but a session is stored, then returns [isLoggedIn]. */
    suspend fun ensureChecked(): Boolean {
        if (!isLoggedIn && cookieStore.hasUserSession()) refresh()
        return isLoggedIn
    }

    /** Called when an authenticated request got 401 mid-use: drop the session and publish LoggedOut. */
    fun onUnauthorized() {
        cookieStore.clearUserSession()
        _state.value = AuthState.LoggedOut
    }

    private suspend fun fetchState(): AuthState {
        val profile = api.me().data?.toProfile()
        // 200 but unrecognisable body: the cookie was accepted (401 would have been thrown), so treat as logged in.
        return AuthState.LoggedIn(
            userId = profile?.id ?: "",
            nickname = profile?.nickname ?: "",
            isPremium = profile?.isPremium ?: false,
        )
    }
}
