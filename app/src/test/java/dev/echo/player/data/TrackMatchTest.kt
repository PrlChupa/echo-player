package dev.echo.player.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchExtractor
import java.util.concurrent.atomic.AtomicInteger

class TrackMatchTest {
    private fun yt(id: String, title: String, artist: String, sec: Long) = Track(id, title, artist, sec, null)

    @Test
    fun queryDropsFeatAndRemasterButKeepsLive() {
        assertEquals("Fleetwood Mac Dreams", TrackMatch.query(SourceTrack("Dreams - 2004 Remaster", listOf("Fleetwood Mac"), 257)))
        assertEquals("Don Toliver VOGUE", TrackMatch.query(SourceTrack("VOGUE (feat. Tame Impala & FKA Twigs)", listOf("Don Toliver", "Tame Impala"), 187)))
        assertEquals("Би-2 Полковнику никто не пишет Live", TrackMatch.query(SourceTrack("Полковнику никто не пишет (Live)", listOf("Би-2"), 250)))
        // A dash that is part of the name stays.
        assertEquals("Ёлка Цепи - ленты", TrackMatch.query(SourceTrack("Цепи - ленты", listOf("Ёлка"), 233)))
        assertEquals("Jessie J Price Tag Acoustic Version", TrackMatch.query(SourceTrack("Price Tag (Acoustic Version)", listOf("Jessie J"), 198)))
    }

    @Test
    fun picksTheSameRecordingOverCoversAndKaraoke() {
        val source = SourceTrack("Dreams - 2004 Remaster", listOf("Fleetwood Mac"), 257)
        val candidates = listOf(
            yt("k", "Dreams (Karaoke Version)", "Sing King", 258),
            yt("c", "Dreams", "The Cranberries", 272),
            yt("o", "Dreams (2004 Remaster)", "Fleetwood Mac", 258),
            yt("x", "Dreams (Live)", "Fleetwood Mac", 290),
        )
        assertEquals("o", TrackMatch.best(source, candidates)?.id)
    }

    @Test
    fun theLengthDecidesBetweenAlikeTitles() {
        val source = SourceTrack("Titanium (feat. Sia)", listOf("David Guetta", "Sia"), 246)
        val candidates = listOf(
            yt("long", "Titanium (Extended)", "David Guetta", 415),
            yt("radio", "Titanium (feat. Sia)", "David Guetta", 245),
        )
        assertEquals("radio", TrackMatch.best(source, candidates)?.id)
    }

    @Test
    fun cyrillicArtistMatchesItsLatinSpelling() {
        val source = SourceTrack("Прованс", listOf("Ёлка"), 204)
        assertEquals("p", TrackMatch.best(source, listOf(yt("p", "Прованс", "Elka", 205)))?.id)
        assertEquals("q", TrackMatch.best(SourceTrack("Моя игра", listOf("Баста"), 230), listOf(yt("q", "Moya igra", "Basta", 231)))?.id)
    }

    @Test
    fun rejectsWhatIsPlainlyNotIt() {
        val source = SourceTrack("Stairway to Heaven - Remaster", listOf("Led Zeppelin"), 482)
        assertNull(TrackMatch.best(source, listOf(yt("a", "Highway to Hell", "AC/DC", 208))))
        // Right song, far too short: a snippet or an edit that isn't it.
        assertNull(TrackMatch.best(source, listOf(yt("b", "Stairway to Heaven", "Led Zeppelin", 120))))
        // Same title, unknown performer, different length.
        assertNull(TrackMatch.best(source, listOf(yt("c", "Stairway to Heaven", "Some Choir", 300))))
        assertNull(TrackMatch.best(source, listOf(yt("d", "Stairway to Heaven (Slowed + Reverb)", "Led Zeppelin", 490))))
        assertNull(TrackMatch.best(source, emptyList()))
    }

    @Test
    fun aVideoFromTheArtistsChannelStillCounts() {
        val source = SourceTrack("Price Tag", listOf("Jessie J"), 223)
        assertEquals("v", TrackMatch.best(source, listOf(yt("v", "Price Tag ft. B.o.B", "JessieJVEVO", 236)))?.id)
    }

    @Test
    fun aMissingDurationIsNeutral() {
        assertNotNull(TrackMatch.best(SourceTrack("Bohemian Rhapsody", listOf("Queen"), 0), listOf(yt("q", "Bohemian Rhapsody", "Queen", 355))))
    }

    @Test
    fun normalizesCaseAccentsAndCyrillic() {
        assertEquals("beyonce halo", TrackMatch.normalize("Beyoncé — HALO!"))
        assertEquals("elka provans", TrackMatch.normalize("Ёлка Прованс"))
        assertEquals("dont stop me now", TrackMatch.normalize("Don't Stop Me Now"))
    }

    @Test
    fun searchesInOrderNeverMoreThanFourAtOnce() = runBlocking {
        val source = (1..20).map { SourceTrack("Song $it", listOf("Artist"), 200) }
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = matchTracks(source, search = { query ->
            val now = running.incrementAndGet()
            peak.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            Thread.sleep(20)
            running.decrementAndGet()
            val n = query.substringAfterLast(' ').toInt()
            // Every third song is nowhere to be found.
            if (n % 3 == 0) emptyList() else listOf(yt("id$n", "Song $n", "Artist", 201))
        }) { done, found -> synchronized(progress) { progress += done to found } }

        assertEquals(20, result.size)
        assertTrue("peak ${peak.get()}", peak.get() in 1..4)
        for ((i, track) in result.withIndex()) {
            val n = i + 1
            if (n % 3 == 0) assertNull(track) else assertEquals("id$n", track?.id)
        }
        assertEquals(20, progress.size)
        assertEquals(20, progress.maxOf { it.first })
        assertEquals(14, progress.maxOf { it.second })
    }

    @Test
    fun aFailingSearchIsRetriedOnceThenCountsAsNotFound() = runBlocking {
        val calls = AtomicInteger()
        val result = matchTracks(listOf(SourceTrack("A", listOf("X"), 100), SourceTrack("B", listOf("X"), 100)), search = { q ->
            calls.incrementAndGet()
            if (q.endsWith("A")) throw java.io.IOException("reset") else listOf(yt("b", "B", "X", 100))
        })
        assertEquals(listOf(null, "b"), result.map { it?.id })
        assertEquals(3, calls.get())
    }

    @Test
    fun whenEverySearchFailsTheErrorComesOut() = runBlocking {
        val error = runCatching {
            matchTracks(listOf(SourceTrack("A", listOf("X"), 100)), search = { throw java.io.IOException("offline") })
        }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
    }

    /** YouTube knowing none of the songs is an answer; a captcha isn't one, and asking again won't help. */
    @Test
    fun nothingFoundIsAnAnswerAndACaptchaIsNot() = runBlocking {
        val calls = AtomicInteger()
        val songs = listOf(SourceTrack("A", listOf("X"), 100), SourceTrack("B", listOf("X"), 100))
        val none = matchTracks(songs, search = { calls.incrementAndGet(); throw SearchExtractor.NothingFoundException("none") })
        assertEquals(listOf(null, null), none)
        assertEquals(2, calls.getAndSet(0))
        val captcha = runCatching { matchTracks(songs, search = { calls.incrementAndGet(); throw ReCaptchaException("captcha", "") }) }
        assertTrue("$captcha", captcha.exceptionOrNull() is ReCaptchaException)
        assertEquals(2, calls.get())
    }

    @Test
    fun cancellingStopsTheSearches() = runBlocking {
        val started = AtomicInteger()
        val job = async(Dispatchers.Default) {
            matchTracks((1..40).map { SourceTrack("S$it", listOf("A"), 100) }, search = {
                started.incrementAndGet()
                Thread.sleep(200)
                emptyList()
            })
        }
        withTimeout(5_000) { while (started.get() == 0) delay(10) }
        job.cancel()
        val outcome = runCatching { job.await() }.exceptionOrNull()
        assertTrue(outcome is CancellationException)
        delay(400)
        assertTrue("started ${started.get()}", started.get() <= 8)
    }
}
