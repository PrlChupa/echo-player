package dev.echo.player.sync

import dev.echo.player.data.Library
import dev.echo.player.data.LibraryDoc
import dev.echo.player.data.Track
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** What goes to the server and how its answers are read. The server is made up: nothing leaves this computer. */
class SupabaseTest {
    private var code = 200
    private var answer = ""
    private lateinit var asked: Request

    private val supabase = Supabase(
        OkHttpClient.Builder().addInterceptor { chain ->
            asked = chain.request()
            Response.Builder().request(asked).protocol(Protocol.HTTP_1_1).code(code).message("-").body(answer.toResponseBody()).build()
        }.build(),
        url = "https://example.supabase.co",
        key = "public",
    )

    private fun sent() = JSONObject(Buffer().also { asked.body!!.writeTo(it) }.readUtf8())

    private fun token(user: String) = """{"access_token":"a","refresh_token":"r","expires_in":3600,"user":$user}"""

    @Test
    fun aSignInIsReadWithWhatGitHubKnows() {
        answer = token("""{"id":"u","email":"me@example.com","user_metadata":{"user_name":"octo","full_name":"Octo Cat","avatar_url":"https://a/1"}}""")
        val before = System.currentTimeMillis()
        val session = supabase.exchange("code", "verifier")
        assertEquals("pkce", asked.url.queryParameter("grant_type"))
        assertEquals("code", sent().getString("auth_code"))
        assertEquals("verifier", sent().getString("code_verifier"))
        assertTrue(session.expiresAt in before + 3_600_000..System.currentTimeMillis() + 3_600_000)
        assertEquals(Session("a", "r", session.expiresAt, "u", "me@example.com", "Octo Cat", "https://a/1"), session)

        // By mail there is no name and no picture; a picture over plain http isn't taken.
        answer = token("""{"id":"u","email":"","user_metadata":{"avatar_url":"http://a/1"}}""")
        val mail = supabase.refresh("r0")
        assertEquals("refresh_token", asked.url.queryParameter("grant_type"))
        assertEquals("r0", sent().getString("refresh_token"))
        assertEquals(listOf(null, null, null), listOf(mail.email, mail.name, mail.picture))
    }

    /** Null, not an error, is how the server says another device saved first. */
    @Test
    fun theLibraryGoesWithTheVersionItWasMadeFrom() {
        val doc = Library(Files.createTempDirectory("supabase").resolve("l.json").toFile())
            .apply { toggleFavorite(Track("a", "A", "X", 100, null)) }.snapshot()
        answer = "8"
        assertEquals(8L, supabase.saveLibrary("token", doc, 7))
        assertEquals("/rest/v1/rpc/save_library", asked.url.encodedPath)
        assertEquals("Bearer token", asked.header("Authorization"))
        assertEquals(7L, sent().getLong("expected_version"))
        assertEquals(doc, LibraryDoc.fromJson(sent().getJSONObject("new_data")))
        answer = "null"
        assertNull(supabase.saveLibrary("token", doc, 7))

        answer = "[]"
        assertNull(supabase.fetchLibrary("token"))
        answer = """[{"data":${doc.toJson()},"version":8}]"""
        assertEquals(Stored(doc, 8), supabase.fetchLibrary("token"))
    }

    @Test
    fun thePictureIsSentOnlyWhenItChanged() {
        supabase.saveProfile("t", "u", RemoteProfile("Аня", "p", 5), withAvatar = false, avatar = null)
        assertEquals("Аня", sent().getString("name"))
        assertEquals(5L, sent().getLong("changed_at"))
        assertFalse("иначе картинка стёрлась бы", sent().has("avatar") || sent().has("avatar_id"))
        supabase.saveProfile("t", "u", RemoteProfile("Аня", null, 5), withAvatar = true, avatar = null)
        assertTrue(sent().isNull("avatar") && sent().has("avatar"))

        val picture = byteArrayOf(1, -2, 3)
        supabase.saveProfile("t", "u", RemoteProfile("Аня", "p", 5), withAvatar = true, avatar = picture)
        answer = """[{"avatar":"${sent().getString("avatar")}"}]"""
        assertArrayEquals(picture, supabase.fetchAvatar("t"))
        answer = """[{"name":"Аня","avatar_id":null,"changed_at":5}]"""
        assertEquals(RemoteProfile("Аня", null, 5), supabase.fetchProfile("t"))
    }

    @Test
    fun aRefusalKeepsItsCodeAndTheServersWords() {
        fun refusal() = runCatching { supabase.fetchLibrary("t") }.exceptionOrNull() as CloudException
        code = 401
        answer = """{"message":"JWT expired"}"""
        assertEquals(401 to "JWT expired", refusal().let { it.status to it.message })
        code = 400
        answer = """{"error":"invalid_grant","error_description":"Invalid Refresh Token"}"""
        assertEquals("Invalid Refresh Token", refusal().message)
        code = 502
        answer = "<html>Bad gateway</html>"
        assertEquals(502 to "HTTP 502", refusal().let { it.status to it.message })
    }

    @Test
    fun theSessionIsKeptInAFileAndABrokenOneMeansSignedOut() {
        val dir = Files.createTempDirectory("session").toFile()
        try {
            val file = dir.resolve("deep/account.json")
            val session = Session("a", "r", 5, "u", null, "Octo", null)
            assertNull(SessionFile(file).load())
            SessionFile(file).save(session)
            assertEquals(session, SessionFile(file).load())
            file.writeText("{\"accessToken\":")
            assertNull(SessionFile(file).load())
            SessionFile(file).save(null)
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
