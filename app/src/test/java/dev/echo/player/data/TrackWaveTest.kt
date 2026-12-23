package dev.echo.player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch

/** A track's wave: started from one song, it grows from that song's mix. Made-up mixes: nothing goes to YouTube. */
class TrackWaveTest {

    private fun track(id: String) = Track(id, "Песня $id", "Артист $id", 200, null)

    private fun library() = Library(File.createTempFile("library", ".json").apply { delete() }).apply {
        listOf("a", "b", "c", "d").forEach { toggleFavorite(track(it)) }
    }

    private fun mixOf(seed: String, count: Int = 30) = (1..count).map { track("$seed-$it") }

    private val asked = mutableListOf<String>()
    private fun wave() = Wave(library(), mix = { seed -> synchronized(asked) { asked += seed }; mixOf(seed) })

    @Test
    fun isSeededByThatTrackAlone() {
        val wave = wave()
        wave.start(from = track("x"))
        assertEquals("x", wave.from.value?.id)
        val batch = runBlocking { wave.nextBatch() }
        assertEquals(listOf("x"), asked) // not the favorites
        assertEquals(20, batch.size)
        assertTrue(batch.all { it.id.startsWith("x-") }) // and no favorite slipped in
    }

    @Test
    fun leavesOutDislikedServedTooShortAndRepeatedTracks() {
        val library = library()
        val disliked = track("x-1")
        repeat(2) { library.recordListen(disliked, completed = false, skipped = true) }
        val wave = Wave(library, mix = { seed ->
            listOf(
                track("x"), // the track itself
                disliked,
                track("x-2").copy(durationSec = 20), // a jingle
                track("x-3"),
                track("x-3b").copy(title = "Песня x-3 (Official Video)"), // the same song again
                track("x-4"),
            ) + mixOf("$seed-more", 4)
        })
        wave.start(from = track("x"))
        val ids = runBlocking { wave.nextBatch() }.map { it.id }
        assertTrue(listOf("x", "x-1", "x-2").none { it in ids })
        assertTrue("x-3" in ids != "x-3b" in ids)
        assertTrue("x-4" in ids)
        assertTrue(runBlocking { wave.nextBatch() }.none { it.id in ids }) // nothing twice
    }

    @Test
    fun keepsGrowingFromWhatWasHeard() {
        val wave = wave()
        wave.start(from = track("x"))
        val first = runBlocking { wave.nextBatch() }
        wave.onListened(first[0], completed = true, skipped = false)
        wave.onListened(first[1], completed = false, skipped = true)
        asked.clear()
        val seen = first.map { it.id }.toMutableSet()
        repeat(4) {
            val batch = runBlocking { wave.nextBatch() }
            assertTrue(batch.isNotEmpty())
            assertTrue(batch.none { it.id in seen })
            seen += batch.map { it.id }
            wave.onListened(batch[0], completed = true, skipped = false)
        }
        assertTrue("x" in asked) // the track itself stays a seed
        assertTrue(first[0].id in asked) // what was heard to the end leads on
        assertTrue(first[1].id !in asked) // what was skipped doesn't
    }

    @Test
    fun growsOnWhenOnlyItsOwnTrackWasHeard() {
        val wave = wave()
        wave.start(from = track("x"))
        val seen = runBlocking { wave.nextBatch() }.map { it.id }.toSet()
        wave.onListened(track("x"), completed = true, skipped = false)
        asked.clear()
        val next = runBlocking { wave.nextBatch() }
        assertTrue(asked.size > 1) // its own mix alone would soon run dry
        assertTrue(next.isNotEmpty() && next.none { it.id in seen })
    }

    @Test
    fun myWaveIsTheSameAfterwards() {
        val wave = wave()
        wave.start(from = track("x"))
        runBlocking { wave.nextBatch() }
        wave.stop()
        assertEquals(null, wave.from.value)
        asked.clear()
        wave.start()
        assertEquals(null, wave.from.value)
        assertTrue(runBlocking { wave.nextBatch() }.isNotEmpty())
        assertTrue(asked.isNotEmpty() && asked.all { it in setOf("a", "b", "c", "d") }) // seeded by favorites again
    }

    @Test
    fun aReplacedOrStoppedWaveIsNoLongerCurrent() {
        val wave = wave()
        val first = wave.start()
        assertTrue(wave.isCurrent(first))
        val second = wave.start(from = track("x"))
        assertFalse(wave.isCurrent(first))
        assertTrue(wave.isCurrent(second))
        wave.stop()
        assertFalse(wave.isCurrent(second))
    }

    @Test
    fun aFetchForAnEarlierWaveIsNotAddedToTheNewOne() = runBlocking {
        val asking = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val wave = Wave(library(), mix = { seed -> if (seed == "x") { asking.countDown(); answer.await() }; mixOf(seed) })
        wave.start(from = track("x"))
        val late = async(Dispatchers.Default) { wave.grow() }
        asking.await()
        assertTrue(wave.growing.value)
        assertNull(wave.grow()) // the player and the queue list asked at once: one fetch
        wave.start(from = track("y"))
        answer.countDown()
        assertNull(late.await())
        assertEquals(20, wave.grow()?.size) // and the new one can grow at once
    }

    @Test
    fun aStoppedWaveDoesNotGrow() = runBlocking {
        val wave = wave()
        wave.start(from = track("x"))
        assertEquals(20, wave.grow()?.size)
        wave.stop()
        assertNull(wave.grow())
    }

    @Test
    fun withoutAConnectionThereIsNothingAndThenItGoesOn() = runBlocking {
        var online = false
        val wave = Wave(library(), mix = { if (online) mixOf(it) else throw IOException("offline") })
        wave.start(from = track("x"))
        assertNull(wave.grow())
        assertFalse(wave.growing.value)
        online = true
        assertEquals(20, wave.grow()?.size)
    }

    /** "My wave" grows from several of what is liked, never from what is mostly skipped. */
    @Test
    fun myWaveMixesSeveralSeedsAndLeavesTheSkippedOut() = runBlocking {
        val library = Library(File.createTempFile("library", ".json").apply { delete() })
        listOf("a", "b", "c").forEach { library.toggleFavorite(track(it)) }
        repeat(3) { library.recordListen(track("a"), completed = false, skipped = true) }
        library.recordListen(track("d"), completed = true, skipped = false)
        val wave = Wave(library, mix = { seed -> synchronized(asked) { asked += seed }; mixOf(seed) })
        wave.start()
        val batch = wave.nextBatch()
        assertEquals(setOf("b", "c", "d"), asked.toSet())
        for (seed in listOf("b", "c", "d")) assertTrue(seed, batch.count { it.id.startsWith("$seed-") } >= 6)
        assertTrue(batch.none { it.id == "a" })
        assertEquals(batch.size, batch.distinctBy { it.id }.size)
    }
}
