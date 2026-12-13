package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryTest {

    private fun track(id: String) = Track(id, "Title $id", "Artist", 200, null)

    private fun tempFile() = File.createTempFile("library", ".json").apply { delete() }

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
}
