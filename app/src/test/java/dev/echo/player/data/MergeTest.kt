package dev.echo.player.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class MergeTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun favorites(vararg added: Pair<String, Long>, order: Long = 0, removed: Map<String, Long> = emptyMap()) =
        LibraryDoc(
            favorites = added.map { track(it.first) },
            marks = SyncMarks(favoriteAddedAt = added.toMap(), favoritesOrderUpdatedAt = order, removedFavorites = removed),
        )

    private fun LibraryDoc.ids() = favorites.map { it.id }

    @Test
    fun favoritesAddedOnEitherDeviceAreKept() {
        val pc = favorites("b" to 20, "a" to 10)
        val phone = favorites("c" to 30, "a" to 10)
        val merged = merge(pc, phone)
        assertEquals(listOf("c", "b", "a"), merged.ids())
        assertEquals(mapOf("a" to 10L, "b" to 20L, "c" to 30L), merged.marks.favoriteAddedAt)
        // The same favorites and times either way round (the order isn't compared: each side puts what is new to it on top).
        val other = merge(phone, pc)
        assertEquals(merged.ids().toSet(), other.ids().toSet())
        assertEquals(merged.marks, other.marks)
    }

    @Test
    fun aRemovalWinsOverAnOlderAddButNotANewerOne() {
        val pc = favorites("a" to 10, "b" to 10)
        val phone = favorites(removed = mapOf("a" to 50, "b" to 5))
        val merged = merge(pc, phone)
        assertEquals(listOf("b"), merged.ids())
        assertEquals(mapOf("a" to 50L), merged.marks.removedFavorites)

        // Added again after it was removed elsewhere: it's back.
        val again = merge(favorites("a" to 60), phone)
        assertEquals(listOf("a"), again.ids())
        assertFalse("a" in again.marks.removedFavorites)
    }

    @Test
    fun theLaterReorderWinsAndNewFavoritesGoOnTop() {
        val pc = favorites("a" to 1, "b" to 2, "c" to 3, order = 100) // dragged into a b c
        val phone = favorites("d" to 50, "c" to 3, "b" to 2, "a" to 1, order = 0)
        assertEquals(listOf("d", "a", "b", "c"), merge(phone, pc).ids())
        assertEquals(100, merge(phone, pc).marks.favoritesOrderUpdatedAt)
    }

    @Test
    fun playlistsTakeTheNewerNameAndTheNewerTracksEachOnItsOwn() {
        val base = Playlist("p", "Ночь", listOf(track("a")), createdAt = 1)
        val renamedOnPc = base.copy(name = "Ночь, город", nameUpdatedAt = 10)
        val addedOnPhone = base.copy(tracks = listOf(track("a"), track("b")), tracksUpdatedAt = 20)
        val merged = merge(LibraryDoc(playlists = listOf(renamedOnPc)), LibraryDoc(playlists = listOf(addedOnPhone)))
        val p = merged.playlists.single()
        assertEquals("Ночь, город", p.name)
        assertEquals(listOf("a", "b"), p.tracks.map { it.id })
        assertEquals(10, p.nameUpdatedAt)
        assertEquals(20, p.tracksUpdatedAt)
    }

    @Test
    fun aDeletedPlaylistStaysDeletedAndNewOnesComeFirst() {
        val old = Playlist("old", "Старый", createdAt = 1)
        val gone = Playlist("gone", "Удалённый", createdAt = 2)
        val fresh = Playlist("new", "Новый", createdAt = 3)
        val pc = LibraryDoc(playlists = listOf(gone, old))
        val phone = LibraryDoc(playlists = listOf(fresh, old), marks = SyncMarks(removedPlaylists = mapOf("gone" to 9)))
        val merged = merge(pc, phone)
        assertEquals(listOf("new", "old"), merged.playlists.map { it.id })
        assertEquals(mapOf("gone" to 9L), merged.marks.removedPlaylists)
    }

    @Test
    fun mergingTwiceChangesNothingMore() {
        val pc = favorites("a" to 1, "b" to 2, order = 5, removed = mapOf("x" to 3))
            .copy(playlists = listOf(Playlist("p", "P", listOf(track("a")), createdAt = 1)))
        val phone = favorites("c" to 4, removed = mapOf("a" to 9))
        val once = merge(pc, phone)
        assertEquals(once, merge(once, phone))
        assertEquals(once, merge(once, pc))
        assertEquals(once, merge(once, once))
    }

    @Test
    fun oldRemovalsAreForgotten() {
        val doc = favorites(removed = mapOf("a" to 5, "b" to 50))
        assertEquals(setOf("b"), merge(doc, LibraryDoc(), keepSince = 10).marks.removedFavorites.keys)
    }

    @Test
    fun theCloudCopyReadsBackTheSame() {
        val doc = merge(
            favorites("a" to 1, "b" to 2, order = 7, removed = mapOf("x" to 3)),
            LibraryDoc(
                playlists = listOf(Playlist("p", "Ночь", listOf(track("a")), createdAt = 1, nameUpdatedAt = 4, tracksUpdatedAt = 6)),
                marks = SyncMarks(removedPlaylists = mapOf("q" to 8)),
            ),
        )
        assertEquals(doc, LibraryDoc.fromJson(JSONObject(doc.toJson().toString())))
    }

    @Test
    fun theLibraryTakesAMergeOnlyIfNothingChangedMeanwhile() {
        var time = 1_000L // every change at its own moment, as when a person taps
        val library = Library(File.createTempFile("library", ".json").apply { delete() }, clock = { time++ })
        library.toggleFavorite(track("a"))
        val before = library.snapshot()
        val merged = merge(before, favorites("b" to Long.MAX_VALUE / 2))
        library.toggleFavorite(track("c")) // the listener did something during the sync
        assertFalse(library.adopt(merged, basedOn = before))
        assertEquals(listOf("c", "a"), library.favorites.value.map { it.id })

        val now = library.snapshot()
        assertTrue(library.adopt(merge(now, favorites("b" to Long.MAX_VALUE / 2)), basedOn = now))
        assertEquals(listOf("b", "c", "a"), library.favorites.value.map { it.id })
    }

    /** Everything but the order of favorites, which [merge] leaves to the side it runs on. */
    private fun LibraryDoc.unordered() = Triple(favorites.toSet(), playlists.toSet(), marks)

    /** Three devices with made-up histories agree on the same library, whoever syncs with whom first. */
    @Test
    fun theOrderOfSyncingDoesNotMatter() {
        val random = Random(7)
        repeat(300) { round ->
            var time = 0L
            fun some(names: String) = names.map { "$it" }.filter { random.nextBoolean() }
            val times = (1L..60L).shuffled(random).iterator()
            fun device(): LibraryDoc {
                val here = some("abcdef")
                val lists = some("pqr")
                return LibraryDoc(
                    favorites = here.map(::track),
                    playlists = lists.map { Playlist(it, "$it${times.next()}", some("abc").map(::track), 100L + it[0].code, times.next(), times.next()) }
                        .sortedByDescending { it.createdAt },
                    marks = SyncMarks(
                        favoriteAddedAt = here.associateWith { times.next() },
                        favoritesOrderUpdatedAt = time++,
                        removedFavorites = some("abcdef").filter { it !in here }.associateWith { times.next() },
                        removedPlaylists = some("pqr").filter { it !in lists }.associateWith { times.next() },
                    ),
                )
            }
            val (a, b, c) = List(3) { device() }
            val expected = merge(merge(a, b), c).unordered()
            for ((x, y, z) in listOf(Triple(b, a, c), Triple(c, a, b), Triple(b, c, a))) {
                assertEquals("round $round", expected, merge(merge(x, y), z).unordered())
                assertEquals("round $round", expected, merge(z, merge(x, y)).unordered())
            }
        }
    }

    /** Favorites from before sync have no time: any removal is newer, and nothing else may drop them. */
    @Test
    fun favoritesFromBeforeSyncAreKeptUntilRemoved() {
        val old = LibraryDoc(favorites = listOf(track("a"), track("b")))
        val merged = merge(old, favorites("c" to 5, removed = mapOf("b" to 3)))
        assertEquals(setOf("a", "c"), merged.ids().toSet())
        assertEquals(old.ids(), merge(old, LibraryDoc()).ids())
    }

    @Test
    fun editingAPlaylistDoesNotBringItBackAfterItWasDeletedElsewhere() {
        val edited = Playlist("p", "P", listOf(track("a")), createdAt = 1, tracksUpdatedAt = 100)
        val deleted = LibraryDoc(marks = SyncMarks(removedPlaylists = mapOf("p" to 50)))
        assertTrue(merge(LibraryDoc(playlists = listOf(edited)), deleted).playlists.isEmpty())
        assertTrue(merge(deleted, LibraryDoc(playlists = listOf(edited))).playlists.isEmpty())
    }
}
