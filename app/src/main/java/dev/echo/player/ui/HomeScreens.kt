package dev.echo.player.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlin.math.asin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.echo.player.data.PlayStat
import dev.echo.player.data.Playlist
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry

// ---------------------------------------------------------------- Listen (home)

/**
 * Echo's own mark set going: a dot in the middle sending arcs of sound out to both sides. Each
 * arc grows, flattens as it travels and fades at the edge while the next one leaves the dot, so
 * the picture loops without a seam. Slow at rest, quicker and brighter while the wave plays.
 */
@Composable
private fun WaveLines(playing: Boolean, modifier: Modifier = Modifier) {
    // Position in the loop, 0 until 1; one arc leaves the dot every 1/ARCS of it.
    var cycle by remember { mutableFloatStateOf(0f) }
    val energy by animateFloatAsState(if (playing) 1f else 0f, Motion.smooth(), label = "energy")
    val currentEnergy by rememberUpdatedState(energy)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val perSecond = IDLE_LOOPS + (PLAYING_LOOPS - IDLE_LOOPS) * currentEnergy
                    cycle = (cycle + (now - last) / 1_000_000_000f * perSecond) % 1f
                }
                last = now
            }
            // About 30 frames a second: arcs this slow look the same at 60 or 120 Hz,
            // and the phone isn't asked to redraw in between (saves battery).
            delay(FRAME_GAP_MS)
        }
    }
    Canvas(modifier) {
        val center = Offset(size.width / 2, size.height / 2)
        val reach = size.width / 2
        // Arcs never grow taller than this, so far out they flatten into gentle curves.
        val maxHalfHeight = size.height * 0.42f
        val dot = 6.dp.toPx()
        val thick = 3.dp.toPx()
        val thin = 1.dp.toPx()
        val brightness = 0.75f + 0.25f * energy
        for (k in 0 until ARCS) {
            val p = (cycle + k / ARCS.toFloat()) % 1f // 0 at the dot, 1 at the edge
            val r = dot * 2.2f + (reach - dot * 2.2f) * p
            // Eases in as it leaves the dot, fades out towards the edge.
            val alpha = brightness * (p / 0.08f).coerceAtMost(1f) * (1f - p) * (1f - p)
            if (alpha <= 0.01f) continue
            val half = Math.toDegrees(asin((maxHalfHeight / r).coerceAtMost(1f)).toDouble()).toFloat()
                .coerceAtMost(MAX_HALF_SWEEP)
            val stroke = Stroke(width = thick + (thin - thick) * p, cap = StrokeCap.Round)
            val topLeft = Offset(center.x - r, center.y - r)
            val arcSize = Size(r * 2, r * 2)
            val color = Color.White.copy(alpha = alpha)
            drawArc(color, -half, half * 2, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
            drawArc(color, 180f - half, half * 2, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        }
        // The dot swells a little each time an arc leaves it.
        val sinceEmit = (cycle * ARCS) % 1f
        val pulse = 1f + (0.12f + 0.12f * energy) * (1f - sinceEmit).let { it * it * it }
        drawCircle(Color.White, radius = dot * pulse, center = center)
    }
}

private const val ARCS = 7
private const val MAX_HALF_SWEEP = 52f
private const val IDLE_LOOPS = 0.07f // a full loop in ~14 s at rest
private const val PLAYING_LOOPS = 0.14f
private const val FRAME_GAP_MS = 25L // plus the wait for the next screen refresh, ~1/30 s

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListenScreen(
    player: PlayerUiState,
    favorites: List<Track>,
    stats: Map<String, PlayStat>,
    onStartWave: () -> Unit,
    onTogglePlay: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onOpenJournal: () -> Unit,
) {
    val topArtists = remember(favorites, stats) { topArtists(favorites, stats) }
    val recent = remember(stats) {
        stats.values.sortedByDescending { it.lastPlayed }.filter { it.plays > 0 }.take(12).map { it.track }
    }
    val wavePlaying = player.waveActive && player.isPlaying

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomInset.current),
    ) {
        LargeTitle("Слушать")

        Column(
            Modifier
                .padding(horizontal = ScreenPadding)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Ink.Raised)
                .border(0.75.dp, Ink.Hairline, RoundedCornerShape(24.dp)),
        ) {
            WaveLines(
                playing = wavePlaying,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(168.dp)
                    .padding(horizontal = 4.dp),
            )
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                Text("Моя волна", style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Похожее на то, что ты дослушиваешь. Пропущенное сразу больше не попадётся",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.TextSecondary,
                )
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = when {
                        player.waveLoading -> "Подбираю"
                        wavePlaying -> "Пауза"
                        player.waveActive -> "Продолжить"
                        else -> "Слушать"
                    }
                    CapsuleButton(
                        text = label,
                        icon = if (wavePlaying) AppIcons.Pause else AppIcons.Play,
                        primary = true,
                        enabled = !player.waveLoading,
                        onClick = { if (player.waveActive) onTogglePlay() else onStartWave() },
                    )
                    if (player.waveLoading) {
                        Spacer(Modifier.width(16.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.TextSecondary)
                    } else if (player.waveActive) {
                        Spacer(Modifier.width(8.dp))
                        CapsuleButton("Заново", null, primary = false, onClick = onStartWave)
                    }
                }
            }
        }

        if (recent.isNotEmpty()) {
            SectionTitle("Недавно")
            LazyRow(
                contentPadding = PaddingValues(horizontal = ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(recent, key = { _, t -> t.id }) { i, track ->
                    Column(
                        Modifier
                            .width(136.dp)
                            .tappable { onPlay(recent, i) },
                    ) {
                        Artwork(track.thumbnail, 136.dp, corner = 12.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(track.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (topArtists.isNotEmpty()) {
            SectionTitle("Твои исполнители")
            FlowRow(
                Modifier.padding(horizontal = ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                topArtists.forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink.Text,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Ink.Surface)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        // Quiet footer: which version this is, and the diary for reporting a problem.
        val context = androidx.compose.ui.platform.LocalContext.current
        val version = remember {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        }
        Text(
            "Echo ${version.orEmpty()}  ·  Журнал",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.TextMuted,
            modifier = Modifier
                .padding(start = ScreenPadding, top = 32.dp)
                .tappable(onClick = onOpenJournal)
                .padding(vertical = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = Ink.Text,
        modifier = Modifier.padding(start = ScreenPadding, top = 32.dp, bottom = 12.dp),
    )
}

private fun topArtists(favorites: List<Track>, stats: Map<String, PlayStat>): List<String> {
    val score = HashMap<String, Int>()
    favorites.forEach { score.merge(it.artist, 3, Int::plus) }
    stats.values.forEach { score.merge(it.track.artist, it.plays - it.skips, Int::plus) }
    return score.filter { it.key.isNotBlank() && it.value > 0 }
        .entries.sortedByDescending { it.value }
        .take(10)
        .map { it.key }
}

// ---------------------------------------------------------------- Mine

/** iOS-style segmented control: the thumb slides with a spring. */
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Ink.Surface)
            .padding(2.dp),
    ) {
        val width = maxWidth / options.size
        val thumbX by animateDpAsState(width * selected, Motion.sheet(), label = "segment")
        Box(
            Modifier
                .offset(x = thumbX)
                .width(width)
                .fillMaxSize()
                .clip(RoundedCornerShape(8.dp))
                .background(Ink.SurfaceHighest),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .tappable(pressed = 0.97f) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (i == selected) Ink.Text else Ink.TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Up to four covers in a 2×2 grid, one cover alone, or a quiet glyph when empty. */
@Composable
fun PlaylistCover(playlist: Playlist, size: Dp, modifier: Modifier = Modifier) {
    val covers = playlist.tracks.mapNotNull { it.thumbnail }.distinct()
    val shape = RoundedCornerShape(if (size > 120.dp) 16.dp else 12.dp)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Ink.Surface)
            .border(0.75.dp, Ink.Hairline, shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            covers.size >= 4 -> Column {
                for (row in 0..1) Row {
                    for (col in 0..1) Artwork(covers[row * 2 + col], size / 2, corner = 0.dp)
                }
            }
            covers.isNotEmpty() -> Artwork(covers.first(), size, corner = 0.dp)
            else -> Icon(AppIcons.Note, null, Modifier.size(size / 3), tint = Ink.TextMuted)
        }
    }
}

@Composable
fun CollectionScreen(
    player: PlayerUiState,
    favorites: List<Track>,
    playlists: List<Playlist>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    playlistActions: PlaylistActions,
    onPlay: (List<Track>, Int, Boolean) -> Unit,
    onDownloadAll: (List<Track>) -> Unit,
) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val open = playlists.firstOrNull { it.id == openId }

    AnimatedContent(
        targetState = open?.id,
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(Motion.smooth()) { it } + fadeIn(Motion.quick())) togetherWith
                    (slideOutHorizontally(Motion.smooth()) { -it / 4 } + fadeOut(Motion.quick()))
            } else {
                (slideInHorizontally(Motion.smooth()) { -it / 4 } + fadeIn(Motion.quick())) togetherWith
                    (slideOutHorizontally(Motion.smooth()) { it } + fadeOut(Motion.quick()))
            }
        },
        label = "mine",
    ) { id ->
        val playlist = playlists.firstOrNull { it.id == id }
        if (playlist != null) {
            androidx.activity.compose.BackHandler {
                dev.echo.player.Journal.log("назад: закрываю плейлист")
                openId = null
            }
            PlaylistScreen(
                playlist = playlist,
                player = player,
                favorites = favorites,
                downloads = downloads,
                actions = actions,
                playlistActions = playlistActions,
                onBack = { openId = null },
                onPlay = onPlay,
                onDownloadAll = onDownloadAll,
            )
        } else {
            MineOverview(
                player = player,
                favorites = favorites,
                playlists = playlists,
                downloads = downloads,
                actions = actions,
                onCreatePlaylist = playlistActions.create,
                onOpen = { openId = it },
                onPlay = onPlay,
                onDownloadAll = onDownloadAll,
            )
        }
    }
}

@Composable
private fun MineOverview(
    player: PlayerUiState,
    favorites: List<Track>,
    playlists: List<Playlist>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    onCreatePlaylist: () -> Unit,
    onOpen: (String) -> Unit,
    onPlay: (List<Track>, Int, Boolean) -> Unit,
    onDownloadAll: (List<Track>) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val favoriteIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val downloaded = remember(downloads) { downloads.values.map { it.track } }

    Column(Modifier.fillMaxSize()) {
        LargeTitle("Моё")
        Segmented(
            options = listOf("Плейлисты", "Избранное", "Скачанное"),
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp),
        )
        AnimatedContent(
            targetState = tab,
            transitionSpec = { fadeIn(Motion.quick()) togetherWith fadeOut(Motion.quick()) },
            label = "mineTab",
        ) { t ->
            when (t) {
                0 -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 12.dp, bottom = LocalBottomInset.current + 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "new") {
                        Column(Modifier.tappable(onClick = onCreatePlaylist)) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(0.75.dp, Ink.SurfaceHighest, RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) { Icon(AppIcons.Add, null, Modifier.size(32.dp), tint = Ink.TextSecondary) }
                            Spacer(Modifier.height(8.dp))
                            Text("Новый плейлист", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text)
                            Text(" ", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    items(playlists, key = { it.id }) { playlist ->
                        Column(
                            Modifier
                                .animateItem()
                                .tappable { onOpen(playlist.id) },
                        ) {
                            BoxWithConstraints { PlaylistCover(playlist, maxWidth) }
                            Spacer(Modifier.height(8.dp))
                            Text(playlist.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tracksCount(playlist.tracks.size), style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                        }
                    }
                    if (playlists.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            Text(
                                "Собирай треки в плейлисты: «⋯» у трека → «В плейлист»",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.TextMuted,
                            )
                        }
                    }
                }

                else -> {
                    val tracks = if (t == 1) favorites else downloaded
                    val playable = if (t == 1) favorites else downloads.values.filter { it.completed }.map { it.track }
                    if (tracks.isEmpty()) {
                        EmptyNote(
                            if (t == 1) "Нажми на сердце в плеере, и трек появится здесь"
                            else "Скачанное играет без интернета. Скачать можно из меню трека или в плеере",
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = LocalBottomInset.current + 16.dp),
                        ) {
                            item(key = "actions") {
                                Row(
                                    Modifier.padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp, bottom = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CapsuleButton("Слушать", AppIcons.Play, primary = true, enabled = playable.isNotEmpty()) { onPlay(playable, 0, false) }
                                    CapsuleButton("Перемешать", AppIcons.Shuffle, primary = false, enabled = playable.isNotEmpty()) { onPlay(playable, 0, true) }
                                    if (t == 1 && favorites.any { downloads[it.id]?.completed != true }) {
                                        Box(
                                            Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(Ink.SurfaceHigh)
                                                .tappable { onDownloadAll(favorites) },
                                            contentAlignment = Alignment.Center,
                                        ) { Icon(AppIcons.Download, "Скачать всё", Modifier.size(18.dp), tint = Ink.Text) }
                                    }
                                }
                            }
                            itemsIndexed(tracks, key = { _, tr -> tr.id }) { _, track ->
                                TrackRow(
                                    track = track,
                                    current = track.id == player.current?.mediaId,
                                    playing = player.isPlaying,
                                    favorite = track.id in favoriteIds,
                                    download = downloads[track.id],
                                    actions = actions,
                                    modifier = Modifier.animateItem(),
                                    onClick = {
                                        val index = playable.indexOfFirst { it.id == track.id }
                                        if (index >= 0) onPlay(playable, index, false) else onPlay(listOf(track), 0, false)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What can be done with playlists. */
class PlaylistActions(
    val create: () -> Unit,
    val rename: (Playlist) -> Unit,
    val delete: (Playlist) -> Unit,
    val removeTrack: (Playlist, Track) -> Unit,
)

@Composable
private fun PlaylistScreen(
    playlist: Playlist,
    player: PlayerUiState,
    favorites: List<Track>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    playlistActions: PlaylistActions,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int, Boolean) -> Unit,
    onDownloadAll: (List<Track>) -> Unit,
) {
    val favoriteIds = remember(favorites) { favorites.map { it.id }.toSet() }
    var menu by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = LocalBottomInset.current + 16.dp),
    ) {
        item(key = "header") {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .tappable(onClick = onBack)
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Back, null, tint = Ink.Text)
                        Text("Моё", style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                    }
                    Spacer(Modifier.weight(1f))
                    Box {
                        Box(Modifier.size(44.dp).tappable { menu = true }, contentAlignment = Alignment.Center) {
                            Icon(AppIcons.MoreHorizontal, "Действия с плейлистом", tint = Ink.Text)
                        }
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                            shape = RoundedCornerShape(14.dp),
                            containerColor = Ink.SurfaceHigh,
                        ) {
                            DropdownMenuItem(text = { Text("Переименовать", color = Ink.Text) }, onClick = { menu = false; playlistActions.rename(playlist) })
                            DropdownMenuItem(text = { Text("Скачать всё", color = Ink.Text) }, onClick = { menu = false; onDownloadAll(playlist.tracks) })
                            DropdownMenuItem(text = { Text("Удалить плейлист", color = Ink.Error) }, onClick = { menu = false; playlistActions.delete(playlist) })
                        }
                    }
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PlaylistCover(playlist, 216.dp)
                    Spacer(Modifier.height(16.dp))
                    Text(playlist.name, style = MaterialTheme.typography.headlineSmall, color = Ink.Text, modifier = Modifier.padding(horizontal = 32.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (playlist.tracks.isEmpty()) "Пока пусто"
                        else "${tracksCount(playlist.tracks.size)} · ${formatTotal(playlist.tracks.sumOf { it.durationSec })}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink.TextSecondary,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapsuleButton("Слушать", AppIcons.Play, primary = true, enabled = playlist.tracks.isNotEmpty()) { onPlay(playlist.tracks, 0, false) }
                        CapsuleButton("Перемешать", AppIcons.Shuffle, primary = false, enabled = playlist.tracks.isNotEmpty()) { onPlay(playlist.tracks, 0, true) }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        if (playlist.tracks.isEmpty()) {
            item(key = "empty") {
                Text(
                    "Добавляй треки из поиска или плеера: «⋯» → «В плейлист»",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.TextMuted,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 24.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        itemsIndexed(playlist.tracks, key = { _, t -> t.id }) { i, track ->
            TrackRow(
                track = track,
                current = track.id == player.current?.mediaId,
                playing = player.isPlaying,
                favorite = track.id in favoriteIds,
                download = downloads[track.id],
                actions = actions,
                modifier = Modifier.animateItem(),
                extraMenu = { close ->
                    DropdownMenuItem(
                        text = { Text("Убрать из плейлиста", color = Ink.Error) },
                        leadingIcon = { Icon(AppIcons.Close, null, Modifier.size(18.dp), tint = Ink.Error) },
                        onClick = { close(); playlistActions.removeTrack(playlist, track) },
                    )
                },
                onClick = { onPlay(playlist.tracks, i, false) },
            )
        }
    }
}

// ---------------------------------------------------------------- Sheets and dialogs

/** Picks a playlist for [track], or starts a new one with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPicker(
    track: Track,
    playlists: List<Playlist>,
    onPick: (Playlist) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Ink.Surface,
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                "В плейлист",
                style = MaterialTheme.typography.titleLarge,
                color = Ink.Text,
                modifier = Modifier.padding(horizontal = ScreenPadding),
            )
            Text(
                track.title,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = ScreenPadding),
            )
            Spacer(Modifier.height(12.dp))
            PickerRow(onClick = onCreate) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).border(0.75.dp, Ink.SurfaceHighest, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) { Icon(AppIcons.Add, null, tint = Ink.Text) }
                Text("Новый плейлист", color = Ink.Text, modifier = Modifier.padding(start = 12.dp))
            }
            LazyColumn {
                items(playlists, key = { it.id }) { playlist ->
                    val has = playlist.tracks.any { it.id == track.id }
                    PickerRow(onClick = { onPick(playlist) }) {
                        PlaylistCover(playlist, 48.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(playlist.name, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (has) "Уже здесь" else tracksCount(playlist.tracks.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink.TextMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerRow(onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .tappable(pressed = 0.98f, onClick = onClick)
            .padding(horizontal = ScreenPadding, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ink.SurfaceHigh,
        shape = RoundedCornerShape(20.dp),
        title = { Text(title, color = Ink.Text, style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Название", color = Ink.TextMuted) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Ink.TextSecondary,
                    unfocusedBorderColor = Ink.SurfaceHighest,
                    cursorColor = Ink.Text,
                    focusedTextColor = Ink.Text,
                    unfocusedTextColor = Ink.Text,
                ),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(confirm, color = if (name.isNotBlank()) Ink.Text else Ink.TextMuted, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = Ink.TextSecondary) }
        },
    )
}

@Composable
fun ConfirmDialog(text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ink.SurfaceHigh,
        shape = RoundedCornerShape(20.dp),
        text = { Text(text, color = Ink.Text, style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = Ink.Error, fontWeight = FontWeight.SemiBold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена", color = Ink.TextSecondary) } },
    )
}

