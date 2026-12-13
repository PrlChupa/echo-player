package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** How a track has gone down with the listener. */
data class PlayStat(
    val track: Track,
    val plays: Int = 0,
    val skips: Int = 0,
    val lastPlayed: Long = 0,
)

/**
 * [nameUpdatedAt] and [tracksUpdatedAt] say when the name and the track list were last changed,
 * so that two devices editing the same playlist keep the newer of each.
 */
data class Playlist(
    val id: String,
    val name: String,
    val tracks: List<Track> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val nameUpdatedAt: Long = createdAt,
    val tracksUpdatedAt: Long = createdAt,
)

/**
 * What a sync needs beyond the visible lists: when each favorite was added, when the favorites were
 * last reordered, and what was removed and when (so a removal on one device isn't undone by another).
 * All times are milliseconds since the epoch.
 */
data class SyncMarks(
    /** Track id → when it was (last) added to favorites. */
    val favoriteAddedAt: Map<String, Long> = emptyMap(),
    val favoritesOrderUpdatedAt: Long = 0,
    /** Track id → when it was removed from favorites. */
    val removedFavorites: Map<String, Long> = emptyMap(),
    /** Playlist id → when it was deleted. */
    val removedPlaylists: Map<String, Long> = emptyMap(),
)

/** Favorites, playlists and listening history, kept in one JSON file in the app's private storage. */
class Library(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var pendingSave: Job? = null

    private val _favorites = MutableStateFlow<List<Track>>(emptyList())
    /** Newest first, unless the listener reordered them. */
    val favorites: StateFlow<List<Track>> = _favorites.asStateFlow()

    private val _stats = MutableStateFlow<Map<String, PlayStat>>(emptyMap())
    val stats: StateFlow<Map<String, PlayStat>> = _stats.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    /** Newest first. Deleted playlists are not here, only in [syncMarks]. */
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    @Volatile private var marks = SyncMarks()

    /** Times of changes and removals, for syncing with other devices. */
    fun syncMarks(): SyncMarks = marks

    init {
        load()
    }

    /** A time for a change that is never earlier than the one it replaces, even if the clock went back. */
    private fun stamp(previous: Long = 0): Long = maxOf(clock(), previous + 1)

    /** Returns the new playlist's id. */
    fun createPlaylist(name: String, tracks: List<Track> = emptyList()): String {
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { dev.echo.player.ui.S.newPlaylist },
            tracks = tracks.distinctBy { it.id },
            createdAt = stamp(),
        )
        synchronized(lock) { _playlists.value = listOf(playlist) + _playlists.value }
        save()
        return playlist.id
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        editPlaylist(id) {
            if (it.name == name.trim()) it else it.copy(name = name.trim(), nameUpdatedAt = stamp(it.nameUpdatedAt))
        }
    }

    fun deletePlaylist(id: String) {
        synchronized(lock) {
            val list = _playlists.value
            if (list.none { it.id == id }) return
            _playlists.value = list.filterNot { it.id == id }
            marks = marks.copy(removedPlaylists = marks.removedPlaylists + (id to stamp()))
        }
        save()
    }

    /** Adds tracks that aren't in the playlist yet; returns how many were added. */
    fun addToPlaylist(id: String, tracks: List<Track>): Int {
        var added = 0
        editTracks(id) { current ->
            val present = current.map { it.id }.toHashSet()
            val fresh = tracks.distinctBy { it.id }.filter { it.id !in present }
            added = fresh.size
            current + fresh
        }
        return added
    }

    fun removeFromPlaylist(id: String, trackId: String) =
        editTracks(id) { tracks -> tracks.filterNot { it.id == trackId } }

    fun moveInPlaylist(id: String, from: Int, to: Int) = editTracks(id) { tracks ->
        if (from !in tracks.indices || to !in tracks.indices) tracks
        else tracks.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Changes a playlist's track list and marks when, if anything actually changed. */
    private fun editTracks(id: String, edit: (List<Track>) -> List<Track>) = editPlaylist(id) { p ->
        val tracks = edit(p.tracks)
        if (tracks.map { it.id } == p.tracks.map { it.id }) p
        else p.copy(tracks = tracks, tracksUpdatedAt = stamp(p.tracksUpdatedAt))
    }

    private fun editPlaylist(id: String, edit: (Playlist) -> Playlist) {
        var changed = false
        synchronized(lock) {
            _playlists.value = _playlists.value.map {
                if (it.id != id) it else edit(it).also { new -> changed = new != it }
            }
        }
        if (changed) save()
    }

    /** Moves a favorite from one place in the list to another, as dragged in the list. */
    fun moveFavorite(from: Int, to: Int) {
        synchronized(lock) {
            val list = _favorites.value
            if (from !in list.indices || to !in list.indices || from == to) return
            _favorites.value = list.toMutableList().apply { add(to, removeAt(from)) }
            marks = marks.copy(favoritesOrderUpdatedAt = stamp(marks.favoritesOrderUpdatedAt))
        }
        save()
    }

    fun isFavorite(id: String): Boolean = _favorites.value.any { it.id == id }

    fun toggleFavorite(track: Track) {
        synchronized(lock) {
            val list = _favorites.value
            val m = marks
            if (list.any { it.id == track.id }) {
                _favorites.value = list.filterNot { it.id == track.id }
                val at = stamp(m.favoriteAddedAt[track.id] ?: 0)
                marks = m.copy(
                    favoriteAddedAt = m.favoriteAddedAt - track.id,
                    removedFavorites = m.removedFavorites + (track.id to at),
                )
            } else {
                _favorites.value = listOf(track) + list
                val at = stamp(m.removedFavorites[track.id] ?: 0)
                marks = m.copy(
                    favoriteAddedAt = m.favoriteAddedAt + (track.id to at),
                    removedFavorites = m.removedFavorites - track.id,
                )
            }
        }
        save()
    }

    /** [completed]: heard to the end or most of it. [skipped]: dropped within the first seconds. */
    fun recordListen(track: Track, completed: Boolean, skipped: Boolean) {
        if (!completed && !skipped) return
        synchronized(lock) {
            val stats = _stats.value
            val old = stats[track.id] ?: PlayStat(track)
            val updated = old.copy(
                track = track,
                plays = old.plays + if (completed) 1 else 0,
                skips = old.skips + if (skipped) 1 else 0,
                lastPlayed = clock(),
            )
            val all = stats + (track.id to updated)
            _stats.value = if (all.size <= MAX_STATS) all
            else all.values.sortedByDescending { it.lastPlayed }.take(MAX_STATS).associateBy { it.track.id }
        }
        save()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            val favorites = root.optJSONArray("favorites") ?: JSONArray()
            val favoriteObjects = List(favorites.length()) { favorites.getJSONObject(it) }
            _favorites.value = favoriteObjects.map { it.toTrack() }
            val playlists = root.optJSONArray("playlists") ?: JSONArray()
            _playlists.value = List(playlists.length()) { i ->
                val o = playlists.getJSONObject(i)
                val tracks = o.optJSONArray("tracks") ?: JSONArray()
                val createdAt = o.optLong("createdAt")
                Playlist(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    tracks = List(tracks.length()) { tracks.getJSONObject(it).toTrack() },
                    createdAt = createdAt,
                    // Files from before sync have no change times: the playlist is as old as it is.
                    nameUpdatedAt = o.optLong("nameUpdatedAt", createdAt),
                    tracksUpdatedAt = o.optLong("tracksUpdatedAt", createdAt),
                )
            }
            val stats = root.optJSONArray("stats") ?: JSONArray()
            _stats.value = List(stats.length()) { i ->
                val o = stats.getJSONObject(i)
                PlayStat(
                    track = o.getJSONObject("track").toTrack(),
                    plays = o.optInt("plays"),
                    skips = o.optInt("skips"),
                    lastPlayed = o.optLong("lastPlayed"),
                )
            }.associateBy { it.track.id }
            // Removals are remembered for a year: long enough for any device to come back online and learn of them.
            val keepSince = clock() - TOMBSTONE_TTL_MS
            marks = SyncMarks(
                favoriteAddedAt = favoriteObjects.associate { it.getString("id") to it.optLong("addedAt") },
                favoritesOrderUpdatedAt = root.optLong("favoritesOrderUpdatedAt"),
                removedFavorites = root.optJSONArray("removedFavorites").readTimes().filterValues { it >= keepSince },
                removedPlaylists = root.optJSONArray("removedPlaylists").readTimes().filterValues { it >= keepSince },
            )
        }
    }

    private fun save() {
        synchronized(lock) {
            pendingSave?.cancel()
            pendingSave = scope.launch {
                delay(500)
                writeSafely()
            }
        }
    }

    /** Writes pending changes now, e.g. before the app quits. */
    fun flush() {
        synchronized(lock) {
            val pending = pendingSave ?: return
            pending.cancel()
            pendingSave = null
        }
        writeSafely()
    }

    /** A failed save must never take the app (and the music) down with it; the next one retries. */
    private fun writeSafely() {
        try {
            write()
        } catch (e: Exception) {
            System.err.println("Library: save failed: $e")
        }
    }

    @Synchronized
    private fun write() {
        val root = JSONObject()
        val m: SyncMarks
        synchronized(lock) {
            m = marks
            root.put("version", FORMAT_VERSION)
            root.put("favorites", JSONArray(_favorites.value.map {
                it.toJson().put("addedAt", m.favoriteAddedAt[it.id] ?: 0)
            }))
            root.put("favoritesOrderUpdatedAt", m.favoritesOrderUpdatedAt)
            root.put("playlists", JSONArray(_playlists.value.map { p ->
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("createdAt", p.createdAt)
                    .put("nameUpdatedAt", p.nameUpdatedAt)
                    .put("tracksUpdatedAt", p.tracksUpdatedAt)
                    .put("tracks", JSONArray(p.tracks.map { it.toJson() }))
            }))
            root.put("stats", JSONArray(_stats.value.values.map {
                JSONObject()
                    .put("track", it.track.toJson())
                    .put("plays", it.plays)
                    .put("skips", it.skips)
                    .put("lastPlayed", it.lastPlayed)
            }))
        }
        root.put("removedFavorites", m.removedFavorites.toJson())
        root.put("removedPlaylists", m.removedPlaylists.toJson())
        file.absoluteFile.parentFile.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        // File.renameTo won't replace an existing file on Windows.
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val MAX_STATS = 3000
        const val FORMAT_VERSION = 2
        const val TOMBSTONE_TTL_MS = 365L * 24 * 60 * 60 * 1000

        fun Map<String, Long>.toJson() = JSONArray(map { (id, at) -> JSONObject().put("id", id).put("at", at) })

        fun JSONArray?.readTimes(): Map<String, Long> {
            if (this == null) return emptyMap()
            return List(length()) { getJSONObject(it) }.associate { it.getString("id") to it.optLong("at") }
        }
    }
}

fun Track.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("artist", artist)
    .put("duration", durationSec)
    .put("thumbnail", thumbnail ?: JSONObject.NULL)

fun JSONObject.toTrack(): Track = Track(
    id = getString("id"),
    title = optString("title"),
    artist = optString("artist"),
    durationSec = optLong("duration"),
    thumbnail = if (isNull("thumbnail")) null else optString("thumbnail"),
)
