package dev.echo.player.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/**
 * Real Spotify, Yandex Music and YouTube: the first songs of public playlists are found.
 * Skipped when a service refuses (see [LiveNet]); an answer Echo can't read, or a playlist that is
 * gone, fails: either way someone has to look.
 */
class ImportLiveTest {
    private val http = LiveNet.http

    @get:Rule
    val live = LiveNet("spotify.com", "music.yandex.net", *LiveNet.YOUTUBE)

    private fun importFirst(link: String, count: Int = 12): Pair<Int, Int> {
        YouTube.init(OkHttpDownloader(http), Locale.forLanguageTag("ru-RU"))
        val source = ImportSources.load(ImportLink.parse(link)!!, http)
        assertTrue("only ${source.tracks.size} songs read", source.tracks.size >= 5)
        val tracks = source.tracks.take(count)
        val found = runBlocking { matchTracks(tracks, { YouTube.search(it).tracks }) }
        for ((s, t) in tracks.zip(found)) println("${s.label} (${s.durationSec}s) -> ${t?.let { "${it.artist} — ${it.title} (${it.durationSec}s)" } ?: "NOT FOUND"}")
        return found.count { it != null } to tracks.size
    }

    @Test
    fun spotifyPlaylist() {
        val (found, total) = importFirst("https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U")
        assertTrue("$found of $total", found * 10 >= total * 7)
    }

    @Test
    fun yandexPlaylist() {
        val (found, total) = importFirst("https://music.yandex.ru/users/music-blog/playlists/2011")
        assertTrue("$found of $total", found * 10 >= total * 7)
    }

    @Test
    fun yandexAlbum() {
        val (found, total) = importFirst("https://music.yandex.ru/album/336848")
        assertTrue("$found of $total", found * 10 >= total * 7)
    }
}
