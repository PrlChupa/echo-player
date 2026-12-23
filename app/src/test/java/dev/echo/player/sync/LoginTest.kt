package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.Track
import dev.echo.player.ui.S
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Collections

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

    /** The made-up server's answer to a request for a mail; nothing here goes to the network. */
    private var answer: Pair<Int, String>? = 200 to "{}"
    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        val (code, body) = answer ?: throw IOException("offline")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-").body(body.toResponseBody()).build()
    }.build()
    private val supabase = Supabase(http, url = "https://example.supabase.co", key = "public")

    @After
    fun tearDown() = scope.cancel()

    private fun library() = Library(File.createTempFile("library", ".json").apply { delete() }).apply {
        toggleFavorite(Track("a", "A", "X", 100, null))
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "не дождались" }
            Thread.sleep(10)
        }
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
        // The example from RFC 7636, appendix B.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val verifier = Pkce.verifier()
        assertTrue(verifier.length in 43..128)
        assertTrue(verifier.matches(Regex("[A-Za-z0-9_-]+")))
        assertNotEquals("каждый вход со своим секретом", verifier, Pkce.verifier())
    }

    @Test
    fun aLinkIsMailedAndItsAnswerSignsIn() {
        val cloud = FakeCloud()
        val sync = CloudSync(library(), cloud, MemoryStore(), scope)
        val pending = MemoryPending()
        val login = Login(sync, supabase, scope, pending, browse = { error("браузер тут не нужен") })
        login.withEmail(" me@example.com ")
        waitFor { login.step.value == Login.Step.LinkSent("me@example.com") }

        val request = requests.single()
        assertEquals("/auth/v1/otp", request.url.encodedPath)
        assertEquals(Login.REDIRECT, request.url.queryParameter("redirect_to"))
        assertEquals("public", request.header("apikey"))
        val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("me@example.com", body.getString("email"))
        val verifier = pending.verifier!!
        assertEquals(Pkce.challenge(verifier), body.getString("code_challenge"))
        assertFalse("секрет остаётся на телефоне", verifier in body.toString())

        assertTrue(login.handle("dev.echo.player://auth-callback?code=good"))
        waitFor { sync.account.value is Account.SignedIn }
        assertEquals(verifier, cloud.verifier)
    }

    @Test
    fun aMailThatCouldNotBeSentSaysWhy() {
        val login = Login(CloudSync(library(), FakeCloud(), MemoryStore(), scope), supabase, scope, MemoryPending(), browse = {})
        answer = 429 to """{"code":429,"msg":"email rate limit exceeded"}"""
        login.withEmail("me@example.com")
        waitFor { login.step.value == Login.Step.Failed("email rate limit exceeded") }
        answer = null
        login.withEmail("me@example.com")
        waitFor { login.step.value == Login.Step.Failed(S.noConnection) }
    }

    /** Any page can open Echo's address, whatever it writes in it. */
    @Test
    fun aBrokenReturnAddressDoesNotCrash() {
        val login = Login(CloudSync(library(), FakeCloud(), MemoryStore(), scope), supabase, scope, MemoryPending(), browse = {})
        assertTrue(login.handle("${Login.REDIRECT}?code=%"))
        assertEquals(mapOf("code" to "%zz"), Login.callbackParams("${Login.REDIRECT}?code=%zz"))
    }

    /** The mail's answer comes after another way to sign in was picked: good or bad, it no longer matters. */
    @Test
    fun aLateMailAnswerLeavesTheNewerSignInAlone() {
        for (code in listOf(200, 500)) {
            val asked = java.util.concurrent.CountDownLatch(1)
            val go = java.util.concurrent.CountDownLatch(1)
            val done = java.util.concurrent.CountDownLatch(1)
            val slow = OkHttpClient.Builder().addInterceptor { chain ->
                asked.countDown()
                go.await()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-").body("{}".toResponseBody()).build()
            }.eventListener(object : okhttp3.EventListener() {
                override fun callEnd(call: okhttp3.Call) = done.countDown()
                override fun callFailed(call: okhttp3.Call, ioe: IOException) = done.countDown()
            }).build()
            val server = Supabase(slow, url = "https://example.supabase.co", key = "public")
            val login = Login(CloudSync(library(), FakeCloud(), MemoryStore(), scope), server, scope, MemoryPending(), browse = {})
            login.withEmail("me@example.com")
            asked.await()
            login.withGitHub()
            waitFor { login.step.value == Login.Step.InBrowser }
            go.countDown()
            done.await(5, java.util.concurrent.TimeUnit.SECONDS)
            Thread.sleep(200)
            assertEquals(Login.Step.InBrowser, login.step.value)
        }
    }
}
