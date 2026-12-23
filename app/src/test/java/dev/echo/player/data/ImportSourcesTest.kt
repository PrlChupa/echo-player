package dev.echo.player.data

import okhttp3.FormBody
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** Spotify's and Yandex Music's answers, saved small in test resources: no network here. */
class ImportSourcesTest {
    private fun fixture(name: String) = javaClass.getResource("/import/$name")!!.readText()

    @Test
    fun spotifyEmbedGivesTracksWithoutEpisodes() {
        val list = ImportSources.parseSpotifyEmbed(fixture("spotify-embed-playlist.html"))
        assertEquals("Rock Classics", list.name)
        assertEquals(3, list.tracks.size)
        assertEquals(SourceTrack("Dreams - 2004 Remaster", listOf("Fleetwood Mac"), 257), list.tracks[0])
        // Several artists, separated by a comma and a no-break space.
        assertEquals(listOf("Don Toliver", "Tame Impala", "FKA twigs"), list.tracks[2].artists)
        assertEquals(187, list.tracks[2].durationSec)
        assertEquals(3, list.total)
    }

    @Test
    fun spotifyFullPageCountsTheSongs() {
        assertEquals(200, ImportSources.parseSpotifySongCount(fixture("spotify-page-meta.html")))
        assertNull(ImportSources.parseSpotifySongCount("<html></html>"))
    }

    @Test
    fun spotifyNotFoundPageIsNotFound() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"status":404,"title":"Page not found"}}}</script>"""
        val e = assertThrows(ImportException::class.java) { ImportSources.parseSpotifyEmbed(html) }
        assertEquals(ImportException.Reason.NotFound, e.reason)
        val broken = assertThrows(ImportException::class.java) { ImportSources.parseSpotifyEmbed("<html>captcha</html>") }
        assertEquals(ImportException.Reason.Unavailable, broken.reason)
    }

    @Test
    fun yandexPlaylistWithVersionsAndAnEntryWithoutItsTrack() {
        val (list, missing) = ImportSources.parseYandexPlaylist(fixture("yandex-playlist.json"))
        assertEquals("Верните мой 2011", list.name)
        assertEquals(4, list.total)
        assertEquals(
            listOf(
                SourceTrack("Price Tag (Acoustic Version)", listOf("Jessie J"), 198),
                SourceTrack("Titanium (feat. Sia)", listOf("David Guetta", "Sia"), 246),
                SourceTrack("Прованс", listOf("Ёлка"), 204),
            ),
            list.tracks,
        )
        assertEquals(listOf("123"), missing)
    }

    @Test
    fun yandexAlbumAcrossDiscs() {
        val list = ImportSources.parseYandexAlbum(fixture("yandex-album.json"))
        assertEquals("Точки расставлены", list.name)
        assertEquals(3, list.tracks.size)
        assertEquals(listOf("Ёлка"), list.tracks[0].artists)
    }

    @Test
    fun yandexErrorsAreNotFound() {
        val json = """{"invocationInfo":{},"error":{"name":"playlist-not-found","message":""}}"""
        val e = assertThrows(ImportException::class.java) { ImportSources.parseYandexPlaylist(json) }
        assertEquals(ImportException.Reason.NotFound, e.reason)
    }

    @Test
    fun yandexTracksAnswer() {
        val json = """{"result":[{"id":"123","title":"Song","version":"","durationMs":180500,"artists":[{"name":"A"},{"name":"B"}]}]}"""
        assertEquals(listOf("123" to SourceTrack("Song", listOf("A", "B"), 180)), ImportSources.parseYandexTracks(json))
    }

    // --- Whole imports, the service made up --------------------------------------------------------

    private val yandex = ImportLink.YandexUserPlaylist("music blog", "1")
    private val spotify = ImportLink.Spotify(ImportLink.Spotify.Kind.Playlist, "37i9dQZF1DXcBWIGoYBM5M")

    private fun embed(songs: Int) = (1..songs).joinToString(
        ",", """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"name":"P","trackList":[""", "]}}}}}}</script>",
    ) { """{"title":"Song $it","subtitle":"A","duration":180000,"entityType":"track"}""" }

    /** Entries listed by id only are asked for and put where they belong; one that can't be found is left out. */
    @Test
    fun yandexFillsInTheMissingTracksInOrder() {
        val asked = mutableListOf<String>()
        val http = fakeHttp { request ->
            asked += "${request.method} ${request.url.encodedPath}"
            fakeResponse(request, 200, if (request.method == "POST") {
                assertEquals("2,3", (request.body as FormBody).value(0))
                """{"result":[{"id":"2","title":"Second","durationMs":1000}]}"""
            } else """{"result":{"title":"P","trackCount":4,"tracks":[
                {"id":1,"track":{"id":"1","title":"First"}},{"id":2},{"id":3},{"id":4,"track":{"id":"4","title":"Fourth"}}]}}""")
        }
        val list = ImportSources.load(yandex, http)
        assertEquals(listOf("First", "Second", "Fourth"), list.tracks.map { it.title })
        assertEquals(4, list.total)
        assertEquals(listOf("GET /users/music%20blog/playlists/1", "POST /tracks"), asked)
        // Those extra tracks not answered: what the list itself had still comes.
        val half = fakeHttp { if (it.method == "POST") fakeResponse(it, 500, "") else fakeResponse(it, 200, """{"result":{"tracks":[{"id":1,"track":{"id":"1","title":"First"}},{"id":2}]}}""") }
        assertEquals(listOf("First"), ImportSources.load(yandex, half).tracks.map { it.title })
    }

    /** The embed stops at a hundred: the full page says how many are left behind, if it can be read. */
    @Test
    fun aLongSpotifyListSaysHowLongItIs() {
        fun http(page: Int) = fakeHttp {
            if ("/embed/" in it.url.encodedPath) fakeResponse(it, 200, embed(100)) else fakeResponse(it, page, fixture("spotify-page-meta.html"))
        }
        assertEquals(200, ImportSources.load(spotify, http(200)).total)
        assertEquals(100, ImportSources.load(spotify, http(500)).total)
        val short = fakeHttp { check("/embed/" in it.url.encodedPath); fakeResponse(it, 200, embed(3)) }
        assertEquals(3, ImportSources.load(spotify, short).total)
    }

    @Test
    fun whyAnImportDidNotWork() {
        fun reason(http: OkHttpClient) = assertThrows(ImportException::class.java) { ImportSources.load(spotify, http) }.reason
        assertEquals(ImportException.Reason.NotFound, reason(fakeHttp { fakeResponse(it, 404, "") }))
        assertEquals(ImportException.Reason.Unavailable, reason(fakeHttp { fakeResponse(it, 502, "") }))
        assertEquals(ImportException.Reason.Unavailable, reason(fakeHttp { throw IOException("offline") }))
        assertEquals(ImportException.Reason.Empty, reason(fakeHttp { fakeResponse(it, 200, embed(0)) }))
    }
}
