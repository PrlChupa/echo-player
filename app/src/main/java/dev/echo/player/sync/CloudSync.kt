package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.merge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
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
            if (e.status in 400..499) {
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
