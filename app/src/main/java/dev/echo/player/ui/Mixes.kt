package dev.echo.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.echo.player.data.Mix
import dev.echo.player.data.MixStore
import dev.echo.player.data.Track
import dev.echo.player.playback.DownloadEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.minutes

// ---------------------------------------------------------------- The row and the opened mix

/** "Your mixes" under the wave card: a row of covers, each a mix built from what you listen to. */
@Composable
fun MixesRow(store: MixStore, onOpen: (index: Int) -> Unit) {
    // Made anew at start, then checked now and then while the screen stays open: [MixStore.ensure]
    // only builds once the mixes are an hour old, so the checks themselves cost nothing.
    LaunchedEffect(store) {
        while (true) {
            store.ensure()
            delay(10.minutes)
        }
    }
    val mixes by store.mixes.collectAsStateWithLifecycle()
    val list = mixes.orEmpty()
    if (list.isEmpty()) return
    Column {
        SectionTitle(S.yourMixes)
        LazyRow(
            contentPadding = PaddingValues(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(list, key = { i, _ -> i }) { i, mix -> MixTile(i, mix) { onOpen(i) } }
        }
    }
}

private val TILE = 136.dp

/** A mix's cover with its name and artists under it, the size of a "Recently played" tile. */
@Composable
private fun MixTile(index: Int, mix: Mix, onClick: () -> Unit) {
    Column(Modifier.width(TILE).tappable(onClick = onClick)) {
        MixCover(index, mix.cover?.thumbnail, TILE, corner = 12.dp)
        Spacer(Modifier.height(8.dp))
        Text(
            S.mixTitle(index + 1),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            mix.artists.joinToString(", "),
            style = MaterialTheme.typography.bodySmall,
            color = Ink.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One mix opened: its cover, who it's built around, play and shuffle, and its tracks. */
@Composable
fun MixScreen(
    index: Int,
    store: MixStore,
    player: PlayerUiState,
    favorites: List<Track>,
    downloads: Map<String, DownloadEntry>,
    actions: TrackActions,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int, Boolean) -> Unit,
) {
    // No rebuild from here; and the mix stays as it was opened, even if the row's mixes are made
    // anew meanwhile, so the list doesn't change under the listener's finger.
    val mixes by store.mixes.collectAsStateWithLifecycle()
    val live = mixes?.getOrNull(index)
    var opened by remember(store, index) { mutableStateOf(live) }
    LaunchedEffect(live) { if (opened == null) opened = live }
    val mix = opened ?: live
    val tracks = mix?.tracks.orEmpty()
    val favoriteIds = remember(favorites) { favorites.map { it.id }.toSet() }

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
                        Text(S.listen, style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
                    }
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MixCover(index, mix?.cover?.thumbnail, 216.dp, corner = 16.dp)
                    Spacer(Modifier.height(16.dp))
                    Text(S.mixTitle(index + 1), style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                    mix?.artists?.takeIf { it.isNotEmpty() }?.let { artists ->
                        Text(
                            artists.joinToString(", "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.Text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                    if (tracks.isNotEmpty()) {
                        Text(
                            "${tracksCount(tracks.size)} · ${formatTotal(tracks.sumOf { it.durationSec })}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink.TextSecondary,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapsuleButton(S.listen, AppIcons.Play, primary = true, enabled = tracks.isNotEmpty()) { onPlay(tracks, 0, false) }
                        CapsuleButton(S.shuffle, AppIcons.Shuffle, primary = false, enabled = tracks.isNotEmpty()) { onPlay(tracks, 0, true) }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, track ->
            TrackRow(
                track = track,
                current = track.id == player.current?.mediaId,
                playing = player.isPlaying,
                favorite = track.id in favoriteIds,
                download = downloads[track.id],
                actions = actions,
                onClick = { onPlay(tracks, i, false) },
            )
        }
    }
}

// ---------------------------------------------------------------- The cover: the lead track's picture as a halftone of white dots, and "MIX n"

/** Dots across the cover. */
private const val GRID = 18
/** Dots in a row: one more than [GRID], since every other row is shifted by half a dot. */
private const val COLUMNS = GRID + 1
/** The size the desktop's cover was drawn for; the lettering scales from it. */
private const val DESIGN_SIZE = 168f
/** The cover is its own small artwork: black with white dots in the light theme too; a colour theme prints it in its own. */
private val CoverInk = Color(0xFF0A0A0B)

/** Where dot ([row], [col]) sits on the cover, 0 until 1 each way. Every other row is shifted by half. */
private fun dotX(row: Int, col: Int): Float = (col + if (row % 2 == 0) 0.5f else 0f) / GRID
private fun dotY(row: Int): Float = (row + 0.5f) / GRID

/** Grayscale brightness under each dot, computed once per picture and kept across screens and recompositions. */
private val halftones = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > 48
}

/** While the picture loads (or if there is none): soft light from a corner that differs per mix. */
private fun placeholderTone(index: Int): FloatArray {
    val (lx, ly) = listOf(0.78f to 0.22f, 0.25f to 0.3f, 0.7f to 0.7f, 0.3f to 0.75f, 0.5f to 0.35f)[index % 5]
    return FloatArray(GRID * COLUMNS) { i ->
        val r = i / COLUMNS
        val c = i % COLUMNS
        val dx = dotX(r, c) - lx
        val dy = dotY(r) - ly
        val d = sqrt(dx * dx + dy * dy)
        val v = (1f - d / 0.95f).coerceIn(0f, 1f)
        v * v * 0.9f
    }
}

/** Reads a picture through Coil (and its cache) and samples its centre square under the dots. */
private suspend fun loadHalftone(context: android.content.Context, url: String): FloatArray? = runCatching {
    // A software bitmap: a hardware one can't be read pixel by pixel.
    val request = ImageRequest.Builder(context).data(url).size(128).allowHardware(false).build()
    val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
    withContext(Dispatchers.Default) {
        val bitmap = result.image.toBitmap()
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return@withContext null
        val side = minOf(w, h)
        val left = (w - side) / 2
        val top = (h - side) / 2
        fun luma(x: Float, y: Float): Float {
            val px = (left + x * side).toInt().coerceIn(0, w - 1)
            val py = (top + y * side).toInt().coerceIn(0, h - 1)
            val c = bitmap.getPixel(px, py)
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
        }
        val cell = 1f / GRID / 3f
        val raw = FloatArray(GRID * COLUMNS) { i ->
            val r = i / COLUMNS
            val c = i % COLUMNS
            val x = dotX(r, c)
            val y = dotY(r)
            var sum = 0f
            for (dy in -1..1) for (dx in -1..1) sum += luma((x + dx * cell).coerceIn(0f, 0.999f), (y + dy * cell).coerceIn(0f, 0.999f))
            sum / 9f
        }
        // Stretch the picture's own range, so a dim cover still has a full set of dot sizes.
        val sorted = raw.sorted()
        val low = sorted[sorted.size / 50]
        val high = sorted[sorted.size - 1 - sorted.size / 50]
        val range = high - low
        if (range < 0.12f) raw
        else FloatArray(raw.size) { ((raw[it] - low) / range).coerceIn(0f, 1f) }
    }
}.getOrNull()

/**
 * A mix's cover, like a daily mix in black and white: the lead track's picture as a halftone
 * of white dots (the brighter, the bigger), Echo's mark in the corner, "MIX n" across the bottom.
 * The picture is read once and remembered; nothing moves except a short settle when it arrives.
 */
@Composable
fun MixCover(index: Int, thumbnail: String?, size: Dp, corner: Dp = 12.dp) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(corner)
    // In a colour theme the print is in its colours; the dots are always the light part.
    val palette = Ink.palette
    val paper = if (!palette.colored) CoverInk else if (palette.light) lerp(palette.accent, Color.Black, 0.35f) else palette.raised
    val dots = if (!palette.colored) Color.White else if (palette.light) palette.background else palette.accent
    val placeholder = remember(index) { placeholderTone(index) }
    var tone by remember(thumbnail) { mutableStateOf(thumbnail?.let { synchronized(halftones) { halftones[it] } }) }
    val arrive = remember(thumbnail) { Animatable(if (tone != null) 1f else 0f) }
    LaunchedEffect(thumbnail) {
        if (thumbnail == null || tone != null) return@LaunchedEffect
        val loaded = loadHalftone(context.applicationContext, thumbnail) ?: return@LaunchedEffect
        synchronized(halftones) { halftones[thumbnail] = loaded }
        tone = loaded
        arrive.animateTo(1f, tween(450))
    }

    Box(Modifier.size(size).clip(shape).background(paper).border(0.75.dp, Color.White.copy(alpha = 0.08f), shape)) {
        Canvas(Modifier.fillMaxSize()) {
            val pitch = this.size.width / GRID
            val maxRadius = pitch * 0.56f
            val dot = dots.copy(alpha = 0.82f)
            val target = tone
            val t = arrive.value
            for (r in 0 until GRID) {
                for (c in 0 until COLUMNS) {
                    val i = r * COLUMNS + c
                    val v = if (target == null) placeholder[i] else placeholder[i] + (target[i] - placeholder[i]) * t
                    // The dot's area follows the brightness, as in print.
                    val radius = maxRadius * sqrt(v.coerceIn(0f, 1f))
                    if (radius < 0.35f) continue
                    drawCircle(dot, radius = radius, center = Offset(dotX(r, c) * this.size.width, dotY(r) * this.size.height))
                }
            }
            // Darker towards the bottom, so the name reads over any picture.
            drawRect(Brush.verticalGradient(0.45f to Color.Transparent, 1f to paper.copy(alpha = 0.92f)))
            drawEchoMark(Offset(this.size.width * 0.075f, this.size.width * 0.075f), this.size.width * 0.12f)
        }
        // From dp, not sp: the lettering is part of the picture and must not grow with the phone's font size.
        val letters = with(LocalDensity.current) { (size * (30f / DESIGN_SIZE)).toSp() }
        Text(
            "MIX ${index + 1}",
            color = Color.White,
            fontSize = letters,
            lineHeight = letters,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.05).em,
            maxLines = 1,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = size * 0.075f, bottom = size * 0.06f),
        )
    }
}

/** Echo's mark, small: a dot sending an arc of sound to each side. [at] is its top-left corner. */
private fun DrawScope.drawEchoMark(at: Offset, width: Float) {
    val center = Offset(at.x + width / 2, at.y + width / 2)
    drawCircle(Color.White, radius = width * 0.12f, center = center)
    val stroke = width * 0.09f
    for ((radius, alpha) in listOf(width * 0.3f to 0.9f, width * 0.48f to 0.5f)) {
        val topLeft = Offset(center.x - radius, center.y - radius)
        val arc = Size(radius * 2, radius * 2)
        val style = Stroke(width = stroke, cap = StrokeCap.Round)
        drawArc(Color.White.copy(alpha = alpha), -42f, 84f, useCenter = false, topLeft = topLeft, size = arc, style = style)
        drawArc(Color.White.copy(alpha = alpha), 138f, 84f, useCenter = false, topLeft = topLeft, size = arc, style = style)
    }
}
