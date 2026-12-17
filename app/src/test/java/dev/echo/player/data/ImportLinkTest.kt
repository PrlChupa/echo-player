package dev.echo.player.data

import dev.echo.player.data.ImportLink.Spotify.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportLinkTest {
    private val id = "37i9dQZF1DXcBWIGoYBM5M"

    @Test
    fun spotifyPlaylistInEveryShapePeopleCopy() {
        val expected = ImportLink.Spotify(Kind.Playlist, id)
        for (link in listOf(
            "https://open.spotify.com/playlist/$id",
            "https://open.spotify.com/playlist/$id?si=1a2b3c4d5e6f",
            "open.spotify.com/playlist/$id",
            "https://open.spotify.com/intl-ru/playlist/$id?si=abc&pi=x",
            "https://open.spotify.com/embed/playlist/$id",
            "  https://open.spotify.com/playlist/$id/  ",
            "Слушай: https://open.spotify.com/playlist/$id",
            "spotify:playlist:$id",
            "http://play.spotify.com/playlist/$id",
        )) assertEquals(link, expected, ImportLink.parse(link))
    }

    @Test
    fun spotifyAlbum() {
        assertEquals(ImportLink.Spotify(Kind.Album, "4LH4d3cOWNNsVw41Gqt2kv"), ImportLink.parse("https://open.spotify.com/intl-de/album/4LH4d3cOWNNsVw41Gqt2kv?si=q"))
        assertEquals(ImportLink.Spotify(Kind.Album, "4LH4d3cOWNNsVw41Gqt2kv"), ImportLink.parse("spotify:album:4LH4d3cOWNNsVw41Gqt2kv"))
    }

    @Test
    fun yandexUserPlaylistOnEveryDomain() {
        for (domain in listOf("ru", "com", "by", "kz", "uz")) {
            assertEquals(
                ImportLink.YandexUserPlaylist("music-blog", "2011"),
                ImportLink.parse("https://music.yandex.$domain/users/music-blog/playlists/2011?utm_source=share"),
            )
        }
        assertEquals(ImportLink.YandexUserPlaylist("music.partners", "1"), ImportLink.parse("music.yandex.ru/users/music.partners/playlists/1"))
        assertEquals(ImportLink.YandexUserPlaylist("Иван", "3"), ImportLink.parse("https://music.yandex.ru/users/%D0%98%D0%B2%D0%B0%D0%BD/playlists/3"))
    }

    @Test
    fun yandexNewPlaylistLinks() {
        assertEquals(
            ImportLink.YandexPlaylist("lk.9bc8ab4e-1f7d-4a2f-9d1b-5c3f3e4f2a10"),
            ImportLink.parse("https://music.yandex.ru/playlists/lk.9bc8ab4e-1f7d-4a2f-9d1b-5c3f3e4f2a10?utm_medium=copy_link"),
        )
        assertEquals(
            ImportLink.YandexPlaylist("047288d9-5187-42a2-1a8a-7b6e6bbd88b3"),
            ImportLink.parse("https://next.music.yandex.ru/playlists/047288d9-5187-42a2-1a8a-7b6e6bbd88b3"),
        )
    }

    @Test
    fun yandexAlbumEvenFromATrackLink() {
        assertEquals(ImportLink.YandexAlbum("336848"), ImportLink.parse("https://music.yandex.com/album/336848"))
        assertEquals(ImportLink.YandexAlbum("336848"), ImportLink.parse("https://music.yandex.ru/album/336848/track/25684531"))
    }

    @Test
    fun anythingElseIsNotALink() {
        for (text in listOf(
            "",
            "Ночь",
            "https://www.youtube.com/playlist?list=PL123",
            "https://open.spotify.com/track/0KZi2EIPlUGzm75Mcp9MGo",
            "https://open.spotify.com/artist/0KZi2EIPlUGzm75Mcp9MGo",
            "https://open.spotify.com/",
            "https://music.yandex.ru/artist/219036",
            "https://music.yandex.ru/users/music-blog/playlists/abc",
            "https://evil-yandex.com/users/a/playlists/1",
            "https://music.yandex.ru.evil.com/album/1",
            "spotify.link/abc",
        )) assertNull(text, ImportLink.parse(text))
    }
}
