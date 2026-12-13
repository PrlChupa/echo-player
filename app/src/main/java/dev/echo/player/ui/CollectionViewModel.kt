package dev.echo.player.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.util.UnstableApi
import dev.echo.player.EchoApp
import dev.echo.player.data.PlayStat
import dev.echo.player.data.Playlist
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry
import kotlinx.coroutines.flow.StateFlow

/** Favorites, playlists, downloads and listening stats, for every screen that shows tracks. */
@UnstableApi
class CollectionViewModel(app: Application) : AndroidViewModel(app) {

    private val echo = app as EchoApp

    val favorites: StateFlow<List<Track>> = echo.library.favorites
    val playlists: StateFlow<List<Playlist>> = echo.library.playlists
    val downloads: StateFlow<Map<String, DownloadEntry>> = echo.downloads.entries
    val stats: StateFlow<Map<String, PlayStat>> = echo.library.stats

    fun toggleFavorite(track: Track) = echo.library.toggleFavorite(track)

    fun createPlaylist(name: String, tracks: List<Track> = emptyList()): String =
        echo.library.createPlaylist(name, tracks)

    fun renamePlaylist(id: String, name: String) = echo.library.renamePlaylist(id, name)

    fun deletePlaylist(id: String) = echo.library.deletePlaylist(id)

    fun addToPlaylist(id: String, track: Track): Boolean = echo.library.addToPlaylist(id, listOf(track)) > 0

    fun removeFromPlaylist(id: String, trackId: String) = echo.library.removeFromPlaylist(id, trackId)

    fun moveInPlaylist(id: String, from: Int, to: Int) = echo.library.moveInPlaylist(id, from, to)

    fun moveFavorite(from: Int, to: Int) = echo.library.moveFavorite(from, to)

    fun download(track: Track) {
        val existing = downloads.value[track.id]
        if (existing == null || existing.failed) echo.downloads.download(track)
    }

    fun removeDownload(id: String) = echo.downloads.remove(id)

    /** Returns how many downloads were started. */
    fun downloadAll(tracks: List<Track>): Int {
        val missing = tracks.filter { downloads.value[it.id]?.let { d -> d.failed } ?: true }
        missing.forEach(echo.downloads::download)
        return missing.size
    }
}
