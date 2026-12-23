package dev.echo.player.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.echo.player.data.CatalogAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way in and out of artist pages, and where songs found late go in the queue. */
class ArtistPagesTest {
    private val album = CatalogAlbum(11, "Звезда", "1989", null, false)

    @Test
    fun backWalksTheSameWayOut() {
        val artist = Trail().artist("Кино")
        val deep = artist.album(album, "Кино").artist("Земфира")
        assertEquals(3, deep.places.size)
        assertTrue(deep.places.zipWithNext().all { (a, b) -> a.id < b.id })
        assertEquals(artist, deep.back().back())
        assertNull(deep.back().back().back().top)
        assertNull(Trail().back().top)
    }

    @Test
    fun theSamePageIsNotOpenedTwice() {
        val artist = Trail().artist("Кино")
        assertEquals(artist, artist.artist(" кино"))
        assertEquals(artist, artist.artist(""))
        val onAlbum = artist.album(album, "Кино")
        assertEquals(onAlbum, onAlbum.album(album, "Кино"))
    }

    @Test
    fun survivesBeingSaved() {
        val trail = Trail().artist("Кино").album(album, "Кино").album(album.copy(id = 12, year = null, cover = "https://c", single = true), "Кино")
        assertEquals(trail.places, trail.places.map { Trail.read(Trail.write(it)) })
        assertNull(Trail.read("не то"))
    }

    @Test
    fun lateSongsTakeTheirPlaces() {
        val order = listOf("a", "b", "c", null, "e")
        assertEquals("после ближайшей предыдущей", 1, QueuePlace.of(order, 1, listOf("a", "c")))
        assertEquals("перед следующей, если раньше ничего нет", 0, QueuePlace.of(order, 0, listOf("c", "e")))
        assertEquals("ненайденная пропускается", 3, QueuePlace.of(order, 4, listOf("a", "b", "c")))
        assertEquals("чужие треки остаются на местах", 2, QueuePlace.of(order, 1, listOf("x", "a", "c")))
        assertNull("играет другое", QueuePlace.of(order, 1, listOf("x", "y")))
    }

    /** The saver itself, as the system uses it; a page it can't read is left out, the rest stay. */
    @Test
    fun theWholeTrailIsRestored() {
        val trail = Trail().artist("Кино").album(album, "Кино").artist("Земфира")
        val saved = with(Trail.Saver) { SaverScope { true }.save(trail) }!!
        assertEquals(trail, Trail.Saver.restore(saved))
        val lines = (saved as List<*>).toMutableList().also { it[1] = "{\"id\":5,\"album\":\"?\"}" }
        assertEquals(listOf("Кино", "Земфира"), Trail.Saver.restore(lines)!!.places.map { (it as Place.Artist).name })
    }
}
