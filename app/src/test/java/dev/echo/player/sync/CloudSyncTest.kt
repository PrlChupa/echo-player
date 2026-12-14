package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CloudSyncTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun tempFile(name: String) = File(File.createTempFile("sync", "").apply { delete(); mkdirs() }, name)

    /** The server, in memory: one library per listener, versions, tokens that can run out. */
    private class FakeCloud : CloudApi {
        var stored: Stored? = null
        var tokenNumber = 0
        val validTokens = HashSet<String>()
        var refreshWorks = true
        /** Another device saves right before this one's first save attempt. */
        var raceOnce: LibraryDoc? = null
        var saves = 0

        private fun session(): Session {
            tokenNumber++
            validTokens += "access$tokenNumber"
            return Session("access$tokenNumber", "refresh$tokenNumber", Long.MAX_VALUE, "user", "me@example.com")
        }

        private fun check(token: String) {
            if (token !in validTokens) throw CloudException(401, "JWT expired")
        }

        override fun exchange(code: String, verifier: String): Session {
            if (code != "good" || verifier != "v") throw CloudException(400, "invalid flow state")
            return session()
        }

        override fun refresh(refreshToken: String): Session {
            if (!refreshWorks) throw CloudException(400, "Invalid Refresh Token")
            return session()
        }

        override fun fetchLibrary(accessToken: String): Stored? {
            check(accessToken)
            return stored
        }

        override fun saveLibrary(accessToken: String, doc: LibraryDoc, expectedVersion: Long): Long? {
            check(accessToken)
            raceOnce?.let { other ->
                raceOnce = null
                stored = Stored(other, (stored?.version ?: 0) + 1)
            }
            if ((stored?.version ?: 0) != expectedVersion) return null
            saves++
            stored = Stored(doc, expectedVersion + 1)
            return expectedVersion + 1
        }

        override fun signOut(accessToken: String) {
            validTokens -= accessToken
        }
    }

    private class MemoryStore(var session: Session? = null) : SessionStore {
        override fun load() = session
        override fun save(session: Session?) {
            this.session = session
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun signingInMergesThisLibraryWithTheCloudOne() = runBlocking {
        val cloud = FakeCloud()
        val phone = Library(tempFile("phone.json")).apply { toggleFavorite(track("p")) }
        cloud.stored = Stored(phone.snapshot(), 1)

        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("c")) }
        val store = MemoryStore()
        val sync = CloudSync(library, cloud, store, scope)
        assertEquals(Account.SignedOut(), sync.account.value)

        sync.signIn("good", "v")
        assertEquals(setOf("p", "c"), library.favorites.value.map { it.id }.toSet())
        assertEquals(library.snapshot(), cloud.stored!!.doc)
        assertEquals(2L, cloud.stored!!.version)
        val account = sync.account.value as Account.SignedIn
        assertEquals("me@example.com", account.email)
        assertTrue(account.syncedAt != null && !account.failed && !account.syncing)
        assertEquals("access1", store.session!!.accessToken)
    }

    @Test
    fun nothingIsSavedWhenTheCloudAlreadyHasIt() = runBlocking {
        val cloud = FakeCloud()
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("a")) }
        val sync = CloudSync(library, cloud, MemoryStore(), scope)
        sync.signIn("good", "v")
        assertEquals(1, cloud.saves)
        sync.syncNow()
        assertEquals(1, cloud.saves)
    }

    @Test
    fun anotherDeviceSavingFirstIsMergedInNotOverwritten() = runBlocking {
        val cloud = FakeCloud()
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("mine")) }
        cloud.raceOnce = Library(tempFile("phone.json")).apply { toggleFavorite(track("theirs")) }.snapshot()
        val sync = CloudSync(library, cloud, MemoryStore(), scope)
        sync.signIn("good", "v")
        assertEquals(setOf("mine", "theirs"), cloud.stored!!.doc.favorites.map { it.id }.toSet())
        assertEquals(cloud.stored!!.doc, library.snapshot())
    }

    @Test
    fun anExpiredTokenIsRenewedQuietly() = runBlocking {
        val cloud = FakeCloud()
        val store = MemoryStore(Session("old", "refresh0", Long.MAX_VALUE, "user", null))
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("a")) }
        val sync = CloudSync(library, cloud, store, scope)
        sync.syncNow()
        assertEquals(listOf("a"), cloud.stored!!.doc.favorites.map { it.id })
        assertEquals("access1", store.session!!.accessToken)
        assertTrue(sync.account.value is Account.SignedIn)
    }

    @Test
    fun aRevokedSignInSignsOutButKeepsTheLibrary() = runBlocking {
        val cloud = FakeCloud().apply { refreshWorks = false }
        val store = MemoryStore(Session("old", "refresh0", 0, "user", null))
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("a")) }
        val sync = CloudSync(library, cloud, store, scope)
        sync.syncNow()
        assertEquals(Account.SignedOut(expired = true), sync.account.value)
        assertNull(store.session)
        assertEquals(listOf("a"), library.favorites.value.map { it.id })
    }

    @Test
    fun noConnectionKeepsTheSignInAndSaysSo() = runBlocking {
        val broken = object : CloudApi by FakeCloud() {
            override fun fetchLibrary(accessToken: String): Stored? = throw java.io.IOException("offline")
        }
        val store = MemoryStore(Session("t", "r", Long.MAX_VALUE, "user", "me@example.com"))
        val sync = CloudSync(Library(tempFile("pc.json")), broken, store, scope)
        sync.syncNow()
        assertEquals(Account.SignedIn("me@example.com", failed = true), sync.account.value)
        assertTrue(store.session != null)
    }

    @Test
    fun signingOutForgetsTheSessionAndKeepsTheLibrary() = runBlocking {
        val cloud = FakeCloud()
        val store = MemoryStore()
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("a")) }
        val sync = CloudSync(library, cloud, store, scope)
        sync.signIn("good", "v")
        sync.signOut()
        assertEquals(Account.SignedOut(), sync.account.value)
        assertNull(store.session)
        assertTrue(cloud.validTokens.isEmpty())
        assertEquals(listOf("a"), library.favorites.value.map { it.id })
    }

    @Test
    fun aBadCodeLeavesItSignedOut() = runBlocking {
        val sync = CloudSync(Library(tempFile("pc.json")), FakeCloud(), MemoryStore(), scope)
        val result = runCatching { sync.signIn("bad", "v") }
        assertTrue(result.exceptionOrNull() is CloudException)
        assertEquals(Account.SignedOut(), sync.account.value)
    }

    @Test
    fun aChangeIsSyncedAMomentLater() = runBlocking {
        val cloud = FakeCloud()
        val library = Library(tempFile("pc.json"))
        val sync = CloudSync(library, cloud, MemoryStore(), scope, settle = 50, every = 60_000)
        sync.signIn("good", "v")
        sync.start()
        library.toggleFavorite(track("new"))
        val until = System.currentTimeMillis() + 5_000
        while (cloud.stored?.doc?.favorites?.map { it.id } != listOf("new") && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(listOf("new"), cloud.stored!!.doc.favorites.map { it.id })
    }

    @Test
    fun pkceChallengeIsTheHashOfTheVerifier() {
        // The example from RFC 7636, appendix B.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        assertTrue(Pkce.verifier().length >= 43)
    }
}
