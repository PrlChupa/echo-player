package dev.echo.player.ui

import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import dev.echo.player.Settings
import dev.echo.player.playback.DownloadEntry
import dev.echo.player.playback.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private val MediaItem.title get() = mediaMetadata.title?.toString().orEmpty()
private val MediaItem.artist get() = mediaMetadata.artist?.toString().orEmpty()

/**
 * Position of the full-screen player: 0 open, 1 closed (as a fraction of the screen height).
 * Driven by the finger while dragging, by a spring that inherits the finger's speed afterwards.
 */
@Stable
class PlayerSheetState(private val scope: CoroutineScope) {
    val offset = Animatable(1f)
    var heightPx by mutableFloatStateOf(1f)

    val isOpen: Boolean get() = offset.targetValue < 0.5f
    val visible: Boolean get() = offset.value < 0.999f

    fun open(velocity: Float = 0f) = scope.launch { offset.animateTo(0f, Motion.sheet(), velocity) }

    fun close(velocity: Float = 0f) = scope.launch { offset.animateTo(1f, Motion.sheet(), velocity) }

    fun dragBy(deltaPx: Float) = scope.launch {
        offset.snapTo((offset.value + deltaPx / heightPx).coerceIn(0f, 1f))
    }

    /** Settles where the gesture was heading, not where the finger let go. */
    fun settle(velocityPx: Float) {
        val velocity = velocityPx / heightPx
        val projected = offset.value + project(velocity)
        if (projected > 0.5f) close(velocity) else open(velocity)
    }

    private fun project(velocity: Float, deceleration: Float = 0.998f) =
        velocity / 1000f * deceleration / (1f - deceleration)
}

@Composable
fun rememberPlayerSheetState(): PlayerSheetState {
    val scope = rememberCoroutineScope()
    return remember { PlayerSheetState(scope) }
}

@Composable
fun PlayPauseGlyph(s: PlayerUiState, size: Int = 24, tint: Color = Ink.Accent) {
    val state = when {
        s.isBuffering && !s.isPlaying -> 2
        s.isPlaying -> 1
        else -> 0
    }
    AnimatedContent(
        targetState = state,
        transitionSpec = {
            (fadeIn(Motion.quick()) + scaleIn(Motion.lively(), initialScale = 0.6f)) togetherWith
                (fadeOut(Motion.quick()) + scaleOut(Motion.quick(), targetScale = 0.6f))
        },
        label = "playPause",
    ) { st ->
        when (st) {
            2 -> CircularProgressIndicator(Modifier.size((size * 0.8f).dp), strokeWidth = 2.dp, color = tint)
            1 -> Icon(AppIcons.Pause, S.pause, Modifier.size(size.dp), tint = tint)
            else -> Icon(AppIcons.Play, S.play, Modifier.size(size.dp), tint = tint)
        }
    }
}

/** Title and artist that roll to the next track instead of blinking. */
@Composable
private fun NowPlayingText(item: MediaItem, big: Boolean, modifier: Modifier = Modifier, onArtist: (() -> Unit)? = null) {
    AnimatedContent(
        targetState = item.mediaId to (item.title to item.artist),
        transitionSpec = {
            (slideInVertically(Motion.smooth()) { it / 2 } + fadeIn(Motion.smooth())) togetherWith
                (slideOutVertically(Motion.smooth()) { -it / 2 } + fadeOut(Motion.quick()))
        },
        label = "nowPlaying",
        modifier = modifier,
    ) { (_, text) ->
        Column {
            Text(
                text.first,
                style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
                fontWeight = if (big) FontWeight.SemiBold else FontWeight.Medium,
                color = Ink.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text.second,
                style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                color = Ink.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (onArtist != null && text.second.isNotBlank()) Modifier.tappable(onClick = onArtist) else Modifier,
            )
        }
    }
}

/** Floating glass capsule. Tap or swipe up to open the full player. */
@Composable
fun MiniPlayer(s: PlayerUiState, vm: PlayerViewModel, sheet: PlayerSheetState, modifier: Modifier = Modifier) {
    val item = s.current ?: return
    val progress = if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier
            .fillMaxWidth()
            .height(64.dp)
            .glass(shape)
            .tappable(pressed = 0.98f) { sheet.open() }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> sheet.dragBy(delta) },
                onDragStopped = { velocity -> sheet.settle(velocity) },
            ),
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(item.mediaMetadata.artworkUri, 44.dp, corner = 10.dp)
            NowPlayingText(item, big = false, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            Box(
                Modifier
                    .size(44.dp)
                    .tappable(pressed = 0.85f, onClick = vm::togglePlay),
                contentAlignment = Alignment.Center,
            ) { PlayPauseGlyph(s, 26) }
            Box(
                Modifier
                    .size(44.dp)
                    .tappable(pressed = 0.85f, onClick = vm::next),
                contentAlignment = Alignment.Center,
            ) { Icon(AppIcons.Next, S.next, Modifier.size(26.dp), tint = Ink.Text) }
        }
        // Progress as a hairline along the bottom edge of the glass.
        Canvas(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .height(2.dp),
        ) {
            drawRoundRect(Ink.Text.copy(alpha = 0.12f), cornerRadius = CornerRadius(1f))
            drawRoundRect(
                Ink.Accent.copy(alpha = 0.75f),
                size = Size(size.width * progress, size.height),
                cornerRadius = CornerRadius(1f),
            )
        }
    }
}

/** Apple-style scrubber: no thumb, the bar thickens under the finger and moves relative to it. */
@Composable
private fun Scrubber(
    progress: Float,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val current by rememberUpdatedState(progress)
    // The gesture handlers below live as long as the bar does; read the callbacks through
    // state so a seek uses the length of the track playing now, not of the first one.
    val preview by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    val thickness by animateDpAsState(if (drag != null) 10.dp else 5.dp, Motion.quick(), label = "scrub")
    val shown = drag ?: progress

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = current; preview(current) },
                    onDragEnd = { drag?.let(seek); drag = null; preview(null) },
                    onDragCancel = { drag = null; preview(null) },
                ) { change, dx ->
                    change.consume()
                    drag = ((drag ?: current) + dx / size.width).coerceIn(0f, 1f)
                    preview(drag)
                }
            }
            .pointerInput(Unit) { detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) } },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(thickness)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Ink.Text.copy(alpha = 0.16f), cornerRadius = r)
            drawRoundRect(
                Ink.Accent.copy(alpha = if (drag != null) 1f else 0.8f),
                topLeft = Offset.Zero,
                size = Size(size.width * shown, size.height),
                cornerRadius = r,
            )
        }
    }
}

@Composable
private fun RoundControl(
    onClick: () -> Unit,
    size: Int = 56,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(size.dp)
            .tappable(pressed = 0.82f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * The top of the upright player, over either look: tap the handle to close, the look is switched on
 * the right. The place on the left, as wide as a button, is free for one more.
 */
@Composable
private fun PlayerTopBar(sheet: PlayerSheetState, onSwitchLook: () -> Unit) {
    val vinyl = PlayerStyle.look == PlayerLook.Vinyl
    Row(
        Modifier.fillMaxWidth().height(PlayerTopBarHeight).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A veil, as under the look's button on the other side: the record's edge may be there.
        Box(
            Modifier.clip(RoundedCornerShape(16.dp)).background(if (vinyl) Ink.Background.copy(alpha = 0.6f) else Color.Transparent),
        ) { SleepButton() }
        Box(Modifier.size(width = 88.dp, height = 44.dp).tappable { sheet.close() }, contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(width = 40.dp, height = 5.dp)
                    .clip(CircleShape)
                    // The record is black in every theme, and the handle lies on it.
                    .background(if (vinyl) Color.White.copy(alpha = 0.55f) else Ink.Text.copy(alpha = 0.3f))
                    .then(if (vinyl) Modifier.border(0.5.dp, Color.Black.copy(alpha = 0.25f), CircleShape) else Modifier),
            )
        }
        Box(Modifier.size(44.dp).tappable(pressed = 0.82f, onClick = onSwitchLook), contentAlignment = Alignment.Center) {
            // The record's black edge may be under it: a veil keeps the icon readable.
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (vinyl) Ink.Background.copy(alpha = 0.6f) else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (vinyl) AppIcons.Album else AppIcons.Vinyl,
                    if (vinyl) S.playerClassic else S.playerVinyl,
                    Modifier.size(22.dp),
                    tint = Ink.Text,
                )
            }
        }
    }
}

/** The heart: it beats once when the track becomes a favorite. */
@Composable
private fun LikeButton(item: MediaItem, favorite: Boolean, actions: TrackActions, iconSize: Int) {
    var pulse by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (pulse) 1.25f else 1f,
        Motion.lively(),
        finishedListener = { pulse = false },
        label = "heart",
    )
    RoundControl(size = 44, onClick = {
        if (!favorite) pulse = true
        actions.toggleFavorite(Media.track(item))
    }) {
        Icon(
            if (favorite) AppIcons.Heart else AppIcons.HeartOutline,
            if (favorite) S.removeFavorite else S.addFavorite,
            Modifier.size(iconSize.dp).graphicsLayer { scaleX = scale; scaleY = scale },
            tint = if (favorite) Ink.Accent else Ink.TextSecondary,
        )
    }
}

/** Previous, play, next; [side] and [play] are the sizes of the buttons in dp. */
@Composable
private fun Transport(s: PlayerUiState, vm: PlayerViewModel, side: Int, play: Int) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundControl(onClick = vm::previous, size = side) {
            Icon(AppIcons.Previous, S.previous, Modifier.size((side * 5 / 8).dp), tint = Ink.Text)
        }
        RoundControl(onClick = vm::togglePlay, size = play) { PlayPauseGlyph(s, play * 2 / 3) }
        RoundControl(onClick = vm::next, size = side) {
            Icon(AppIcons.Next, S.next, Modifier.size((side * 5 / 8).dp), tint = Ink.Text)
        }
    }
}

/** The row of small buttons at the bottom of the upright player. */
@Composable
private fun TrackControls(
    s: PlayerUiState,
    vm: PlayerViewModel,
    item: MediaItem,
    download: DownloadEntry?,
    actions: TrackActions,
    onQueue: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundControl(onClick = vm::toggleShuffle, size = 44) {
            Icon(AppIcons.Shuffle, S.shuffle, Modifier.size(22.dp), tint = if (s.shuffle) Ink.Accent else Ink.TextMuted)
        }
        RoundControl(onClick = vm::cycleRepeat, size = 44) {
            Icon(
                if (s.repeatMode == Player.REPEAT_MODE_ONE) AppIcons.RepeatOne else AppIcons.Repeat,
                S.repeat,
                Modifier.size(22.dp),
                tint = if (s.repeatMode == Player.REPEAT_MODE_OFF) Ink.TextMuted else Ink.Accent,
            )
        }
        RoundControl(onClick = { actions.addToPlaylist(Media.track(item)) }, size = 44) {
            Icon(AppIcons.PlaylistAdd, S.addToPlaylist, Modifier.size(22.dp), tint = Ink.TextSecondary)
        }
        RoundControl(size = 44, onClick = {
            val track = Media.track(item)
            when {
                download == null || download.failed -> actions.download(track)
                download.completed -> actions.removeDownload(track)
            }
        }) {
            if (download == null || download.failed) {
                Icon(AppIcons.Download, S.download, Modifier.size(22.dp), tint = Ink.TextSecondary)
            } else {
                DownloadBadge(download, 22.dp)
            }
        }
        RoundControl(onClick = { LyricsView.shown = !LyricsView.shown }, size = 44) {
            Icon(AppIcons.Lyrics, S.lyrics, Modifier.size(22.dp), tint = if (LyricsView.shown) Ink.Accent else Ink.TextSecondary)
        }
        RoundControl(onClick = onQueue, size = 44) {
            Icon(AppIcons.Queue, S.queue, Modifier.size(22.dp), tint = Ink.TextSecondary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayer(
    s: PlayerUiState,
    vm: PlayerViewModel,
    sheet: PlayerSheetState,
    favorite: Boolean,
    download: DownloadEntry?,
    actions: TrackActions,
) {
    val item = s.current ?: return
    val context = LocalContext.current
    var showQueue by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Float?>(null) }
    // Where playback was when the drag began, to show how far it moves.
    var scrubFrom by remember { mutableLongStateOf(0L) }

    // Like Apple Music: the cover steps back while paused and springs forward on play.
    val artScale by animateFloatAsState(if (s.isPlaying || s.isBuffering) 1f else 0.84f, Motion.lively(), label = "art")
    val scope = rememberCoroutineScope()
    // Right after the look is switched the new one shows through a veil that clears.
    val veil = remember { Animatable(0f) }
    val switchLook = {
        val look = if (PlayerStyle.look == PlayerLook.Vinyl) PlayerLook.Classic else PlayerLook.Vinyl
        // Undispatched: the veil is up before the first frame of the new look.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            veil.snapTo(1f)
            veil.animateTo(0f, Motion.smooth())
        }
        Settings.setPlayerLook(context, look)
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = sheet.offset.value.coerceIn(0f, 1f) * sheet.heightPx }
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(Ink.Background)
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> sheet.dragBy(delta) },
                onDragStopped = { velocity -> sheet.settle(velocity) },
            )
            .drawWithContent {
                drawContent()
                if (veil.value > 0f) drawRect(Ink.Background, alpha = veil.value.coerceAtMost(1f))
            },
    ) {
        // On its side the phone becomes a turntable (see VinylPlayer.kt), whichever look is picked:
        // the classic one has no layout for a low, wide screen.
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            val length = s.durationMs.coerceAtLeast(1)
            VinylPlayer(
                s,
                preview = preview,
                onPreview = {
                    if (preview == null && it != null) scrubFrom = s.positionMs
                    preview = it
                },
                onSeek = { vm.seekTo((it * length).toLong()) },
                readout = {
                    ScrubReadout(preview?.let { (it * length).toLong() }, scrubFrom, s.durationMs)
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { NowPlayingText(item, big = true, onArtist = { actions.goToArtist(Media.track(item)) }) }
                    SleepButton()
                    LikeButton(item, favorite, actions, iconSize = 24)
                }
                LyricsPanel(Media.track(item), s, vm, Modifier.weight(1f).fillMaxWidth())
                s.error?.let { Text(it, color = Ink.Error, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundControl(onClick = vm::toggleShuffle, size = 44) {
                        Icon(AppIcons.Shuffle, S.shuffle, Modifier.size(20.dp), tint = if (s.shuffle) Ink.Accent else Ink.TextMuted)
                    }
                    RoundControl(onClick = vm::previous, size = 52) {
                        Icon(AppIcons.Previous, S.previous, Modifier.size(32.dp), tint = Ink.Text)
                    }
                    RoundControl(onClick = vm::togglePlay, size = 60) { PlayPauseGlyph(s, 44) }
                    RoundControl(onClick = vm::next, size = 52) {
                        Icon(AppIcons.Next, S.next, Modifier.size(32.dp), tint = Ink.Text)
                    }
                    RoundControl(onClick = { showQueue = true }, size = 44) {
                        Icon(AppIcons.Queue, S.queue, Modifier.size(20.dp), tint = Ink.TextSecondary)
                    }
                }
            }
            return@Box
        }

        if (PlayerStyle.look == PlayerLook.Vinyl) {
            val length = s.durationMs.coerceAtLeast(1)
            VinylUpright(
                s,
                preview = preview,
                onPreview = {
                    if (preview == null && it != null) scrubFrom = s.positionMs
                    preview = it
                },
                onSeek = { vm.seekTo((it * length).toLong()) },
                wordsOpen = LyricsView.shown,
                readout = { shown ->
                    ScrubReadout(preview?.takeIf { shown }?.let { (it * length).toLong() }, scrubFrom, s.durationMs)
                },
                topBar = { PlayerTopBar(sheet, switchLook) },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            NowPlayingText(item, big = true, onArtist = { actions.goToArtist(Media.track(item)) })
                            // One line for both, so the words keep their room: trouble matters more than the wave.
                            val error = s.error
                            val wave = s.waveFrom?.takeIf { s.waveActive }
                            if (error != null || wave != null) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    error ?: S.trackWave(wave?.title.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (error != null) Ink.Error else Ink.TextMuted,
                                    maxLines = if (error != null) 2 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        LikeButton(item, favorite, actions, iconSize = 26)
                    }
                },
                words = { modifier -> LyricsPanel(Media.track(item), s, vm, modifier) },
            ) {
                Transport(s, vm, side = 60, play = 72)
                Spacer(Modifier.height(4.dp))
                TrackControls(s, vm, item, download, actions, onQueue = { showQueue = true })
            }
            return@Box
        }

        // Ambient light: the cover itself, blurred far out, in grey.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AsyncImage(
                model = item.mediaMetadata.artworkUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = Grayscale,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.45f; scaleX = 1.3f; scaleY = 1.3f }
                    .blur(90.dp),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Ink.Background.copy(alpha = 0.35f), Ink.Background.copy(alpha = 0.85f)))),
        )
        Scene(SceneLayer.Player, Modifier.fillMaxSize())

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // PlayerTopBar lies here; it is wider than this column, so it's drawn over it, below.
            Spacer(Modifier.height(PlayerTopBarHeight))

            // The cover, or the words in its place: they take all the height above the title, more
            // than the square cover had, so a few lines can be read ahead.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = LyricsView.shown,
                    transitionSpec = {
                        (fadeIn(Motion.smooth()) + scaleIn(Motion.smooth(), initialScale = 0.96f)) togetherWith
                            fadeOut(Motion.quick())
                    },
                    contentAlignment = Alignment.Center,
                    label = "coverOrWords",
                ) { lyrics ->
                    if (lyrics) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LyricsPanel(
                                Media.track(item),
                                s,
                                vm,
                                Modifier
                                    .fillMaxSize()
                                    .scrubFocus(scrubbing = preview != null, shape = RoundedCornerShape(16.dp)),
                            )
                            ScrubReadout(
                                targetMs = preview?.let { (it * s.durationMs.coerceAtLeast(1)).toLong() },
                                fromMs = scrubFrom,
                                lengthMs = s.durationMs,
                            )
                        }
                    } else {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                            AsyncImage(
                                model = item.mediaMetadata.artworkUri,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                colorFilter = Grayscale,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { scaleX = artScale; scaleY = artScale }
                                    .shadow(32.dp, RoundedCornerShape(16.dp), ambientColor = Color.Black, spotColor = Color.Black)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Ink.SurfaceHigh)
                                    .scrubFocus(scrubbing = preview != null, shape = RoundedCornerShape(16.dp)),
                            )
                            // While scrubbing the cover steps out of focus and the time takes its place.
                            ScrubReadout(
                                targetMs = preview?.let { (it * s.durationMs.coerceAtLeast(1)).toLong() },
                                fromMs = scrubFrom,
                                lengthMs = s.durationMs,
                            )
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    NowPlayingText(item, big = true, onArtist = { actions.goToArtist(Media.track(item)) })
                    // Which track this endless queue grew from.
                    s.waveFrom?.takeIf { s.waveActive }?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            S.trackWave(it.title),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                LikeButton(item, favorite, actions, iconSize = 26)
            }

            Spacer(Modifier.height(20.dp))
            val duration = s.durationMs.coerceAtLeast(1)
            Scrubber(
                progress = (s.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                onPreview = {
                    if (preview == null && it != null) scrubFrom = s.positionMs
                    preview = it
                },
                onSeek = { vm.seekTo((it * duration).toLong()) },
            )
            Row(Modifier.fillMaxWidth()) {
                val shown = preview?.let { (it * duration).toLong() } ?: s.positionMs
                Text(formatTime(shown), style = MaterialTheme.typography.labelSmall.merge(Figures), color = Ink.TextSecondary)
                Spacer(Modifier.weight(1f))
                Text(
                    "−" + formatTime((s.durationMs - shown).coerceAtLeast(0)),
                    style = MaterialTheme.typography.labelSmall.merge(Figures),
                    color = Ink.TextSecondary,
                )
            }

            Spacer(Modifier.height(16.dp))
            Transport(s, vm, side = 64, play = 84)

            Spacer(Modifier.height(16.dp))
            TrackControls(s, vm, item, download, actions, onQueue = { showQueue = true })

            Box(Modifier.height(32.dp), contentAlignment = Alignment.Center) {
                s.error?.let {
                    Text(it, color = Ink.Error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Box(Modifier.statusBarsPadding()) { PlayerTopBar(sheet, switchLook) }
    }

    if (showQueue) {
        ModalBottomSheet(
            onDismissRequest = { showQueue = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Ink.Surface,
            scrimColor = Color.Black.copy(alpha = 0.5f),
        ) {
            QueueList(s, vm)
        }
    }
}

@Composable
private fun QueueList(s: PlayerUiState, vm: PlayerViewModel) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (s.index - 2).coerceAtLeast(0))
    // "My wave" never ends: scrolled near the bottom, the next tracks are fetched by themselves.
    val nearEnd by remember {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - LOAD_AHEAD_ROWS
        }
    }
    // Keyed on the queue size too, so a stretch that lands while the end is still in view asks for
    // the next one. Not keyed on the fetch finishing: a failed fetch would retry in a tight loop;
    // instead it's tried again once the list is scrolled away from the end and back.
    LaunchedEffect(nearEnd, s.queue.size, s.waveActive) {
        if (nearEnd && s.waveActive) vm.loadMoreWave()
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = ScreenPadding, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(S.queue, style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                Text(
                    when {
                        s.waveActive && s.waveFrom != null -> S.trackWave(s.waveFrom.title)
                        s.waveActive -> S.myWaveOnTheGo
                        else -> tracksCount(s.queue.size)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.TextMuted,
                )
            }
            Text(
                S.clear,
                style = MaterialTheme.typography.titleSmall,
                color = Ink.TextSecondary,
                modifier = Modifier
                    .tappable(onClick = vm::clearQueue)
                    .padding(8.dp),
            )
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(s.queue, key = { i, item -> "$i:${item.mediaId}" }) { i, item ->
                val current = i == s.index
                Row(
                    Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .tappable(pressed = 0.98f) { vm.skipTo(i) }
                        .padding(start = ScreenPadding, top = 6.dp, bottom = 6.dp, end = 4.dp)
                        .graphicsLayer { alpha = if (i < s.index) 0.45f else 1f },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Artwork(item.mediaMetadata.artworkUri, 40.dp, corner = 6.dp)
                        if (current) {
                            Box(
                                Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Ink.palette.coverVeil),
                                contentAlignment = Alignment.Center,
                            ) { LevelMeter(s.isPlaying, color = Ink.palette.onCover) }
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) Ink.Accent else Ink.Text, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                        Text(item.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Ink.TextSecondary)
                    }
                    if (!current) {
                        Box(Modifier.size(44.dp).tappable(pressed = 0.85f) { vm.remove(i) }, contentAlignment = Alignment.Center) {
                            Icon(AppIcons.Close, S.removeFromQueue, Modifier.size(18.dp), tint = Ink.TextMuted)
                        }
                    } else {
                        Spacer(Modifier.width(44.dp))
                    }
                }
            }
            if (s.waveActive && s.waveGrowing) {
                item(key = "waveGrowing") {
                    Box(Modifier.fillMaxWidth().padding(14.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.TextSecondary)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Rows left below the last visible one when the next stretch of "My wave" is asked for. */
private const val LOAD_AHEAD_ROWS = 4

/** Blurs and dims the cover while the scrubber is dragged; springs back when it's let go. */
@Composable
private fun Modifier.scrubFocus(scrubbing: Boolean, shape: androidx.compose.ui.graphics.Shape): Modifier {
    val radius by animateDpAsState(if (scrubbing) 28.dp else 0.dp, Motion.smooth(), label = "scrubBlur")
    // Blur needs Android 12+; the dimming alone still pushes the cover back on older phones.
    val dim by animateFloatAsState(if (scrubbing) 0.5f else 0f, Motion.smooth(), label = "scrubDim")
    return this
        .then(if (radius > 0.5.dp) Modifier.blur(radius, androidx.compose.ui.draw.BlurredEdgeTreatment(shape)) else Modifier)
        .drawWithContent {
            drawContent()
            if (dim > 0f) drawRect(Ink.Background.copy(alpha = dim))
        }
}

/** The large time over the cover while scrubbing: where you'll land, and how far that is. */
@Composable
private fun ScrubReadout(targetMs: Long?, fromMs: Long, lengthMs: Long) {
    // Kept while fading out, so the numbers don't blank before they're gone.
    var last by remember { mutableLongStateOf(0L) }
    var from by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    if (targetMs != null) {
        last = targetMs
        from = fromMs
        length = lengthMs
    }
    AnimatedVisibility(
        visible = targetMs != null,
        enter = fadeIn(Motion.quick()) + scaleIn(Motion.quick(), initialScale = 0.92f),
        exit = fadeOut(Motion.quick()) + scaleOut(Motion.quick(), targetScale = 0.96f),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                formatTime(last),
                style = MaterialTheme.typography.displayLarge.merge(Figures).copy(
                    fontSize = 84.sp,
                    lineHeight = 84.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-2).sp,
                ),
                color = Ink.Text,
            )
            Spacer(Modifier.height(4.dp))
            val delta = last - from
            val sign = if (delta >= 0) "+" else "−"
            Text(
                "$sign${formatTime(kotlin.math.abs(delta))}  ·  ${S.ofLength(formatTime(length))}",
                style = MaterialTheme.typography.titleMedium.merge(Figures),
                color = Ink.TextSecondary,
            )
        }
    }
}
