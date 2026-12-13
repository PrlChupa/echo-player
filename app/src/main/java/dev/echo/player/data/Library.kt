package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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

data class Playlist(
    val id: String,
    val name: String,
    val tracks: List<Track> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
)

/** Favorites, playlists and listening history, kept in one JSON file in the app's private storage. */
class Library(private val file: File) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var pendingSave: Job? = null

    private val _favorites = MutableStateFlow<List<Track>>(emptyList())
    /** Newest first. */
    val favorites: StateFlow<List<Track>> = _favorites.asStateFlow()

    private val _stats = MutableStateFlow<Map<String, PlayStat>>(emptyMap())
    val stats: StateFlow<Map<String, PlayStat>> = _stats.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    /** Newest first. */
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    init {
        load()
    }

    /** Returns the new playlist's id. */
    fun createPlaylist(name: String, tracks: List<Track> = emptyList()): String {
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { dev.echo.player.ui.S.newPlaylist },
            tracks = tracks.distinctBy { it.id },
        )
        _playlists.update { listOf(playlist) + it }
        save()
        return playlist.id
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        editPlaylist(id) { it.copy(name = name.trim()) }
    }

    fun deletePlaylist(id: String) {
        _playlists.update { list -> list.filterNot { it.id == id } }
        save()
    }

    /** Adds tracks that aren't in the playlist yet; returns how many were added. */
    fun addToPlaylist(id: String, tracks: List<Track>): Int {
        var added = 0
        editPlaylist(id) { playlist ->
            val present = playlist.tracks.map { it.id }.toHashSet()
            val fresh = tracks.distinctBy { it.id }.filter { it.id !in present }
            added = fresh.size
            playlist.copy(tracks = playlist.tracks + fresh)
        }
        return added
    }

    fun removeFromPlaylist(id: String, trackId: String) =
        editPlaylist(id) { p -> p.copy(tracks = p.tracks.filterNot { it.id == trackId }) }

    fun moveInPlaylist(id: String, from: Int, to: Int) = editPlaylist(id) { p ->
        if (from !in p.tracks.indices || to !in p.tracks.indices) return@editPlaylist p
        val tracks = p.tracks.toMutableList()
        tracks.add(to, tracks.removeAt(from))
        p.copy(tracks = tracks)
    }

    private fun editPlaylist(id: String, edit: (Playlist) -> Playlist) {
        _playlists.update { list -> list.map { if (it.id == id) edit(it) else it } }
        save()
    }

    /** Moves a favorite from one place in the list to another, as dragged in the list. */
    fun moveFavorite(from: Int, to: Int) {
        _favorites.update { list ->
            if (from !in list.indices || to !in list.indices) return@update list
            list.toMutableList().apply { add(to, removeAt(from)) }
        }
        save()
    }

    fun isFavorite(id: String): Boolean = _favorites.value.any { it.id == id }

    fun toggleFavorite(track: Track) {
        _favorites.update { list ->
            if (list.any { it.id == track.id }) list.filterNot { it.id == track.id } else listOf(track) + list
        }
        save()
    }

    /** [completed]: heard to the end or most of it. [skipped]: dropped within the first seconds. */
    fun recordListen(track: Track, completed: Boolean, skipped: Boolean) {
        if (!completed && !skipped) return
        _stats.update { stats ->
            val old = stats[track.id] ?: PlayStat(track)
            val updated = old.copy(
                track = track,
                plays = old.plays + if (completed) 1 else 0,
                skips = old.skips + if (skipped) 1 else 0,
                lastPlayed = System.currentTimeMillis(),
            )
            val all = stats + (track.id to updated)
            if (all.size <= MAX_STATS) all
            else all.values.sortedByDescending { it.lastPlayed }.take(MAX_STATS).associateBy { it.track.id }
        }
        save()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            val favorites = root.optJSONArray("favorites") ?: JSONArray()
            _favorites.value = List(favorites.length()) { favorites.getJSONObject(it).toTrack() }
            val playlists = root.optJSONArray("playlists") ?: JSONArray()
            _playlists.value = List(playlists.length()) { i ->
                val o = playlists.getJSONObject(i)
                val tracks = o.optJSONArray("tracks") ?: JSONArray()
                Playlist(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    tracks = List(tracks.length()) { tracks.getJSONObject(it).toTrack() },
                    createdAt = o.optLong("createdAt"),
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
        root.put("favorites", JSONArray(_favorites.value.map { it.toJson() }))
        root.put("playlists", JSONArray(_playlists.value.map { p ->
            JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("createdAt", p.createdAt)
                .put("tracks", JSONArray(p.tracks.map { it.toJson() }))
        }))
        root.put("stats", JSONArray(_stats.value.values.map {
            JSONObject()
                .put("track", it.track.toJson())
                .put("plays", it.plays)
                .put("skips", it.skips)
                .put("lastPlayed", it.lastPlayed)
        }))
        file.absoluteFile.parentFile.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        // File.renameTo won't replace an existing file on Windows.
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val MAX_STATS = 3000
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
