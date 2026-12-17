package dev.echo.player.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import java.util.Locale

/**
 * Real Spotify, Yandex Music and YouTube: the first songs of public playlists are found.
 * Skipped, not failed, when the network or a service doesn't answer.
 */
class ImportLiveTest {
    private val http = okhttp3.OkHttpClient()

    private fun importFirst(link: String, count: Int = 12): Pair<Int, Int> {
        YouTube.init(OkHttpDownloader(http), Locale.forLanguageTag("ru-RU"))
        val source = try {
            ImportSources.load(ImportLink.parse(link)!!, http)
        } catch (e: ImportException) {
            assumeNoException(e)
            error("unreachable")
        }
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
