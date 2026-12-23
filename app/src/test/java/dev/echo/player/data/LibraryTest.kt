package dev.echo.player.data

import dev.echo.player.ui.S
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.YearMonth
import java.util.TimeZone

class LibraryTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun tempFile() = File.createTempFile("library", ".json").apply { delete() }

    /**
     * Saves come a moment after a change: waits for [file] to hold what it should, however slow the
     * machine. The file is opened only after its size has changed: Windows won't replace a file
     * that is being read, so constant peeking would make the save itself fail.
     */
    private fun awaitSaved(file: File, saved: (Library) -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        var seen = 0L
        while (true) {
            val size = file.length()
            if (size != seen && saved(Library(file))) return
            seen = size
            assertTrue("not saved by itself", System.nanoTime() < until)
            Thread.sleep(20)
        }
    }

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

        awaitSaved(file) { it.isFavorite("z") } // the last change; nothing asks for the save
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
        awaitSaved(file) { it.isFavorite("a") }
        library.toggleFavorite(track("b")) // second save: the file already exists
        awaitSaved(file) { it.isFavorite("b") }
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
        assertEquals(S.newPlaylist, library.playlists.value.last().name)
        assertEquals("Второй", library.playlists.value.first().name) // newest first
        library.renamePlaylist(first, " ")
        assertEquals(S.newPlaylist, library.playlists.value.last().name)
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

    /** A month ends at the listener's own midnight, not at Greenwich's. */
    @Test
    fun aMonthEndsAtLocalMidnight() {
        val was = TimeZone.getDefault()
        try {
            for ((zone, month) in listOf("Asia/Tokyo" to 1, "UTC" to 12, "America/New_York" to 12)) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val library = Library(tempFile(), clock = { Instant.parse("2026-12-31T20:00:00Z").toEpochMilli() })
                library.recordHeard(track("a"), 1_000)
                assertEquals(zone, month, library.months.value.single().month.monthValue)
            }
        } finally {
            TimeZone.setDefault(was)
        }
    }

    @Test
    fun aYearOfMonthsIsKept() {
        var now = 0L
        val library = Library(tempFile(), clock = { now })
        val first = YearMonth.of(2025, 1)
        for (i in 0L..19L) {
            now = first.plusMonths(i).atDay(15).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            library.recordHeard(track("a"), 1_000)
        }
        assertEquals((19L downTo 7L).map { first.plusMonths(it) }, library.months.value.map { it.month })
    }

    /** Too many songs in a month: the ones heard least go, but the time they took still counts. */
    @Test
    fun aCrowdedMonthKeepsItsFavoritesAndItsTotal() {
        val library = Library(tempFile(), clock = { 1_800_000_000_000 })
        library.recordListen(track("loved"), completed = true, skipped = false)
        for (i in 1..1000) library.recordHeard(track("t$i"), 1_000L + i)
        val month = library.months.value.single()
        assertTrue("${month.tracks.size}", month.tracks.size < 1000)
        assertEquals((1..1000).sumOf { 1_000L + it }, month.heardMs)
        assertTrue("loved" in month.tracks && "t1000" in month.tracks)
        assertFalse("t1" in month.tracks)
    }

    @Test
    fun listensAreCountedAndPassingByIsNot() {
        val file = tempFile()
        val library = Library(file, clock = { 5_000 })
        library.recordListen(track("a"), completed = false, skipped = false)
        library.recordHeard(track("a"), 0)
        assertTrue(library.stats.value.isEmpty() && library.months.value.isEmpty())
        library.recordListen(track("a"), completed = true, skipped = false)
        library.recordListen(track("a"), completed = true, skipped = false)
        library.recordListen(track("a"), completed = false, skipped = true)
        library.flush()
        assertEquals(mapOf("a" to PlayStat(track("a"), plays = 2, skips = 1, lastPlayed = 5_000)), Library(file).stats.value)
    }

    /** Whatever is in the file, the app starts, and what is done next is saved. */
    @Test
    fun aDamagedFileDoesNotStopTheApp() {
        for (text in listOf("", "{", "[]", "null", """{"favorites":[{"title":"no id"}]}""", """{"favorites":[],"stats":[{"plays":1}]}""")) {
            val file = tempFile().apply { writeText(text) }
            val library = Library(file)
            assertTrue(text, library.favorites.value.isEmpty() && library.stats.value.isEmpty())
            library.toggleFavorite(track("a"))
            library.flush()
            assertEquals(text, listOf("a"), Library(file).favorites.value.map { it.id })
        }
    }

    @Test
    fun aFailedSaveLeavesTheLibraryWorking() {
        val notAFolder = File.createTempFile("library", "")
        val library = Library(File(notAFolder, "library.json"))
        library.toggleFavorite(track("a"))
        library.flush()
        assertTrue(library.isFavorite("a"))
        notAFolder.delete()
        library.toggleFavorite(track("b")) // room again: everything is saved, not only the last change
        library.flush()
        assertEquals(listOf("b", "a"), Library(File(notAFolder, "library.json")).favorites.value.map { it.id })
    }
}
