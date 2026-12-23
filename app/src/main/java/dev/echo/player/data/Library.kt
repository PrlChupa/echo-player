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
import dev.echo.player.data.LibraryDoc.Companion.read
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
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

/** What one track was to the listener in one month: how long it sounded, how often it was heard out. */
data class MonthTrack(val track: Track, val heardMs: Long = 0, val plays: Int = 0)

/** A month of listening, by track id. [heardMs] counts every track, the ones no longer kept too. */
data class MonthStats(
    val month: YearMonth,
    val heardMs: Long = 0,
    val tracks: Map<String, MonthTrack> = emptyMap(),
    /** The day listening was first counted in this month: the 1st, except when Echo began later. */
    val since: LocalDate = month.atDay(1),
)

/** Favorites, playlists and listening history, kept in one JSON file in the app's private storage. */
class Library(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val damaged = File(file.absoluteFile.parentFile, file.name + ".damaged")
    private var pendingSave: Job? = null

    private val _favorites = MutableStateFlow<List<Track>>(emptyList())
    /** Newest first, unless the listener reordered them. */
    val favorites: StateFlow<List<Track>> = _favorites.asStateFlow()

    private val _stats = MutableStateFlow<Map<String, PlayStat>>(emptyMap())
    val stats: StateFlow<Map<String, PlayStat>> = _stats.asStateFlow()

    private val _months = MutableStateFlow<List<MonthStats>>(emptyList())
    /** Listening month by month, the newest first; stays on this device. */
    val months: StateFlow<List<MonthStats>> = _months.asStateFlow()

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
            // Never older than what it orders, even if another device's clock runs ahead (see merge).
            val newest = marks.favoriteAddedAt.values.maxOrNull() ?: 0
            marks = marks.copy(favoritesOrderUpdatedAt = stamp(maxOf(marks.favoritesOrderUpdatedAt, newest)))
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
        if (completed) editMonth { m ->
            val old = m.tracks[track.id] ?: MonthTrack(track)
            m.copy(tracks = m.tracks + (track.id to old.copy(track = track, plays = old.plays + 1)))
        }
        save()
    }

    /** [track] sounded for [ms] more, whether it was heard out or not. */
    fun recordHeard(track: Track, ms: Long) {
        if (ms <= 0) return
        editMonth { m ->
            val old = m.tracks[track.id] ?: MonthTrack(track)
            m.copy(heardMs = m.heardMs + ms, tracks = m.tracks + (track.id to old.copy(track = track, heardMs = old.heardMs + ms)))
        }
        save()
    }

    private fun editMonth(edit: (MonthStats) -> MonthStats) = synchronized(lock) {
        val today = Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()).toLocalDate()
        val now = YearMonth.from(today)
        val all = _months.value
        val current = all.find { it.month == now }
            // The very first month is counted from today; later ones from their 1st.
            ?: MonthStats(now, since = if (all.isEmpty()) today else now.atDay(1))
        var edited = edit(current)
        if (edited.tracks.size > MAX_MONTH_TRACKS) {
            val kept = edited.tracks.values.sortedWith(compareByDescending<MonthTrack> { it.plays }.thenByDescending { it.heardMs })
            edited = edited.copy(tracks = kept.take(MAX_MONTH_TRACKS * 3 / 4).associateBy { it.track.id })
        }
        _months.value = (all.filter { it.month != now } + edited).sortedByDescending { it.month }.take(MAX_MONTHS)
    }

    /** Favorites, playlists and the times of their changes, as they are now: what a sync sends. */
    fun snapshot(): LibraryDoc = synchronized(lock) { LibraryDoc(_favorites.value, _playlists.value, marks) }

    /**
     * Replaces favorites and playlists with [doc] (a merge with another device's library), unless
     * something changed here since [basedOn] was taken: then returns false, and the merge is redone.
     */
    fun adopt(doc: LibraryDoc, basedOn: LibraryDoc): Boolean {
        synchronized(lock) {
            if (LibraryDoc(_favorites.value, _playlists.value, marks) != basedOn) return false
            if (doc == basedOn) return true
            _favorites.value = doc.favorites
            _playlists.value = doc.playlists
            marks = doc.marks
        }
        save()
        return true
    }

    private fun load() {
        if (!file.exists()) return
        runCatching { read(skipBad = false) }.onFailure {
            // Damaged: kept aside as it was, before a save puts what could be read in its place.
            runCatching { Files.copy(file.toPath(), damaged.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            runCatching { read(skipBad = true) }
        }
    }

    /** Fills in everything from the file, or nothing if it throws. */
    private fun read(skipBad: Boolean) {
        val root = JSONObject(file.readText())
        val doc = LibraryDoc.fromJson(root, skipBad).pruned(keepSince = clock() - LibraryDoc.REMOVALS_KEPT_MS)
        val stats = root.optJSONArray("stats").read(skipBad) { o ->
            PlayStat(
                track = o.getJSONObject("track").toTrack(),
                plays = o.optInt("plays"),
                skips = o.optInt("skips"),
                lastPlayed = o.optLong("lastPlayed"),
            )
        }
        val months = root.optJSONArray("months").read(skipBad) { it.toMonth(skipBad) }
        _favorites.value = doc.favorites
        _playlists.value = doc.playlists
        marks = doc.marks
        _stats.value = stats.associateBy { it.track.id }
        _months.value = months.sortedByDescending { it.month }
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
        val root: JSONObject
        synchronized(lock) {
            root = snapshot().toJson()
            root.put("stats", JSONArray(_stats.value.values.map {
                JSONObject()
                    .put("track", it.track.toJson())
                    .put("plays", it.plays)
                    .put("skips", it.skips)
                    .put("lastPlayed", it.lastPlayed)
            }))
            root.put("months", JSONArray(_months.value.map { it.toJson() }))
        }
        file.absoluteFile.parentFile.mkdirs()
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        // File.renameTo won't replace an existing file on Windows.
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val MAX_STATS = 3000
        /** A year to look back on, and the month going on. */
        const val MAX_MONTHS = 13
        const val MAX_MONTH_TRACKS = 1000
    }
}

private fun MonthStats.toJson(): JSONObject = JSONObject()
    .put("month", month.toString())
    .put("heard", heardMs)
    .put("since", since.toString())
    .put("tracks", JSONArray(tracks.values.map {
        JSONObject().put("track", it.track.toJson()).put("heard", it.heardMs).put("plays", it.plays)
    }))

private fun JSONObject.toMonth(skipBad: Boolean): MonthStats {
    val month = YearMonth.parse(getString("month"))
    return MonthStats(
        month = month,
        heardMs = optLong("heard"),
        tracks = optJSONArray("tracks").read(skipBad) { o ->
            MonthTrack(o.getJSONObject("track").toTrack(), o.optLong("heard"), o.optInt("plays"))
        }.associateBy { it.track.id },
        since = optString("since").takeIf { it.isNotEmpty() }?.let(LocalDate::parse) ?: month.atDay(1),
    )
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
