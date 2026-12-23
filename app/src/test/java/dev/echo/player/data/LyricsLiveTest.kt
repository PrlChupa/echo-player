package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.Locale

/** Asks the real LRCLIB, NetEase and YouTube. Run with: gradlew :app:testDebugUnitTest */
class LyricsLiveTest {

    companion object {
        private val http = LiveNet.http

        @BeforeClass
        @JvmStatic
        fun setUp() {
            YouTube.init(OkHttpDownloader(http), Locale.forLanguageTag("ru-RU"))
        }
    }

    @get:Rule
    val live = LiveNet("lrclib.net", "music.163.com", *LiveNet.YOUTUBE)

    private val find = LyricsStore.finder(http)

    private fun show(track: Track, lyrics: Lyrics) = println(
        "${track.artist} - ${track.title}: " + when (lyrics) {
            is Lyrics.Synced -> "${lyrics.lines.size} timed lines${if (lyrics.stretched) ", stretched" else ""}, last at ${lyrics.lines.last().timeMs / 1000} s"
            is Lyrics.Plain -> "${lyrics.lines.size} lines without times"
            else -> "$lyrics"
        },
    )

    @Test
    fun findsWordsOfRealSongs() {
        val songs = listOf(
            Track("a", "Группа крови", "Кино", 285, null),
            Track("b", "Blinding Lights (Official Video)", "The Weeknd", 201, null),
            // Someone else's upload: the artist is in the title, after the song.
            Track("c", "порезы на руках - FORTUNA 812", "music channel", 144, null),
        )
        val found = songs.map { track -> find(track).also { show(track, it) } }
        assertTrue(found.all { it is Lyrics.Synced || it is Lyrics.Plain })
        assertTrue(found.count { it is Lyrics.Synced } >= 2)
    }

    @Test
    fun netEaseAnswersOnItsOwn() {
        val track = Track("b", "Blinding Lights", "The Weeknd", 200, null)
        val lyrics = NetEase.over(http).lyrics(track)
        show(track, lyrics)
        assertTrue(lyrics is Lyrics.Synced)
    }

    /** A sped up version: its words by the title, and the recordings it would be compared with. */
    @Test
    fun findsTheOriginalOfASpedUpSong() {
        val sped = YouTube.search("порезы на руках speed up").tracks.first { LyricsNames.isRetimed(it.title) }
        val found = find(sped)
        show(sped, found)
        val compared = mutableListOf<Track>()
        // Sound can't be decoded here: the original "can't be read", which is not an answer to keep.
        val asked = runCatching {
            RetimedLyrics({ YouTube.search(it).tracks }, find, { t, _ -> if (t.id == sped.id) SongPrint.Builder().build() else null.also { compared += t } }).of(sped, found)
        }
        compared.forEach { println("  original: ${it.artist} - ${it.title}, ${it.durationSec} s") }
        assertTrue("$asked", asked.exceptionOrNull() is IOException)
        assertTrue(compared.isNotEmpty())
        assertEquals(emptyList<Track>(), compared.filter { LyricsNames.isRetimed(it.title) })
    }
}
