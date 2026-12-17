package dev.echo.player.sync

import dev.echo.player.data.LibraryDoc
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Echo's Supabase project. The key is the public one: it opens nothing by itself, the database's rules decide. */
object EchoCloud {
    const val URL = "https://nxppoyokqslfjjosysdt.supabase.co"
    const val KEY = "sb_publishable_BLBE_Oku4MxDRNJcgIHn1A_zzI66ld_"
}

/**
 * A signed-in listener. [expiresAt] is when [accessToken] stops working, in ms since the epoch.
 * [name] and [picture] (a URL) are what the sign-in service knows about them, GitHub's name and
 * avatar; a profile that's still empty starts from them.
 */
data class Session(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val userId: String,
    val email: String?,
    val name: String? = null,
    val picture: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("accessToken", accessToken)
        .put("refreshToken", refreshToken)
        .put("expiresAt", expiresAt)
        .put("userId", userId)
        .put("email", email ?: JSONObject.NULL)
        .put("name", name ?: JSONObject.NULL)
        .put("picture", picture ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Session(
            accessToken = o.getString("accessToken"),
            refreshToken = o.getString("refreshToken"),
            expiresAt = o.getLong("expiresAt"),
            userId = o.getString("userId"),
            email = o.text("email"),
            name = o.text("name"),
            picture = o.text("picture"),
        )

        private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifEmpty { null }
    }
}

/** The profile as the cloud keeps it, without the picture itself (that comes only when it changed). */
data class RemoteProfile(val name: String, val avatarId: String?, val changedAt: Long)

/** Keeping the profile (name and avatar) in the account. */
interface ProfileApi {
    /** Null if this listener has never saved a profile. */
    fun fetchProfile(accessToken: String): RemoteProfile?
    /** The picture as JPEG bytes; null if there is none. */
    fun fetchAvatar(accessToken: String): ByteArray?
    /** Saves the profile; the picture only with [withAvatar] ([avatar] null: no picture). */
    fun saveProfile(accessToken: String, userId: String, profile: RemoteProfile, withAvatar: Boolean, avatar: ByteArray?)
    /** A picture from the sign-in service (GitHub's avatar). */
    fun download(url: String): ByteArray
}

/** Where the session is kept between launches; null means signed out. */
interface SessionStore {
    fun load(): Session?
    fun save(session: Session?)
}

/** A session kept in a file in the app's own folder. */
class SessionFile(private val file: File) : SessionStore {
    override fun load(): Session? = runCatching { Session.fromJson(JSONObject(file.readText())) }.getOrNull()

    override fun save(session: Session?) {
        if (session == null) {
            file.delete()
            return
        }
        file.absoluteFile.parentFile.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(session.toJson().toString())
        java.nio.file.Files.move(
            tmp.toPath(), file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    }
}

/** The library as the cloud keeps it, and its version (each save adds one). */
data class Stored(val doc: LibraryDoc, val version: Long)

/** A refusal from the server; [status] is the HTTP code. */
class CloudException(val status: Int, message: String) : Exception(message)

/** What sync needs from the server: sign-in, and reading and saving the library. */
interface CloudApi {
    /** A finished sign-in: the code the browser came back with, and the verifier made before it went. */
    fun exchange(code: String, verifier: String): Session
    fun refresh(refreshToken: String): Session
    /** Null if this listener has never saved a library. */
    fun fetchLibrary(accessToken: String): Stored?
    /** The new version, or null if another device saved since [expectedVersion] (0: there is none yet). */
    fun saveLibrary(accessToken: String, doc: LibraryDoc, expectedVersion: Long): Long?
    fun signOut(accessToken: String)
}

/**
 * Sign-in with PKCE: a secret [verifier] stays in the app, only its hash ([challenge]) goes
 * through the browser, so a code caught on the way is useless without the app.
 */
object Pkce {
    private val random = SecureRandom()

    fun verifier(): String = ByteArray(48).also(random::nextBytes).let(::base64Url)

    fun challenge(verifier: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun base64Url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** Supabase's auth and data endpoints, over plain HTTP. Every call blocks: run them off the main thread. */
class Supabase(
    private val http: OkHttpClient,
    private val url: String = EchoCloud.URL,
    private val key: String = EchoCloud.KEY,
) : CloudApi, ProfileApi {

    /** The page that signs in with [provider] ("github", "google") and then comes back to [redirect]. */
    fun authorizeUrl(provider: String, redirect: String, challenge: String): String =
        "$url/auth/v1/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("provider", provider)
            .addQueryParameter("redirect_to", redirect)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "s256")
            .build().toString()

    /** Mails a sign-in link to [email]; opening it comes back to [redirect]. New addresses get an account. */
    fun sendMagicLink(email: String, redirect: String, challenge: String) {
        val target = "$url/auth/v1/otp".toHttpUrl().newBuilder().addQueryParameter("redirect_to", redirect).build()
        call(
            Request.Builder().url(target).post(
                JSONObject()
                    .put("email", email.trim())
                    .put("create_user", true)
                    .put("code_challenge", challenge)
                    .put("code_challenge_method", "s256")
                    .toBody(),
            ),
        )
    }

    override fun exchange(code: String, verifier: String): Session =
        token("pkce", JSONObject().put("auth_code", code).put("code_verifier", verifier))

    override fun refresh(refreshToken: String): Session =
        token("refresh_token", JSONObject().put("refresh_token", refreshToken))

    private fun token(grant: String, body: JSONObject): Session {
        val o = JSONObject(call(Request.Builder().url("$url/auth/v1/token?grant_type=$grant").post(body.toBody())))
        val user = o.getJSONObject("user")
        // GitHub's name and avatar, as Supabase passes them on; nothing for a sign-in by mail.
        val meta = user.optJSONObject("user_metadata") ?: JSONObject()
        fun meta(vararg keys: String) = keys.firstNotNullOfOrNull { k -> meta.optString(k).trim().ifEmpty { null } }
        return Session(
            accessToken = o.getString("access_token"),
            refreshToken = o.getString("refresh_token"),
            expiresAt = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000,
            userId = user.getString("id"),
            email = user.optString("email").ifEmpty { null },
            name = meta("full_name", "name", "user_name", "preferred_username"),
            picture = meta("avatar_url", "picture")?.takeIf { it.startsWith("https://") },
        )
    }

    override fun fetchProfile(accessToken: String): RemoteProfile? {
        val rows = org.json.JSONArray(
            call(Request.Builder().url("$url/rest/v1/profiles?select=name,avatar_id,changed_at").get(), accessToken),
        )
        if (rows.length() == 0) return null
        val row = rows.getJSONObject(0)
        return RemoteProfile(
            name = row.optString("name"),
            avatarId = if (row.isNull("avatar_id")) null else row.optString("avatar_id").ifEmpty { null },
            changedAt = row.optLong("changed_at"),
        )
    }

    override fun fetchAvatar(accessToken: String): ByteArray? {
        val rows = org.json.JSONArray(call(Request.Builder().url("$url/rest/v1/profiles?select=avatar").get(), accessToken))
        if (rows.length() == 0) return null
        val row = rows.getJSONObject(0)
        if (row.isNull("avatar")) return null
        return runCatching { Base64.getDecoder().decode(row.getString("avatar")) }.getOrNull()
    }

    override fun saveProfile(accessToken: String, userId: String, profile: RemoteProfile, withAvatar: Boolean, avatar: ByteArray?) {
        val body = JSONObject()
            .put("user_id", userId)
            .put("name", profile.name)
            .put("changed_at", profile.changedAt)
            .put("updated_at", java.time.Instant.now().toString())
        if (withAvatar) {
            body.put("avatar_id", profile.avatarId ?: JSONObject.NULL)
            body.put("avatar", avatar?.let { Base64.getEncoder().encodeToString(it) } ?: JSONObject.NULL)
        }
        // An upsert: the row is made the first time, and later only the columns sent here change.
        call(
            Request.Builder()
                .url("$url/rest/v1/profiles?on_conflict=user_id")
                .header("Prefer", "resolution=merge-duplicates,return=minimal")
                .post(body.toBody()),
            accessToken,
        )
    }

    override fun download(url: String): ByteArray {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw CloudException(response.code, "HTTP ${response.code}")
            val bytes = response.body.bytes()
            check(bytes.size < 10_000_000) { "picture too big" }
            return bytes
        }
    }

    override fun fetchLibrary(accessToken: String): Stored? {
        val rows = org.json.JSONArray(
            call(Request.Builder().url("$url/rest/v1/libraries?select=data,version").get(), accessToken),
        )
        if (rows.length() == 0) return null
        val row = rows.getJSONObject(0)
        return Stored(LibraryDoc.fromJson(row.getJSONObject("data")), row.getLong("version"))
    }

    override fun saveLibrary(accessToken: String, doc: LibraryDoc, expectedVersion: Long): Long? {
        val body = JSONObject().put("new_data", doc.toJson()).put("expected_version", expectedVersion)
        val answer = call(Request.Builder().url("$url/rest/v1/rpc/save_library").post(body.toBody()), accessToken).trim()
        return answer.toLongOrNull()
    }

    override fun signOut(accessToken: String) {
        call(Request.Builder().url("$url/auth/v1/logout").post("".toRequestBody()), accessToken)
    }

    private fun call(request: Request.Builder, accessToken: String? = null): String {
        request.header("apikey", key)
        if (accessToken != null) request.header("Authorization", "Bearer $accessToken")
        http.newCall(request.build()).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw CloudException(response.code, errorText(text) ?: "HTTP ${response.code}")
            return text
        }
    }

    /** Supabase's own words for what went wrong, from whichever field this endpoint puts them in. */
    private fun errorText(body: String): String? = runCatching {
        val o = JSONObject(body)
        listOf("msg", "error_description", "message", "error").firstNotNullOfOrNull { k -> o.optString(k).ifEmpty { null } }
    }.getOrNull()

    private fun JSONObject.toBody() = toString().toRequestBody("application/json".toMediaType())
}
