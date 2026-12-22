package dev.echo.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import coil3.compose.AsyncImage
import dev.echo.player.data.AlbumPage
import dev.echo.player.data.ArtistPage
import dev.echo.player.data.Artists
import dev.echo.player.data.CatalogAlbum
import dev.echo.player.data.CatalogSong
import dev.echo.player.data.PageTrouble
import dev.echo.player.data.SourceTrack
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry
import kotlinx.coroutines.delay

/** What a list of the catalog's songs needs to show and play them. */
@UnstableApi
data class SongContext(
    val vm: ArtistViewModel,
    val player: PlayerViewModel,
    val playingId: String?,
    val playing: Boolean,
    val favoriteIds: Set<String>,
    val downloads: Map<String, DownloadEntry>,
    val actions: TrackActions,
    val say: (String) -> Unit,
)

/** An artist: their photo melting into the page, the songs most listened to, albums and singles. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun ArtistScreen(name: String, songs: SongContext, onBack: () -> Unit, onAlbum: (CatalogAlbum, artist: String) -> Unit) {
    val vm = songs.vm
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(name, attempt) { vm.loadArtist(name) }
    val pages by vm.artistPages.collectAsStateWithLifecycle()
    val matches by vm.matches.collectAsStateWithLifecycle()
    val wanted by vm.wanted.collectAsStateWithLifecycle()
    val page = pages[Artists.key(name)] ?: ArtistPage(name)
    val (singles, albums) = remember(page.albums) { page.albums.partition { it.single } }
    // A popular song YouTube doesn't have is left out, like on the desktop.
    val popular = remember(page.popular, matches) { page.popular.filterNot { isMissing(it.song, matches) } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomInset.current + 16.dp)) {
        item(key = "header") {
            ArtistHeader(page, playable = popular.isNotEmpty(), onBack = onBack) { shuffle ->
                vm.play(popular.map { it.song }, start = null, shuffle = shuffle, player = songs.player, say = songs.say)
            }
        }
        if (popular.isNotEmpty()) {
            item(key = "popular") { SectionTitle(S.artistPopular) }
            songRows(popular, matches, wanted, songs)
        }
        if (page.searching) item(key = "searching") { Searching() }
        page.trouble?.let { item(key = "trouble") { Trouble(it, S.artistNotFound) { attempt++ } } }
        if (albums.isNotEmpty()) item(key = "albums") { AlbumShelf(S.artistAlbums, albums) { onAlbum(it, page.name) } }
        if (singles.isNotEmpty()) item(key = "singles") { AlbumShelf(S.artistSingles, singles) { onAlbum(it, page.name) } }
    }
}

/** An album: its cover, play and shuffle, and its songs, listed at once and found as they are needed. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun AlbumScreen(album: CatalogAlbum, artist: String, songs: SongContext, onBack: () -> Unit) {
    val vm = songs.vm
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(album.id, attempt) { vm.loadAlbum(album) }
    val pages by vm.albumPages.collectAsStateWithLifecycle()
    val matches by vm.matches.collectAsStateWithLifecycle()
    val wanted by vm.wanted.collectAsStateWithLifecycle()
    val page = pages[album.id] ?: AlbumPage()
    val list = remember(page.songs) { page.songs.map { it.copy(cover = it.cover ?: album.cover) } }
    val play = { shuffle: Boolean ->
        vm.play(list.map { it.song }, start = null, shuffle = shuffle, player = songs.player, say = songs.say)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomInset.current + 16.dp)) {
        item(key = "header") {
            Column(Modifier.fillMaxWidth().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                BackLink(onBack, Modifier.align(Alignment.Start))
                Artwork(album.cover, 216.dp, corner = 16.dp)
                Spacer(Modifier.height(16.dp))
                Text(
                    album.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = Ink.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(artist, album.year, list.size.takeIf { it > 0 }?.let(::tracksCount)).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
                Spacer(Modifier.height(16.dp))
                PlayButtons(enabled = list.isNotEmpty(), onPlay = play)
                Spacer(Modifier.height(16.dp))
            }
        }
        songRows(list, matches, wanted, songs)
        if (page.searching) item(key = "searching") { Searching() }
        page.trouble?.let { item(key = "trouble") { Trouble(it, S.nothingFound) { attempt++ } } }
    }
}

private fun isMissing(song: SourceTrack, matches: Map<SourceTrack, Track?>) = song in matches && matches[song] == null

@androidx.annotation.OptIn(UnstableApi::class)
private fun LazyListScope.songRows(
    list: List<CatalogSong>,
    matches: Map<SourceTrack, Track?>,
    wanted: SourceTrack?,
    songs: SongContext,
) = items(list.size, key = { i -> list[i].song.run { "song|$title|$artists|$durationSec" } }) { i ->
    val song = list[i].song
    SongRow(list[i], matches[song], isMissing(song, matches), wanted == song, songs, Modifier.animateItem()) {
        songs.vm.play(list.map { it.song }, start = i, shuffle = false, player = songs.player, say = songs.say)
    }
}

/** The catalog's song as the app's own track row, whether or not it's found on YouTube yet. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun SongRow(
    item: CatalogSong,
    found: Track?,
    missing: Boolean,
    wanted: Boolean,
    songs: SongContext,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val song = item.song
    val vm = songs.vm
    if (found == null && !missing) LaunchedEffect(song) {
        // Rows flung past aren't worth a search each.
        delay(LOOK_AFTER_MS)
        vm.lookAhead(song)
    }
    // The menu works before the song is found too: what was picked is done as soon as it is.
    val actions = remember(songs.actions, song, found != null) {
        if (found != null) songs.actions else songs.actions.afterFinding { then -> vm.find(song, songs.say, then) }
    }
    TrackRow(
        track = found ?: Track("", song.title, song.artists.joinToString(", "), song.durationSec, item.cover),
        // Tapped and still being looked for, it is marked like the playing one, its bars at rest.
        current = wanted || (found != null && found.id == songs.playingId),
        playing = songs.playing && !wanted,
        favorite = found != null && found.id in songs.favoriteIds,
        download = found?.let { songs.downloads[it.id] },
        actions = actions,
        modifier = if (missing) modifier.alpha(0.4f) else modifier,
        onClick = onClick,
    )
}

private fun TrackActions.afterFinding(find: (then: (Track) -> Unit) -> Unit) = TrackActions(
    playNext = { find(playNext) },
    addToQueue = { find(addToQueue) },
    toggleFavorite = { find(toggleFavorite) },
    addToPlaylist = { find(addToPlaylist) },
    download = { find(download) },
    removeDownload = { find(removeDownload) },
    startWave = { find(startWave) },
    goToArtist = goToArtist,
)

@Composable
private fun BackLink(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .tappable(onClick = onBack)
            .heightIn(min = 44.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Back, null, tint = Ink.Text)
        Text(S.back, style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
    }
}

@Composable
private fun PlayButtons(enabled: Boolean, onPlay: (shuffle: Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CapsuleButton(S.listen, AppIcons.Play, primary = true, enabled = enabled) { onPlay(false) }
        CapsuleButton(S.shuffle, AppIcons.Shuffle, primary = false, enabled = enabled) { onPlay(true) }
    }
}

/** The photo fades into the page towards the bottom, so the name sits on calm ground whatever the picture. */
@Composable
private fun ArtistHeader(page: ArtistPage, playable: Boolean, onBack: () -> Unit, onPlay: (shuffle: Boolean) -> Unit) {
    val screen = LocalConfiguration.current
    val photoHeight = minOf(screen.screenWidthDp * 1f, screen.screenHeightDp * 0.55f).coerceAtLeast(220f).dp
    // The photo's room is kept while it may still come, so the page doesn't jump when it does.
    val roomy = page.picture != null || page.searching
    Box(Modifier.fillMaxWidth().heightIn(min = if (roomy) photoHeight else 0.dp)) {
        if (page.picture != null) {
            AsyncImage(
                model = page.picture.replace("/1000x1000-", "/720x720-"),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                colorFilter = Grayscale,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(photoHeight)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.verticalGradient(0.35f to Color.Black, 1f to Color.Transparent),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            )
        }
        BackLink(onBack, Modifier.statusBarsPadding())
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .statusBarsPadding()
                // Clear of the back link even with large letters.
                .padding(start = ScreenPadding, end = ScreenPadding, top = 60.dp),
        ) {
            Text(
                page.name,
                style = MaterialTheme.typography.displaySmall,
                color = Ink.Text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            PlayButtons(playable, onPlay)
        }
    }
}

@Composable
private fun AlbumShelf(title: String, albums: List<CatalogAlbum>, onAlbum: (CatalogAlbum) -> Unit) {
    Column {
        SectionTitle(title)
        LazyRow(
            contentPadding = PaddingValues(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(albums, key = { it.id }) { album ->
                Column(Modifier.width(136.dp).tappable { onAlbum(album) }) {
                    Artwork(album.cover, 136.dp, corner = 12.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(album.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(album.year.orEmpty(), style = MaterialTheme.typography.bodySmall.merge(Figures), color = Ink.TextSecondary, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Searching() {
    Row(
        Modifier.padding(horizontal = ScreenPadding, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.TextSecondary)
        Spacer(Modifier.width(12.dp))
        Text(S.artistSearching, style = MaterialTheme.typography.bodyMedium, color = Ink.TextSecondary)
    }
}

@Composable
private fun Trouble(trouble: PageTrouble, notFound: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            if (trouble == PageTrouble.Offline) S.noConnection else notFound,
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.TextSecondary,
            textAlign = TextAlign.Center,
        )
        Text(
            S.retry,
            style = MaterialTheme.typography.titleSmall,
            color = Ink.Text,
            modifier = Modifier.padding(top = 8.dp).tappable(onClick = onRetry).padding(12.dp),
        )
    }
}

/** How long a row stays on screen before its song is looked for. */
private const val LOOK_AFTER_MS = 250L
