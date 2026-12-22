package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.Locale

/** Real artists from Deezer's catalog, their songs found on YouTube. Run with: gradlew :app:testDebugUnitTest */
class ArtistsLiveTest {

    companion object {
        private val client = OkHttpClient()

        @BeforeClass
        @JvmStatic
        fun setUp() {
            YouTube.init(OkHttpDownloader(client), Locale.forLanguageTag("ru-RU"))
        }
    }

    private val artists = Artists(CoroutineScope(Dispatchers.Default), Catalog(client), { YouTube.search(it).tracks })

    private fun opens(name: String) = runBlocking {
        artists.loadArtist(name)
        val page = artists.artistPages.value.getValue(Artists.key(name))
        println("ARTIST ${page.name}: ${page.popular.map { it.song.title }}, albums ${page.albums.size}")
        assertEquals(name, page.name)
        assertTrue(page.complete)
        assertNotNull(page.picture)
        assertTrue(page.popular.size >= 5)

        val song = page.popular.first().song
        val track = artists.look(song)
        println("  $song → $track")
        assertNotNull(track)

        val album = page.albums.first { !it.single }
        artists.loadAlbum(album)
        val songs = artists.albumPages.value.getValue(album.id).songs
        println("  ${album.title} (${album.year}): ${songs.map { it.song.title }}")
        assertTrue(songs.isNotEmpty())
    }

    @Test
    fun opensAnArtist() = opens("Daft Punk")

    @Test
    fun opensARussianArtist() = opens("Кино")
}
