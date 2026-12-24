package dev.echo.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import kotlin.random.Random

/** The update check against a made-up GitHub: versions, the answer, "Later", the download and its checks. */
class UpdatesTest {

    private val apk = Random(11).nextBytes(700 * 1024 + 5)
    private var tag = "v1.0.40"
    private var digest: String? = "sha256:" + Updater.sha256(apk.inputStream())
    private var url: String? = null
    /** The account's new name, once it was renamed. */
    private var movedTo: String? = null
    private var apiCode = 200
    @Volatile private var slow = false
    /** The connection ends after this many bytes, though more were promised. */
    private var cutAt = Int.MAX_VALUE
    private var retryAfter: String? = null
    private var now = 1_000_000_000L
    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private val dir = Files.createTempDirectory("updates").toFile()
    private val launched = mutableListOf<File>()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val gitHub = Interceptor { chain ->
        val request = chain.request()
        requests += request
        fun answer(code: Int) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("-")
        if (request.url.toString() == Updater.LATEST_RELEASE_API) {
            when {
                apiCode != 200 -> answer(apiCode).apply { retryAfter?.let { header("Retry-After", it) } }.body("".toResponseBody()).build()
                request.header("If-None-Match") == "\"$tag\"" -> answer(304).body("".toResponseBody()).build()
                else -> answer(200).header("ETag", "\"$tag\"").body(releaseJson().toResponseBody()).build()
            }
        } else if (movedTo != null && request.url.toString() == ReleasePages.LATEST) {
            answer(301).header("Location", "https://github.com/$movedTo/echo-player/releases/latest").body("".toResponseBody()).build()
        } else if (movedTo != null && request.url.toString() == "https://github.com/$movedTo/echo-player/releases/latest") {
            answer(302).header("Location", "https://github.com/$movedTo/echo-player/releases/tag/$tag").body("".toResponseBody()).build()
        } else if (request.url.toString() == ReleasePages.LATEST) {
            answer(302).header("Location", "$RELEASES_URL/tag/$tag").body("".toResponseBody()).build()
        } else if ("/expanded_assets/" in request.url.toString()) {
            answer(200).body(filesPage().toResponseBody()).build()
        } else {
            answer(200).body(download(chain.call()::isCanceled).buffer().asResponseBody(null, apk.size.toLong())).build()
        }
    }

    /** The file, all at once or (when [slow]) in small late pieces, breaking off once cancelled like a real one. */
    private fun download(cancelled: () -> Boolean) = object : Source {
        private var at = 0
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (at == apk.size || at >= cutAt) return -1
            if (slow) Thread.sleep(50)
            if (cancelled()) throw IOException("Canceled")
            val n = minOf(8 * 1024, apk.size - at, byteCount.toInt())
            sink.write(apk, at, n)
            at += n
            return n.toLong()
        }
        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    /** How GitHub's page lists a release's files, shortened; another file stands before and after ours. */
    private fun filesPage(): String {
        fun row(name: String, sum: String?) =
            """<li><a href="/TomiRoba/echo-player/releases/download/$tag/$name" rel="nofollow"><span>$name</span></a>""" +
                (sum?.let { """<span class="Truncate-text">$it</span><clipboard-copy value="$it">""" } ?: "") + "</li>"
        return row("a.txt", "sha256:" + "1".repeat(64)) + row("Echo.apk", digest) + row("z.txt", "sha256:" + "2".repeat(64))
    }

    private fun releaseJson() = JSONObject()
        .put("tag_name", tag).put("html_url", "$RELEASES_URL/tag/$tag").put("draft", false).put("prerelease", false)
        .put(
            "assets",
            JSONArray().put(
                JSONObject().put("name", "Echo.apk").put("size", apk.size).put("digest", digest)
                    .put("browser_download_url", url ?: "$RELEASES_URL/download/$tag/Echo.apk"),
            ),
        ).toString()

    private fun updater(current: String? = "1.0.39", launch: suspend (File) -> Unit = { launched += it }) = Updater(
        http = OkHttpClient.Builder().addInterceptor(gitHub).build(),
        current = AppVersionNumber.parse(current),
        dir = dir,
        launch = launch,
        now = { now },
    )

    private fun downloads() = requests.count { it.url.encodedPath.endsWith("/Echo.apk") }

    private suspend fun Updater.offered() = (check(manual = true) as UpdateStatus.Available).release

    private fun problem(u: Updater) = (u.status.value as UpdateStatus.Failed).problem

    @Test
    fun versionsCompareAsNumbers() {
        val v = { s: String -> AppVersionNumber.parse(s)!! }
        assertTrue(v("1.0.9") < v("1.0.10"))
        assertEquals(0, v("v1.0.39").compareTo(v("1.0.39")))
        assertEquals(0, v("1.0").compareTo(v("1.0.0")))
        assertTrue(v("2.0.0") > v("1.99.99"))
        listOf(null, "", "latest", "v", "1.0-beta", "v1.0.39-rc1", "1..2", "x1.0.0").forEach { assertNull(it, AppVersionNumber.parse(it)) }
        // GitHub's redirect counts only when it leads to a release of Echo's own.
        assertEquals("1.0.40", ReleasePages.version("$RELEASES_URL/tag/v1.0.40").toString())
        listOf(null, RELEASES_URL, "https://example.com/tag/v1.0.40").forEach { assertNull(it, ReleasePages.version(it)) }
    }

    @Test
    fun draftsPrereleasesAndJunkAreSkipped() {
        assertEquals("1.0.40", ReleaseJson.parse(releaseJson())!!.version.toString())
        assertNull(ReleaseJson.parse(JSONObject(releaseJson()).put("draft", true).toString()))
        assertNull(ReleaseJson.parse(JSONObject(releaseJson()).put("prerelease", true).toString()))
        assertNull(ReleaseJson.parse(JSONObject(releaseJson()).put("tag_name", "nightly").toString()))
        assertNull(ReleaseJson.parse("<html>rate limited</html>"))
        digest = "md5:0123"
        assertNull(ReleaseJson.parse(releaseJson())!!.apk!!.sha256)
    }

    @Test
    fun onlyANewerReleaseIsOffered() = runBlocking {
        assertTrue(updater().check() is UpdateStatus.Available)
        assertEquals("Echo/1.0.39", requests.single().header("User-Agent"))
        assertEquals(UpdateStatus.UpToDate, updater(current = "1.0.40").check())
        assertEquals(UpdateStatus.UpToDate, updater(current = "?").check())
        tag = "v1.0.9"
        assertEquals(UpdateStatus.UpToDate, updater(current = "1.0.10").check())
    }

    @Test
    fun aFailedCheckKeepsWhatWasOffered() = runBlocking {
        apiCode = 500
        val u = updater()
        assertEquals(UpdateStatus.CheckFailed, u.check())
        apiCode = 200
        u.check()
        apiCode = 500
        assertTrue(u.check() is UpdateStatus.Available)
    }

    @Test
    fun anUnchangedAnswerIsAskedWithItsTag() = runBlocking {
        val u = updater()
        u.check()
        assertTrue(u.check() is UpdateStatus.Available)
        assertEquals("\"v1.0.40\"", requests.last().header("If-None-Match"))
    }

    @Test
    fun whenTheApiIsLimitedItsWebPagesAreReadInstead() = runBlocking {
        apiCode = 403
        val u = updater()
        val release = u.offered()
        assertEquals("1.0.40", release.version.toString())
        assertEquals("$RELEASES_URL/tag/v1.0.40", release.page)
        u.install(release)
        assertArrayEquals(apk, launched.single().readBytes()) // checked against the page's checksum
        // The API is left alone while it asked to wait.
        u.check()
        assertEquals(1, requests.count { it.url.host == "api.github.com" })
        tag = "v1.0.39"
        assertEquals(UpdateStatus.UpToDate, u.check())
    }

    @Test
    fun aPageWithoutTheChecksumIsNotInstalledFrom() = runBlocking {
        apiCode = 403
        digest = null // the neighbours' checksums aren't taken for it
        val u = updater()
        u.install(u.offered())
        assertEquals(UpdateProblem.NoDigest, problem(u))
        assertEquals(0, downloads())
    }

    @Test
    fun laterHidesThatVersionForADay() {
        val r = ReleaseJson.parse(releaseJson())!!
        val now = 1_000_000L
        val snooze = UpdateSnooze.of(r, now)
        assertTrue(snooze.hides(r, now + UpdateSnooze.LATER_MS - 1))
        assertFalse(snooze.hides(r, now + UpdateSnooze.LATER_MS))
        assertFalse(snooze.hides(r.copy(version = AppVersionNumber.parse("1.0.41")!!), now + 1)) // a newer one shows at once
        assertFalse(UpdateSnooze.None.hides(r, now))
    }

    @Test
    fun aGoodDownloadIsOpenedAndUsedAgain() = runBlocking {
        val u = updater()
        val release = u.offered()
        u.install(release)
        assertEquals("Echo-1.0.40.apk", launched.single().name)
        assertArrayEquals(apk, launched.single().readBytes())
        // The installer was closed: the update is still on offer, and isn't downloaded twice.
        assertTrue(u.status.value is UpdateStatus.Available)
        u.install(release)
        assertEquals(2, launched.size)
        assertEquals(1, downloads())
        // Tampered with meanwhile: downloaded anew.
        launched.last().writeText("not it")
        u.install(release)
        assertEquals(2, downloads())
        assertArrayEquals(apk, launched.last().readBytes())
    }

    @Test
    fun aChangedFileIsRefused() = runBlocking {
        digest = "sha256:" + "0".repeat(64)
        val u = updater()
        u.install(u.offered())
        assertEquals(UpdateProblem.Mismatch, problem(u))
        assertTrue(launched.isEmpty())
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun noChecksumOrAnotherSourceIsNotEvenDownloaded() = runBlocking {
        digest = null
        updater().let { it.install(it.offered()); assertEquals(UpdateProblem.NoDigest, problem(it)) }
        for (bad in listOf("https://example.com/v1.0.40/Echo.apk", "$RELEASES_URL/download/v1.0.38/Echo.apk")) {
            url = bad
            updater().let { it.install(it.offered()); assertEquals(UpdateProblem.WrongSource, problem(it)) }
        }
        assertTrue(launched.isEmpty())
        assertEquals(0, downloads())
    }

    @Test
    fun cancellingStopsTheDownloadAndCleansUp() = runBlocking {
        slow = true
        val u = updater()
        val release = u.offered()
        val job = async(Dispatchers.Default) { u.install(release) }
        withTimeout(10_000) {
            while ((u.status.value as? UpdateStatus.Downloading)?.done?.let { it > 0 } != true) delay(20)
        }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(u.status.value is UpdateStatus.Available)
        assertTrue(launched.isEmpty())
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun anInstallerThatWontOpenIsSaid() = runBlocking {
        val u = updater(launch = { throw IOException("blocked") })
        u.install(u.offered())
        assertEquals(UpdateProblem.Launch, problem(u))
        u.dismissProblem()
        assertTrue(u.status.value is UpdateStatus.Available)
    }

    @Test
    fun onceUpToDateTheDownloadedFileGoes() = runBlocking {
        File(dir, "Echo-1.0.40.apk").writeText("installed by now")
        updater(current = "1.0.40").check()
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    /** A release may carry other files too: only the one called exactly Echo.apk is the update. */
    @Test
    fun theApkIsPickedByItsExactName() {
        fun asset(name: String) = JSONObject().put("name", name).put("size", 5).put("browser_download_url", "https://x/$name")
        fun apkOf(vararg names: String) =
            ReleaseJson.parse(JSONObject(releaseJson()).put("assets", JSONArray(names.map(::asset))).toString())!!.apk
        assertEquals("https://x/Echo.apk", apkOf("Echo.apk.sha256", "Echo-debug.apk", "echo.apk", "Echo.apk", "Echo.exe")?.url)
        assertNull(apkOf("Echo-debug.apk", "echo.apk", "Echo.apk.sha256"))
        assertNull(apkOf())
        assertNull(ReleaseJson.parse(JSONObject(releaseJson()).apply { remove("assets") }.toString())!!.apk)
    }

    @Test
    fun aDownloadCutShortOrOfAnotherSizeIsRefused() = runBlocking {
        cutAt = 100 * 1024
        val u = updater()
        val release = u.offered()
        u.install(release)
        assertEquals(UpdateProblem.Network, problem(u))
        cutAt = Int.MAX_VALUE
        u.install(release.copy(apk = release.apk!!.copy(size = apk.size + 1L)))
        assertEquals(UpdateProblem.Network, problem(u))
        assertTrue(launched.isEmpty())
        assertTrue(dir.listFiles().isNullOrEmpty())
        // The connection is back: the same release installs.
        u.install(release)
        assertArrayEquals(apk, launched.single().readBytes())
    }

    /** A limited API is left alone for an hour, or for as long as it asks, and then asked again. */
    @Test
    fun theApiIsAskedAgainOnceTheWaitIsOver() = runBlocking {
        fun asked() = requests.count { it.url.host == "api.github.com" }
        for ((header, wait) in listOf(null to 3_600_000L, "60" to 3_600_000L, "7200" to 7_200_000L)) {
            requests.clear()
            retryAfter = header
            apiCode = 429
            val u = updater()
            u.check()
            now += wait - 1
            u.check()
            assertEquals("Retry-After $header", 1, asked())
            apiCode = 200
            now += 1
            assertTrue(u.check() is UpdateStatus.Available)
            assertEquals("Retry-After $header", 2, asked())
        }
    }

    @Test
    fun aCheckLeavesARunningDownloadAlone() = runBlocking {
        slow = true
        val u = updater()
        val release = u.offered()
        val job = async(Dispatchers.Default) { u.install(release) }
        withTimeout(10_000) { while (u.status.value !is UpdateStatus.Downloading) delay(5) }
        val before = requests.count { it.url.host == "api.github.com" }
        assertTrue(u.check(manual = true) is UpdateStatus.Downloading)
        assertEquals(before, requests.count { it.url.host == "api.github.com" })
        slow = false
        withTimeout(30_000) { job.await() }
        assertArrayEquals(apk, launched.single().readBytes())
    }

    @Test
    fun aRenamedAccountStillUpdates() = runBlocking {
        for (api in listOf(200, 403)) {
            launched.clear()
            dir.listFiles()?.forEach { it.delete() }
            apiCode = api
            movedTo = "New-Name1"
            url = "https://github.com/$movedTo/echo-player/releases/download/$tag/Echo.apk"
            val u = updater()
            u.installLatest(u.offered())
            assertEquals("API $api", "Echo-1.0.40.apk", launched.single().name)
        }
    }

    @Test
    fun onlyEchosOwnFileOfThatVersionIsTrusted() {
        val v = AppVersionNumber.parse("1.0.40")!!
        assertTrue(ReleasePages.isApk("$RELEASES_URL/download/v1.0.40/Echo.apk", v))
        listOf(
            "http://github.com/a/echo-player/releases/download/v1.0.40/Echo.apk",
            "https://github.com.evil.example/a/echo-player/releases/download/v1.0.40/Echo.apk",
            "https://github.com/a/other/releases/download/v1.0.40/Echo.apk",
            "https://github.com/a/b/echo-player/releases/download/v1.0.40/Echo.apk",
            "https://github.com/a/echo-player/releases/download/v1.0.41/Echo.apk",
            "https://github.com/a/echo-player/releases/download/v1.0.40/Echo.apk?x",
            "https://github.com/a/echo-player/releases/download/v1.0.40/Other.apk",
        ).forEach { assertFalse(it, ReleasePages.isApk(it, v)) }
    }

    @Test
    fun severalVersionsBehindGoesStraightToTheNewest() = runBlocking {
        val u = updater(current = "1.0.27")
        tag = "v1.0.31"
        u.installLatest(u.offered())
        assertEquals("Echo-1.0.31.apk", launched.single().name)
        assertEquals(1, downloads())
    }

    @Test
    fun aVersionReleasedAfterTheNoticeIsInstalledInstead() = runBlocking {
        for (api in listOf(200, 403)) {
            launched.clear()
            requests.clear()
            dir.listFiles()?.forEach { it.delete() }
            tag = "v1.0.40"
            apiCode = api
            val u = updater()
            val offered = u.offered()
            tag = "v1.0.43"
            u.installLatest(offered)
            assertEquals("Echo-1.0.43.apk", launched.single().name)
            assertEquals(1, downloads())
            assertEquals("1.0.43", (u.status.value as UpdateStatus.Available).release.version.toString())
        }
    }

    @Test
    fun theOfferedVersionIsInstalledWhenNothingBetterIsKnown() = runBlocking {
        // GitHub doesn't answer; the newer one has no checksum; "latest" went back to an older one.
        val changes = listOf<() -> Unit>({ apiCode = 500 }, { tag = "v1.0.41"; digest = null }, { tag = "v1.0.38" })
        val good = digest
        for (change in changes) {
            launched.clear()
            dir.listFiles()?.forEach { it.delete() }
            tag = "v1.0.40"
            digest = good
            apiCode = 200
            val u = updater()
            val offered = u.offered()
            change()
            u.installLatest(offered)
            assertEquals("Echo-1.0.40.apk", launched.single().name)
        }
    }

    @Test
    fun aFailedDownloadStaysOnOfferWhenTheNextCheckFailsToo() = runBlocking {
        val u = updater()
        val release = u.offered()
        cutAt = 1
        u.install(release)
        assertTrue(u.status.value is UpdateStatus.Failed)
        // Neither the API nor the pages lead to a release.
        apiCode = 500
        tag = "junk"
        assertTrue(u.check() is UpdateStatus.Failed)
        assertEquals(UpdateStatus.CheckFailed, u.check(manual = true))
    }
}
