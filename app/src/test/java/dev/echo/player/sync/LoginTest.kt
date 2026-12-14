package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.Track
import dev.echo.player.ui.S
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LoginTest {

    /** A server that accepts the code "good", whatever the verifier. */
    private class FakeCloud : CloudApi {
        var stored: Stored? = null
        var verifier: String? = null
        override fun exchange(code: String, verifier: String): Session {
            if (code != "good") throw CloudException(400, "invalid code")
            this.verifier = verifier
            return Session("a", "r", Long.MAX_VALUE, "u", "me@example.com")
        }
        override fun refresh(refreshToken: String) = throw CloudException(400, "no")
        override fun fetchLibrary(accessToken: String) = stored
        override fun saveLibrary(accessToken: String, doc: LibraryDoc, expectedVersion: Long): Long {
            stored = Stored(doc, expectedVersion + 1)
            return expectedVersion + 1
        }
        override fun signOut(accessToken: String) {}
    }

    private class MemoryStore : SessionStore {
        var session: Session? = null
        override fun load() = session
        override fun save(session: Session?) { this.session = session }
    }

    private class MemoryPending : PendingLogin {
        override var verifier: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val supabase = Supabase(OkHttpClient(), url = "https://example.supabase.co", key = "public")

    private fun library() = Library(File.createTempFile("library", ".json").apply { delete() }).apply {
        toggleFavorite(Track("a", "A", "X", 100, null))
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(20)
    }

    @Test
    fun gitHubSignInComesBackThroughTheDeepLinkAndSyncs() {
        val cloud = FakeCloud()
        val sync = CloudSync(library(), cloud, MemoryStore(), scope)
        val pending = MemoryPending()
        var opened: String? = null
        val login = Login(sync, supabase, scope, pending, browse = { opened = it })

        login.withGitHub()
        waitFor { login.step.value == Login.Step.InBrowser }
        val url = opened!!
        assertTrue(url.startsWith("https://example.supabase.co/auth/v1/authorize?provider=github"))
        assertTrue("redirect_to=dev.echo.player%3A%2F%2Fauth-callback" in url)
        assertTrue("code_challenge_method=s256" in url)
        val verifier = pending.verifier!!
        assertTrue("code_challenge=${Pkce.challenge(verifier)}" in url)

        assertTrue(login.handle("dev.echo.player://auth-callback?code=good"))
        waitFor { (sync.account.value as? Account.SignedIn)?.syncedAt != null && login.step.value == Login.Step.Idle }
        assertEquals(Login.Step.Idle, login.step.value)
        assertEquals(verifier, cloud.verifier)
        assertNull(pending.verifier) // a code works once
        assertEquals("me@example.com", (sync.account.value as Account.SignedIn).email)
        assertEquals(listOf("a"), cloud.stored!!.doc.favorites.map { it.id })
    }

    @Test
    fun theSignInSurvivesEchoBeingClosedWhileInTheBrowser() {
        val cloud = FakeCloud()
        val pending = MemoryPending()
        Login(CloudSync(library(), cloud, MemoryStore(), scope), supabase, scope, pending, browse = {}).withGitHub()
        waitFor { pending.verifier != null }
        val verifier = pending.verifier

        // A new process: a new Login, the same kept verifier.
        val sync = CloudSync(library(), cloud, MemoryStore(), scope)
        val login = Login(sync, supabase, scope, pending, browse = {})
        assertTrue(login.handle("dev.echo.player://auth-callback?code=good"))
        waitFor { sync.account.value is Account.SignedIn }
        assertEquals(verifier, cloud.verifier)
    }

    @Test
    fun aRefusalInTheBrowserIsShown() {
        val sync = CloudSync(library(), FakeCloud(), MemoryStore(), scope)
        val pending = MemoryPending()
        val login = Login(sync, supabase, scope, pending, browse = {})
        login.withGitHub()
        waitFor { pending.verifier != null }
        login.handle("dev.echo.player://auth-callback?error=access_denied&error_description=The+user+denied+access")
        waitFor { login.step.value is Login.Step.Failed }
        assertEquals(Login.Step.Failed("The user denied access"), login.step.value)
        assertEquals(Account.SignedOut(), sync.account.value)
        assertNull(pending.verifier)
    }

    @Test
    fun aLinkWithoutASignInInProgressIsStale() {
        val sync = CloudSync(library(), FakeCloud(), MemoryStore(), scope)
        val login = Login(sync, supabase, scope, MemoryPending(), browse = {})
        assertTrue(login.handle("dev.echo.player://auth-callback?code=good"))
        waitFor { login.step.value is Login.Step.Failed }
        assertEquals(Login.Step.Failed(S.loginStale), login.step.value)
        assertEquals(Account.SignedOut(), sync.account.value)
    }

    @Test
    fun cancelForgetsTheSignIn() {
        val pending = MemoryPending()
        val login = Login(CloudSync(library(), FakeCloud(), MemoryStore(), scope), supabase, scope, pending, browse = {})
        login.withGitHub()
        waitFor { login.step.value == Login.Step.InBrowser }
        login.cancel()
        assertEquals(Login.Step.Idle, login.step.value)
        assertNull(pending.verifier)
    }

    @Test
    fun otherAddressesAreLeftAlone() {
        val login = Login(CloudSync(library(), FakeCloud(), MemoryStore(), scope), supabase, scope, MemoryPending(), browse = {})
        assertFalse(login.handle("https://example.com/?code=good"))
        assertFalse(login.handle("dev.echo.player://other?code=good"))
        assertEquals(Login.Step.Idle, login.step.value)
    }

    @Test
    fun callbackParamsReadTheQueryAndTheFragment() {
        assertEquals(mapOf("code" to "abc"), Login.callbackParams("dev.echo.player://auth-callback?code=abc"))
        assertEquals(mapOf("code" to "abc"), Login.callbackParams("dev.echo.player://auth-callback/?code=abc"))
        assertEquals(
            mapOf("error" to "access_denied", "error_description" to "Email link is invalid or has expired"),
            Login.callbackParams("dev.echo.player://auth-callback#error=access_denied&error_description=Email+link+is+invalid+or+has+expired"),
        )
        assertEquals(emptyMap<String, String>(), Login.callbackParams("dev.echo.player://auth-callback"))
        assertNull(Login.callbackParams("dev.echo.player://auth-callbackx?code=abc"))
        assertNull(Login.callbackParams("https://example.com"))
    }

    @Test
    fun pkceChallengeIsTheVerifiersHash() {
        // SHA-256, then base64url without padding (RFC 7636, S256).
        assertEquals("Qb37uWCvo5qvL95F5QQK5lQEaT5JfBxXckXsTHisJKY", Pkce.challenge("dBjftJeZ4CVP-mJ92K-1J7Eq3Hm8E3lwbjgHVhwChI"))
        val verifier = Pkce.verifier()
        assertTrue(verifier.length in 43..128)
        assertTrue(verifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertNotNull(Pkce.challenge(verifier))
    }
}
