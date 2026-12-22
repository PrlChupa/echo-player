package dev.echo.player.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import dev.echo.player.EchoApp
import dev.echo.player.data.AlbumPage
import dev.echo.player.data.ArtistPage
import dev.echo.player.data.CatalogAlbum
import dev.echo.player.data.SourceTrack
import dev.echo.player.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Artist and album pages, and playing their lists while the songs are still being found. */
@UnstableApi
class ArtistViewModel(app: Application) : AndroidViewModel(app) {

    private val artists = (app as EchoApp).artists

    val artistPages: StateFlow<Map<String, ArtistPage>> = artists.artistPages
    val albumPages: StateFlow<Map<Long, AlbumPage>> = artists.albumPages
    val matches: StateFlow<Map<SourceTrack, Track?>> = artists.matches

    private val _wanted = MutableStateFlow<SourceTrack?>(null)
    /** The song asked to play that is still being looked for. */
    val wanted: StateFlow<SourceTrack?> = _wanted.asStateFlow()

    private var playing: Job? = null

    // These run in the page's own scope: leaving it cancels them.
    suspend fun loadArtist(name: String) = artists.loadArtist(name)
    suspend fun loadAlbum(album: CatalogAlbum) = artists.loadAlbum(album)

    /** Finds a song that is on screen, so a tap on it plays at once. One that fails is found on the tap. */
    suspend fun lookAhead(song: SourceTrack) {
        try {
            artists.look(song)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Does [then] with what [song] is on YouTube, once that is known. */
    fun find(song: SourceTrack, say: (String) -> Unit, then: (Track) -> Unit) {
        viewModelScope.launch {
            try {
                artists.look(song, urgent = true)?.let(then) ?: say(S.nothingFound)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                say(S.noYoutube)
            }
        }
    }

    /**
     * Plays [songs] from [start] (from the first one there is, or any one when shuffled, if null).
     * The music starts as soon as that song is found; the others take their places in the queue
     * as they are found, until something else is put on.
     */
    fun play(songs: List<SourceTrack>, start: Int?, shuffle: Boolean, player: PlayerViewModel, say: (String) -> Unit) {
        playing?.cancel()
        playing = viewModelScope.launch {
            val feed = this
            val before = player.queueNumber
            val first = try {
                firstFound(songs, start, shuffle, say)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                say(S.noYoutube)
                return@launch
            }
            // Something else was put on while this was being looked for: it stays.
            if (player.queueNumber != before) return@launch
            if (first == null) {
                say(S.nothingFound)
                return@launch
            }
            val ready = artists.matches.value.let { m -> songs.mapNotNull { m[it] } }.distinctBy { it.id }
            player.playAll(ready, ready.indexOfFirst { it.id == first.second.id }.coerceAtLeast(0), shuffle)

            val number = player.queueNumber
            val lanes = Semaphore(FEED_PARALLEL)
            // What comes after the playing song is needed first, what is before it last.
            val rest = (first.first + 1 until songs.size) + (0 until first.first)
            rest.filter { songs[it] !in artists.matches.value }.forEach { i ->
                launch {
                    val track = lanes.withPermit {
                        try {
                            artists.look(songs[i], urgent = true)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    } ?: return@launch
                    val order = artists.matches.value.let { m -> songs.map { m[it]?.id } }
                    if (!player.insertFound(track, order, i, number)) feed.cancel()
                }
            }
        }
    }

    private suspend fun firstFound(songs: List<SourceTrack>, start: Int?, shuffle: Boolean, say: (String) -> Unit): Pair<Int, Track>? {
        val known = artists.matches.value
        val tries = when {
            start != null -> listOf(start)
            shuffle -> songs.indices.shuffled().sortedByDescending { known[songs[it]] != null }
            else -> songs.indices.toList()
        }
        var told = false
        for (i in tries) {
            val song = songs[i]
            if (song !in known && !told) {
                told = true
                say(S.artistSearching)
            }
            _wanted.value = song
            try {
                artists.look(song, urgent = true)?.let { return i to it }
            } finally {
                _wanted.compareAndSet(song, null)
            }
        }
        return null
    }

    private companion object {
        /** Searches at once for the rest of a list that already plays: there is no hurry. */
        const val FEED_PARALLEL = 3
    }
}

/** Where a song found late goes in the queue: pure, so it can be checked without a player. */
internal object QueuePlace {
    /**
     * The place in [queued] for the song at [index] of a list whose songs are [order] (ids, null
     * for those not found yet): right after the closest one before it, else right before the
     * closest one after it. Null when none of the list is queued any more.
     */
    fun of(order: List<String?>, index: Int, queued: List<String>): Int? {
        for (i in index - 1 downTo 0) {
            val at = order[i]?.let(queued::lastIndexOf) ?: -1
            if (at >= 0) return at + 1
        }
        for (i in index + 1 until order.size) {
            val at = order[i]?.let(queued::indexOf) ?: -1
            if (at >= 0) return at
        }
        return null
    }
}
