package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.merge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Whether someone is signed in, and how their library's sync is going. */
sealed interface Account {
    /** [expired]: signed out because the server stopped accepting this device's sign-in. */
    data class SignedOut(val expired: Boolean = false) : Account

    /**
     * [syncedAt]: when the library last matched the cloud (ms), null before the first time.
     * [failed]: the last sync didn't go through (no connection, most likely). Nothing is lost:
     * it is tried again on the next change or in a few minutes.
     */
    data class SignedIn(
        val email: String?,
        val syncing: Boolean = false,
        val syncedAt: Long? = null,
        val failed: Boolean = false,
    ) : Account
}

/** The profile on this device: when it was last edited ([changedAt], 0: never since sync came). */
data class LocalProfileState(val name: String, val avatarId: String?, val changedAt: Long)

/** This device's side of the profile; the app knows where its name and picture live. */
interface LocalProfile {
    /** Fires after every edit here (a name typed, a picture chosen or removed). */
    val edits: Flow<Any?>
    fun current(): LocalProfileState
    /** The picture to keep in the account: a JPEG; null if there is none (or it's gone). */
    fun avatarForUpload(): ByteArray?
    /** Takes the account's profile: [avatar] is the new picture, or null to keep this one when [avatarId] is the same. */
    fun adopt(name: String, avatarId: String?, avatar: ByteArray?, changedAt: Long)
    /** A first profile from the sign-in service: [name] and [picture] where this one is still empty. Counts as an edit. */
    fun startFrom(name: String?, picture: ByteArray?)
}

/**
 * Keeps [library] the same on every device the listener signed in on. Signing in is optional:
 * signed out, nothing here runs and the library just lives on this device.
 *
 * A sync reads the cloud copy, merges it with this one (see [merge]), takes the result here and
 * saves it there, unless another device saved in between: then it reads again and merges again.
 * It runs after sign-in, at launch, a moment after every change, and every few minutes, to bring
 * in what other devices did.
 */
class CloudSync(
    private val library: Library,
    val api: CloudApi,
    private val store: SessionStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val every: Long = 3 * 60_000L,
    private val settle: Long = 1_500L,
    /** The profile, kept in the account too: the newest edit wins. Null: only the library syncs. */
    private val profile: LocalProfile? = null,
    private val profileApi: ProfileApi? = api as? ProfileApi,
) {
    private val mutex = Mutex()
    private var session: Session? = store.load()
    /** What the library and the cloud last agreed on: a change back to it needs no sync. */
    private var agreed: LibraryDoc? = null

    private val _account = MutableStateFlow<Account>(session?.let { Account.SignedIn(it.email) } ?: Account.SignedOut())
    val account: StateFlow<Account> = _account.asStateFlow()

    /** Called with every failure, for the problem report's log. */
    var onError: (Throwable) -> Unit = {}

    /** Starts syncing in the background, for as long as [scope] lives. */
    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch { syncNow() }
        scope.launch {
            // No drop(1): a change made before this starts listening must not slip by. A library that
            // already matches the cloud costs nothing here.
            combine(library.favorites, library.playlists) { _, _ -> }
                .debounce(settle)
                .collect { if (session != null && library.snapshot() != agreed) syncNow() }
        }
        scope.launch {
            while (true) {
                delay(every)
                syncNow()
            }
        }
        profile?.let { local ->
            scope.launch {
                local.edits.debounce(settle).collect {
                    mutex.withLock { if (session != null) syncProfile() }
                }
            }
        }
    }

    /** Finishes a sign-in begun in the browser, then syncs. Throws if the server refuses the code. */
    suspend fun signIn(code: String, verifier: String) {
        val fresh = withContext(io) { api.exchange(code, verifier) }
        mutex.withLock {
            session = fresh
            agreed = null
            withContext(io) { store.save(fresh) }
            _account.value = Account.SignedIn(fresh.email)
        }
        syncNow()
    }

    /** Signs out here. The library stays on this device as it is; the cloud copy stays for next time. */
    suspend fun signOut() {
        val old = mutex.withLock {
            val old = session
            session = null
            agreed = null
            withContext(io) { store.save(null) }
            _account.value = Account.SignedOut()
            old
        }
        if (old != null) withContext(io) { runCatching { api.signOut(old.accessToken) } }
    }

    /** Brings the library and the cloud together now. Does nothing when signed out. */
    suspend fun syncNow() {
        mutex.withLock {
            val signedIn = _account.value as? Account.SignedIn ?: return
            if (session == null) return
            _account.value = signedIn.copy(syncing = true)
            val outcome = runCatching { withContext(io) { exchangeWithCloud() } }
            val now = _account.value as? Account.SignedIn ?: return
            outcome.onSuccess {
                _account.value = now.copy(syncing = false, syncedAt = clock(), failed = false)
            }.onFailure { e ->
                onError(e)
                _account.value = if (session == null) Account.SignedOut(expired = true) else now.copy(syncing = false, failed = true)
            }
            if (outcome.isSuccess) syncProfile()
        }
    }

    /** Brings the profile and the account's copy together. Never fails the library's sync: errors only go to [onError]. */
    private suspend fun syncProfile() {
        val local = profile ?: return
        val api = profileApi ?: return
        if (session == null) return
        runCatching { withContext(io) { exchangeProfile(local, api) } }.onFailure { e ->
            // 404: the profiles table isn't in the database yet (profiles.sql not run). Nothing to do until it is.
            if (!(e is CloudException && e.status == 404)) onError(e)
        }
    }

    private fun exchangeProfile(local: LocalProfile, api: ProfileApi) {
        val remote = authorized { api.fetchProfile(it) }
        var mine = local.current()

        // Edited later on another device: take that.
        if (remote != null && remote.changedAt > mine.changedAt) {
            val newPicture = remote.avatarId != null && remote.avatarId != mine.avatarId
            val picture = if (newPicture) authorized { api.fetchAvatar(it) } else null
            local.adopt(remote.name, if (newPicture && picture == null) null else remote.avatarId, picture, remote.changedAt)
            return
        }

        // This account has no profile yet: an empty one starts from GitHub's name and avatar.
        if (remote == null) {
            val s = session ?: return
            val name = s.name?.takeIf { mine.name.isBlank() }
            val pictureUrl = s.picture?.takeIf { mine.avatarId == null }
            if (name != null || pictureUrl != null) {
                val picture = pictureUrl?.let { url -> runCatching { api.download(url) }.onFailure(onError).getOrNull() }
                if (name != null || picture != null) {
                    local.startFrom(name, picture)
                    mine = local.current()
                }
            }
            if (mine.name.isBlank() && mine.avatarId == null) return // nothing worth keeping
        }

        // Edited here since (or never sent): send it, the picture only when it changed.
        if (remote == null || mine.changedAt > remote.changedAt) {
            val withAvatar = remote == null || mine.avatarId != remote.avatarId
            val picture = if (withAvatar && mine.avatarId != null) local.avatarForUpload() else null
            val sent = RemoteProfile(
                name = mine.name,
                avatarId = if (picture == null) null else mine.avatarId,
                // A profile from before sync has no time: the smallest, so any real edit elsewhere wins.
                changedAt = mine.changedAt.coerceAtLeast(1),
            )
            val userId = session?.userId ?: return
            authorized { api.saveProfile(it, userId, sent, withAvatar, picture) }
        }
    }

    private fun exchangeWithCloud() {
        repeat(5) {
            val stored = authorized { api.fetchLibrary(it) }
            val mine = library.snapshot()
            val keepSince = clock() - LibraryDoc.REMOVALS_KEPT_MS
            val merged = if (stored == null) mine else merge(mine, stored.doc, keepSince)
            // The listener changed something meanwhile: merge again with that.
            if (!library.adopt(merged, basedOn = mine)) return@repeat
            if (stored == null || merged != stored.doc) {
                authorized { api.saveLibrary(it, merged, stored?.version ?: 0) } ?: return@repeat // another device saved first
            }
            agreed = merged
            return
        }
        throw IllegalStateException("The library kept changing during sync")
    }

    /** Runs [call] with a working access token, renewing it first if needed or if the server says it ran out. */
    private fun <T> authorized(call: (String) -> T): T {
        val current = session ?: throw IllegalStateException("Signed out")
        val fresh = if (current.expiresAt - clock() < 60_000) renew(current) else current
        return try {
            call(fresh.accessToken)
        } catch (e: CloudException) {
            if (e.status != 401) throw e
            call(renew(fresh).accessToken)
        }
    }

    private fun renew(old: Session): Session {
        val fresh = try {
            api.refresh(old.refreshToken)
        } catch (e: CloudException) {
            // The sign-in is no longer valid: signed out, until the listener signs in again.
            // "Too slow" and "too many requests" say nothing about it: tried again later.
            if (e.status in 400..499 && e.status != 408 && e.status != 429) {
                session = null
                store.save(null)
            }
            throw e
        }
        session = fresh
        store.save(fresh)
        return fresh
    }
}
