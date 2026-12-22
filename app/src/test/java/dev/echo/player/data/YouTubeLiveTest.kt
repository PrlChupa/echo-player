package dev.echo.player.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.Locale

/** Hits real YouTube Music. Run with: gradlew :app:testDebugUnitTest */
class YouTubeLiveTest {

    companion object {
        private val client = OkHttpClient()

        @BeforeClass
        @JvmStatic
        fun setUp() {
            YouTube.init(OkHttpDownloader(client), Locale.forLanguageTag("ru-RU"))
        }
    }

    @Test
    fun cleansVideoNoiseFromTitles() {
        assertEquals("Happy", YouTube.cleanTitle("Happy (Official Video)"))
        assertEquals("Я свободен", YouTube.cleanTitle("Я свободен (Official video)"))
        assertEquals("Чародейка", YouTube.cleanTitle("Чародейка ( официальный видеоклип)"))
        assertEquals("порезы на руках (slowed)", YouTube.cleanTitle("порезы на руках (slowed)"))
        assertEquals("Get Lucky (feat. Pharrell)", YouTube.cleanTitle("Get Lucky (feat. Pharrell) [Official Audio]"))
    }

    @Test
    fun suggestsAsYouType() {
        val one = YouTube.suggestions("b")
        val more = YouTube.suggestions("blinding l")
        println("b → $one")
        println("blinding l → $more")
        assertTrue(one.size >= 3)
        assertTrue(more.any { it.contains("blinding lights", ignoreCase = true) })
        // YouTube Music knows little of a rare word; YouTube's general list still answers.
        println("фенибут → ${YouTube.suggestions("фенибут")}")
        assertTrue(YouTube.suggestions("  ").isEmpty())
    }

    @Test
    fun readsYouTubeMusicSuggestions() {
        val json = """{"contents":[{"searchSuggestionsSectionRenderer":{"contents":[
            {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"the weeknd "},{"text":"blinding lights","bold":true}]}}},
            {"historySuggestionRenderer":{}},
            {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"blinding lights slowed"}]}}}
        ]}}]}"""
        assertEquals(listOf("the weeknd blinding lights", "blinding lights slowed"), YouTube.parseMusicSuggestions(json))
        assertEquals(emptyList<String>(), YouTube.parseMusicSuggestions("""{"responseContext":{}}"""))
    }

    /** YouTube puts a "may be inappropriate" warning over some searches; the results are still there. */
    @Test
    fun searchesPastYouTubesContentWarning() {
        val page = YouTube.search("SUA CAVALONA")
        println("found ${page.tracks.size}")
        page.tracks.take(5).forEach { println("  $it") }
        assertTrue(page.tracks.isNotEmpty())
        // And what it finds plays.
        assertTrue(YouTube.audioUrl(page.tracks.first().id).startsWith("http"))
    }

    /** Hour-long videos (soundtracks played whole, streams) show up for a game's name: they are left out. */
    @Test
    fun searchLeavesOutWhatIsTooLongToBeASong() {
        val page = YouTube.search("expedition 33 ost full soundtrack")
        assertTrue(page.tracks.isNotEmpty())
        assertTrue(page.tracks.joinToString { "${it.title} ${it.durationSec}" }, page.tracks.all { it.durationSec in 1..YouTube.MAX_TRACK_SEC })
    }

    @Test
    fun searchesResolvesAndDownloadsAudio() {
        val page = YouTube.search("Кино Группа крови")
        println("found ${page.tracks.size}, more=${page.hasMore}")
        page.tracks.take(5).forEach { println("  $it") }
        assertTrue(page.tracks.isNotEmpty())

        val next = YouTube.more(page)
        println("page 2: ${next.tracks.size}")

        val mix = YouTube.mix(page.tracks.first().id)
        println("mix: ${mix.size} tracks")
        assertTrue(mix.size > 10)

        val track = page.tracks.first()
        val url = YouTube.audioUrl(track.id)
        println("audio url host: ${url.substringAfter("://").substringBefore('/')}")

        val started = System.nanoTime()
        val bytes = client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", OkHttpDownloader.USER_AGENT)
                .header("Range", "bytes=0-1048575") // the app reads in ranged chunks too
                .build()
        ).execute().use { response ->
            println("http ${response.code}, type ${response.header("Content-Type")}")
            assertTrue(response.isSuccessful)
            response.body.bytes().size
        }
        val seconds = (System.nanoTime() - started) / 1e9
        println("downloaded ${bytes / 1024} KiB in %.1f s (%.0f KiB/s)".format(seconds, bytes / 1024 / seconds))
        assertTrue(bytes == 1_048_576)
    }
}
