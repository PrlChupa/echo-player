package dev.echo.player.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class MixesTest {

    private val now = 1_800_000_000_000L

    private fun track(id: String, artist: String, title: String = "Song $id", duration: Long = 200) =
        Track(id, title, artist, duration, "https://i.example/$id.jpg")

    private fun stat(track: Track, plays: Int, skips: Int = 0, ago: Long = 0) =
        PlayStat(track, plays, skips, now - ago)

    @Test
    fun primaryArtistDropsFeaturingAndChannelSuffixes() {
        assertEquals("Кино", MixMaker.primaryArtist("Кино, Земфира"))
        assertEquals("Кино", MixMaker.primaryArtist("Кино - Topic"))
        assertEquals("Adele", MixMaker.primaryArtist("AdeleVEVO"))
        assertEquals("Drake", MixMaker.primaryArtist("Drake feat. Rihanna"))
        assertEquals("AC/DC", MixMaker.primaryArtist("AC/DC"))
        assertEquals(MixMaker.artistKey("Кино"), MixMaker.artistKey("КИНО - Topic"))
    }

    @Test
    fun tooLittleHistoryMakesNoMixes() {
        assertTrue(MixMaker.clusters(emptyList(), emptyList(), now).isEmpty())
        // Two liked tracks are not enough.
        val stats = listOf(stat(track("a", "A"), 5), stat(track("b", "A"), 5))
        assertTrue(MixMaker.clusters(stats, emptyList(), now).isEmpty())
        // Three tracks heard once each by three artists: nobody stands out enough to lead a mix.
        val thin = listOf(stat(track("a", "A"), 1), stat(track("b", "B"), 1), stat(track("c", "C"), 1))
        assertTrue(MixMaker.clusters(thin, emptyList(), now).isEmpty())
    }

    @Test
    fun clustersFollowTheMostListenedArtists() {
        val stats = listOf(
            stat(track("k1", "Кино"), 10), stat(track("k2", "Кино - Topic"), 4),
            stat(track("z1", "Земфира"), 6),
            stat(track("s1", "Сплин"), 3),
        )
        val clusters = MixMaker.clusters(stats, emptyList(), now)
        assertEquals(listOf("Кино", "Земфира", "Сплин"), clusters.map { it.artists.first() })
        // The best liked track comes first: it seeds the mix and draws the cover.
        assertEquals(listOf("k1", "k2"), clusters[0].tracks.map { it.id })
    }

    @Test
    fun favoritesCountExtraAndSkipsAgainst() {
        val stats = listOf(
            stat(track("a1", "A"), 3), stat(track("a2", "A"), 0, skips = 4),
            stat(track("b1", "B"), 2),
        )
        val favorite = track("c1", "C")
        val clusters = MixMaker.clusters(stats, listOf(favorite), now)
        // C: one favorite (4) beats B (2); A's skips (3 - 6) drop it below the line.
        assertEquals(listOf("C", "B"), clusters.map { it.artists.first() })
        // The mostly skipped track is never in a mix.
        assertFalse(clusters.flatMap { it.tracks }.any { it.id == "a2" })
    }

    @Test
    fun atMostFiveMixesAndQuieterArtistsJoinThem() {
        val stats = (1..9).map { stat(track("t$it", "Artist$it"), 20 - it) } +
            (10..13).map { stat(track("t$it", "Quiet$it"), 1, ago = 60L * 24 * 60 * 60 * 1000) }
        val clusters = MixMaker.clusters(stats, emptyList(), now)
        assertEquals(MixMaker.MAX_MIXES, clusters.size)
        assertEquals((1..5).map { "Artist$it" }, clusters.map { it.artists.first() })
        // Everyone heard enough lands in some mix, a mix has a few names, no artist is in two.
        val all = clusters.flatMap { it.artists }
        assertEquals(all.size, all.toSet().size)
        assertTrue("Artist6" in all && "Quiet13" in all)
        assertTrue(clusters.all { it.artists.size <= 1 + MixMaker.MAX_EXTRA_ARTISTS })
    }

    @Test
    fun interleaveStartsFamiliarAndSpreadsOwnTracks() {
        val own = (1..3).map { track("o$it", "A") }
        val found = (1..9).map { track("f$it", "B") }
        val mix = MixMaker.interleave(own, found)
        assertEquals(12, mix.size)
        assertEquals("o1", mix.first().id)
        val positions = own.map { o -> mix.indexOfFirst { it.id == o.id } }
        assertEquals(listOf(0, 4, 8), positions)
        assertEquals(found, MixMaker.interleave(emptyList(), found))
        assertEquals(own, MixMaker.interleave(own, emptyList()))
    }

    @Test
    fun assembleMixesOwnAndDiscoveriesWithoutRepeats() {
        val own = (1..20).map { track("o$it", "A") }
        val cluster = MixCluster(listOf("A"), own)
        val found = listOf(
            // Within the first [MixMaker.MIX_DEPTH] of each, where they'd be picked if allowed.
            listOf(track("o2", "A"), track("short", "X", duration = 20)) + (1..20).map { track("x$it", "X") },
            listOf(track("dup", "Y", title = "Song x1 (Official Video)"), track("bad", "Y")) + (1..20).map { track("y$it", "Y") },
        )
        val mix = MixMaker.assemble(cluster, found, avoid = setOf("bad"), random = Random(1))
        assertEquals("o1", mix.first().id)
        assertEquals(mix.size, mix.map { it.id }.toSet().size)
        assertTrue(mix.size in 25..MixMaker.MAX_SIZE)
        assertEquals(MixMaker.OWN_MAX, mix.count { it.id.startsWith("o") })
        // "o2" is the listener's own and comes once at most (ids are unique above).
        assertFalse(mix.any { it.id == "short" || it.id == "bad" })
        // "Song x1 (Official Video)" is the same song as "Song x1": only one of them.
        assertFalse(mix.any { it.id == "dup" } && mix.any { it.id == "x1" })
        assertTrue(mix.any { it.id.startsWith("x") } && mix.any { it.id.startsWith("y") })
        // The same generation's random gives the same mix.
        assertEquals(mix, MixMaker.assemble(cluster, found, setOf("bad"), Random(1)))
    }

    @Test
    fun withoutDiscoveriesAMixIsTheListenersOwnTracks() {
        val own = (1..5).map { track("o$it", "A") }
        assertEquals(own, MixMaker.assemble(MixCluster(listOf("A"), own), emptyList(), emptySet(), Random(1)))
    }

    @Test
    fun savedFileRoundTripsAndOldDailyFilesStillLoad() {
        val mixes = listOf(Mix(listOf("Кино", "Сплин"), listOf(track("a", "Кино"), track("b", "Сплин")), track("a", "Кино")))
        val json = JSONObject(MixMaker.toJson(now, 42L, mixes).toString())
        assertEquals(now, json.getLong("madeAt"))
        assertEquals(mixes, MixMaker.fromJson(json))
        // A file of the daily mixes: the same mixes under a "date".
        val old = JSONObject(json.toString()).apply { remove("madeAt"); remove("seed"); put("version", 1); put("date", "2026-12-14") }
        assertEquals(mixes, MixMaker.fromJson(old))
        assertNull(MixMaker.fromJson(JSONObject("{}")))
    }

    @Test
    fun seedsVaryWithTheGeneration() {
        val cluster = MixCluster(listOf("A"), (1..10).map { track("o$it", "A") })
        val picks = (1..20L).map { g -> cluster.seeds(Random(g)).map { it.id } }
        assertTrue(picks.all { it.size == MixMaker.SEEDS && it.all { id -> id.removePrefix("o").toInt() <= MixMaker.SEED_POOL } })
        assertTrue(picks.toSet().size > 1)
    }

    private fun library(): Library {
        // The mixes' own clock: listening from "today" weighs more, and the test must not depend on the date.
        val lib = Library(File.createTempFile("library", ".json").apply { delete() }, clock = { now })
        listOf("k1" to "Кино", "k2" to "Кино", "z1" to "Земфира", "z2" to "Земфира").forEach { (id, artist) ->
            repeat(if (artist == "Кино") 4 else 3) { lib.recordListen(track(id, artist), completed = true, skipped = false) }
        }
        return lib
    }

    private class Clock(var now: Long) : () -> Long {
        override fun invoke() = now
    }

    /** A fake YouTube: plenty of tracks for each seed, counted. */
    private class Fetch {
        val calls = AtomicInteger()
        @Volatile var failing = false
        @Volatile var onCall: () -> Unit = {}
        val fn: suspend (String) -> List<Track> = { seed ->
            calls.incrementAndGet()
            onCall()
            if (failing) error("offline")
            (1..25).map { Track("$seed-$it", "Found $seed $it", "Other$it", 200, null) }
        }
    }

    @Test
    fun storeShowsSavedMixesFirstThenMakesFreshOnes() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val lib = library()
        val clock = Clock(now)
        val fetch = Fetch()
        val store = MixStore(file, lib, clock = clock, fetch = fetch.fn)
        store.refresh()
        val first = store.mixes.value!!
        assertEquals(listOf("Кино", "Земфира"), first.map { it.artists.first() })
        assertTrue(first.all { it.tracks.size >= 20 })
        assertTrue(file.exists())
        assertTrue(fetch.calls.get() > 0)

        // A new start: the saved mixes show while the fresh ones are fetched, then are replaced.
        val again = MixStore(file, lib, clock = clock, fetch = fetch.fn)
        var shownMeanwhile: List<Mix>? = null
        fetch.onCall = { if (shownMeanwhile == null) shownMeanwhile = again.mixes.value }
        again.refresh()
        assertEquals(first, shownMeanwhile)
        assertNotEquals(first, again.mixes.value)
        assertEquals(listOf("Кино", "Земфира"), again.mixes.value!!.map { it.artists.first() })
    }

    @Test
    fun storeKeepsMixesForAnHourThenMakesThemAnew() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val clock = Clock(now)
        val fetch = Fetch()
        val store = MixStore(file, library(), clock = clock, fetch = fetch.fn)
        store.refresh()
        val first = store.mixes.value!!
        val fetched = fetch.calls.get()

        clock.now += MixStore.FRESH_MS - 1
        store.refresh()
        assertEquals(fetched, fetch.calls.get())
        assertSame(first, store.mixes.value)

        clock.now += 1
        store.refresh()
        assertTrue(fetch.calls.get() > fetched)
        assertNotEquals(first, store.mixes.value)
    }

    @Test
    fun twoGenerationsDiffer() = runBlocking {
        val clock = Clock(now)
        val fetch = Fetch()
        val one = MixStore(File.createTempFile("mixes", ".json").apply { delete() }, library(), clock = clock, fetch = fetch.fn)
        val two = MixStore(File.createTempFile("mixes", ".json").apply { delete() }, library(), clock = clock, fetch = fetch.fn)
        one.refresh()
        two.refresh()
        val a = one.mixes.value!!.first().tracks.map { it.id }
        val b = two.mixes.value!!.first().tracks.map { it.id }
        assertNotEquals(a, b)
        // Both still start with the familiar track the cover is drawn from.
        assertEquals(a.first(), b.first())
    }

    @Test
    fun aFailedFetchKeepsThePreviousMixes() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val clock = Clock(now)
        val fetch = Fetch()
        val store = MixStore(file, library(), clock = clock, fetch = fetch.fn)
        store.refresh()
        val first = store.mixes.value!!
        val saved = file.readText()

        fetch.failing = true
        clock.now += MixStore.FRESH_MS
        store.refresh()
        assertSame(first, store.mixes.value)
        assertEquals(saved, file.readText())

        // A new start while offline: the saved mixes, not the own tracks alone.
        val offline = MixStore(file, library(), clock = clock, fetch = fetch.fn)
        offline.refresh()
        assertEquals(first, offline.mixes.value)

        // Not tried again for a few minutes; then, back online, made anew.
        val calls = fetch.calls.get()
        fetch.failing = false
        store.refresh()
        assertEquals(calls, fetch.calls.get())
        clock.now += MixStore.RETRY_MS
        store.refresh()
        assertTrue(fetch.calls.get() > calls)
        assertNotEquals(first, store.mixes.value)
    }

    @Test
    fun aSavedFileOfAnotherLibraryIsNotUsed() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val stranger = listOf(Mix(listOf("X"), listOf(track("x", "X")), track("x", "X")))
        file.writeText(MixMaker.toJson(now, 1L, stranger).toString())
        val store = MixStore(file, library(), fetch = { emptyList() })
        store.refresh()
        assertEquals(listOf("Кино", "Земфира"), store.mixes.value!!.map { it.artists.first() })
    }

    @Test
    fun offlineStoreWithNothingSavedFallsBackToOwnTracksAndDoesNotSave() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val store = MixStore(file, library(), fetch = { error("offline") })
        store.refresh()
        val mixes = store.mixes.value!!
        assertEquals(2, mixes.size)
        assertEquals(listOf("k1", "k2"), mixes[0].tracks.map { it.id }.sorted())
        assertFalse(file.exists())
    }

    @Test
    fun emptyLibraryHasNoMixes() = runBlocking {
        val file = File.createTempFile("mixes", ".json").apply { delete() }
        val lib = Library(File.createTempFile("library", ".json").apply { delete() })
        val store = MixStore(file, lib, fetch = { error("must not fetch") })
        store.refresh()
        assertEquals(emptyList<Mix>(), store.mixes.value)
    }
}
