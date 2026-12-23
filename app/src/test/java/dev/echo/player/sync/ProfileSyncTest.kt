package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The profile (name and avatar) in the account: the newest edit wins, GitHub's fills an empty one. */
class ProfileSyncTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private class Cloud(var missingTable: Boolean = false) : CloudApi, ProfileApi {
        @Volatile var row: RemoteProfile? = null
        var profileDown = false
        var picture: ByteArray? = null
        var saves = 0
        var pictureDownloads = 0
        var githubPicture: ByteArray? = byteArrayOf(7, 7, 7)
        var githubDownloads = 0

        override fun exchange(code: String, verifier: String) = error("not here")
        override fun refresh(refreshToken: String) = error("not here")
        override fun fetchLibrary(accessToken: String): Stored? = null
        override fun saveLibrary(accessToken: String, doc: LibraryDoc, expectedVersion: Long): Long = expectedVersion + 1
        override fun signOut(accessToken: String) {}

        override fun fetchProfile(accessToken: String): RemoteProfile? {
            if (profileDown) throw java.io.IOException("offline")
            if (missingTable) throw CloudException(404, "relation \"public.profiles\" does not exist")
            return row
        }

        override fun fetchAvatar(accessToken: String): ByteArray? {
            pictureDownloads++
            return picture
        }

        override fun saveProfile(accessToken: String, userId: String, profile: RemoteProfile, withAvatar: Boolean, avatar: ByteArray?) {
            assertEquals("user", userId)
            saves++
            row = if (withAvatar) profile else profile.copy(avatarId = row?.avatarId)
            if (withAvatar) picture = avatar
        }

        override fun download(url: String): ByteArray {
            githubDownloads++
            return githubPicture ?: throw CloudException(404, "gone")
        }
    }

    /** The device's profile, in memory. */
    private class Device(var name: String = "", var avatarId: String? = null, var changedAt: Long = 0L) : LocalProfile {
        var picture: ByteArray? = null
        override val edits = MutableSharedFlow<Any?>(extraBufferCapacity = 1)
        override fun current() = LocalProfileState(name, avatarId, changedAt)
        override fun avatarForUpload() = picture
        override fun adopt(name: String, avatarId: String?, avatar: ByteArray?, changedAt: Long) {
            this.name = name
            if (avatarId == null) picture = null else if (avatar != null) picture = avatar
            this.avatarId = if (picture == null) null else avatarId
            this.changedAt = changedAt
        }
        override fun startFrom(name: String?, picture: ByteArray?) {
            if (name != null && this.name.isBlank()) this.name = name
            if (picture != null && this.picture == null) {
                this.picture = picture
                avatarId = "github"
            }
            changedAt = 1_000
        }
    }

    private class Store(var session: Session?) : SessionStore {
        override fun load() = session
        override fun save(session: Session?) { this.session = session }
    }

    private fun session(name: String? = null, picture: String? = null) =
        Session("a", "r", Long.MAX_VALUE, "user", null, name, picture)

    private fun sync(cloud: Cloud, device: Device, session: Session = session(), errors: MutableList<Throwable> = mutableListOf()) =
        CloudSync(
            Library(File.createTempFile("library", ".json").apply { delete() }), cloud, Store(session), scope,
            clock = { 5_000L }, settle = 50, profile = device,
        ).also { s -> s.onError = { errors += it } }

    @Test
    fun aGitHubSignInStartsAnEmptyProfileFromGitHub() = runBlocking {
        val cloud = Cloud()
        val device = Device()
        sync(cloud, device, session(name = "Octo Cat", picture = "https://avatars.githubusercontent.com/u/1")).syncNow()
        assertEquals("Octo Cat", device.name)
        assertArrayEquals(byteArrayOf(7, 7, 7), device.picture)
        // And it is kept in the account right away.
        assertEquals(RemoteProfile("Octo Cat", "github", 1_000), cloud.row)
        assertArrayEquals(byteArrayOf(7, 7, 7), cloud.picture)
    }

    @Test
    fun aPictureOfYourOwnIsNotReplacedByGitHubs() = runBlocking {
        val cloud = Cloud()
        val device = Device(name = "Аня", avatarId = "mine", changedAt = 2_000).apply { picture = byteArrayOf(1) }
        sync(cloud, device, session(name = "Octo Cat", picture = "https://avatars.githubusercontent.com/u/1")).syncNow()
        assertEquals("Аня", device.name)
        assertArrayEquals(byteArrayOf(1), device.picture)
        assertEquals(0, cloud.githubDownloads)
        assertEquals(RemoteProfile("Аня", "mine", 2_000), cloud.row)
    }

    @Test
    fun aRemovedPictureDoesNotComeBackFromGitHub() = runBlocking {
        // The account already has a profile: GitHub's picture is only for a first, empty one.
        val cloud = Cloud().apply { row = RemoteProfile("Аня", null, 3_000) }
        val device = Device(name = "Аня", changedAt = 3_000)
        sync(cloud, device, session(picture = "https://avatars.githubusercontent.com/u/1")).syncNow()
        assertNull(device.picture)
        assertEquals(0, cloud.githubDownloads)
        assertEquals(0, cloud.saves)
    }

    @Test
    fun aNewerProfileFromAnotherDeviceIsTakenWithItsPicture() = runBlocking {
        val cloud = Cloud().apply { row = RemoteProfile("Новое имя", "p2", 9_000); picture = byteArrayOf(2) }
        val device = Device(name = "Старое", avatarId = "p1", changedAt = 4_000).apply { picture = byteArrayOf(1) }
        val s = sync(cloud, device)
        s.syncNow()
        assertEquals("Новое имя", device.name)
        assertEquals("p2", device.avatarId)
        assertArrayEquals(byteArrayOf(2), device.picture)
        assertEquals(0, cloud.saves)
        // The same picture isn't fetched twice.
        s.syncNow()
        assertEquals(1, cloud.pictureDownloads)
    }

    @Test
    fun aNewerEditHereIsSentAndThePictureOnlyWhenItChanged() = runBlocking {
        val cloud = Cloud().apply { row = RemoteProfile("Аня", "p1", 4_000); picture = byteArrayOf(1) }
        val device = Device(name = "Аня Б.", avatarId = "p1", changedAt = 6_000).apply { picture = byteArrayOf(1) }
        sync(cloud, device).syncNow()
        assertEquals(RemoteProfile("Аня Б.", "p1", 6_000), cloud.row)
        assertEquals(1, cloud.saves)

        // A new picture chosen: now it goes too.
        device.picture = byteArrayOf(3); device.avatarId = "p3"; device.changedAt = 7_000
        sync(cloud, device).syncNow()
        assertEquals("p3", cloud.row?.avatarId)
        assertArrayEquals(byteArrayOf(3), cloud.picture)
    }

    @Test
    fun aPictureRemovedElsewhereIsRemovedHere() = runBlocking {
        val cloud = Cloud().apply { row = RemoteProfile("Аня", null, 8_000) }
        val device = Device(name = "Аня", avatarId = "p1", changedAt = 4_000).apply { picture = byteArrayOf(1) }
        sync(cloud, device).syncNow()
        assertNull(device.picture)
        assertNull(device.avatarId)
    }

    @Test
    fun withoutTheProfilesTableTheLibraryStillSyncsQuietly() = runBlocking {
        val cloud = Cloud(missingTable = true)
        val errors = mutableListOf<Throwable>()
        val s = sync(cloud, Device(name = "Аня", changedAt = 1), errors = errors)
        s.syncNow()
        assertTrue(errors.isEmpty())
        val account = s.account.value as Account.SignedIn
        assertTrue(!account.failed && account.syncedAt != null)
    }

    @Test
    fun aGitHubSessionRemembersItsNameAndPicture() {
        val s = session(name = "Octo Cat", picture = "https://avatars.githubusercontent.com/u/1")
        assertEquals(s, Session.fromJson(s.toJson()))
        // Saved before names were: still reads.
        val old = s.toJson().apply { remove("name"); remove("picture") }
        assertEquals(s.copy(name = null, picture = null), Session.fromJson(old))
    }

    @Test
    fun anEditIsSentAMomentLater() {
        val cloud = Cloud()
        val device = Device()
        val s = sync(cloud, device)
        s.start()
        fun waitFor(what: String, condition: () -> Boolean) {
            val until = System.currentTimeMillis() + 10_000
            while (!condition()) {
                check(System.currentTimeMillis() < until) { "не дождались: $what" }
                Thread.sleep(10)
            }
        }
        // Past the sync at launch: from here only the edit itself can send anything.
        waitFor("запуск") { device.edits.subscriptionCount.value > 0 && (s.account.value as Account.SignedIn).syncedAt != null }
        assertNull("пустой профиль не отправляется", cloud.row)
        device.name = "Аня"
        device.changedAt = 6_000
        device.edits.tryEmit(Unit)
        waitFor("правка в аккаунте") { cloud.row == RemoteProfile("Аня", null, 6_000) }
    }

    @Test
    fun aProfileThatFailsIsReportedButTheLibraryIsSynced() = runBlocking {
        val errors = mutableListOf<Throwable>()
        val device = Device(name = "Аня", changedAt = 1)
        val s = sync(Cloud().apply { profileDown = true }, device, errors = errors)
        s.syncNow()
        assertEquals("offline", errors.single().message)
        assertEquals(false, (s.account.value as Account.SignedIn).failed)
        assertEquals("Аня", device.name)
    }

    @Test
    fun withoutGitHubsPictureTheNameStillComes() = runBlocking {
        val cloud = Cloud().apply { githubPicture = null }
        val device = Device()
        sync(cloud, device, session(name = "Octo Cat", picture = "https://avatars.githubusercontent.com/u/1")).syncNow()
        assertEquals(RemoteProfile("Octo Cat", null, 1_000), cloud.row)
        assertNull(device.picture)
    }
}
