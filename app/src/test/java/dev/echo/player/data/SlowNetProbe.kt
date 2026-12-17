package dev.echo.player.data

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * A diagnostic, not a check: where the time goes from search to the first sound on a bad
 * connection. Run with ECHO_PROBE=1; skipped otherwise.
 */
class SlowNetProbe {

    private class Slow(val latencyMs: Long, val bytesPerSec: Long) : Interceptor {
        val log = StringBuilder()
        override fun intercept(chain: Interceptor.Chain): Response {
            val t0 = System.nanoTime()
            Thread.sleep(latencyMs)
            val response = chain.proceed(chain.request())
            val bytes = response.body!!.bytes()
            Thread.sleep(bytes.size * 1000L / bytesPerSec)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val url = chain.request().url
            synchronized(log) {
                log.append("  ${ms}ms ${bytes.size / 1024}KB ${chain.request().method} ${url.host}${url.encodedPath.take(60)}\n")
            }
            return response.newBuilder().body(bytes.toResponseBody(response.body!!.contentType())).build()
        }
    }

    private fun <T> timed(name: String, slow: Slow, block: () -> T): T {
        slow.log.setLength(0)
        val t0 = System.nanoTime()
        val r = block()
        println("$name: ${(System.nanoTime() - t0) / 1_000_000} ms\n${slow.log}")
        return r
    }

    @Test
    fun probe() {
        assumeTrue(System.getenv("ECHO_PROBE") == "1")
        // Roughly a poor 3G link: 300 ms round trip, ~40 KB/s.
        val slow = Slow(latencyMs = 300, bytesPerSec = 40_000)
        val client = OkHttpClient.Builder().addNetworkInterceptor(slow).readTimeout(60, TimeUnit.SECONDS).build()
        YouTube.init(OkHttpDownloader(client), Locale.forLanguageTag("ru-RU"))

        val page = timed("search", slow) { YouTube.search("Кино Группа крови") }
        val id = page.tracks.first().id
        timed("search again", slow) { YouTube.search("Земфира искала") }
        timed("warmUp (at app start)", slow) { YouTube.warmUp() }
        val url = timed("audio #1, slow link", slow) { YouTube.audio(id, maxBitrate = 120_000).url }
        timed("audio #2", slow) { YouTube.audio(page.tracks[1].id, maxBitrate = 120_000) }
        println("itag=" + Regex("[?&]itag=(\\d+)").find(url)?.groupValues?.get(1) +
            " clen=" + Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1))
        timed("first 64KB of audio", slow) {
            client.newCall(Request.Builder().url(url).header("Range", "bytes=0-65535").build()).execute().use { it.code }
        }
        println("cover: " + page.tracks.first().thumbnail)
    }
}
