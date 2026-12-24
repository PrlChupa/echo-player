package dev.echo.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** "1.0.10" as numbers, so 1.0.9 < 1.0.10. */
data class AppVersionNumber(val parts: List<Int>) : Comparable<AppVersionNumber> {
    override fun compareTo(other: AppVersionNumber): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val c = parts.getOrElse(i) { 0 }.compareTo(other.parts.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    override fun toString() = parts.joinToString(".")

    companion object {
        private val pattern = Regex("""[vV]?(\d{1,6}(?:\.\d{1,6}){0,3})""")

        /** "v1.0.10" or "1.0.10"; null for anything else ("latest", "1.0-beta", ""). */
        fun parse(text: String?): AppVersionNumber? {
            val match = pattern.matchEntire(text?.trim() ?: return null) ?: return null
            return AppVersionNumber(match.groupValues[1].split('.').map { it.toInt() })
        }
    }
}

/** The APK of a release, as GitHub lists it. [sha256] is lower-case hex, null if GitHub gave none. */
data class ReleaseAsset(val url: String, val size: Long, val sha256: String?)

/** A published release: its version, its page and its APK (null if it has none). */
data class Release(val version: AppVersionNumber, val page: String, val apk: ReleaseAsset?)

/** GitHub's "latest release" answer. */
object ReleaseJson {
    /** The release, or null for a draft, a pre-release, an odd tag or anything unreadable. */
    fun parse(json: String): Release? = runCatching {
        val o = JSONObject(json)
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val version = AppVersionNumber.parse(o.optString("tag_name")) ?: return null
        val page = o.optString("html_url").takeIf(ReleasePages::isPage) ?: RELEASES_URL
        val assets = o.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            .find { it.optString("name") == Updater.APK_NAME }
            ?.let { a ->
                val digest = a.optString("digest").takeIf { it.startsWith("sha256:", ignoreCase = true) }
                    ?.substringAfter(':')?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                ReleaseAsset(a.optString("browser_download_url"), a.optLong("size", -1), digest)
            }
        Release(version, page, apk)
    }.getOrNull()
}

/**
 * The same facts from GitHub's ordinary web pages. Its API answers 60 times an hour per address,
 * and behind a VPN or a mobile operator thousands of people share one; the pages have no such limit.
 */
object ReleasePages {
    const val LATEST = "$RELEASES_URL/latest"

    // The account can be renamed (GitHub then leads from the old address to the new one), so the
    // owner's name isn't looked at: only GitHub itself, the repository and what is asked of it.
    private const val ANY_OWNER = """https://github\.com/[A-Za-z0-9-]+/echo-player/releases"""
    private val page = Regex("$ANY_OWNER/tag/([^/?#]+)")
    private val moved = Regex("$ANY_OWNER/latest")
    private val file = Regex("$ANY_OWNER/download/v([0-9.]+)/${Regex.escape(Updater.APK_NAME)}")

    fun isPage(url: String) = page.matches(url)

    /** "Latest" under the account's new name. */
    fun isMoved(url: String?) = url != null && moved.matches(url)

    /** The APK of that very [version] in Echo's releases, over https. */
    fun isApk(url: String, version: AppVersionNumber) = file.matchEntire(url)?.groupValues?.get(1) == version.toString()

    fun files(version: AppVersionNumber) = "$RELEASES_URL/expanded_assets/v$version"

    /** "Latest" answers with a redirect to the release's own page, whose address ends in its tag. */
    fun version(location: String?): AppVersionNumber? =
        location?.let(page::matchEntire)?.groupValues?.get(1)?.let(AppVersionNumber::parse)

    /** The checksum listed next to the APK; null if the page doesn't show one where it used to. */
    fun apkDigest(html: String, version: AppVersionNumber): String? =
        html.substringAfter("/releases/download/v$version/${Updater.APK_NAME}\"", "")
            // Up to the next file's link: its checksum isn't ours.
            .substringBefore("/releases/download/")
            .let { Regex("sha256:([0-9a-f]{64})(?![0-9a-f])").find(it) }?.groupValues?.get(1)
}

/** What the update check is doing, for the notice and the "About" card. */
sealed interface UpdateStatus {
    /** Not asked yet this run. */
    data object Unknown : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data object CheckFailed : UpdateStatus
    data class Available(val release: Release) : UpdateStatus
    /** [total] is -1 while unknown. */
    data class Downloading(val release: Release, val done: Long, val total: Long) : UpdateStatus
    data class Failed(val release: Release, val problem: UpdateProblem) : UpdateStatus
}

enum class UpdateProblem {
    /** The download broke off. */
    Network,
    /** GitHub gave no checksum for the file: nothing to check it against, so it isn't offered to install. */
    NoDigest,
    /** The file isn't the one GitHub lists: changed or damaged on the way. */
    Mismatch,
    /** The link doesn't lead to Echo's own releases. */
    WrongSource,
    /** The phone has nothing that would open the APK. */
    Launch,
}

/**
 * Echo looks for its own new versions on GitHub and, when asked, downloads the APK, checks it
 * against the SHA-256 GitHub lists for it and hands it to the system installer, which asks the
 * listener and only takes an APK signed with the same key as the Echo already here.
 * The only request is GitHub's public "latest release" (and the file itself): nothing about the
 * listener goes with it.
 *
 * [current] is this build's version (null: unknown, so nothing is offered). [launch] opens the
 * installer.
 */
class Updater(
    private val http: OkHttpClient,
    private val current: AppVersionNumber?,
    private val dir: File,
    private val launch: suspend (File) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Unknown)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private val userAgent = "Echo/${current ?: "?"}"

    /** GitHub's tag for the last answer: an unchanged answer then costs nothing of the hourly limit. */
    private var etag: String? = null
    private var lastRelease: Release? = null
    /** GitHub's API said "too many requests": until this time its web pages are asked instead. */
    private var quietUntil = 0L

    /**
     * Asks GitHub for the latest release. [manual]: the listener pressed the button, so the check
     * and its failure show. Never throws, except when cancelled.
     */
    suspend fun check(manual: Boolean = false): UpdateStatus = withContext(Dispatchers.IO) {
        val before = _status.value
        if (before is UpdateStatus.Downloading) return@withContext before
        if (manual) _status.value = UpdateStatus.Checking
        val result = runCatching { fetchLatest() }.getOrNull()
        val next = when {
            // A known release stays on offer, also after its download failed.
            result == null -> if (manual || (before !is UpdateStatus.Available && before !is UpdateStatus.Failed)) UpdateStatus.CheckFailed else before
            current != null && result.version > current -> UpdateStatus.Available(result)
            else -> UpdateStatus.UpToDate
        }
        // "Update" may have been pressed while GitHub was answering: the download's own status stays.
        while (true) {
            val seen = _status.value
            if (seen is UpdateStatus.Downloading) return@withContext seen
            if (_status.compareAndSet(seen, next)) break
        }
        // Up to date: whatever was downloaded has been installed.
        if (next == UpdateStatus.UpToDate) cleanUp()
        next
    }

    private fun fetchLatest(client: OkHttpClient = http): Release? {
        if (now() >= quietUntil) {
            val release = askApi(client)
            if (now() >= quietUntil) return release
        }
        return readPages(client)
    }

    /** The latest release by GitHub's web pages; the checksum may be missing, then it can't be installed from here. */
    private fun readPages(client: OkHttpClient): Release? {
        fun get(url: String) = Request.Builder().url(url).header("User-Agent", userAgent).build()
        val stay = client.newBuilder().followRedirects(false).build()
        fun leadsTo(url: String) = stay.newCall(get(url)).execute().use { it.header("Location") }
        val first = leadsTo(ReleasePages.LATEST)
        val location = if (ReleasePages.isMoved(first)) leadsTo(first!!) else first
        val version = ReleasePages.version(location) ?: return null
        val page = "$RELEASES_URL/tag/v$version"
        // Nothing newer: no need for its files.
        if (current == null || version <= current) return Release(version, page, null)
        val digest = runCatching {
            client.newCall(get(ReleasePages.files(version))).execute().use {
                if (it.isSuccessful) ReleasePages.apkDigest(it.body.string(), version) else null
            }
        }.getOrNull()
        return Release(version, page, ReleaseAsset("${TRUSTED_DOWNLOADS}v$version/$APK_NAME", -1, digest))
    }

    private fun askApi(client: OkHttpClient): Release? {
        val request = Request.Builder().url(LATEST_RELEASE_API)
            .header("User-Agent", userAgent)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { etag?.let { header("If-None-Match", it) } }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 304) return lastRelease
            if (response.code == 403 || response.code == 429) {
                val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
                val retry = response.header("Retry-After")?.toLongOrNull()?.times(1000)?.plus(now())
                quietUntil = maxOf(reset ?: 0L, retry ?: 0L, now() + 60 * 60 * 1000L)
                return null
            }
            if (!response.isSuccessful) return null
            val release = ReleaseJson.parse(response.body.string()) ?: return null
            etag = response.header("ETag")
            lastRelease = release
            return release
        }
    }

    /**
     * "Update" was pressed on [offered]. The notice may be hours old and a newer version out since:
     * GitHub is asked once more, and the newest is installed at once, never one version after
     * another. If GitHub doesn't answer soon, or the newest can't be checked, it's [offered].
     */
    suspend fun installLatest(offered: Release) = withContext(Dispatchers.IO) {
        // Shows that the press was taken, and keeps a check from changing the offer meanwhile.
        _status.value = UpdateStatus.Downloading(offered, 0, offered.apk?.size ?: -1)
        val quick = http.newBuilder().callTimeout(ASK_AGAIN_MS, TimeUnit.MILLISECONDS).build()
        val newest = runCatching { fetchLatest(quick) }.getOrNull()
            ?.takeIf { it.version > offered.version && it.apk?.sha256 != null }
        if (!isActive) _status.value = UpdateStatus.Available(newest ?: offered)
        ensureActive()
        install(newest ?: offered)
    }

    /**
     * Downloads the APK of [release] with its progress in [status], checks it and opens the
     * installer. A copy downloaded and checked before (the installer was closed, or the phone had
     * to be told to allow it) is used again. Cancelling the coroutine stops the download and
     * removes the part.
     */
    suspend fun install(release: Release) = withContext(Dispatchers.IO) {
        val apk = release.apk
        val problem = when {
            // Only Echo's own release of that very version, over https.
            apk == null || !ReleasePages.isApk(apk.url, release.version) -> UpdateProblem.WrongSource
            apk.sha256 == null -> UpdateProblem.NoDigest
            else -> null
        }
        if (problem != null || apk == null) {
            _status.value = UpdateStatus.Failed(release, problem ?: UpdateProblem.WrongSource)
            return@withContext
        }
        val file = File(dir, "Echo-${release.version}.apk")
        val ready = file.isFile && runCatching { file.inputStream().use(::sha256) }.getOrNull() == apk.sha256
        if (!ready && !fetch(release, apk, file)) return@withContext
        try {
            launch(file)
            // From here it's between the listener and the system. Closed there, the update is simply still on offer.
            _status.value = UpdateStatus.Available(release)
        } catch (e: CancellationException) {
            _status.value = UpdateStatus.Available(release)
            throw e
        } catch (e: Exception) {
            Journal.log("обновление ${release.version}: установщик не открылся: $e")
            _status.value = UpdateStatus.Failed(release, UpdateProblem.Launch)
        }
    }

    /** Downloads [apk] into [file] and checks it; false (with the reason in [status]) if it isn't good. */
    private suspend fun fetch(release: Release, apk: ReleaseAsset, file: File): Boolean {
        cleanUp()
        dir.mkdirs()
        val part = File(dir, file.name + ".part")
        fun fail(problem: UpdateProblem): Boolean {
            part.delete()
            _status.value = UpdateStatus.Failed(release, problem)
            return false
        }
        _status.value = UpdateStatus.Downloading(release, 0, apk.size)
        val sum = try {
            download(apk, part) { done, total -> _status.value = UpdateStatus.Downloading(release, done, total) }
        } catch (e: Exception) {
            // Cancelled: the call was closed under the read, which surfaces as an IOException.
            if (e is CancellationException || !currentCoroutineContext().isActive) {
                part.delete()
                _status.value = UpdateStatus.Available(release)
                throw (e as? CancellationException ?: CancellationException("Update cancelled"))
            }
            null
        }
        if (sum == null) return fail(UpdateProblem.Network)
        if (sum != apk.sha256) {
            Journal.log("обновление ${release.version}: SHA-256 $sum, на GitHub указан ${apk.sha256}")
            return fail(UpdateProblem.Mismatch)
        }
        return part.renameTo(file) || fail(UpdateProblem.Network)
    }

    /** Writes the file to [to] and returns its SHA-256 in hex; null if it came short or long. */
    private suspend fun download(apk: ReleaseAsset, to: File, progress: (Long, Long) -> Unit): String? {
        // Never from https down to http on a redirect.
        val client = http.newBuilder().followSslRedirects(false).build()
        val call = client.newCall(Request.Builder().url(apk.url).header("User-Agent", userAgent).build())
        // Cancel closes the connection at once, even in the middle of a read.
        @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
        val stop = currentCoroutineContext()[Job]
            ?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { call.cancel() }
        try {
            return read(call, apk, to, progress)
        } finally {
            stop?.dispose()
        }
    }

    private fun read(call: Call, apk: ReleaseAsset, to: File, progress: (Long, Long) -> Unit): String? {
        call.execute().use { response ->
            if (!response.isSuccessful) return null
            val total = response.body.contentLength().takeIf { it > 0 } ?: apk.size
            if (apk.size > 0 && total != apk.size) return null
            var done = 0L
            var shown = 0L
            val sum = to.outputStream().use { output ->
                response.body.byteStream().use { input ->
                    sha256(input) { buffer, n ->
                        output.write(buffer, 0, n)
                        done += n
                        // A step of the bar every half per cent is plenty.
                        if (total <= 0 || done - shown >= total / 200 || done == total) {
                            shown = done
                            progress(done, total)
                        }
                    }
                }
            }
            return sum.takeIf { apk.size <= 0 || done == apk.size }
        }
    }

    /** The listener closed the error: back to offering the update. */
    fun dismissProblem() {
        val s = _status.value
        if (s is UpdateStatus.Failed) _status.value = UpdateStatus.Available(s.release)
    }

    /** Removes what earlier updates left behind, broken-off downloads included. */
    private fun cleanUp() {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    companion object {
        /** How long a press on "Update" may wait for GitHub's word on a newer version. */
        private const val ASK_AGAIN_MS = 4_000L
        /** What every release calls its APK. */
        const val APK_NAME = "Echo.apk"
        /** echo-player by its number: the account's name can change and then be taken by anyone, the number can't. */
        const val LATEST_RELEASE_API = "https://api.github.com/repositories/1492846104/releases/latest"
        const val TRUSTED_DOWNLOADS = "$RELEASES_URL/download/"

        /** The SHA-256 of all of [input] in hex, handing each piece read to [onRead] on the way. */
        fun sha256(input: InputStream, onRead: (ByteArray, Int) -> Unit): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                onRead(buffer, n)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256(input: InputStream): String = sha256(input) { _, _ -> }
    }
}

/** "Later" on the notice: that version stays quiet for a day; a newer one shows at once. */
data class UpdateSnooze(val version: String?, val until: Long) {
    fun hides(release: Release, now: Long): Boolean = version == release.version.toString() && now < until

    companion object {
        const val LATER_MS = 24 * 60 * 60 * 1000L
        val None = UpdateSnooze(null, 0)
        fun of(release: Release, now: Long) = UpdateSnooze(release.version.toString(), now + LATER_MS)
    }
}

/** The app's side of [Updater]: when to check, "Later", the switch, and the download as a job. */
object Updates {
    private const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L
    /** Asked again sooner when GitHub couldn't be reached: the phone may just have been offline. */
    private const val RETRY_MS = 30 * 60 * 1000L
    /** Not in the way of the first screen and the first track. */
    private const val FIRST_CHECK_MS = 5_000L

    private lateinit var app: Context
    private lateinit var updater: Updater
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var nextCheckAt = 0L

    val status: StateFlow<UpdateStatus> get() = updater.status

    /** Check by itself on start and every few hours; on until turned off. */
    var auto by mutableStateOf(true)
        private set
    var snooze by mutableStateOf(UpdateSnooze.None)
        private set
    /** Moves every minute, so a "Later" that ran out shows the notice again. */
    var clock by mutableLongStateOf(System.currentTimeMillis())
        private set

    /** Echo is on screen: Android lets only a visible app open the installer. */
    val visible = MutableStateFlow(false)

    fun init(context: Context, http: OkHttpClient) {
        app = context.applicationContext
        auto = Settings.autoUpdates(app)
        snooze = Settings.updateSnooze(app)
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        updater = Updater(
            http = http,
            current = AppVersionNumber.parse(version),
            dir = File(app.cacheDir, "updates"),
            launch = { file ->
                // The download may finish while Echo is in the background; the installer waits for it to come back.
                visible.first { it }
                Journal.log("обновление: открываю установщик, ${file.name}")
                openInstaller(file)
            },
        )
    }

    /** Runs while Echo is on screen: a check soon after launch, then every few hours. */
    suspend fun runChecks() {
        delay(FIRST_CHECK_MS)
        while (true) {
            clock = System.currentTimeMillis()
            if (auto && clock >= nextCheckAt) {
                val result = updater.check()
                nextCheckAt = System.currentTimeMillis() + if (result == UpdateStatus.CheckFailed) RETRY_MS else CHECK_EVERY_MS
            }
            delay(60_000)
        }
    }

    fun checkNow() {
        scope.launch { updater.check(manual = true) }
    }

    fun install(release: Release) {
        if (job?.isActive == true) return
        job = scope.launch { updater.installLatest(release) }
    }

    fun cancel() {
        job?.cancel()
    }

    fun later(release: Release) {
        updater.dismissProblem()
        snooze = UpdateSnooze.of(release, System.currentTimeMillis())
        Settings.setUpdateSnooze(app, snooze)
    }

    fun setAutomatic(on: Boolean) {
        auto = on
        Settings.setAutoUpdates(app, on)
    }

    fun openPage(release: Release) {
        runCatching {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /**
     * The system installer over Echo. The first time, Android itself asks to allow installs from
     * Echo and leads to that switch.
     */
    private fun openInstaller(file: File) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", file)
        app.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
