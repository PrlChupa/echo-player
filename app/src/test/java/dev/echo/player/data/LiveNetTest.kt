package dev.echo.player.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

/** When a live test may be skipped instead of failing: [LiveNet] itself, checked without a network. */
class LiveNetTest {
    private val refusals = mutableMapOf<String, String>()
    private var answer: () -> Pair<Int, String> = { 200 to "{}" }
    private val http = OkHttpClient.Builder()
        .addInterceptor(LiveNet.watching(refusals))
        .addInterceptor { chain -> answer().let { (code, body) -> fakeResponse(chain.request(), code, body) } }
        .build()

    private fun ask(url: String) = runCatching { http.newCall(Request.Builder().url(url).build()).execute().close() }
    private fun excuse(vararg services: String) = LiveNet.excuse(AssertionError("empty"), services.toList(), refusals)

    @Test
    fun anAnswerThatEchoCannotReadIsNoExcuse() {
        for (code in listOf(200, 400, 404)) {
            answer = { code to "<html>something new</html>" }
            ask("https://open.spotify.com/embed/playlist/1")
            assertNull("$code", excuse("spotify.com"))
        }
    }

    @Test
    fun aRefusalExcusesOnlyWhoeverWasAsked() {
        for (code in listOf(403, 429, 503)) {
            answer = { code to "" }
            ask("https://lrclib.net/api/get?a=1")
            assertNotNull("$code", excuse("lrclib.net"))
            assertNull(excuse("spotify.com"))
            // It answered after all: a failure now is Echo's.
            answer = { 200 to "" }
            ask("https://lrclib.net/api/get?a=2")
            assertNull(excuse("lrclib.net"))
        }
        answer = { throw IOException("no network") }
        ask("https://lrclib.net/api/get")
        assertNotNull(excuse("lrclib.net"))
    }

    @Test
    fun refusalsSaidWithAnOrdinaryAnswer() {
        answer = { 200 to """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""" }
        ask("https://api.deezer.com/search/artist")
        assertNotNull(excuse("deezer.com"))
        answer = { 200 to """{"error":{"type":"DataException","message":"no data","code":800}}""" }
        ask("https://api.deezer.com/search/artist")
        assertNull(excuse("deezer.com"))
        val captcha = RuntimeException(ReCaptchaException("captcha", "https://www.youtube.com"))
        assertNotNull(LiveNet.excuse(captcha, emptyList(), emptyMap()))
    }

    @Test
    fun youTubeMusicMissingInACountryHidesNothing() {
        answer = { 403 to "" }
        ask("https://music.youtube.com/youtubei/v1/search")
        assertNull(excuse(*LiveNet.YOUTUBE))
        ask("https://rr3---sn-abc.googlevideo.com/videoplayback?id=1")
        assertNotNull(excuse(*LiveNet.YOUTUBE))
    }
}
