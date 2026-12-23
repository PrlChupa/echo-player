package dev.echo.player.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.random.Random

/** Builds "My wave" from real YouTube mixes. Run with: gradlew :app:testDebugUnitTest */
class WaveLiveTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun setUp() {
            YouTube.init(OkHttpDownloader(LiveNet.http), Locale.forLanguageTag("ru-RU"))
        }
    }

    @get:Rule
    val live = LiveNet(*LiveNet.YOUTUBE)

    private fun track(id: String, title: String, artist: String) = Track(id, title, artist, 240, null)

    @Test
    fun aTracksWaveGoesOnFromOneTrack() = runBlocking {
        val wave = Wave(Library(File.createTempFile("library", ".json").apply { delete() }), Random(42))
        val from = track("xKpzH5bxYsk", "Группа Крови", "Виктор Цой")
        wave.start(from)
        val seen = mutableSetOf(from.id)
        repeat(3) { n ->
            val batch = wave.nextBatch()
            println("TRACK WAVE batch ${n + 1} (${batch.size}): ${batch.take(6).map { it.artist + " - " + it.title }}")
            assertTrue("batch ${n + 1} should have tracks", batch.size >= 5)
            assertTrue(batch.all { seen.add(it.id) && it.durationSec <= YouTube.MAX_TRACK_SEC })
        }
    }

    @Test
    fun buildsBatchesFromFavoritesWithoutRepeatsOrSkippedTracks() = runBlocking {
        val file = File.createTempFile("library", ".json").apply { delete() }
        val library = Library(file)
        library.toggleFavorite(track("xKpzH5bxYsk", "Группа Крови", "Виктор Цой"))
        library.toggleFavorite(track("5NV6Rdv1a3I", "Get Lucky", "Daft Punk"))

        val wave = Wave(library, Random(42))
        assertTrue(wave.hasSeeds())
        wave.start()

        val first = wave.nextBatch()
        println("WAVE batch 1 (${first.size}):")
        first.forEach { println("WAVE   ${it.artist} — ${it.title} (${it.durationSec}s)") }
        assertTrue("first batch should be full", first.size >= 15)
        assertEquals("no duplicates in a batch", first.size, first.map { it.id }.toSet().size)
        assertTrue(first.all { it.durationSec in 60..600 })

        // A track skipped in the first seconds must not come back.
        val skipped = first.first()
        library.recordListen(skipped, completed = false, skipped = true)
        wave.onListened(skipped, completed = false, skipped = true)
        wave.onListened(first[1], completed = true, skipped = false)

        val second = wave.nextBatch()
        println("WAVE batch 2 (${second.size}): ${second.take(5).map { it.title }}")
        assertTrue(second.isNotEmpty())
        assertFalse(second.any { it.id == skipped.id })
        assertTrue("batches don't repeat tracks", second.none { s -> first.any { it.id == s.id } })
    }
}
