package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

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
}
