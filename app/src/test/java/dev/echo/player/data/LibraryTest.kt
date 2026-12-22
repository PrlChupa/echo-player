package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun tempFile() = File.createTempFile("library", ".json").apply { delete() }

    /** Listening is kept by month, in the file too; the first month says from which day it counts. */
    @Test
    fun monthsOfListening() {
        val file = tempFile()
        fun at(day: String) = java.time.LocalDate.parse(day).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        var now = at("2026-12-22")
        val library = Library(file, clock = { now })
        library.recordHeard(track("a"), 60_000)
        library.recordHeard(track("a"), 30_000)
        library.recordListen(track("a"), completed = true, skipped = false)
        library.recordListen(track("b"), completed = false, skipped = true)
        now = at("2027-01-05")
        library.recordHeard(track("b"), 10_000)

        val (january, december) = library.months.value
        assertEquals(java.time.YearMonth.of(2026, 12), december.month)
        assertEquals(90_000L, december.heardMs)
        assertEquals(java.time.LocalDate.of(2026, 12, 22), december.since)
        assertEquals(MonthTrack(track("a"), 90_000, 1), december.tracks.getValue("a"))
        assertEquals(1, december.tracks.size)
        assertEquals(java.time.LocalDate.of(2027, 1, 1), january.since)
        library.flush()
        assertEquals(library.months.value, Library(file).months.value)
    }

    /** A file from before months were counted opens as it was, and what syncs says nothing of months. */
    @Test
    fun monthsStayOnThisDevice() {
        val file = tempFile()
        val old = Library(file).apply { toggleFavorite(track("a")); recordListen(track("a"), completed = true, skipped = false); flush() }
        file.writeText(org.json.JSONObject(file.readText()).apply { remove("months") }.toString())
        val library = Library(file)
        assertEquals(emptyList<MonthStats>(), library.months.value)
        assertEquals(old.stats.value, library.stats.value)

        val before = library.snapshot()
        library.recordHeard(track("a"), 60_000)
        assertEquals(before, library.snapshot())
        assertFalse(library.snapshot().toJson().has("months"))
    }

    @Test
    fun playlistsSurviveRestart() {
        val file = tempFile()
        val library = Library(file)
        val id = library.createPlaylist("  Ночь  ", listOf(track("a"), track("b"), track("a")))
        assertEquals(1, library.addToPlaylist(id, listOf(track("b"), track("c"))))
        library.moveInPlaylist(id, from = 2, to = 0)
        library.removeFromPlaylist(id, "b")
        library.renamePlaylist(id, "Ночь, город")
        library.toggleFavorite(track("z"))

        Thread.sleep(1200) // saves are debounced
        val reloaded = Library(file)
        val playlist = reloaded.playlists.value.single()
        assertEquals("Ночь, город", playlist.name)
        assertEquals(listOf("c", "a"), playlist.tracks.map { it.id })
        assertEquals(listOf("z"), reloaded.favorites.value.map { it.id })
    }

    @Test
    fun laterSavesReplaceTheFile() {
        val file = File(File.createTempFile("library", "").apply { delete() }, "nested/library.json")
        val library = Library(file)
        library.toggleFavorite(track("a"))
        Thread.sleep(1200)
        library.toggleFavorite(track("b")) // second save: the file already exists
        Thread.sleep(1200)
        assertEquals(listOf("b", "a"), Library(file).favorites.value.map { it.id })
    }

    @Test
    fun favoritesKeepTheOrderTheyWereDraggedInto() {
        val file = tempFile()
        val library = Library(file)
        listOf("a", "b", "c").forEach { library.toggleFavorite(track(it)) } // newest first: c, b, a
        library.moveFavorite(from = 2, to = 0)
        library.moveFavorite(from = 5, to = 0) // out of range: nothing happens
        library.flush()
        assertEquals(listOf("a", "c", "b"), Library(file).favorites.value.map { it.id })
    }

    @Test
    fun flushSavesImmediately() {
        val file = tempFile()
        Library(file).apply { toggleFavorite(track("a")) }.flush()
        assertEquals(listOf("a"), Library(file).favorites.value.map { it.id })
    }

    @Test
    fun deletingAndEmptyNames() {
        val library = Library(tempFile())
        val first = library.createPlaylist("   ")
        library.createPlaylist("Второй")
        assertEquals("Новый плейлист", library.playlists.value.last().name)
        assertEquals("Второй", library.playlists.value.first().name) // newest first
        library.renamePlaylist(first, " ")
        assertEquals("Новый плейлист", library.playlists.value.last().name)
        library.deletePlaylist(first)
        assertTrue(library.playlists.value.none { it.id == first })
    }

    /** A clock that moves on one millisecond per reading, so every change gets its own time. */
    private class Ticks(var now: Long = 1_000) : () -> Long {
        override fun invoke() = now++
    }

    @Test
    fun changesAreStampedAndRemovalsRemembered() {
        val file = tempFile()
        val clock = Ticks()
        val library = Library(file, clock)
        library.toggleFavorite(track("a"))
        library.toggleFavorite(track("b"))
        val added = library.syncMarks().favoriteAddedAt
        assertTrue(added.getValue("b") > added.getValue("a"))

        library.toggleFavorite(track("a")) // removed
        assertEquals(setOf("a"), library.syncMarks().removedFavorites.keys)
        assertFalse("a" in library.syncMarks().favoriteAddedAt)
        library.toggleFavorite(track("a")) // and back: no longer marked removed
        assertTrue(library.syncMarks().removedFavorites.isEmpty())
        assertTrue(library.syncMarks().favoriteAddedAt.getValue("a") > added.getValue("b"))

        val beforeMove = library.syncMarks().favoritesOrderUpdatedAt
        library.moveFavorite(0, 1)
        assertTrue(library.syncMarks().favoritesOrderUpdatedAt > beforeMove)

        val id = library.createPlaylist("Ночь")
        val created = library.playlists.value.single()
        library.renamePlaylist(id, "Ночь") // same name: nothing changes
        assertEquals(created, library.playlists.value.single())
        library.addToPlaylist(id, listOf(track("x")))
        val p = library.playlists.value.single()
        assertEquals(created.nameUpdatedAt, p.nameUpdatedAt)
        assertTrue(p.tracksUpdatedAt > created.tracksUpdatedAt)
        library.renamePlaylist(id, "День")
        assertTrue(library.playlists.value.single().nameUpdatedAt > p.tracksUpdatedAt)

        val gone = library.createPlaylist("Удалить")
        library.deletePlaylist(gone)
        assertEquals(listOf(id), library.playlists.value.map { it.id })
        assertEquals(setOf(gone), library.syncMarks().removedPlaylists.keys)

        library.flush()
        val reloaded = Library(file, clock)
        assertEquals(library.syncMarks(), reloaded.syncMarks())
        assertEquals(library.playlists.value, reloaded.playlists.value)
        assertEquals(library.favorites.value, reloaded.favorites.value)
    }

    @Test
    fun aClockThatWentBackStillMovesChangesForward() {
        val clock = Ticks(now = 5_000)
        val library = Library(tempFile(), clock)
        library.toggleFavorite(track("a"))
        val first = library.syncMarks().favoriteAddedAt.getValue("a")
        clock.now = 10 // the system clock was set back
        library.toggleFavorite(track("a"))
        assertTrue(library.syncMarks().removedFavorites.getValue("a") > first)
    }

    @Test
    fun aFileFromBeforeSyncStillOpens() {
        val file = tempFile()
        file.writeText(
            """{"favorites":[{"id":"a","title":"A","artist":"X","duration":1,"thumbnail":null}],
               "playlists":[{"id":"p","name":"Старый","createdAt":777,"tracks":[]}],"stats":[]}"""
        )
        val library = Library(file)
        assertEquals(listOf("a"), library.favorites.value.map { it.id })
        val p = library.playlists.value.single()
        assertEquals(777, p.nameUpdatedAt)
        assertEquals(777, p.tracksUpdatedAt)
        assertEquals(SyncMarks(favoriteAddedAt = mapOf("a" to 0L)), library.syncMarks())
    }

    @Test
    fun removalsOlderThanAYearAreForgotten() {
        val file = tempFile()
        val year = 365L * 24 * 60 * 60 * 1000
        val clock = Ticks(now = 1_000)
        Library(file, clock).apply {
            toggleFavorite(track("old")); toggleFavorite(track("old"))
            deletePlaylist(createPlaylist("x"))
            flush()
        }
        clock.now = 1_000 + year - 100
        assertEquals(1, Library(file, clock).syncMarks().removedFavorites.size)
        clock.now = 1_000 + year + 100
        val later = Library(file, clock).syncMarks()
        assertTrue(later.removedFavorites.isEmpty())
        assertTrue(later.removedPlaylists.isEmpty())
    }
}
