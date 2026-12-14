package dev.echo.player.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The part of the library that follows the listener between devices: favorites, playlists and
 * the times of their changes and removals. Listening stats stay on each device.
 */
data class LibraryDoc(
    val favorites: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val marks: SyncMarks = SyncMarks(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", FORMAT_VERSION)
        .put("favorites", JSONArray(favorites.map { it.toJson().put("addedAt", marks.favoriteAddedAt[it.id] ?: 0) }))
        .put("favoritesOrderUpdatedAt", marks.favoritesOrderUpdatedAt)
        .put("playlists", JSONArray(playlists.map { p ->
            JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("createdAt", p.createdAt)
                .put("nameUpdatedAt", p.nameUpdatedAt)
                .put("tracksUpdatedAt", p.tracksUpdatedAt)
                .put("tracks", JSONArray(p.tracks.map { it.toJson() }))
        }))
        .put("removedFavorites", marks.removedFavorites.timesToJson())
        .put("removedPlaylists", marks.removedPlaylists.timesToJson())

    /** Without removals older than [keepSince]: by then every device has heard of them. */
    fun pruned(keepSince: Long): LibraryDoc = copy(
        marks = marks.copy(
            removedFavorites = marks.removedFavorites.filterValues { it >= keepSince },
            removedPlaylists = marks.removedPlaylists.filterValues { it >= keepSince },
        ),
    )

    companion object {
        const val FORMAT_VERSION = 2

        /** Removals are remembered for a year: long enough for any device to come back online and learn of them. */
        const val REMOVALS_KEPT_MS = 365L * 24 * 60 * 60 * 1000

        /** Reads both this format and the one from before sync (no times: everything counts as old). */
        fun fromJson(root: JSONObject): LibraryDoc {
            val favorites = root.optJSONArray("favorites").objects()
            val playlists = root.optJSONArray("playlists").objects().map { o ->
                val createdAt = o.optLong("createdAt")
                Playlist(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    tracks = o.optJSONArray("tracks").objects().map { it.toTrack() },
                    createdAt = createdAt,
                    nameUpdatedAt = o.optLong("nameUpdatedAt", createdAt),
                    tracksUpdatedAt = o.optLong("tracksUpdatedAt", createdAt),
                )
            }
            return LibraryDoc(
                favorites = favorites.map { it.toTrack() },
                playlists = playlists,
                marks = SyncMarks(
                    favoriteAddedAt = favorites.associate { it.getString("id") to it.optLong("addedAt") },
                    favoritesOrderUpdatedAt = root.optLong("favoritesOrderUpdatedAt"),
                    removedFavorites = root.optJSONArray("removedFavorites").readTimes(),
                    removedPlaylists = root.optJSONArray("removedPlaylists").readTimes(),
                ),
            )
        }

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else List(length()) { getJSONObject(it) }

        private fun Map<String, Long>.timesToJson() =
            JSONArray(map { (id, at) -> JSONObject().put("id", id).put("at", at) })

        private fun JSONArray?.readTimes(): Map<String, Long> =
            objects().associate { it.getString("id") to it.optLong("at") }
    }
}

/**
 * Two devices' libraries made into one, so that nothing either of them did is lost.
 *
 * - A favorite is in if it was added after it was last removed, on whichever device.
 * - The favorites keep the order of the device that reordered them last; favorites it hasn't
 *   seen yet go on top, newest first.
 * - A deleted playlist stays deleted. Of a playlist edited on both, the newer name and the newer
 *   track list win, each on its own.
 *
 * [mine] wins ties. Removals older than [keepSince] are forgotten.
 */
fun merge(mine: LibraryDoc, theirs: LibraryDoc, keepSince: Long = Long.MIN_VALUE): LibraryDoc {
    // Favorites.
    val tracks = HashMap<String, Track>()
    val addedAt = HashMap<String, Long>()
    for (doc in listOf(theirs, mine)) { // mine last: its copy of a track wins a tie
        for (track in doc.favorites) {
            val at = doc.marks.favoriteAddedAt[track.id] ?: 0
            if (at >= (addedAt[track.id] ?: Long.MIN_VALUE)) {
                tracks[track.id] = track
                addedAt[track.id] = at
            }
        }
    }
    val removedAt = later(mine.marks.removedFavorites, theirs.marks.removedFavorites)
    val present = tracks.keys.filter { id -> (addedAt[id] ?: 0) >= (removedAt[id] ?: Long.MIN_VALUE) }.toHashSet()

    val orderedBy = if (theirs.marks.favoritesOrderUpdatedAt > mine.marks.favoritesOrderUpdatedAt) theirs else mine
    val kept = orderedBy.favorites.map { it.id }.filter { it in present }
    val keptSet = kept.toHashSet()
    val fresh = present.filter { it !in keptSet }.sortedByDescending { addedAt[it] }
    val favorites = (fresh + kept).map { tracks.getValue(it) }

    // Playlists.
    val removedPlaylists = later(mine.marks.removedPlaylists, theirs.marks.removedPlaylists)
    val mineById = mine.playlists.associateBy { it.id }
    val theirsById = theirs.playlists.associateBy { it.id }
    val playlists = (mine.playlists.map { it.id } + theirs.playlists.map { it.id })
        .distinct()
        .filter { it !in removedPlaylists }
        .map { id ->
            val a = mineById[id]
            val b = theirsById[id]
            when {
                a == null -> b!!
                b == null -> a
                else -> Playlist(
                    id = id,
                    name = if (b.nameUpdatedAt > a.nameUpdatedAt) b.name else a.name,
                    tracks = if (b.tracksUpdatedAt > a.tracksUpdatedAt) b.tracks else a.tracks,
                    createdAt = minOf(a.createdAt, b.createdAt),
                    nameUpdatedAt = maxOf(a.nameUpdatedAt, b.nameUpdatedAt),
                    tracksUpdatedAt = maxOf(a.tracksUpdatedAt, b.tracksUpdatedAt),
                )
            }
        }
        .sortedByDescending { it.createdAt } // newest first, as the library keeps them

    return LibraryDoc(
        favorites = favorites,
        playlists = playlists,
        marks = SyncMarks(
            favoriteAddedAt = present.associateWith { addedAt.getValue(it) },
            favoritesOrderUpdatedAt = maxOf(mine.marks.favoritesOrderUpdatedAt, theirs.marks.favoritesOrderUpdatedAt),
            removedFavorites = removedAt.filterKeys { it !in present },
            removedPlaylists = removedPlaylists,
        ),
    ).pruned(keepSince)
}

/** Both maps in one, keeping the later time of each key. */
private fun later(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
    val out = HashMap(a)
    for ((k, v) in b) if (v > (out[k] ?: Long.MIN_VALUE)) out[k] = v
    return out
}
