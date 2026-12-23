package dev.echo.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import dev.echo.player.Journal
import dev.echo.player.data.Artists
import dev.echo.player.data.CatalogAlbum
import dev.echo.player.playback.DownloadEntry
import org.json.JSONObject

/** One page of the trail artist → album → another artist… [id] grows along it and never repeats. */
sealed interface Place {
    val id: Long

    data class Artist(override val id: Long, val name: String) : Place
    data class Album(override val id: Long, val album: CatalogAlbum, val artist: String) : Place
}

/** The pages opened from one another, the shown one last. "Back" walks the same way out. */
data class Trail(val places: List<Place> = emptyList()) {
    val top: Place? get() = places.lastOrNull()

    // By the clock, so a page opened right after another was closed can't take over its id
    // (and with it the scroll position) while that one is still sliding away.
    private fun nextId() = maxOf(System.currentTimeMillis(), (top?.id ?: 0) + 1)

    fun artist(name: String): Trail {
        val now = top
        if (name.isBlank() || (now is Place.Artist && Artists.key(now.name) == Artists.key(name))) return this
        return Trail(places + Place.Artist(nextId(), name.trim()))
    }

    fun album(album: CatalogAlbum, artist: String): Trail {
        val now = top
        if (now is Place.Album && now.album.id == album.id) return this
        return Trail(places + Place.Album(nextId(), album, artist))
    }

    fun back() = Trail(places.dropLast(1))

    companion object {
        /** Each page as a line of JSON: a trail saved by an older version of the app can't break a newer one. */
        val Saver: Saver<Trail, Any> = listSaver(
            save = { it.places.map(::write) },
            restore = { saved -> Trail(saved.mapNotNull(::read)) },
        )

        internal fun write(place: Place): String = when (place) {
            is Place.Artist -> JSONObject().put("id", place.id).put("artist", place.name)
            is Place.Album -> JSONObject().put("id", place.id).put("artist", place.artist)
                .put("album", place.album.id).put("title", place.album.title)
                .put("year", place.album.year).put("cover", place.album.cover).put("single", place.album.single)
        }.toString()

        internal fun read(line: String): Place? = runCatching {
            val o = JSONObject(line)
            fun text(key: String) = if (o.has(key)) o.getString(key) else null
            if (!o.has("album")) return Place.Artist(o.getLong("id"), o.getString("artist"))
            val album = CatalogAlbum(o.getLong("album"), o.getString("title"), text("year"), text("cover"), o.getBoolean("single"))
            Place.Album(o.getLong("id"), album, o.getString("artist"))
        }.getOrNull()
    }
}

/**
 * Artist and album pages over the tabs, under the floating player and tab bar. Going back finds
 * each page scrolled where it was left.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun ArtistPages(
    trail: Trail,
    onTrail: (Trail) -> Unit,
    /** Off while the full player covers the pages: "back" closes that first. */
    backEnabled: Boolean,
    player: PlayerViewModel,
    playingId: String?,
    playing: Boolean,
    favoriteIds: Set<String>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    say: (String) -> Unit,
    vm: ArtistViewModel = viewModel(),
) {
    val states = rememberSaveableStateHolder()
    val ids = trail.places.map { it.id }
    val before = remember { mutableSetOf<Long>() }
    LaunchedEffect(ids) {
        (before - ids.toSet()).forEach(states::removeState)
        before.clear()
        before += ids
    }
    // Opened from a search with the keyboard up: it would cover the page.
    val focus = LocalFocusManager.current
    LaunchedEffect(trail.top == null) { if (trail.top != null) focus.clearFocus() }

    AnimatedContent(
        targetState = trail.top,
        transitionSpec = {
            val slide = if ((targetState?.id ?: 0) > (initialState?.id ?: 0)) {
                (slideInHorizontally(Motion.smooth()) { it } + fadeIn(Motion.quick())) togetherWith
                    (slideOutHorizontally(Motion.smooth()) { -it / 4 } + fadeOut(Motion.quick()))
            } else {
                (slideInHorizontally(Motion.smooth()) { -it / 4 } + fadeIn(Motion.quick())) togetherWith
                    (slideOutHorizontally(Motion.smooth()) { it } + fadeOut(Motion.quick()))
            }
            // No growing from nothing: with no page open this is empty and takes no room.
            slide using null
        },
        label = "artist",
    ) { place ->
        if (place == null) return@AnimatedContent
        CoversScenes(SceneLayer.Artist)
        // Here, not above: added when a page opens, it comes before the handlers of the tab under it.
        // Not while sliding away, or it would swallow a second quick "back".
        BackHandler(enabled = backEnabled && place.id == trail.top?.id) {
            Journal.log("назад: закрываю ${if (trail.top is Place.Album) "альбом" else "исполнителя"}")
            onTrail(trail.back())
        }
        states.SaveableStateProvider(place.id) {
            // Opaque over the tab, yet your own picture or the theme's scene shows here too.
            Box(Modifier.fillMaxSize().background(Ink.Background)) {
                Backdrop(SceneLayer.Artist)
                val songs = SongContext(vm, player, playingId, playing, favoriteIds, downloads, actions, say)
                when (place) {
                    is Place.Artist -> ArtistScreen(
                        name = place.name,
                        songs = songs,
                        onBack = { onTrail(trail.back()) },
                        onAlbum = { album, artist -> onTrail(trail.album(album, artist)) },
                    )
                    is Place.Album -> AlbumScreen(
                        album = place.album,
                        artist = place.artist,
                        songs = songs,
                        onBack = { onTrail(trail.back()) },
                    )
                }
            }
        }
    }
}
