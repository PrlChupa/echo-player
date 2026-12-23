package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The artist page: whom the catalog means, its songs found on YouTube, and what is left without it. */
class ArtistsTest {
    private val scope = CoroutineScope(Dispatchers.Default)

    private fun answer(url: String): String = when {
        "/search/artist" in url -> """{"data":[
            {"id":1,"name":"Kino","picture_xl":"https://x/artist//1000.jpg","nb_fan":900},
            {"id":2,"name":"Кино","picture_xl":"https://x/artist/ab/1000.jpg","nb_fan":500},
            {"id":3,"name":"Кино","picture_xl":"https://x/artist/cd/1000.jpg","nb_fan":3}]}"""
        "/top" in url -> """{"data":[
            {"title":"Группа крови","duration":285,"artist":{"name":"Кино"},"album":{"cover_medium":"m"}},
            {"title":"Такой песни нет","duration":100,"artist":{"name":"Кино"}}]}"""
        "/albums" in url -> """{"data":[
            {"id":10,"title":"Ночь","release_date":"1986-01-01","record_type":"album","cover_xl":"c"},
            {"id":11,"title":"Звезда","release_date":"1989-01-01","record_type":"album","cover_xl":"c"},
            {"id":12,"title":"звезда","release_date":"1989-01-01","record_type":"album","cover_xl":"c"},
            {"id":13,"title":"Атаман","release_date":"2012-01-01","record_type":"single","cover_xl":null}]}"""
        "/album/11/tracks" in url -> """{"data":[{"title":"Группа крови","duration":285,"artist":{"name":"Кино"}}]}"""
        else -> error(url)
    }

    private val blood = Track("yt1", "Группа крови", "Кино", 286, null)
    private val bloodSong = SourceTrack("Группа крови", listOf("Кино"), 285)
    private val star = CatalogAlbum(11, "Звезда", "1989", null, false)
    private val searches = AtomicInteger()
    private fun search(q: String): List<Track> {
        searches.incrementAndGet()
        return if ("Группа" in q || q == "Кино") listOf(blood) else emptyList()
    }

    private fun Artists.page(name: String) = artistPages.value[Artists.key(name)]!!

    @Test
    fun picksTheSameNameWithMostFans() {
        val found = Catalog.parseArtists(answer("/search/artist"))
        assertEquals(2L, Catalog.pickArtist("кино", found)?.id)
        assertNull("чужой исполнитель", Catalog.pickArtist("Король и Шут", found))
        assertNull("серая заглушка вместо фото", found.first { it.id == 1L }.picture)
    }

    @Test
    fun albumsNewestFirstWithoutTwins() {
        val albums = Catalog.parseAlbums(answer("/albums"))
        assertEquals(listOf(13L, 11L, 10L), albums.map { it.id })
        assertEquals(listOf("2012", "1989", "1986"), albums.map { it.year })
        assertTrue(albums.first().single)
    }

    /** The list is the catalog's, and nothing is searched for until a song is needed. */
    @Test
    fun songsAreLookedForOnlyWhenAsked() = runBlocking {
        val artists = Artists(scope, Catalog(::answer), ::search)
        artists.loadArtist("Кино")
        val page = artists.page("кино")
        assertTrue(page.complete)
        assertNull(page.trouble)
        assertEquals("m", page.popular.first().cover)
        assertEquals(listOf("Группа крови", "Такой песни нет"), page.popular.map { it.song.title })
        assertEquals(3, page.albums.size)
        assertEquals(0, searches.get())

        assertEquals("yt1", artists.look(page.popular[0].song)?.id)
        assertNull(artists.look(page.popular[1].song))
        assertTrue("нет на YouTube — тоже ответ", page.popular[1].song in artists.matches.value)
        val asked = searches.get()
        artists.look(page.popular[0].song)
        artists.look(page.popular[1].song)
        assertEquals("второй раз не ищется", asked, searches.get())
    }

    /** The album is listed before its songs are found; opened after a restart, nothing is searched again. */
    @Test
    fun foundSongsAreRemembered() = runBlocking {
        val file = File.createTempFile("matches", ".json").apply { delete() }
        try {
            val first = Artists(scope, Catalog(::answer), ::search, MatchCache(file))
            first.loadAlbum(star)
            assertEquals("Группа крови", first.albumPages.value[11L]!!.songs.single().song.title)
            assertTrue(first.matches.value.isEmpty())
            assertEquals(blood, first.look(bloodSong))
            withTimeout(10_000) { while (!file.exists()) delay(20) }

            val again = Artists(scope, Catalog(::answer), { error("искать незачем") }, MatchCache(file))
            again.loadAlbum(star)
            assertEquals(blood, again.matches.value[bloodSong])
        } finally {
            file.delete()
        }
    }

    @Test
    fun aDamagedFileOfMatchesStartsOver() {
        val file = File.createTempFile("matches", ".json")
        try {
            file.writeText("""{"кино|группа""")
            val cache = MatchCache(file)
            assertNull(cache[bloodSong])
            cache[bloodSong] = blood
            cache.save()
            assertEquals(blood, MatchCache(file)[bloodSong])
        } finally {
            file.delete()
        }
    }

    /** A tap on a song already being looked for waits for that search instead of starting another. */
    @Test
    fun oneSearchPerSong() = runBlocking {
        val gate = CountDownLatch(1)
        val artists = Artists(scope, Catalog(::answer), { q -> gate.await(); search(q) })
        val seen = async(Dispatchers.Default) { artists.look(bloodSong) }
        val tapped = async(Dispatchers.Default) { artists.look(bloodSong, urgent = true) }
        delay(100)
        gate.countDown()
        assertEquals("yt1", seen.await()?.id)
        assertEquals("yt1", tapped.await()?.id)
        assertEquals(1, searches.get())
    }

    /** Leaving the page interrupts the search; the song isn't taken for one that doesn't exist. */
    @Test
    fun leavingCancelsTheSearch() = runBlocking {
        val started = CountDownLatch(1)
        val artists = Artists(scope, Catalog(::answer), { started.countDown(); Thread.sleep(60_000); emptyList() })
        val row = launch(Dispatchers.Default) { artists.look(bloodSong) }
        started.await()
        withTimeout(5_000) { row.cancel(); row.join() }
        assertFalse(bloodSong in artists.matches.value)
    }

    @Test
    fun withoutCatalogTheSearchAnswers() = runBlocking {
        val artists = Artists(scope, Catalog { throw IOException("offline") }, ::search)
        artists.loadArtist("Кино")
        val page = artists.page("Кино")
        assertFalse(page.searching)
        assertEquals(listOf("yt1"), page.popular.map { artists.matches.value[it.song]?.id })
        assertFalse("каталог спросят снова", page.complete)

        artists.loadArtist("Никто")
        assertEquals(PageTrouble.Offline, artists.page("Никто").trouble)
    }

    @Test
    fun unknownIsNotOffline() = runBlocking {
        var online = false
        val artists = Artists(
            scope,
            Catalog { if (online) answer(it) else throw IOException("offline") },
            { if (online) search(it) else throw IOException("offline") },
        )
        artists.loadArtist("Кино")
        assertEquals(PageTrouble.Offline, artists.page("Кино").trouble)
        artists.loadAlbum(star)
        assertEquals(PageTrouble.Offline, artists.albumPages.value[11L]!!.trouble)
        assertTrue(runCatching { artists.look(bloodSong) }.isFailure)
        assertTrue(artists.matches.value.isEmpty())

        online = true
        artists.loadArtist("Кино")
        assertTrue(artists.page("Кино").complete)
        artists.loadAlbum(star)
        assertEquals(1, artists.albumPages.value[11L]!!.songs.size)
        artists.loadArtist("Король и Шут")
        assertEquals(PageTrouble.NotFound, artists.page("Король и Шут").trouble)
    }

    @Test
    fun deezerErrorIsAnError() {
        val refused = runCatching { Catalog.parseTracks("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""") }
        assertTrue(refused.isFailure)
    }

    @Test
    fun opensTheFirstArtist() {
        fun open(artist: String) = artistToOpen(Track("x", "Песня", artist, 200, null))
        assertEquals("Macklemore", open("Macklemore, Ryan Lewis"))
        assertEquals("Macklemore", open("Macklemore & Ryan Lewis"))
        assertEquals("Daft Punk", open("Daft Punk feat. Pharrell"))
        assertEquals("Кино", open("Кино - Topic"))
        assertEquals("Taylor Swift", open("TaylorSwiftVEVO"))
        assertEquals("AC/DC", open("AC/DC"))
        assertEquals("Баста", open("Баста / Гуф"))
    }
}
