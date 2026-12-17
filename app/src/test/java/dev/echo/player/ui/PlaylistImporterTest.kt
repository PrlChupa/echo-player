package dev.echo.player.ui

import dev.echo.player.data.ImportException
import dev.echo.player.data.ImportLink
import dev.echo.player.data.SourcePlaylist
import dev.echo.player.data.SourceTrack
import dev.echo.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/** The import with a pretend Spotify and a pretend YouTube: no network. */
class PlaylistImporterTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private val source = SourcePlaylist(
        name = "Ночь",
        tracks = listOf(
            SourceTrack("Прованс", listOf("Ёлка"), 204),
            SourceTrack("Бросай", listOf("Ёлка"), 184),
            SourceTrack("Нигде нет", listOf("Никто"), 200),
        ),
        total = 150,
    )

    private fun search(query: String): List<Track> = when {
        "Прованс" in query -> listOf(Track("p", "Прованс", "Ёлка", 205, null))
        "Бросай" in query -> listOf(Track("b", "Бросай", "Ёлка", 184, null))
        else -> listOf(Track("x", "Что-то другое", "Кто-то", 100, null))
    }

    private fun PlaylistImporter.waitFor(timeoutMs: Long = 10_000, done: (ImportStep) -> Boolean): ImportStep {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            step.value.let { if (done(it)) return it }
            Thread.sleep(10)
        }
        error("still ${step.value}")
    }

    @Test
    fun importsALinkIntoAPlaylistAndNamesWhatIsMissing() {
        var created: Pair<String, List<Track>>? = null
        val importer = PlaylistImporter(
            scope,
            load = { link ->
                assertEquals(ImportLink.Spotify(ImportLink.Spotify.Kind.Playlist, "37i9dQZF1DXcBWIGoYBM5M"), link)
                source
            },
            search = ::search,
            create = { name, tracks -> created = name to tracks; "new-id" },
        )
        importer.open()
        assertEquals(ImportStep.Input(), importer.step.value)
        importer.start("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x")
        val done = importer.waitFor { it is ImportStep.Finished } as ImportStep.Finished

        assertEquals("Ночь", created?.first)
        assertEquals(listOf("p", "b"), created?.second?.map { it.id })
        assertEquals("new-id", done.playlistId)
        assertEquals(2, done.found)
        assertEquals(3, done.total)
        assertEquals(150, done.sourceTotal)
        assertEquals(listOf("Никто — Нигде нет"), done.missing.map { it.label })
        assertEquals("Найдено 2 из 3", RuStrings.importFound(done.found, done.total))

        importer.close()
        assertEquals(ImportStep.Closed, importer.step.value)
    }

    @Test
    fun aWrongLinkSaysSoAndLoadsNothing() {
        var loaded = false
        val importer = PlaylistImporter(scope, { loaded = true; source }, ::search, { _, _ -> "id" })
        importer.start("https://www.youtube.com/watch?v=x")
        assertEquals(ImportStep.Input("https://www.youtube.com/watch?v=x", ImportError.BadLink), importer.step.value)
        assertFalse(loaded)
    }

    @Test
    fun aPrivatePlaylistIsExplained() {
        val importer = PlaylistImporter(
            scope,
            { throw ImportException(ImportException.Reason.NotFound) },
            ::search,
            { _, _ -> "id" },
        )
        importer.start("music.yandex.ru/users/someone/playlists/3")
        val step = importer.waitFor { it is ImportStep.Input }
        assertEquals(ImportStep.Input("music.yandex.ru/users/someone/playlists/3", ImportError.NotFound), step)
    }

    @Test
    fun noNetworkAndACaptchaAreToldApart() {
        val offline = PlaylistImporter(scope, { source }, { throw java.io.IOException("offline") }, { _, _ -> "id" })
        offline.start("https://open.spotify.com/album/4LH4d3cOWNNsVw41Gqt2kv")
        assertEquals(ImportError.Unavailable, (offline.waitFor { it is ImportStep.Input } as ImportStep.Input).error)

        val limited = PlaylistImporter(scope, { source }, { throw ReCaptchaException("captcha", "") }, { _, _ -> "id" })
        limited.start("https://open.spotify.com/album/4LH4d3cOWNNsVw41Gqt2kv")
        assertEquals(ImportError.Limited, (limited.waitFor { it is ImportStep.Input } as ImportStep.Input).error)
    }

    @Test
    fun nothingFoundCreatesNothing() {
        var created = false
        val importer = PlaylistImporter(scope, { source }, { emptyList() }, { _, _ -> created = true; "id" })
        importer.start("https://open.spotify.com/album/4LH4d3cOWNNsVw41Gqt2kv")
        assertEquals(ImportError.NothingFound, (importer.waitFor { it is ImportStep.Input } as ImportStep.Input).error)
        assertFalse(created)
    }

    @Test
    fun cancellingMidwayCreatesNoPlaylist() {
        var created: String? = null
        val slow = SourcePlaylist("Долго", (1..30).map { SourceTrack("Song $it", listOf("A"), 100) }, 30)
        val importer = PlaylistImporter(
            scope,
            { slow },
            { q -> Thread.sleep(300); listOf(Track(q, q.removePrefix("A "), "A", 100, null)) },
            { name, _ -> created = name; "id" },
        )
        importer.start("https://open.spotify.com/album/4LH4d3cOWNNsVw41Gqt2kv")
        val matching = importer.waitFor { it is ImportStep.Matching } as ImportStep.Matching
        assertEquals(30, matching.total)
        importer.close()
        assertEquals(ImportStep.Closed, importer.step.value)
        Thread.sleep(700)
        assertNull(created)
        assertEquals(ImportStep.Closed, importer.step.value)
    }

    @Test
    fun progressNeverStepsBack() {
        val many = SourcePlaylist("Много", (1..12).map { SourceTrack("Song $it", listOf("A"), 100) }, 12)
        val importer = PlaylistImporter(
            scope,
            { many },
            { q -> Thread.sleep((5L..30L).random()); listOf(Track(q, q.removePrefix("A "), "A", 100, null)) },
            { _, _ -> "id" },
        )
        importer.start("https://open.spotify.com/album/4LH4d3cOWNNsVw41Gqt2kv")
        var last = 0
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            when (val s = importer.step.value) {
                is ImportStep.Matching -> { assertTrue(s.done >= last); last = s.done }
                is ImportStep.Finished -> { assertEquals(12, s.found); return }
                else -> Unit
            }
            Thread.sleep(2)
        }
        error("did not finish")
    }
}
