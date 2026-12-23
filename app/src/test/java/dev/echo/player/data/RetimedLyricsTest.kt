package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Words of songs played faster, slower and cut: [SongFit] and [RetimedLyrics]. */
class RetimedLyricsTest {
    private val rate = SongPrint.RATE

    /** Made-up music: three voices of random notes, new ones every third of a second or so. */
    private fun song(seed: Long, seconds: Int): ShortArray {
        val random = Random(seed)
        val out = FloatArray(seconds * rate)
        repeat(3) {
            var at = 0
            while (at < out.size) {
                val length = (rate * (0.2 + random.nextDouble() * 0.5)).toInt()
                val hz = 220 * 2.0.pow(random.nextInt(36) / 12.0)
                for (i in 0 until minOf(length, out.size - at)) {
                    val t = i / rate.toDouble()
                    out[at + i] += ((sin(2 * PI * hz * t) + 0.5 * sin(4 * PI * hz * t)) * exp(-3 * t) * 0.2).toFloat()
                }
                at += length
            }
        }
        return ShortArray(out.size) { (out[it].coerceIn(-1f, 1f) * 32000).toInt().toShort() }
    }

    /** A record spun [speed] times faster: shorter and higher. */
    private fun ShortArray.spun(speed: Double) = ShortArray((size / speed).toInt() - 1) {
        val at = it * speed
        val i = at.toInt()
        (this[i] + (this[i + 1] - this[i]) * (at - i)).toInt().toShort()
    }

    /** The print of samples that come in pieces of odd sizes, as from a decoder. */
    private fun printOf(samples: ShortArray): SongPrint {
        val builder = SongPrint.Builder()
        val piece = FloatArray(1_777)
        var at = 0
        while (at < samples.size) {
            val n = minOf(piece.size, samples.size - at)
            for (i in 0 until n) piece[i] = samples[at + i] / 32768f
            if (!builder.add(piece, n)) break
            at += n
        }
        return builder.build()
    }

    private fun ShortArray.part(from: Int, to: Int) = copyOfRange(from * rate, to * rate)

    private val original = song(1, 100)
    private val words = (0 until 20).map { LyricLine(it * 5_000L, "line $it") }

    private fun track(id: String, title: String, artist: String = "Artist", sec: Long = 100) = Track(id, title, artist, sec, null)

    private fun near(expected: Long, line: LyricLine) = assertTrue("$line, а не $expected", abs(line.timeMs - expected) <= 250)

    @Test
    fun aCutIntroHasNoWords() {
        val fit = SongFit.of(printOf(original.part(23, 90).spun(1.25)), printOf(original))
        assertNotNull(fit)
        assertEquals(1.25, fit!!.speed, 0.01)
        val lines = fit.lines(words)
        assertEquals((5..17).map { "line $it" }, lines.map { it.text })
        near(((25 - 23) / 1.25 * 1000).toLong(), lines.first())
        near(((85 - 23) / 1.25 * 1000).toLong(), lines.last())
    }

    @Test
    fun aPieceTakenOutAndASlowerSong() {
        val here = (original.part(0, 30) + original.part(60, 100)).spun(0.85)
        val lines = SongFit.of(printOf(here), printOf(original))!!.lines(words)
        assertEquals((0..5) + (12..19), lines.map { it.text.removePrefix("line ").toInt() })
        near((30 / 0.85 * 1000).toLong(), lines[6])
    }

    @Test
    fun anotherSongIsNotTheOriginal() {
        assertNull(SongFit.of(printOf(song(2, 80).spun(1.2)), printOf(original)))
        assertNull(SongFit.of(printOf(ShortArray(rate * 60)), printOf(original)))
        assertNull(SongFit.of(printOf(ShortArray(0)), printOf(original)))
    }

    @Test
    fun namesOfSpedUpSongs() {
        assertEquals("порезы на руках", LyricsNames.withoutSpeed("порезы на руках (speed up)"))
        assertEquals("порезы на руках", LyricsNames.withoutSpeed("порезы на руках (prod. maniken05) speed up ver. ☆"))
        assertEquals("After Dark", LyricsNames.withoutSpeed("After Dark (Slowed + Reverb)"))
        assertEquals("I Really Want to Stay at Your House", LyricsNames.withoutSpeed("NIGHTCORE (I Really Want to Stay at Your House)"))
        assertEquals("After Dark", LyricsNames.withoutSpeed("After Dark (Slowed to Perfection + Rain Effect)"))
        assertEquals("", LyricsNames.withoutSpeed("Sped up"))
        for (t in listOf("x (speedup)", "x sped-up", "X [Slowed]", "песня (спид ап)", "ускоренная версия x")) assertTrue(t, LyricsNames.isRetimed(t))
        for (t in listOf("Speed", "Slow Down", "Fast Car")) assertFalse(t, LyricsNames.isRetimed(t))
    }

    private val sped = track("sped", "Song (speed up)", sec = 53)
    private val guess = Lyrics.Synced(words, stretched = true)
    private val prints by lazy {
        mapOf("sped" to printOf(original.part(23, 90).spun(1.25)), "orig" to printOf(original), "other" to printOf(song(2, 100)))
    }

    @Test
    fun takesTheWordsOfTheOriginalBySound() {
        val asked = mutableListOf<String>()
        val r = RetimedLyrics(
            { listOf(sped, track("live", "Song (Live)"), track("cover", "Another thing"), track("other", "Song"), track("orig", "Song")) },
            { asked += it.id; Lyrics.Synced(words) }, { t, _ -> prints[t.id] },
        )
        assertEquals("line 5", (r.of(sped, guess) as Lyrics.Synced).lines.first().text)
        assertEquals(listOf("other", "orig"), asked)
    }

    @Test
    fun aGuessTheSoundDoesNotBearOutLosesItsTimes() {
        val wrong = RetimedLyrics({ listOf(track("other", "Song")) }, { Lyrics.Synced(words) }, { t, _ -> prints[t.id] })
        assertEquals(guess.untimed(), wrong.of(sped, guess))
        // Words written for this very version keep their times; a guess nobody could check doesn't.
        assertEquals(Lyrics.Synced(words), wrong.of(sped, Lyrics.Synced(words)))
        assertEquals(guess.untimed(), RetimedLyrics({ emptyList() }, { Lyrics.None }, { t, _ -> prints[t.id] }).of(sped, guess))
    }

    private fun <T> inTempDir(block: (File) -> T): T {
        val dir = File.createTempFile("words", "").apply { delete(); mkdirs() }
        try {
            return block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theStoreComparesRememberedVersionsAgainAndKeepsOnlyWhatIsSettled() = inTempDir { dir ->
        val cache = LyricsCache(dir)
        File(dir, "sped.json").writeText("""{"v":2,"kind":"synced","text":"[00:01.00]old"}""")
        File(dir, "plain.json").writeText("""{"v":2,"kind":"synced","text":"[00:01.00]old"}""")
        var broken = true
        var shown: LyricsState? = null
        val fitted = Lyrics.Synced(words.drop(5))
        lateinit var store: LyricsStore
        store = LyricsStore(cache, { guess }, CoroutineScope(Dispatchers.Unconfined), retimed = { _, _, _ ->
            shown = store.states.value["sped"]
            if (broken) throw IOException() else fitted
        })
        fun words() = (store.states.value["sped"] as LyricsState.Ready).lyrics
        // Asked for as the next track: its words are there, nothing is compared yet.
        store.request(sped)
        assertEquals(guess.untimed(), words())
        assertNull(shown)
        runBlocking { store.compare(sped) }
        assertEquals(guess.untimed(), (shown as LyricsState.Ready).lyrics)
        assertEquals(guess.untimed(), words())
        assertNull(cache.read("sped", LyricsCache.FITTED_VERSION))
        // Not settled: tried again the next time it is listened to, and then remembered.
        broken = false
        runBlocking { store.compare(sped) }
        assertEquals(LyricsState.Ready(fitted), store.states.value["sped"])
        assertEquals(fitted, cache.read("sped", LyricsCache.FITTED_VERSION))
        // An ordinary song keeps what it has.
        assertFalse(store.comparable(track("plain", "Song")))
        assertEquals(LyricsState.Ready(Lyrics.Synced(listOf(LyricLine(1000, "old")))), store.load(track("plain", "Song")))
    }

    @Test
    fun anotherTrackStopsTheComparison() = inTempDir { dir ->
        val started = CountDownLatch(1)
        val store = LyricsStore(LyricsCache(dir), { Lyrics.None }, retimed = { _, _, check ->
            started.countDown()
            while (true) {
                check()
                Thread.sleep(5)
            }
            @Suppress("UNREACHABLE_CODE") Lyrics.None
        })
        runBlocking {
            val job = launch(Dispatchers.Default) { store.compare(sped) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            // The original may have words this title didn't lead to: not "none" yet.
            assertEquals(LyricsState.Loading, store.states.value["sped"])
            withTimeout(5_000) { job.cancelAndJoin() }
        }
        assertEquals(LyricsState.Ready(Lyrics.None, Lyrics.None), store.states.value["sped"])
        assertNull(LyricsCache(dir).read("sped"))
    }

    /** A song of usual length has to be compared in a few seconds, on a phone several times slower than this. */
    @Test
    fun comparingAWholeSongIsQuick() {
        val whole = song(3, 210)
        var at = System.nanoTime()
        fun lap() = ((System.nanoTime() - at) / 1_000_000).also { at = System.nanoTime() }
        val original = printOf(whole)
        val here = printOf(whole.part(15, 200).spun(1.2))
        val prints = lap()
        val fit = SongFit.of(here, original)
        val fitting = lap()
        println("two prints: $prints ms, comparing: $fitting ms")
        assertEquals(1.2, fit!!.speed, 0.01)
        assertTrue("$fitting ms", fitting < 15_000)
    }

    @Test
    fun aPrintHasAnEnd() {
        val builder = SongPrint.Builder()
        val minute = FloatArray(SongPrint.RATE * 60)
        var minutes = 0
        while (builder.add(minute, minute.size)) minutes++
        // The last minute is taken too, and is the one after which no more is wanted.
        assertEquals(SongPrint.MAX_SEC / 60 - 1, minutes)
        assertEquals(SongPrint.MAX_SEC * SongPrint.FPS, builder.build().frames)
    }

    /** Half of the search didn't come: the original may have been there, so it isn't "no words" yet. */
    @Test
    fun aSearchThatFailedHalfwayIsNotAnAnswer() {
        val sped = track("s", "Song (sped up)")
        fun ask(first: () -> List<Track>, second: () -> List<Track>): Result<Lyrics> {
            var calls = 0
            return runCatching {
                RetimedLyrics({ if (calls++ == 0) first() else second() }, { Lyrics.None }, { _, _ -> null }).of(sped, Lyrics.None)
            }
        }
        assertTrue(ask({ emptyList() }, { throw IOException("reset") }).exceptionOrNull() is IOException)
        assertTrue(ask({ throw IOException("reset") }, { emptyList() }).exceptionOrNull() is IOException)
        assertEquals(Lyrics.None, ask({ emptyList() }, { emptyList() }).getOrThrow())
        val nothing = { throw org.schabi.newpipe.extractor.search.SearchExtractor.NothingFoundException("none") }
        assertEquals(Lyrics.None, ask(nothing, nothing).getOrThrow())
    }
}
