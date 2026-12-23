package dev.echo.player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch

/** What two devices, a late answer or a damaged file must not do to the library and the wave. */
class LibrarySafetyTest {
    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)
    private fun favorites(vararg added: Pair<String, Long>, order: Long = 0) = LibraryDoc(
        favorites = added.map { track(it.first) },
        marks = SyncMarks(favoriteAddedAt = added.toMap(), favoritesOrderUpdatedAt = order),
    )

    private fun settles(pcStart: LibraryDoc, phoneStart: LibraryDoc) {
        var pc = pcStart
        var phone = phoneStart
        var cloud = pc
        var writes = 0
        repeat(10) {
            phone = merge(phone, cloud); if (phone != cloud) { cloud = phone; writes++ }
            pc = merge(pc, cloud); if (pc != cloud) { cloud = pc; writes++ }
        }
        assertEquals("$writes writes", pc.favorites.map { it.id }, phone.favorites.map { it.id })
        assertTrue("$writes writes", writes <= 2)
    }

    @Test fun twoDevicesSettleOnOneOrder() = settles(favorites("b" to 20, "a" to 10), favorites("c" to 30, "a" to 10))
    @Test fun settleAfterDrag() = settles(favorites("x" to 200, "b" to 20, "a" to 30, order = 100), favorites("y" to 210, "b" to 20, "a" to 30, order = 100))
    @Test fun preSyncOrderSurvivesOnANewDevice() {
        val old = LibraryDoc(favorites = listOf("dQw4w9WgXcQ", "xKpzH5bxYsk", "5NV6Rdv1a3I", "a", "zz").map(::track))
        assertEquals(old.favorites, merge(LibraryDoc(), old).favorites)
    }

    @Test fun lateFetchLeavesTheNewWaveAlone() = runBlocking {
        val asking = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val wave = Wave(Library(File.createTempFile("library", ".json").apply { delete() }), mix = { seed ->
            asked += seed
            if (seed == "x") { asking.countDown(); answer.await() }
            (1..30).map { track("$seed-$it") }
        })
        wave.start(from = track("x"))
        val late = async(Dispatchers.Default) { wave.grow() }
        asking.await()
        wave.start(from = track("y"))
        answer.countDown()
        assertNull(late.await())
        asked.clear()
        wave.grow()
        assertEquals(listOf("y"), asked.toList())
    }

    @Test fun aDraggedFavoriteStaysWhereItWasPut() {
        // Added on another device whose clock is ahead of this one's.
        val library = Library(File.createTempFile("library", ".json").apply { delete() }, clock = { 1_000 })
        library.adopt(favorites("ahead" to 9_000, "b" to 20, "a" to 10), basedOn = library.snapshot())
        library.moveFavorite(0, 2)
        val mine = library.snapshot()
        assertEquals(listOf("b", "a", "ahead"), mine.favorites.map { it.id })
        assertEquals(mine.favorites, merge(mine, favorites("ahead" to 9_000, "b" to 20, "a" to 10)).favorites)
    }

    @Test fun oneBadRecordCostsOnlyItself() {
        val dir = File.createTempFile("library", "").apply { delete(); mkdirs() }
        val file = File(dir, "library.json")
        val text = """{"favorites":[{"id":"a","addedAt":5},{"title":"no id"},{"id":"b"}],
            "playlists":[{"id":"p","name":"P","tracks":[{"title":"no id"},{"id":"c"}]}],
            "stats":[{"plays":3},{"track":{"id":"a"},"plays":2}],
            "months":[{"month":"nonsense"},{"month":"2026-11","heard":7,"tracks":[]}]}"""
        file.writeText(text)
        val library = Library(file)
        assertEquals(listOf("a", "b"), library.favorites.value.map { it.id })
        assertEquals(5L, library.syncMarks().favoriteAddedAt["a"])
        assertEquals(listOf("c"), library.playlists.value.single().tracks.map { it.id })
        assertEquals(2, library.stats.value.getValue("a").plays)
        assertEquals(7L, library.months.value.single().heardMs)
        // The file as it was is kept, whatever is saved from now on.
        library.toggleFavorite(track("d"))
        library.flush()
        assertEquals(text, File(dir, "library.json.damaged").readText())
        assertEquals(listOf("d", "a", "b"), Library(file).favorites.value.map { it.id })
        dir.deleteRecursively()
    }

    @Test fun aHealthyFileLeavesNoCopy() {
        val dir = File.createTempFile("library", "").apply { delete(); mkdirs() }
        val file = File(dir, "library.json")
        Library(file).apply { toggleFavorite(track("a")); flush() }
        assertEquals(1, Library(file).favorites.value.size)
        assertEquals(listOf("library.json"), dir.list()!!.toList())
        dir.deleteRecursively()
    }
}
