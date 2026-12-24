package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class LyricsTest {
    // --- Names ---------------------------------------------------------------------------------

    private fun q(title: String, artist: String) = LyricsQuery.of(title, artist)

    @Test
    fun wordTimesAreReadAndKept() {
        val text = "[00:10.00]<00:10.00>I've <00:10.40>been <00:11.20>on my\n[00:15.00]No tags"
        val lines = Lrc.parse(text)
        // A tag before two words stands for both.
        assertEquals(LyricLine(10_000, "I've been on my", listOf(10_000, 10_400, 11_200, 11_200)), lines[0])
        assertEquals(LyricLine(15_000, "No tags"), lines[1])
        assertEquals(lines, Lrc.parse(Lrc.write(lines)))
        // Tags that don't fit the words, or go backwards, are left out; the words stay.
        assertEquals(LyricLine(1000, "baby"), Lrc.parse("[00:01.00]<00:01.00>ba<00:01.50>by").single())
        assertEquals(LyricLine(1000, "a b"), Lrc.parse("[00:01.00]<00:02.00>a <00:01.00>b").single())
        assertEquals(LyricLine(9500, "a b", listOf(9500, 10_500)), Lrc.parse("[offset:+500]\n[00:10.00]<00:10.00>a <00:11.00>b").single())
    }

    @Test
    fun wordsWithoutTimesAreSpreadOverTheLine() {
        assertEquals(listOf(0..3, 5..8), LyricWords.of("I've been "))
        assertEquals(listOf(0..0, 1..1, 3..4), LyricWords.of("夜空 ab"))
        val line = LyricLine(10_000, "a extraordinary night")
        val slow = LyricWords.starts(line, null)
        assertEquals(10_000, slow.first())
        assertTrue(slow[2] - slow[1] > slow[1] - slow[0]) // the longer word is held longer
        val fast = LyricWords.starts(line, 10_800)
        assertTrue(fast.last() < 10_800 && fast == fast.sorted())
        // A line followed by a long pause isn't stretched over it; the dots of the pause are.
        assertEquals(slow, LyricWords.starts(line, 60_000))
        assertEquals(listOf(0L, 3000L, 6000L), LyricWords.starts(LyricLine(0, ""), 9_000))
        assertEquals(listOf(5L, 6L), LyricWords.starts(LyricLine(5, "a b", listOf(5, 6)), 9_000))
    }

    @Test
    fun cleansWhatYouTubeAddsToTitles() {
        assertEquals(LyricsQuery("Never Gonna Give You Up", "Rick Astley"), q("Never Gonna Give You Up (Official Music Video)", "Rick Astley"))
        assertEquals(LyricsQuery("Blinding Lights", "The Weeknd"), q("Blinding Lights [Lyrics]", "The Weeknd"))
        assertEquals(LyricsQuery("Get Lucky", "Daft Punk"), q("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", "Daft Punk - Topic"))
        assertEquals(LyricsQuery("SICKO MODE", "Travis Scott"), q("SICKO MODE ft. Drake", "Travis Scott"))
        assertEquals(LyricsQuery("Mask Off", "Future"), q("Mask Off (prod. Metro Boomin)", "Future"))
        assertEquals(LyricsQuery("Bohemian Rhapsody", "Queen"), q("Bohemian Rhapsody - Remastered 2011", "Queen - Topic"))
        assertEquals(LyricsQuery("Song Title", "Artist"), q("Song Title | Official Visualizer", "Artist"))
        assertEquals(LyricsQuery("Song", "Artist"), q("Song #shorts #music", "Artist"))
        assertEquals(LyricsQuery("Группа крови", "Кино"), q("«Группа крови»", "Кино"))
        assertEquals(LyricsQuery("Кукушка", "Кино"), q("Кукушка (Official Video) [HD]", "Кино"))
        assertEquals(LyricsQuery("Звезда по имени Солнце", "Кино"), q("Звезда по имени Солнце (клип)", "Кино"))
    }

    @Test
    fun keepsWhatIsPartOfTheSong() {
        assertEquals("Titanium (Alesso Remix)", q("Titanium (Alesso Remix)", "David Guetta").title)
        assertEquals("Defeated (Remix)", q("Defeated (Remix)", "X").title)
        assertEquals("Lose Yourself (Live)", q("Lose Yourself (Live)", "Eminem").title)
        // Nothing left after cleaning: the title as it was.
        assertEquals("(Official Video)", q("(Official Video)", "X").title)
    }

    @Test
    fun takesTheArtistOutOfTheTitle() {
        // Left in the title by the uploader.
        assertEquals(LyricsQuery("Never Gonna Give You Up", "Rick Astley"), q("Rick Astley - Never Gonna Give You Up (Official Video) [4K Remaster]", "RickAstleyVEVO"))
        // No artist known: the one before the dash.
        assertEquals(LyricsQuery("Кукушка", "Кино"), q("Кино - Кукушка", ""))
        // Someone else before the dash: the title is left as it is.
        assertEquals("Daft Punk - Get Lucky", q("Daft Punk - Get Lucky", "Some Uploads").title)
    }

    @Test
    fun cleansArtists() {
        assertEquals("Taylor Swift", q("x", "TaylorSwiftVEVO").artist)
        assertEquals("Imagine Dragons", q("x", "Imagine Dragons Official").artist)
        assertEquals("Daft Punk", q("x", "Daft Punk - Topic").artist)
        assertEquals("Calvin Harris", q("x", "Calvin Harris feat. Rihanna").artist)
        assertEquals("Simon", q("x", "Simon & Garfunkel").primaryArtist)
        assertEquals("Macklemore", q("x", "Macklemore, Ryan Lewis").primaryArtist)
        assertEquals("Кино", q("x", "Кино").primaryArtist)
    }

    @Test
    fun namesCompareWithoutCaseAccentsOrPunctuation() {
        assertEquals(1.0, LyricsNames.similarity("Beyoncé", "beyonce"), 0.0)
        assertEquals(1.0, LyricsNames.similarity("Ёлка", "елка"), 0.0)
        assertEquals(1.0, LyricsNames.similarity("Don't Stop Me Now", "Dont Stop Me Now"), 0.0)
        assertEquals(1.0, LyricsNames.similarity("Get Lucky", "Get Lucky (feat. Pharrell Williams)"), 0.0)
        assertTrue(LyricsNames.similarity("Get Lucky", "Lose Yourself") < 0.1)
    }

    // --- LRC -----------------------------------------------------------------------------------

    @Test
    fun parsesLrc() {
        val lrc = """
            [ar:Test]
            [ti:Song]
            [00:01.00]First
            [00:05.50][01:10.25]Chorus
            [00:08.123]Third <00:08.50>word
            [00:09.00]
            [00:09.50]
            [00:12]Fourth
            not a lyric line
            [00:15.00]
        """.trimIndent()
        assertEquals(
            listOf(
                LyricLine(1000, "First"),
                LyricLine(5500, "Chorus"),
                LyricLine(8123, "Third word"),
                LyricLine(9000, ""),
                LyricLine(12000, "Fourth"),
                LyricLine(15000, ""),
                LyricLine(70250, "Chorus"),
            ),
            Lrc.parse(lrc),
        )
    }

    @Test
    fun lrcTimesInEveryWritingAndWindowsLineEnds() {
        assertEquals(
            listOf(LyricLine(62500, "a"), LyricLine(63345, "b"), LyricLine(64340, "c"), LyricLine(605000, "d")),
            Lrc.parse("[01:02.5]a\r\n[01:03.345]b\r\n[1:04:34]c\r\n[10:05]d"),
        )
    }

    @Test
    fun lrcOffsetShiftsEveryLine() {
        // Positive: the words come sooner.
        assertEquals(listOf(LyricLine(0, "B"), LyricLine(9500, "A")), Lrc.parse("[offset:+500]\n[00:10.00]A\n[00:00.20]B"))
        assertEquals(listOf(LyricLine(10250, "A")), Lrc.parse("[offset:-250]\n[00:10.00]A"))
    }

    @Test
    fun lrcPausesAtTheEdges() {
        // A pause before the first line stays (the intro); pauses at the end go.
        assertEquals(listOf(LyricLine(0, ""), LyricLine(3000, "Hi")), Lrc.parse("[00:00.00]\n[00:03.00]Hi"))
        assertEquals(listOf(LyricLine(1000, "A")), Lrc.parse("[00:01.00]A\n[00:02.00]\n[00:03.00]  "))
        assertEquals(emptyList<LyricLine>(), Lrc.parse(""))
    }

    @Test
    fun currentLineByTime() {
        val lines = listOf(LyricLine(1000, "a"), LyricLine(5000, "b"), LyricLine(9000, "c"))
        assertEquals(-1, Lrc.currentLine(lines, 0))
        assertEquals(-1, Lrc.currentLine(lines, 999))
        assertEquals(0, Lrc.currentLine(lines, 1000))
        assertEquals(0, Lrc.currentLine(lines, 4999))
        assertEquals(1, Lrc.currentLine(lines, 5000))
        assertEquals(2, Lrc.currentLine(lines, 100_000))
        assertEquals(-1, Lrc.currentLine(emptyList(), 5000))
        // Two lines at one moment: the later written one.
        assertEquals(1, Lrc.currentLine(listOf(LyricLine(0, "x"), LyricLine(0, "y")), 10))
        // Many lines: the same answer as a walk through them.
        val many = (0 until 500).map { LyricLine(it * 1000L + (it % 3) * 7, "$it") }
        for (t in listOf(0L, 1L, 999L, 1000L, 1007L, 250_123L, 499_014L, 600_000L)) {
            assertEquals(many.indexOfLast { it.timeMs <= t }, Lrc.currentLine(many, t))
        }
    }

    // --- Choosing a search result ----------------------------------------------------------------

    private fun rec(title: String, artist: String, sec: Double, synced: Boolean = true, plain: Boolean = true, instrumental: Boolean = false) =
        LrcRecord(title, artist, sec, instrumental, if (plain) "words" else null, if (synced) "[00:01.00]words" else null)

    @Test
    fun picksTheRecordingOfTheSameLength() {
        val near = rec("Midnight City", "M83", 241.0)
        val far = rec("Midnight City", "M83", 260.0)
        assertEquals(near, LyricsMatch.best(listOf(far, near), LyricsQuery("Midnight City", "M83"), 243))
    }

    @Test
    fun prefersTimedWords() {
        val plain = rec("Midnight City", "M83", 243.0, synced = false)
        val timed = rec("Midnight City", "M83", 242.0)
        assertEquals(timed, LyricsMatch.best(listOf(plain, timed), LyricsQuery("Midnight City", "M83"), 243))
    }

    @Test
    fun rejectsOtherSongsAndArtists() {
        val query = LyricsQuery("Midnight City", "M83")
        assertNull(LyricsMatch.best(listOf(rec("Midnight City", "Eric Prydz", 243.0)), query, 243))
        assertNull(LyricsMatch.best(listOf(rec("Wait", "M83", 243.0)), query, 243))
        // No words and not instrumental: nothing to show.
        assertNull(LyricsMatch.best(listOf(rec("Midnight City", "M83", 243.0, synced = false, plain = false)), query, 243))
    }

    @Test
    fun anotherLengthGivesWordsWithoutTimes() {
        // A music video with a long intro: the song's words fit, its times would not.
        val studio = rec("Midnight City", "M83", 243.0)
        val chosen = LyricsMatch.best(listOf(studio), LyricsQuery("Midnight City", "M83"), 300)!!
        assertNull(chosen.syncedLyrics)
        assertEquals("words", chosen.plainLyrics)
        // Only timed words known: they are shown without their times.
        val timedOnly = rec("Midnight City", "M83", 243.0, plain = false)
        val words = LyricsMatch.best(listOf(timedOnly), LyricsQuery("Midnight City", "M83"), 300)!!
        assertNull(words.syncedLyrics)
        assertTrue(words.hasWords)
        // Slowed down by the title's own word: the times stretch with the song.
        val slowed = LyricsMatch.best(listOf(timedOnly), LyricsQuery("Midnight City", "M83"), 300, retimed = true)!!
        val before = Lrc.parse(timedOnly.syncedLyrics!!).last().timeMs
        assertEquals(before * 300 / 243.0, Lrc.parse(slowed.syncedLyrics!!).last().timeMs.toDouble(), 2.0)
    }

    /** What people upload under: the artist inside the title, around a bar, in another alphabet. */
    @Test
    fun readsTitlesOfOtherPeoplesUploads() {
        fun finds(title: String, channel: String, record: LrcRecord, sec: Long = 0) =
            LyricsQuery.readings(title, channel).any { LyricsMatch.best(listOf(record), it, sec) != null }
        val house = rec("I Really Want to Stay at Your House", "Rosa Walton", 247.0)
        assertTrue(finds("Cyberpunk: Edgerunners | I Really Want to Stay At Your House by Rosa Walton", "Netflix Anime", house))
        assertTrue(finds("Rosa Walton - I Really Want to Stay at Your House (Lyrics)", "Some Channel", house))
        val cuts = rec("порезы на руках", "FORTUNA 812 ☆", 143.0)
        assertTrue(finds("порезы на руках", "Фортуна 812", cuts))
        assertTrue(finds("порезы на руках - fortuna 812 (slowed + reverb)", "music", cuts))
        for (dash in listOf("-", "--", "–", "—")) assertTrue(dash, finds("Elox1m & FORTUNA 812 $dash порезы на руках (speed up)", "_burich_", cuts, 110))
        assertTrue(finds("порезы на руках (prod. maniken05) speed up ver. ☆", "фортуна⋆812, elox1m", cuts, 119))
        assertFalse(finds("порезы", "Король и Шут", cuts))
        // Nobody named: a long title and the same length are enough, a short one isn't.
        assertNotNull(LyricsMatch.byLength(listOf(cuts), listOf("Порезы на руках"), 144))
        assertNull(LyricsMatch.byLength(listOf(cuts), listOf("Порезы на руках"), 160))
        assertNull(LyricsMatch.byLength(listOf(rec("Порезы", "x", 143.0)), listOf("Порезы"), 143))
    }

    @Test
    fun secondSourceAnswersWhenTheFirstHasNoTimes() {
        val track = Track("x", "t", "a", 100, null)
        val synced = Lyrics.Synced(listOf(LyricLine(0, "a")))
        val plain = Lyrics.Plain(listOf("a"))
        assertEquals(synced, lyricsFrom({ plain }, { synced })(track))
        assertEquals(plain, lyricsFrom({ plain }, { throw IOException() })(track))
        assertEquals(synced, lyricsFrom({ throw IOException() }, { synced })(track))
        assertEquals(Lyrics.None, lyricsFrom({ Lyrics.None }, { throw IOException() })(track))
        assertTrue(runCatching { lyricsFrom({ throw IOException() }, { Lyrics.None })(track) }.exceptionOrNull() is IOException)
        // Timed words, or nothing to sing: the second one isn't bothered.
        for (enough in listOf(synced, Lyrics.Instrumental)) assertEquals(enough, lyricsFrom({ enough }, { error("asked for nothing") })(track))
    }

    @Test
    fun netEaseWordsComeWithoutCredits() {
        val lib = NetEase({ url ->
            if ("search" in url.encodedPath) """{"result":{"songs":[{"id":7,"name":"Кто я","artists":[{"name":"9mice"}],"duration":150000}]}}"""
            else """{"lrc":{"lyric":"[00:00.00] 作词 : X\n[00:01.00]раз\n[00:02.00]два\n[00:03.00]три"}}"""
        })
        assertEquals(listOf("раз", "два", "три"), (lib.lyrics(Track("x", "Кто я", "9mice", 151, null)) as Lyrics.Synced).lines.map { it.text })
        assertEquals(Lyrics.None, lib.lyrics(Track("x", "Другая песня", "9mice", 151, null)))
    }

    @Test
    fun matchesArtistsInTitlesFeaturesAndUnknownLengths() {
        val kino = rec("Кино - Кукушка", "Кино", 399.0)
        assertEquals(kino, LyricsMatch.best(listOf(kino), LyricsQuery("Кукушка", "Кино"), 397))
        val lucky = rec("Get Lucky", "Daft Punk feat. Pharrell Williams", 248.0)
        assertEquals(lucky, LyricsMatch.best(listOf(lucky), LyricsQuery("Get Lucky", "Daft Punk"), 248))
        assertEquals(lucky, LyricsMatch.best(listOf(lucky), LyricsQuery("Get Lucky", "Daft Punk"), 0))
        val instrumental = rec("Intro", "The xx", 128.0, synced = false, plain = false, instrumental = true)
        assertEquals(instrumental, LyricsMatch.best(listOf(instrumental), LyricsQuery("Intro", "The xx"), 127))
    }

    // --- LRCLIB ----------------------------------------------------------------------------------

    private val kukushka = Track("yt1", "Кукушка", "Кино", 397, null)

    private class FakeServer(val answer: (HttpUrl) -> String?) {
        val asked = mutableListOf<HttpUrl>()
        val lib = LrcLib({ url -> asked += url; answer(url) })
    }

    @Test
    fun asksForTheExactTrackFirst() {
        val server = FakeServer { """{"trackName":"Кукушка","artistName":"Кино","duration":398,"instrumental":false,"plainLyrics":"a\nb","syncedLyrics":"[00:01.00]a\n[00:02.00]b"}""" }
        assertEquals(Lyrics.Synced(listOf(LyricLine(1000, "a"), LyricLine(2000, "b"))), server.lib.lyrics(kukushka))
        val url = server.asked.single()
        assertEquals("/api/get", url.encodedPath)
        assertEquals("Кукушка", url.queryParameter("track_name"))
        assertEquals("Кино", url.queryParameter("artist_name"))
        assertEquals("397", url.queryParameter("duration"))
    }

    @Test
    fun searchesWhenTheExactLookupFails() {
        val server = FakeServer { url ->
            if (url.encodedPath == "/api/get") null
            else """[{"trackName":"Wait","artistName":"M83","duration":397,"plainLyrics":"no"},
                     {"trackName":"Кино - Кукушка","artistName":"Кино","duration":399,"plainLyrics":"Песен, ещё ненаписанных","syncedLyrics":null}]"""
        }
        assertEquals(Lyrics.Plain(listOf("Песен, ещё ненаписанных")), server.lib.lyrics(kukushka))
        assertEquals("Кино Кукушка", server.asked[1].queryParameter("q"))
    }

    @Test
    fun instrumentalAndNothing() {
        val instrumental = FakeServer { """{"trackName":"Кукушка","artistName":"Кино","duration":397,"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""" }
        assertEquals(Lyrics.Instrumental, instrumental.lib.lyrics(kukushka))
        val nothing = FakeServer { url -> if (url.encodedPath == "/api/get") null else "[]" }
        assertEquals(Lyrics.None, nothing.lib.lyrics(kukushka))
        // Every search tried once: "artist title", then the title alone.
        assertEquals(listOf("Кино Кукушка", "Кукушка"), nothing.asked.drop(1).map { it.queryParameter("q") })
    }

    @Test(expected = IOException::class)
    fun noConnectionIsAnError() {
        FakeServer { throw IOException("offline") }.lib.lyrics(kukushka)
    }

    // --- Cache and store -------------------------------------------------------------------------

    private val dir = File.createTempFile("lyrics", "").apply { delete(); mkdirs() }
    private var now = 1_000_000L

    @Test
    fun cacheKeepsWordsAndForgetsAbsenceLater() {
        val cache = LyricsCache(dir, clock = { now }, missingTtlMs = 1000)
        val synced = Lyrics.Synced(listOf(LyricLine(0, ""), LyricLine(1234, "Привет"), LyricLine(61_005, "мир")))
        cache.write("a", synced)
        cache.write("b", Lyrics.Plain(listOf("one", "", "two")))
        cache.write("c", Lyrics.Instrumental)
        cache.write("d", Lyrics.None)
        assertEquals(synced, cache.read("a"))
        assertEquals(Lyrics.Plain(listOf("one", "", "two")), cache.read("b"))
        assertEquals(Lyrics.Instrumental, cache.read("c"))
        assertEquals(Lyrics.None, cache.read("d"))
        assertNull(cache.read("unknown"))
        now += 1001
        // "None" is asked again; found words stay.
        assertNull(cache.read("d"))
        assertEquals(synced, cache.read("a"))
        File(dir, "e.json").writeText("{broken")
        assertNull(cache.read("e"))
    }

    private fun store(fetch: (Track) -> Lyrics) =
        LyricsStore(LyricsCache(dir, clock = { now }), fetch, CoroutineScope(Dispatchers.Unconfined), clock = { now }, retryMs = 1000)

    @Test
    fun storeFetchesOnceAndRemembersOnDisk() {
        var calls = 0
        val words = Lyrics.Plain(listOf("la"))
        val first = store { calls++; words }
        first.request(kukushka)
        first.request(kukushka)
        assertEquals(1, calls)
        assertEquals(LyricsState.Ready(words), first.states.value[kukushka.id])
        // Next session: from disk, without asking.
        val second = store { calls++; Lyrics.None }
        second.request(kukushka)
        assertEquals(1, calls)
        assertEquals(LyricsState.Ready(words), second.states.value[kukushka.id])
    }

    @Test
    fun storeRetriesAFailureLaterAndDoesNotRememberIt() {
        var calls = 0
        var online = false
        val s = store { calls++; if (!online) throw IOException("offline"); Lyrics.Instrumental }
        s.request(kukushka)
        assertTrue(s.states.value[kukushka.id] is LyricsState.Failed)
        s.request(kukushka)
        assertEquals(1, calls)
        online = true
        now += 1000
        s.request(kukushka)
        assertEquals(2, calls)
        assertEquals(LyricsState.Ready(Lyrics.Instrumental), s.states.value[kukushka.id])
    }

    @Test
    fun storeRemembersThatThereAreNoWords() {
        var calls = 0
        store { calls++; Lyrics.None }.request(kukushka)
        store { calls++; Lyrics.None }.request(kukushka)
        assertEquals(1, calls)
    }

    /** Asked again when Echo has learned to find more; what was found stays. */
    @Test
    fun cacheOfAnOlderEcho() {
        val cache = LyricsCache(dir, clock = { now })
        File(dir, "none.json").writeText("""{"v":1,"at":$now,"kind":"none","text":""}""")
        File(dir, "words.json").writeText("""{"kind":"plain","text":"la"}""")
        assertNull(cache.read("none"))
        assertEquals(Lyrics.Plain(listOf("la")), cache.read("words"))
        assertNull(cache.read("words", since = LyricsCache.FITTED_VERSION))
    }

    @Test
    fun storeAsksAgainByItselfAfterAFailure() = runBlocking {
        var calls = 0
        val s = LyricsStore(
            LyricsCache(dir), { if (++calls < 3) throw IOException("offline") else Lyrics.Instrumental },
            CoroutineScope(Dispatchers.Default), again = listOf(1, 1, 60_000),
        )
        s.request(kukushka)
        withTimeout(10_000) { s.states.first { it[kukushka.id] == LyricsState.Ready(Lyrics.Instrumental) } }
        assertEquals(3, calls)
    }

    @Test
    fun timedWordsOfALaterSearchBeatUntimedOnesOfAnEarlier() {
        val server = FakeServer { url ->
            when (url.queryParameter("q")) {
                null -> null
                "Кино Кукушка" -> """[{"trackName":"Кукушка","artistName":"Кино","duration":397,"plainLyrics":"a"}]"""
                else -> """[{"trackName":"Кукушка","artistName":"Кино","duration":397,"syncedLyrics":"[00:01.00]a"}]"""
            }
        }
        assertEquals(Lyrics.Synced(listOf(LyricLine(1000, "a"))), server.lib.lyrics(kukushka))
    }

    @Test
    fun anAnswerThatIsNotJsonIsNoWords() {
        val server = FakeServer { "<html>maintenance</html>" }
        assertEquals(Lyrics.None, server.lib.lyrics(kukushka))
        assertEquals(Lyrics.None, NetEase({ "<html>" }).lyrics(kukushka))
        // However many ways a title can be read, a free server isn't flooded.
        server.asked.clear()
        server.lib.lyrics(Track("x", "One - Two | Three by Four // Five - Six", "Someone", 200, null))
        assertTrue("${server.asked.size}", server.asked.size in 2..7)
    }

    /** Stretched too far to be the same song at another speed: the words only. */
    @Test
    fun timesAreNotStretchedBeyondReason() {
        val song = rec("Midnight City", "M83", 243.0)
        for ((sec, timed) in listOf(200L to true, 400L to true, 120L to false, 500L to false)) {
            val best = LyricsMatch.best(listOf(song), LyricsQuery("Midnight City", "M83"), sec, retimed = true)!!
            assertEquals("$sec s", timed, best.syncedLyrics != null)
            assertEquals("$sec s", timed, best.stretched)
        }
    }

    @Test
    fun aBusyServerIsAskedAgainAndARefusalIsAnError() {
        var asked = 0
        val busy = fakeHttp { request ->
            if (++asked == 1) fakeResponse(request, 429, "", "Retry-After" to "1")
            else fakeResponse(request, 200, """{"trackName":"Кукушка","artistName":"Кино","instrumental":true}""")
        }
        assertEquals(Lyrics.Instrumental, LrcLib.over(busy).lyrics(kukushka))
        assertEquals(2, asked)
        assertEquals(Lyrics.None, LrcLib.over(fakeHttp { fakeResponse(it, 404, "") }).lyrics(kukushka))
        val refused = runCatching { LrcLib.over(fakeHttp { fakeResponse(it, 403, "") }).lyrics(kukushka) }
        assertTrue("$refused", refused.exceptionOrNull() is IOException)
    }
}
