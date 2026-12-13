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
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.draw.clipToBounds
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
 * the picture loops without a seam.
 *
 * When music starts the mark turns to dust: it breaks into hundreds of specks that blow away
 * across the card, left to right, and a wide equalizer rises from the bottom in its place, bass
 * in the middle and treble at the edges, its bars growing up and sinking with the sound. On pause the bars sink and the dust
 * flies back together into the mark. Every step can be reversed halfway.
 */
@Composable
private fun WaveLines(sounding: Boolean, modifier: Modifier = Modifier) {
    // Position in the loop, 0 until 1; one arc leaves the dot every 1/ARCS of it.
    var cycle by remember { mutableFloatStateOf(0f) }
    // Frame time, so the dust and the bars are redrawn while they move.
    var now by remember { mutableLongStateOf(0L) }
    // 0: the mark; 1: the equalizer. Linear here, the curves are drawn below.
    val music by animateFloatAsState(
        if (sounding) 1f else 0f,
        androidx.compose.animation.core.tween(MORPH_MS, easing = androidx.compose.animation.core.LinearEasing),
        label = "music",
    )
    val currentMusic by rememberUpdatedState(music)
    // Smoothed levels: they jump up on a hit and are eased between the analyzer's reports.
    val shown = remember { FloatArray(dev.echo.player.playback.LevelAnalyzer.BANDS) }
    var heard by remember { mutableFloatStateOf(0f) } // 0 while nothing is heard, 1 with levels
    // The specks of the mark, made from the mark as it stood when the music started.
    // A plain holder, not state: it's filled while drawing and nothing waits on it.
    val dust = remember { arrayOfNulls<Dust>(1) }

    // The analyzer only works while someone looks at the bars.
    androidx.compose.runtime.DisposableEffect(Unit) {
        dev.echo.player.playback.Levels.watchers.incrementAndGet()
        onDispose { dev.echo.player.playback.Levels.watchers.decrementAndGet() }
    }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { frame ->
                val dt = if (last == 0L) 0f else (frame - last) / 1_000_000_000f
                // The arcs stand still while they are dust, so they come back where they left.
                if (currentMusic == 0f) cycle = (cycle + dt * IDLE_LOOPS) % 1f
                last = frame
                now = frame
                val levels = dev.echo.player.playback.Levels.now()
                heard = (heard + (if (levels != null) dt else -dt) / 0.4f).coerceIn(0f, 1f)
                if (levels != null) {
                    for (b in shown.indices) {
                        val target = levels[b]
                        // Up at once (a beat), down gently (a release), never slower than the frame.
                        shown[b] = if (target > shown[b]) shown[b] + (target - shown[b]) * 0.6f
                        else shown[b] + (target - shown[b]) * (dt * 10f).coerceAtMost(1f)
                    }
                }
            }
            // The bars and the dust need every frame; the arcs alone are slow enough for ~30 a
            // second, and the phone can rest in between.
            if (currentMusic == 0f) delay(FRAME_GAP_MS)
        }
    }
    Canvas(modifier.clipToBounds()) {
        @Suppress("UNUSED_EXPRESSION") now // redraw every frame
        val calm = music == 0f
        if (calm) {
            dust[0] = null
            drawMark(cycle)
        } else {
            val specks = dust[0]?.takeIf { it.width == size.width && it.height == size.height }
                ?: Dust.of(this, cycle).also { dust[0] = it }
            drawDust(specks, music)
        }
        val rise = ((music - EQ_FROM) / (1f - EQ_FROM)).coerceIn(0f, 1f)
        if (rise > 0f) drawEqualizer(rise, shown, heard, now)
    }
}

/** The mark at [cycle] of its loop: the dot and the arcs leaving it. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMark(cycle: Float) {
    val center = Offset(size.width / 2, size.height / 2)
    markArcs(cycle) { r, half, width, alpha ->
        val stroke = Stroke(width = width, cap = StrokeCap.Round)
        val topLeft = Offset(center.x - r, center.y - r)
        val arcSize = Size(r * 2, r * 2)
        val color = Color.White.copy(alpha = alpha)
        drawArc(color, -half, half * 2, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        drawArc(color, 180f - half, half * 2, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
    }
    val sinceEmit = (cycle * ARCS) % 1f
    val pulse = 1f + 0.12f * (1f - sinceEmit).let { it * it * it }
    drawCircle(Color.White, radius = 6.dp.toPx() * pulse, center = center)
}

/** Each arc of the mark at [cycle]: its radius, half sweep in degrees, stroke width and alpha. */
private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.markArcs(
    cycle: Float,
    arc: (r: Float, half: Float, width: Float, alpha: Float) -> Unit,
) {
    val reach = size.width / 2
    // Arcs never grow taller than this, so far out they flatten into gentle curves.
    val maxHalfHeight = size.height * 0.42f
    val dot = 6.dp.toPx()
    val thick = 3.dp.toPx()
    val thin = 1.dp.toPx()
    for (k in 0 until ARCS) {
        val p = (cycle + k / ARCS.toFloat()) % 1f // 0 at the dot, 1 at the edge
        val r = dot * 2.2f + (reach - dot * 2.2f) * p
        // Eases in as it leaves the dot, fades out towards the edge.
        val alpha = 0.75f * (p / 0.08f).coerceAtMost(1f) * (1f - p) * (1f - p)
        if (alpha <= 0.01f) continue
        val half = Math.toDegrees(asin((maxHalfHeight / r).coerceAtMost(1f)).toDouble()).toFloat()
            .coerceAtMost(MAX_HALF_SWEEP)
        arc(r, half, thick + (thin - thick) * p, alpha)
    }
}

/**
 * The mark as specks: where each one sits in the mark, how bright it is there, where the wind
 * takes it and when it lets go. Kept in flat arrays, there are a couple of thousand of them.
 */
private class Dust(
    val width: Float,
    val height: Float,
    val x: FloatArray,
    val y: FloatArray,
    val alpha: FloatArray,
    val dx: FloatArray,
    val dy: FloatArray,
    val start: FloatArray,
    val size: Float,
) {
    companion object {
        fun of(scope: androidx.compose.ui.graphics.drawscope.DrawScope, cycle: Float): Dust = with(scope) {
            val random = java.util.Random(7)
            val step = 1.4.dp.toPx() // one speck every this much of the mark, along and across
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>(); val alphas = ArrayList<Float>()
            fun add(px: Float, py: Float, a: Float) { xs += px; ys += py; alphas += a }
            val center = Offset(size.width / 2, size.height / 2)
            markArcs(cycle) { r, half, width, a ->
                val across = (width / step).toInt().coerceAtLeast(1)
                val along = (r * Math.toRadians(half * 2.0).toFloat() / step).toInt().coerceAtLeast(1)
                for (side in 0..1) {
                    val from = if (side == 0) -half else 180f - half
                    for (i in 0..along) {
                        val angle = Math.toRadians((from + half * 2 * i / along).toDouble())
                        for (j in 0 until across) {
                            val rr = r - width / 2 + width * (j + 0.5f) / across
                            add(center.x + rr * kotlin.math.cos(angle).toFloat(), center.y + rr * kotlin.math.sin(angle).toFloat(), a)
                        }
                    }
                }
            }
            val dot = 6.dp.toPx() * 1.12f
            var gy = -dot
            while (gy <= dot) {
                var gx = -dot
                while (gx <= dot) {
                    if (gx * gx + gy * gy <= dot * dot) add(center.x + gx, center.y + gy, 1f)
                    gx += step
                }
                gy += step
            }
            val n = xs.size
            val wind = size.width * 0.22f
            Dust(
                width = size.width,
                height = size.height,
                x = FloatArray(n) { xs[it] },
                y = FloatArray(n) { ys[it] },
                alpha = FloatArray(n) { alphas[it] },
                // Blown up and to the right, each speck its own way.
                dx = FloatArray(n) { wind * (0.35f + 0.9f * random.nextFloat()) },
                dy = FloatArray(n) { -wind * (0.15f + 0.75f * random.nextFloat()) + (random.nextFloat() - 0.5f) * wind * 0.5f },
                // Lets go left to right, with a little scatter, like a page burning from its edge.
                start = FloatArray(n) {
                    val along = xs[it] / size.width
                    ((along * 0.8f + random.nextFloat() * 0.2f) * (DUST_END - SPECK_LIFE)).coerceAtLeast(0f)
                },
                size = step * 1.15f,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDust(dust: Dust, music: Float) {
    val s = dust.size
    for (i in dust.x.indices) {
        val t = ((music - dust.start[i]) / SPECK_LIFE).coerceIn(0f, 1f)
        if (t >= 1f) continue
        // Slow to come loose, then carried off faster and faster; fades and shrinks as it goes.
        val travel = t * t
        val a = dust.alpha[i] * (1f - t) * (1f - t)
        if (a <= 0.01f) continue
        val side = s * (1f - 0.5f * t)
        drawRect(
            Color.White.copy(alpha = a),
            topLeft = Offset(dust.x[i] + dust.dx[i] * travel - side / 2, dust.y[i] + dust.dy[i] * travel - side / 2),
            size = Size(side, side),
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawEqualizer(rise: Float, shown: FloatArray, heard: Float, nowNanos: Long) {
    val bands = shown.size
    val count = bands * 2
    val center = Offset(size.width / 2, size.height / 2)
    val span = size.width * 0.86f
    val step = span / count
    val barWidth = step * 0.56f
    // The bars stand on the bottom edge and grow up with the beat, like a level meter.
    val base = size.height - 8.dp.toPx()
    val tallest = base - 12.dp.toPx()
    val t = nowNanos / 1_000_000_000.0
    for (i in 0 until count) {
        // Mirrored: the bass in the middle, the treble at both edges.
        val band = if (i < bands) bands - 1 - i else i - bands
        val fromMiddle = kotlin.math.abs(i - (count - 1) / 2f) / (count / 2f)
        // Bars reach full height from the middle out, a little later towards the edges.
        val grow = ((rise - fromMiddle * 0.35f) / 0.65f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
        if (grow <= 0f) continue
        // Until the sound is heard, a low, slow sway says "listening".
        val waiting = 0.08f + 0.07f * kotlin.math.sin(t * 2.2 + band * 0.7).toFloat()
        val level = waiting + (shown[band] - waiting) * heard
        val h = (barWidth + (tallest - barWidth) * level) * grow
        val x = center.x - span / 2 + step * i + (step - barWidth) / 2
        drawRoundRect(
            Color.White.copy(alpha = (0.45f + 0.55f * level) * grow),
            topLeft = Offset(x, base - h.coerceAtLeast(barWidth * grow)),
            size = Size(barWidth, h.coerceAtLeast(barWidth * grow)),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2),
        )
    }
}

private const val ARCS = 7
private const val MAX_HALF_SWEEP = 52f
private const val IDLE_LOOPS = 0.07f // a full loop in ~14 s
private const val FRAME_GAP_MS = 25L // plus the wait for the next screen refresh, ~1/30 s
private const val MORPH_MS = 1500
/** Share of the change by which the last speck is gone. */
private const val DUST_END = 0.75f
/** Share of the change one speck takes from letting go to vanishing. */
private const val SPECK_LIFE = 0.32f
/** The equalizer starts rising at this share of the change, while the last dust still blows. */
private const val EQ_FROM = 0.45f

@Composable
fun ListenScreen(
    player: PlayerUiState,
    favorites: List<Track>,
    stats: Map<String, PlayStat>,
    onStartWave: () -> Unit,
    onTogglePlay: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onOpenJournal: () -> Unit,
    showWaveHint: Boolean = true,
) {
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
                sounding = player.isPlaying,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(168.dp)
                    .padding(horizontal = 4.dp),
            )
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                Text("Моя волна", style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                // How the wave works, for the first few launches; after that it's known.
                if (showWaveHint) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Похожее на то, что ты дослушиваешь. Пропущенное сразу больше не попадётся",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink.TextSecondary,
                    )
                }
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
    onMoveFavorite: (Int, Int) -> Unit,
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
                onMoveFavorite = onMoveFavorite,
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
    onMoveFavorite: (Int, Int) -> Unit,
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
                    // Favorites can be put in order by hand: hold a row and drag it.
                    val list = androidx.compose.foundation.lazy.rememberLazyListState()
                    val (order, reorder, reorderable) = rememberTrackOrder(
                        tracks = if (t == 1) favorites else downloaded,
                        list = list,
                        enabled = t == 1,
                        onMove = onMoveFavorite,
                    )
                    val tracks = order
                    val playable = if (t == 1) order else downloads.values.filter { it.completed }.map { it.track }
                    if (tracks.isEmpty()) {
                        EmptyNote(
                            if (t == 1) "Нажми на сердце в плеере, и трек появится здесь"
                            else "Скачанное играет без интернета. Скачать можно из меню трека или в плеере",
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize().then(reorderable),
                            state = list,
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
                                    modifier = reorderItem(reorder, track.id),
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
    val move: (Playlist, from: Int, to: Int) -> Unit,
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
    // Hold a track and drag it to put the playlist in order.
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val (order, reorder, reorderable) = rememberTrackOrder(
        tracks = playlist.tracks,
        list = list,
        enabled = true,
        onMove = { from, to -> playlistActions.move(playlist, from, to) },
    )

    LazyColumn(
        Modifier.fillMaxSize().then(reorderable),
        state = list,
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
        itemsIndexed(order, key = { _, t -> t.id }) { i, track ->
            TrackRow(
                track = track,
                current = track.id == player.current?.mediaId,
                playing = player.isPlaying,
                favorite = track.id in favoriteIds,
                download = downloads[track.id],
                actions = actions,
                modifier = reorderItem(reorder, track.id),
                extraMenu = { close ->
                    DropdownMenuItem(
                        text = { Text("Убрать из плейлиста", color = Ink.Error) },
                        leadingIcon = { Icon(AppIcons.Close, null, Modifier.size(18.dp), tint = Ink.Error) },
                        onClick = { close(); playlistActions.removeTrack(playlist, track) },
                    )
                },
                onClick = { onPlay(order, i, false) },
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

