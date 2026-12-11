package com.example.nicotv.data

import com.example.nicotv.data.auth.Account
import com.example.nicotv.data.auth.AccountList
import com.example.nicotv.data.auth.AccountStore
import com.example.nicotv.data.auth.AuthRepository
import com.example.nicotv.data.auth.CookiePersistence
import com.example.nicotv.data.auth.CookieStore
import com.example.nicotv.data.auth.KeyCookiePersistence
import com.example.nicotv.data.auth.KeyValueStore
import com.example.nicotv.data.model.AuthState
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.UserProfile
import com.example.nicotv.data.remote.dto.NicoJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Accounts: storage, the migration from the single-account version, switching and the login rules (no network). */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountsTest {

    /** The process "dies" (not an Exception, so nothing in the app can swallow it). */
    private class Crash : Error()

    /** Two SharedPreferences files on one "disk"; [crashAfter] kills the process right after that many commits. */
    private class Disk {
        val meta = HashMap<String, String>()
        val jars = HashMap<String, String>()
        var commits = 0
        var crashAfter = Int.MAX_VALUE

        fun kv(map: HashMap<String, String>) = object : KeyValueStore {
            override fun get(key: String) = map[key]
            override fun keys() = map.keys.toSet()
            override fun commit(key: String, value: String?): Boolean {
                if (value == null) map.remove(key) else map[key] = value
                if (++commits >= crashAfter) throw Crash()
                return true
            }
            override fun apply(key: String, value: String?) {
                if (value == null) map.remove(key) else map[key] = value
            }
        }

        private var ids = 0
        fun store() = AccountStore(kv(meta), kv(jars), newId = { "id${++ids}" })
    }

    private val me = "https://nvapi.nicovideo.jp/v1/users/me".toHttpUrl()

    private fun blobWith(vararg sessions: String, nicosid: Boolean = true): String {
        val p = Mem()
        val s = CookieStore(p)
        sessions.forEach(s::setUserSession)
        if (nicosid) s.saveFromResponse(me, listOf(Cookie.parse(me, "nicosid=n1; Domain=nicovideo.jp; Path=/; Max-Age=3600")!!))
        return p.blob!!
    }

    private class Mem : CookiePersistence {
        var blob: String? = null
        override fun load() = blob
        override fun save(blob: String?) { this.blob = blob }
    }

    private fun sessionIn(blob: String?): String? = blob?.let { b -> CookieStore(Mem().apply { this.blob = b }).getUserSession() }

    // ---- migration ----

    @Test
    fun legacySessionBecomesTheActiveAccountWithoutNetwork() {
        val disk = Disk()
        val legacy = blobWith("session_legacy_1")
        disk.jars[AccountStore.LEGACY_KEY] = legacy
        val list = disk.store().load()
        assertEquals(listOf(Account(AccountStore.LEGACY_ID)), list.accounts)
        assertEquals(AccountStore.LEGACY_ID, list.activeId)
        assertEquals(legacy, disk.jars[AccountStore.jarKey(AccountStore.LEGACY_ID)])
        assertNull(disk.jars[AccountStore.LEGACY_KEY])
        assertEquals(3, disk.commits)
        // A fresh process: the shared jar resolves to the migrated account and still holds the session and nicosid.
        val restarted = disk.store()
        val jar = CookieStore(resolveInitial = { restarted.load().activeId?.let(restarted::jar) })
        assertEquals("session_legacy_1", jar.getUserSession())
        assertEquals(setOf("user_session", "nicosid"), jar.loadForRequest(me).map { it.name }.toSet())
    }

    @Test
    fun legacyBlobWithoutASessionIsDropped() {
        for (legacy in listOf(blobWith(), expiredSessionBlob(), "not json")) {
            val disk = Disk()
            disk.jars[AccountStore.LEGACY_KEY] = legacy
            val list = disk.store().load()
            assertTrue(list.accounts.isEmpty())
            assertNull(list.activeId)
            assertTrue(disk.jars.isEmpty())
            assertTrue(disk.meta.isEmpty())
        }
    }

    /** The stored form written by hand: an expired cookie can not be put into a jar. */
    private fun expiredSessionBlob(): String =
        """[{"name":"user_session","value":"session_old_123","expiresAt":1000,"domain":"nicovideo.jp","path":"/",""" +
            """"secure":true,"httpOnly":true,"hostOnly":false}]"""

    @Test
    fun migrationConvergesAfterACrashAtEveryStep() {
        // Commits: 1 copy, 2 metadata, 3 legacy removal. Die right after each of them, then start again.
        for (crashAfter in 1..3) {
            val disk = Disk()
            val legacy = blobWith("session_legacy_1")
            disk.jars[AccountStore.LEGACY_KEY] = legacy
            disk.crashAfter = crashAfter
            try {
                disk.store().load()
                fail("expected the simulated crash after commit $crashAfter")
            } catch (_: Crash) {
            }
            disk.crashAfter = Int.MAX_VALUE
            val list = disk.store().load()
            assertEquals("crash after $crashAfter", listOf(Account(AccountStore.LEGACY_ID)), list.accounts)
            assertEquals(AccountStore.LEGACY_ID, list.activeId)
            assertEquals(setOf(AccountStore.jarKey(AccountStore.LEGACY_ID)), disk.jars.keys)
            assertEquals("session_legacy_1", sessionIn(disk.jars[AccountStore.jarKey(AccountStore.LEGACY_ID)]))
            // And it stays put on later starts.
            val before = disk.commits
            assertEquals(list, disk.store().load())
            assertEquals(before, disk.commits)
        }
    }

    @Test
    fun alreadyMigratedInstallIsReadAsIs() {
        val disk = Disk()
        val list = AccountList(
            listOf(Account("a", "1", "Alice", true, "https://x/a.jpg"), Account("b", "2", "Bob", needsLogin = true)),
            activeId = "b",
        )
        disk.meta[AccountStore.META_KEY] = NicoJson.encodeToString(list)
        disk.jars[AccountStore.jarKey("a")] = blobWith("session_alice_1")
        disk.jars[AccountStore.jarKey("b")] = blobWith()
        assertEquals(list, disk.store().load())
        assertEquals(0, disk.commits)
    }

    @Test
    fun leftoverLegacyAndUnreferencedJarsAreRemovedOnceMetadataExists() {
        val disk = Disk()
        disk.meta[AccountStore.META_KEY] = NicoJson.encodeToString(AccountList(listOf(Account("a")), "a"))
        disk.jars[AccountStore.jarKey("a")] = blobWith("session_alice_1")
        disk.jars[AccountStore.jarKey("ghost")] = blobWith("session_ghost_1") // crash between jar and metadata
        disk.jars[AccountStore.LEGACY_KEY] = blobWith("session_alice_1")
        assertEquals(listOf("a"), disk.store().load().accounts.map { it.localId })
        assertEquals(setOf(AccountStore.jarKey("a")), disk.jars.keys)
    }

    @Test
    fun unreadableMetadataIsRebuiltFromTheJarsInsteadOfDroppingThem() {
        val disk = Disk()
        disk.meta[AccountStore.META_KEY] = "{broken"
        disk.jars[AccountStore.jarKey("a")] = blobWith()
        disk.jars[AccountStore.jarKey(AccountStore.LEGACY_ID)] = blobWith("session_legacy_1")
        val list = disk.store().load()
        assertEquals(setOf("a", AccountStore.LEGACY_ID), list.accounts.map { it.localId }.toSet())
        assertEquals(AccountStore.LEGACY_ID, list.activeId)
        assertTrue(list.accounts.first { it.localId == "a" }.needsLogin)
        assertEquals(2, disk.jars.size)
        assertEquals(list, disk.store().load())
    }

    // ---- downgrade -> login in the old version -> upgrade again ----

    /** Two accounts after the migration and a refresh; [withLegacy] false: the user removed the migrated one. */
    private fun migratedDisk(withLegacy: Boolean = true): Disk {
        val disk = Disk()
        val accounts = buildList {
            if (withLegacy) add(Account(AccountStore.LEGACY_ID, "1", "Alice", true, "https://x/1.jpg"))
            add(Account("b", "2", "Bob"))
        }
        disk.meta[AccountStore.META_KEY] = NicoJson.encodeToString(AccountList(accounts, "b"))
        if (withLegacy) disk.jars[AccountStore.jarKey(AccountStore.LEGACY_ID)] = blobWith("session_alice_1")
        disk.jars[AccountStore.jarKey("b")] = blobWith("session_bob_1")
        // The old version wrote its single jar again.
        disk.jars[AccountStore.LEGACY_KEY] = blobWith("session_carol_1")
        return disk
    }

    private fun assertReimported(disk: Disk, list: AccountList, withLegacy: Boolean) {
        val legacy = Account(AccountStore.LEGACY_ID) // who it is: unknown until /users/me
        val expected = if (withLegacy) listOf(legacy, Account("b", "2", "Bob")) else listOf(Account("b", "2", "Bob"), legacy)
        assertEquals(AccountList(expected, AccountStore.LEGACY_ID), list)
        assertEquals("session_carol_1", sessionIn(disk.jars[AccountStore.jarKey(AccountStore.LEGACY_ID)]))
        assertEquals("session_bob_1", sessionIn(disk.jars[AccountStore.jarKey("b")]))
        assertNull(disk.jars[AccountStore.LEGACY_KEY])
        assertEquals(list, disk.store().load())
    }

    @Test
    fun newerLegacySessionIsReimportedInsteadOfDropped() {
        for (withLegacy in listOf(true, false)) {
            val disk = migratedDisk(withLegacy)
            assertReimported(disk, disk.store().load(), withLegacy)
        }
    }

    @Test
    fun reimportConvergesAfterACrashAtEveryStep() {
        // Commits: 1 metadata, 2 jar, 3 legacy removal.
        for (withLegacy in listOf(true, false)) {
            for (crashAfter in 1..3) {
                val disk = migratedDisk(withLegacy)
                disk.crashAfter = crashAfter
                try {
                    disk.store().load()
                    fail("expected the simulated crash after commit $crashAfter")
                } catch (_: Crash) {
                }
                disk.crashAfter = Int.MAX_VALUE
                assertReimported(disk, disk.store().load(), withLegacy)
            }
        }
    }

    @Test
    fun legacySessionIsKeptWhenThereIsNoRoomForIt() {
        val disk = Disk()
        val list = AccountList((1..8).map { Account("a$it", "$it") }, "a1")
        disk.meta[AccountStore.META_KEY] = NicoJson.encodeToString(list)
        (1..8).forEach { disk.jars[AccountStore.jarKey("a$it")] = blobWith("session_user_$it") }
        val legacy = blobWith("session_carol_1")
        disk.jars[AccountStore.LEGACY_KEY] = legacy
        assertEquals(list, disk.store().load())
        assertEquals(legacy, disk.jars[AccountStore.LEGACY_KEY])
        assertEquals(0, disk.commits)
    }

    @Test
    fun missingMetadataIsRebuiltFromAccountJars() {
        val disk = Disk()
        disk.jars[AccountStore.jarKey("a")] = blobWith("session_alice_1")
        disk.jars[AccountStore.jarKey("b")] = blobWith()
        val list = disk.store().load()
        assertEquals(AccountList(listOf(Account("a"), Account("b", needsLogin = true)), "a"), list)
        assertEquals(setOf(AccountStore.jarKey("a"), AccountStore.jarKey("b")), disk.jars.keys)
        assertEquals(list, disk.store().load())
    }

    // ---- CookieStore switching ----

    @Test
    fun switchingIsolatesCookiesPerAccountAndDropsSessionCookies() {
        val kv = Disk().run { kv(jars) }
        val a = KeyCookiePersistence(kv, "a")
        val b = KeyCookiePersistence(kv, "b")
        val store = CookieStore()
        store.switchTo(a)
        store.setUserSession("session_alice_1")
        val bid = Cookie.Builder().name("dlive_bid").value("bid1").domain("nicovideo.jp").path("/").secure().build()
        store.addSessionCookies(listOf(bid))
        val key = "https://livedelivery.dlive.nicovideo.jp/hlsbid/keys/abc".toHttpUrl()
        assertTrue(store.loadForRequest(key).any { it.name == "dlive_bid" })

        store.switchTo(b)
        assertNull(store.getUserSession())
        assertTrue(store.loadForRequest(key).isEmpty())
        store.setUserSession("session_bob_1")

        store.switchTo(a)
        assertEquals("session_alice_1", store.getUserSession())
        assertTrue(store.loadForRequest(key).none { it.name == "dlive_bid" })

        // Guest: memory only, nothing written anywhere.
        store.switchTo(null)
        assertNull(store.getUserSession())
        store.setUserSession("session_guest_1")
        assertEquals(setOf("a", "b"), kv.keys())
        assertEquals("session_bob_1", sessionIn(kv.get("b")))

        // replaceWith: the target's stored jar is replaced right away.
        store.switchTo(b, replaceWith = blobWith("session_bob_2", nicosid = false))
        assertEquals("session_bob_2", store.getUserSession())
        assertEquals("session_bob_2", sessionIn(kv.get("b")))
    }

    // ---- AuthRepository ----

    private inner class Harness(val test: TestScope, val disk: Disk = Disk()) {
        val accountStore = disk.store()
        val cookieStore = CookieStore(resolveInitial = { accountStore.load().activeId?.let(accountStore::jar) })
        val profiles = HashMap<String, UserProfile?>()
        val rejected = HashSet<String>()
        var networkDown = false
        val gates = HashMap<String, CompletableDeferred<Unit>>()
        val asked = ArrayList<String?>()

        private val fetch: suspend (CookieJar) -> UserProfile? = { jar ->
            val s = jar.loadForRequest(me).firstOrNull { it.name == "user_session" }?.value
            asked += s
            gates[s]?.await()
            when {
                networkDown -> throw NicoException.Network(IOException("down"))
                s == null || s in rejected || s !in profiles -> throw NicoException.Unauthorized()
                else -> profiles[s]
            }
        }

        val auth = AuthRepository(cookieStore, accountStore, fetch, test.backgroundScope, StandardTestDispatcher(test.testScheduler))

        fun user(session: String, id: String, name: String = "user$id") {
            profiles[session] = UserProfile(id, name, isPremium = id == "1", iconUrl = "https://x/$id.jpg")
        }

        val list get() = auth.accounts.value!!
        fun byUser(id: String) = list.accounts.first { it.userId == id }
        fun jarSession(localId: String) = sessionIn(disk.jars[AccountStore.jarKey(localId)])
    }

    @Test
    fun loginAddsANewAccountAndMakesItActive() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.auth.login("session_alice_1")
        h.auth.login("user_session=session_bob_1; other=1")
        assertEquals(listOf("1", "2"), h.list.accounts.map { it.userId })
        assertEquals(h.byUser("2").localId, h.list.activeId)
        assertEquals(AuthState.LoggedIn("2", "Bob", false, "https://x/2.jpg"), h.auth.state.value)
        assertEquals("session_bob_1", h.cookieStore.getUserSession())
        assertEquals("session_alice_1", h.jarSession(h.byUser("1").localId))
        assertEquals("session_bob_1", h.jarSession(h.byUser("2").localId))
        // Survives a restart.
        assertEquals(h.list, h.disk.store().load())
    }

    @Test
    fun loginWithAKnownUserReplacesThatAccountsJar() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.user("session_alice_2", "1", "Alice2")
        h.auth.login("session_alice_1")
        val aliceId = h.list.activeId!!
        // Alice's session gets rejected -> needsLogin; then Bob; then Alice logs in again.
        h.rejected += "session_alice_1"
        h.auth.refresh()
        assertTrue(h.byUser("1").needsLogin)
        h.auth.login("session_bob_1")
        h.auth.login("session_alice_2")
        assertEquals(2, h.list.accounts.size)
        val alice = h.byUser("1")
        assertEquals(aliceId, alice.localId)
        assertFalse(alice.needsLogin)
        assertEquals("Alice2", alice.nickname)
        assertEquals(aliceId, h.list.activeId)
        assertEquals("session_alice_2", h.jarSession(aliceId))
        assertEquals("session_alice_2", h.cookieStore.getUserSession())
    }

    @Test
    fun rejectedOrFailedLoginLeavesTheActiveAccountUntouched() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.auth.login("session_alice_1")
        val before = h.list
        val state = h.auth.state.value
        h.cookieStore.saveFromResponse(me, listOf(Cookie.parse(me, "nicosid=n9; Domain=nicovideo.jp; Path=/; Max-Age=3600")!!))
        val cookies = h.cookieStore.loadForRequest(me)

        try {
            h.auth.login("session_wrong_1")
            fail()
        } catch (_: NicoException.Unauthorized) {
        }
        h.networkDown = true
        try {
            h.auth.login("session_other_1")
            fail()
        } catch (_: NicoException.Network) {
        }
        try {
            h.auth.login("garbage value with spaces")
            fail()
        } catch (_: NicoException.Unauthorized) {
        }
        assertEquals(before, h.list)
        assertEquals(before, h.disk.store().load())
        assertEquals(state, h.auth.state.value)
        assertEquals(cookies, h.cookieStore.loadForRequest(me))
        assertEquals("session_alice_1", h.jarSession(before.activeId!!))
        // The verification never went through the active jar.
        assertEquals(listOf("session_alice_1", "session_wrong_1", "session_other_1"), h.asked)
    }

    @Test
    fun atMostEightAccounts() = runTest {
        val h = Harness(this)
        for (i in 1..8) {
            h.user("session_user_$i", "$i")
            h.auth.login("session_user_$i")
        }
        h.user("session_user_9", "9")
        try {
            h.auth.login("session_user_9")
            fail()
        } catch (e: NicoException.AccountLimit) {
            assertTrue(e.message!!.contains("8"))
        }
        assertEquals(8, h.list.accounts.size)
        assertEquals("session_user_8", h.cookieStore.getUserSession())
        // Logging in again as a stored user is still fine.
        h.user("session_user_3b", "3")
        h.auth.login("session_user_3b")
        assertEquals(8, h.list.accounts.size)
        assertEquals(h.byUser("3").localId, h.list.activeId)
    }

    @Test
    fun unrecognisableProfileCountsAsANewAccount() = runTest {
        val h = Harness(this)
        h.profiles["session_odd_1"] = null
        h.profiles["session_odd_2"] = null
        h.auth.login("session_odd_1")
        h.auth.login("session_odd_2")
        assertEquals(2, h.list.accounts.size)
        assertEquals(AuthState.LoggedIn("", "", false, null), h.auth.state.value)
    }

    @Test
    fun removingTheActiveAccountLeavesAGuestJar() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.auth.login("session_alice_1")
        h.auth.login("session_bob_1")
        val bob = h.byUser("2").localId
        h.auth.remove(bob)
        assertEquals(AuthState.LoggedOut, h.auth.state.value)
        assertNull(h.list.activeId)
        assertEquals(listOf("1"), h.list.accounts.map { it.userId })
        assertNull(h.cookieStore.getUserSession())
        assertNull(h.disk.jars[AccountStore.jarKey(bob)])
        // Guest cookies are not written anywhere; Alice is not switched to automatically.
        h.cookieStore.saveFromResponse(me, listOf(Cookie.parse(me, "nicosid=g; Domain=nicovideo.jp; Path=/; Max-Age=3600")!!))
        assertEquals(setOf(AccountStore.jarKey(h.byUser("1").localId)), h.disk.jars.keys)
        assertEquals("session_alice_1", h.jarSession(h.byUser("1").localId))
        assertNull(h.disk.store().load().activeId)
    }

    @Test
    fun removingAnotherAccountKeepsTheActiveOne() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.auth.login("session_alice_1")
        h.auth.login("session_bob_1")
        val alice = h.byUser("1").localId
        val state = h.auth.state.value
        h.auth.remove(alice)
        assertEquals(state, h.auth.state.value)
        assertEquals(h.byUser("2").localId, h.list.activeId)
        assertEquals("session_bob_1", h.cookieStore.getUserSession())
        assertNull(h.disk.jars[AccountStore.jarKey(alice)])
    }

    @Test
    fun switchingPublishesTheCachedProfileThenReverifies() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.auth.login("session_alice_1")
        h.auth.login("session_bob_1")
        h.user("session_alice_1", "1", "Alice (renamed)")
        h.networkDown = true
        assertTrue(h.auth.switchTo(h.byUser("1").localId))
        assertEquals(AuthState.LoggedIn("1", "Alice", true, "https://x/1.jpg"), h.auth.state.value)
        assertEquals("session_alice_1", h.cookieStore.getUserSession())
        advanceUntilIdle()
        // Background check failed (network): the optimistic state stays.
        assertEquals("Alice", (h.auth.state.value as AuthState.LoggedIn).nickname)
        h.networkDown = false
        h.auth.refresh()
        assertEquals("Alice (renamed)", (h.auth.state.value as AuthState.LoggedIn).nickname)
        assertEquals("Alice (renamed)", h.byUser("1").nickname)
        assertFalse(h.auth.switchTo(h.byUser("1").localId)) // already active
    }

    @Test
    fun migratedAccountGetsItsProfileOnTheFirstRefresh() = runTest {
        val disk = Disk()
        disk.jars[AccountStore.LEGACY_KEY] = blobWith("session_legacy_1")
        val h = Harness(this, disk)
        h.user("session_legacy_1", "7", "Legacy")
        h.auth.refresh()
        assertEquals(AuthState.LoggedIn("7", "Legacy", false, "https://x/7.jpg"), h.auth.state.value)
        assertEquals(Account(AccountStore.LEGACY_ID, "7", "Legacy", false, "https://x/7.jpg"), h.list.active)
        assertEquals(h.list, disk.store().load())
    }

    @Test
    fun rejectedSessionMarksTheAccountNeedsLogin() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.auth.login("session_alice_1")
        val id = h.list.activeId!!
        h.rejected += "session_alice_1"
        h.auth.refresh()
        assertEquals(AuthState.LoggedOut, h.auth.state.value)
        assertTrue(h.byUser("1").needsLogin)
        assertEquals(id, h.list.activeId) // kept in the list (and active)
        assertNull(h.cookieStore.getUserSession())
        assertNull(h.jarSession(id))
        assertTrue(h.disk.store().load().accounts.single().needsLogin)
    }

    @Test
    fun staleUnauthorizedDoesNotClearAValidSession() = runTest {
        val h = Harness(this)
        h.user("session_alice_1", "1", "Alice")
        h.user("session_bob_1", "2", "Bob")
        h.auth.login("session_alice_1")
        h.auth.login("session_bob_1")
        // A request made under Bob got a 401 (e.g. a server hiccup): re-verify, keep the valid session.
        h.auth.onUnauthorized()
        advanceUntilIdle()
        assertEquals("session_bob_1", h.cookieStore.getUserSession())
        assertEquals(AuthState.LoggedIn("2", "Bob", false, "https://x/2.jpg"), h.auth.state.value)

        // A check of Alice's session is in flight when the user switches to Alice and back to Bob... and Alice's
        // answer (401) comes late: it must not touch Bob.
        assertTrue(h.auth.switchTo(h.byUser("1").localId))
        h.rejected += "session_alice_1"
        val gate = CompletableDeferred<Unit>()
        h.gates["session_alice_1"] = gate
        val pending = launch { h.auth.refresh() }
        advanceUntilIdle()
        assertTrue(h.auth.switchTo(h.byUser("2").localId))
        gate.complete(Unit)
        pending.join()
        advanceUntilIdle()
        assertEquals("session_bob_1", h.cookieStore.getUserSession())
        assertEquals(h.byUser("2").localId, h.list.activeId)
        assertEquals(AuthState.LoggedIn("2", "Bob", false, "https://x/2.jpg"), h.auth.state.value)
        assertFalse(h.byUser("1").needsLogin)
        assertEquals("session_alice_1", h.jarSession(h.byUser("1").localId))
    }
}
