package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class CloudSyncTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun tempFile(name: String) = File(File.createTempFile("sync", "").apply { delete(); mkdirs() }, name)

    /** The server, in memory: one library per listener, versions, tokens that can run out. */
    private class FakeCloud : CloudApi {
        @Volatile var stored: Stored? = null
        var tokenNumber = 0
        val validTokens = HashSet<String>()
        var refreshWorks = true
        var refreshStatus = 400
        /** Another device saves right before this one's first save attempt. */
        var raceOnce: LibraryDoc? = null
        var saves = 0
        @Volatile var fetches = 0
        /** How many times an outdated token was tried. */
        var refused = 0
        var offline = false
        /** Runs while the library is being fetched. */
        var onFetch: () -> Unit = {}

        private fun session(): Session {
            tokenNumber++
            validTokens += "access$tokenNumber"
            return Session("access$tokenNumber", "refresh$tokenNumber", Long.MAX_VALUE, "user", "me@example.com")
        }

        private fun check(token: String) {
            if (offline) throw IOException("offline")
            if (token !in validTokens) {
                refused++
                throw CloudException(401, "JWT expired")
            }
        }

        override fun exchange(code: String, verifier: String): Session {
            if (code != "good" || verifier != "v") throw CloudException(400, "invalid flow state")
            return session()
        }

        override fun refresh(refreshToken: String): Session {
            if (offline) throw IOException("offline")
            if (!refreshWorks) throw CloudException(refreshStatus, "Invalid Refresh Token")
            return session()
        }

        override fun fetchLibrary(accessToken: String): Stored? {
            check(accessToken)
            return stored.also { fetches++; onFetch() }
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
            if (offline) throw IOException("offline")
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

    @After
    fun tearDown() = scope.cancel()

    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "не дождались: $what" }
            Thread.sleep(10)
        }
    }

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
        // Past the sync at launch, which would have sent the change by itself.
        waitFor("синхронизация при запуске") { cloud.fetches >= 2 && !(sync.account.value as Account.SignedIn).syncing }
        library.toggleFavorite(track("new"))
        waitFor("изменение в облаке") { cloud.stored?.doc?.favorites?.map { it.id } == listOf("new") }
        assertEquals(listOf("new"), cloud.stored!!.doc.favorites.map { it.id })
    }

    /** A token in its last minute is renewed first: the server never gets to refuse it. */
    @Test
    fun aTokenAboutToRunOutIsRenewedBeforeItIsUsed() = runBlocking {
        val now = 1_000_000L
        for ((left, renewed) in listOf(59_000L to 1, 61_000L to 0)) {
            val cloud = FakeCloud().apply { validTokens += "old" }
            val store = MemoryStore(Session("old", "refresh0", now + left, "user", null))
            CloudSync(Library(tempFile("pc.json")), cloud, store, scope, clock = { now }).syncNow()
            assertEquals("осталось $left мс", renewed, cloud.tokenNumber)
            assertEquals(0, cloud.refused)
        }
    }

    @Test
    fun aChangeMadeDuringTheSyncIsNotLost() = runBlocking {
        val cloud = FakeCloud()
        cloud.stored = Stored(Library(tempFile("phone.json")).apply { toggleFavorite(track("theirs")) }.snapshot(), 1)
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("before")) }
        // The sync asks for the time between reading this library and putting the merged one in its
        // place: the listener's tap lands exactly there.
        var tap = false
        cloud.onFetch = { if (cloud.fetches == 1) tap = true }
        val clock = {
            if (tap) {
                tap = false
                library.toggleFavorite(track("meanwhile"))
            }
            System.currentTimeMillis()
        }
        CloudSync(library, cloud, MemoryStore(), scope, clock = clock).signIn("good", "v")
        assertEquals("слияние начато заново", 2, cloud.fetches)
        val all = setOf("theirs", "before", "meanwhile")
        assertEquals(all, library.favorites.value.map { it.id }.toSet())
        assertEquals(all, cloud.stored!!.doc.favorites.map { it.id }.toSet())
    }

    /** Another device that saves every single time: the sync gives up for now and nothing is overwritten. */
    @Test
    fun anEndlessRaceGivesUpWithoutLosingAnything() = runBlocking {
        val cloud = FakeCloud()
        var n = 0
        val phone = Library(tempFile("phone.json"))
        cloud.onFetch = { phone.toggleFavorite(track("t${n++}")); cloud.raceOnce = phone.snapshot() }
        val library = Library(tempFile("pc.json")).apply { toggleFavorite(track("mine")) }
        val sync = CloudSync(library, cloud, MemoryStore(), scope)
        sync.signIn("good", "v")
        assertTrue((sync.account.value as Account.SignedIn).failed)
        assertEquals(0, cloud.saves)
        assertTrue(library.isFavorite("mine"))

        cloud.onFetch = {}
        sync.syncNow()
        assertFalse((sync.account.value as Account.SignedIn).failed)
        assertEquals(phone.favorites.value.map { it.id }.toSet() + "mine", cloud.stored!!.doc.favorites.map { it.id }.toSet())
    }

    /** Offline even the renewal of the token fails: that's no reason to sign out. */
    @Test
    fun workDoneOfflineIsSentOnceTheConnectionIsBack() = runBlocking {
        val cloud = FakeCloud()
        val store = MemoryStore(Session("old", "refresh0", 0, "user", null))
        val library = Library(tempFile("pc.json"))
        val sync = CloudSync(library, cloud, store, scope)
        cloud.offline = true
        library.toggleFavorite(track("a"))
        sync.syncNow()
        assertTrue((sync.account.value as Account.SignedIn).failed)
        assertEquals("refresh0", store.session!!.refreshToken)

        cloud.offline = false
        sync.syncNow()
        val account = sync.account.value as Account.SignedIn
        assertTrue(!account.failed && account.syncedAt != null)
        assertEquals(listOf("a"), cloud.stored!!.doc.favorites.map { it.id })
    }

    /** Taken out on one device, a favorite doesn't come back from the other that still had it. */
    @Test
    fun aFavoriteRemovedOnOneDeviceGoesFromTheOther() = runBlocking {
        val cloud = FakeCloud()
        var now = 1_000_000_000L
        val phone = Library(tempFile("phone.json"), clock = { now }).apply { toggleFavorite(track("a")); toggleFavorite(track("b")) }
        val pc = Library(tempFile("pc.json"), clock = { now })
        val phoneSync = CloudSync(phone, cloud, MemoryStore(), scope, clock = { now })
        val pcSync = CloudSync(pc, cloud, MemoryStore(), scope, clock = { now })
        phoneSync.signIn("good", "v")
        pcSync.signIn("good", "v")
        assertEquals(setOf("a", "b"), pc.favorites.value.map { it.id }.toSet())

        now += 60_000
        phone.toggleFavorite(track("a"))
        phoneSync.syncNow()
        pcSync.syncNow()
        phoneSync.syncNow()
        assertEquals(listOf("b"), pc.favorites.value.map { it.id })
        assertEquals(listOf("b"), phone.favorites.value.map { it.id })
        assertEquals(listOf("b"), cloud.stored!!.doc.favorites.map { it.id })
    }

    @Test
    fun signingOutWorksOfflineAndStopsTheSync() = runBlocking {
        val cloud = FakeCloud()
        val store = MemoryStore()
        val sync = CloudSync(Library(tempFile("pc.json")), cloud, store, scope)
        sync.signIn("good", "v")
        cloud.offline = true
        sync.signOut()
        assertEquals(Account.SignedOut(), sync.account.value)
        assertNull(store.session)
        cloud.offline = false
        val fetches = cloud.fetches
        sync.syncNow()
        assertEquals(fetches, cloud.fetches)
    }

    /** "Too many requests" says nothing about the sign-in: only a refusal of the token itself ends it. */
    @Test
    fun aRateLimitedRenewalDoesNotSignOut() = runBlocking {
        for ((status, stays) in listOf(429 to true, 408 to true, 503 to true, 400 to false, 401 to false)) {
            val cloud = FakeCloud().apply { refreshWorks = false; refreshStatus = status }
            val store = MemoryStore(Session("old", "r", 0, "u", null))
            val sync = CloudSync(Library(tempFile("pc.json")), cloud, store, scope)
            sync.syncNow()
            assertEquals("$status", stays, sync.account.value is Account.SignedIn)
            assertEquals("$status", stays, store.session != null)
        }
    }
}
