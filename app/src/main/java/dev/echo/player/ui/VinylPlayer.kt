package dev.echo.player.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Degrees a second at full speed: slow enough to read the cover, clearly turning. */
private const val SPIN_SPEED = 24f
/** How quickly the record gains and loses speed (1/s): it coasts to a stop on pause. */
private const val SPIN_EASE = 2.2f
/** The time arc reaches this far above and below the record's right-hand point. */
internal const val ARC_HALF_DEG = 38f

/**
 * The full player with the phone on its side: the cover is a record that spins, partly off the
 * left edge, the track's time is an arc around it, grey smoke drifts behind, and [content] (the
 * title, the words and the buttons) is on the right.
 */
@Composable
internal fun VinylPlayer(
    s: PlayerUiState,
    preview: Float?,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    readout: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val item = s.current ?: return
    HideSystemBars()
    val spin = rememberSpin(turning = s.isPlaying && !s.isBuffering)
    Box(Modifier.fillMaxSize()) {
        Smoke(item.mediaId, spin::smoke, Modifier.fillMaxSize())
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val radius = minOf(maxHeight * 0.58f, maxWidth * 0.34f)
            val centerX = radius * 0.34f
            val centerY = maxHeight / 2
            val arcRadius = radius + 20.dp
            val textStart = centerX + arcRadius + 36.dp

            val away by animateFloatAsState(if (preview != null) 0.35f else 1f, Motion.smooth(), label = "away")
            Box(Modifier.width(centerX + radius).fillMaxHeight()) {
                Record(
                    item.mediaMetadata.artworkUri,
                    angle = spin::angle,
                    modifier = Modifier
                        .absoluteOffset(centerX - radius, centerY - radius)
                        .oversized(radius * 2)
                        // While the time is dragged the record steps back and the time takes its place.
                        .graphicsLayer { alpha = away },
                )
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { readout() }
            }
            TimeArc(s, preview, onPreview, onSeek, centerX, centerY, arcRadius)
            Column(
                Modifier
                    .absoluteOffset(x = textStart)
                    .width(minOf(maxWidth - textStart, 640.dp))
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Right))
                    .padding(end = 20.dp, top = 14.dp, bottom = 10.dp),
            ) { content() }
        }
    }
}

/** The whole screen for the record; the bars come back with a swipe from the edge, and for good on leaving. */
@Composable
private fun HideSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** A square bigger than the room it's given, laid from its own corner: the record runs off the window's edge. */
private fun Modifier.oversized(side: Dp): Modifier = layout { measurable, _ ->
    val px = side.roundToPx()
    val placeable = measurable.measure(Constraints.fixed(px, px))
    layout(0, 0) { placeable.place(0, 0) }
}

/** Turns the record and moves the smoke. Read only while drawing, so a frame redraws and nothing recomposes. */
internal class Spin {
    var angle by mutableFloatStateOf(0f)
    /** Seconds of smoke. */
    var smoke by mutableFloatStateOf(0f)
    var speed = 0f

    /** One step of [dt] seconds: the speed eases to where it should be, and the angle follows. */
    fun step(dt: Float, turning: Boolean) {
        val target = if (turning) SPIN_SPEED else 0f
        speed += (target - speed) * (dt * SPIN_EASE).coerceAtMost(1f)
        if (!turning && speed < 0.2f) speed = 0f
        angle = (angle + speed * dt) % 360f
        // The smoke lives with the music: it slows down with the record.
        smoke += dt * speed / SPIN_SPEED
    }
}

/** The clock of the record: runs only while something moves; the frames stop by themselves in the background. */
@Composable
private fun rememberSpin(turning: Boolean): Spin {
    val spin = remember { Spin() }
    LaunchedEffect(turning) {
        var last = 0L
        while (turning || spin.speed > 0f) {
            val now = withFrameNanos { it }
            if (last != 0L) spin.step(((now - last) / 1e9f).coerceIn(0f, 0.25f), turning)
            last = now
        }
    }
    return spin
}

/** The disc: black grooves around the cover, light resting on them, the spindle in the middle. */
@Composable
private fun Record(cover: Any?, angle: () -> Float, modifier: Modifier) {
    Box(modifier.shadow(24.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black).clip(CircleShape).background(VinylBlack)) {
        AsyncImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = Grayscale,
            filterQuality = FilterQuality.Medium,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { rotationZ = angle() }
                .padding(RecordRim)
                .clip(CircleShape)
                .background(Color(0xFF1C1C1E)),
        )
        // What doesn't turn: the grooves look the same all around, and light stays where the lamp is.
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val r = size.minDimension / 2
                val rim = RecordRim.toPx()
                val step = 2.dp.toPx()
                val sheen = Brush.sweepGradient(
                    0f to Color.White.copy(alpha = 0.02f),
                    0.08f to Color.White.copy(alpha = 0.16f),
                    0.17f to Color.White.copy(alpha = 0.02f),
                    0.42f to Color.White.copy(alpha = 0.02f),
                    0.56f to Color.White.copy(alpha = 0.12f),
                    0.68f to Color.White.copy(alpha = 0.02f),
                    1f to Color.White.copy(alpha = 0.02f),
                )
                onDrawBehind {
                    drawCircle(sheen, radius = r - rim / 2, style = Stroke(rim))
                    var at = r - rim + step
                    var i = 0
                    while (at < r - 1.dp.toPx()) {
                        // Every few grooves a wider gap, as between songs.
                        val a = if (i % 7 == 3) 0.6f else 0.32f
                        drawCircle(Color.Black.copy(alpha = a), radius = at, style = Stroke(1.dp.toPx()))
                        at += step
                        i++
                    }
                    drawCircle(Color.Black.copy(alpha = 0.55f), radius = r - rim, style = Stroke(2.dp.toPx()))
                    drawCircle(Color.White.copy(alpha = 0.10f), radius = r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
                    // The spindle.
                    drawCircle(VinylBlack, radius = 6.dp.toPx())
                    drawCircle(Color(0xFFD8D8DC), radius = 3.5.dp.toPx())
                }
            },
        )
    }
}

private val RecordRim = 22.dp
private val VinylBlack = Color(0xFF08080A)

/** 0..1 along the arc for an angle in degrees (0: straight right, positive: down); the track starts at the bottom. */
internal fun arcProgress(degrees: Float): Float = ((ARC_HALF_DEG - degrees) / (2 * ARC_HALF_DEG)).coerceIn(0f, 1f)

/** The angle of [progress] along the arc: [arcProgress] the other way. */
internal fun arcDegrees(progress: Float): Float = ARC_HALF_DEG - progress.coerceIn(0f, 1f) * 2 * ARC_HALF_DEG

/** The track's time around the record: from the bottom up, with a knob that is dragged along it. */
@Composable
private fun TimeArc(
    s: PlayerUiState,
    preview: Float?,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    centerX: Dp,
    centerY: Dp,
    radius: Dp,
) {
    var held by remember { mutableStateOf(false) }
    val show by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    val ready by rememberUpdatedState(s.durationMs > 0)
    val knob by animateFloatAsState(if (held) 10f else 6f, Motion.quick(), label = "knob")
    val thickness by animateFloatAsState(if (held) 5f else 3.5f, Motion.quick(), label = "arc")
    val shown = preview ?: (s.positionMs.toFloat() / s.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(centerX, centerY, radius) {
                val center = Offset(centerX.toPx(), centerY.toPx())
                fun degrees(p: Offset) = atan2(p.y - center.y, p.x - center.x) * 180f / PI.toFloat()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val off = abs(hypot(down.position.x - center.x, down.position.y - center.y) - radius.toPx())
                    if (!ready || off > 26.dp.toPx() || abs(degrees(down.position)) > ARC_HALF_DEG + 5f) return@awaitEachGesture
                    down.consume()
                    held = true
                    try {
                        var at = arcProgress(degrees(down.position))
                        show(at)
                        val finished = drag(down.id) { change ->
                            change.consume()
                            at = arcProgress(degrees(change.position))
                            show(at)
                        }
                        if (finished) seek(at)
                    } finally {
                        show(null)
                        held = false
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = radius.toPx()
            val center = Offset(centerX.toPx(), centerY.toPx())
            val topLeft = Offset(center.x - r, center.y - r)
            val box = Size(r * 2, r * 2)
            val stroke = Stroke(thickness.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Ink.Text.copy(alpha = 0.2f), -ARC_HALF_DEG, 2 * ARC_HALF_DEG, false, topLeft, box, style = stroke)
            drawArc(Ink.Accent, ARC_HALF_DEG, -shown * 2 * ARC_HALF_DEG, false, topLeft, box, style = stroke)
            val a = arcDegrees(shown) * PI.toFloat() / 180f
            drawCircle(Ink.Accent, knob.dp.toPx(), Offset(center.x + r * cos(a), center.y + r * sin(a)))
        }
        val end = ARC_HALF_DEG * PI.toFloat() / 180f
        val x = centerX + radius * cos(end) - 10.dp
        val style = MaterialTheme.typography.labelSmall.merge(Figures)
        Text(
            formatTime((shown * s.durationMs).toLong()),
            style = style, color = Ink.TextSecondary,
            modifier = Modifier.absoluteOffset(x, centerY + radius * sin(end) + 10.dp),
        )
        Text(
            formatTime(s.durationMs),
            style = style, color = Ink.TextSecondary,
            modifier = Modifier.absoluteOffset(x, centerY - radius * sin(end) - 26.dp),
        )
    }
}

/**
 * Grey smoke: one picture of it, made once, drawn twice, each copy drifting its own way, so the
 * whole keeps changing without a shader running. Every track
 * starts from its own place in it.
 */
@Composable
private fun Smoke(seed: String, seconds: () -> Float, modifier: Modifier) {
    val picture by produceState(SmokeTexture.ready) {
        if (value == null) value = withContext(Dispatchers.Default) { SmokeTexture.get() }
    }
    val image = picture
    val appear by animateFloatAsState(if (image != null) 1f else 0f, Motion.smooth(), label = "smoke")
    val start = remember(seed) { abs(seed.hashCode() % 1000).toFloat() }
    val light = Ink.palette.light
    Canvas(modifier) {
        drawRect(Ink.Background)
        if (image == null) return@Canvas
        val t = seconds() + start
        fun layer(scale: Float, mirrored: Boolean, dx: Float, dy: Float, turn: Float, alpha: Float) {
            // Always bigger than the window, whatever its shape, with room to drift.
            val fit = maxOf(size.width / image.width, size.height / image.height) * scale
            withTransform({
                translate(size.width / 2 + dx * size.width, size.height / 2 + dy * size.height)
                rotate(turn, Offset.Zero)
                scale(if (mirrored) -fit else fit, fit, Offset.Zero)
                translate(-image.width / 2f, -image.height / 2f)
            }) {
                drawImage(
                    image,
                    dstSize = IntSize(image.width, image.height),
                    alpha = alpha * appear,
                    // White smoke on black; on the light theme the same smoke as shade.
                    colorFilter = Ink.palette.smoke ?: if (light) SmokeShade else null,
                    filterQuality = FilterQuality.Low,
                )
            }
        }
        layer(1.55f, false, 0.10f * sin(t / 17f), 0.08f * cos(t / 23f), 6f * sin(t / 41f), if (light) 0.16f else 0.30f)
        layer(1.8f, true, 0.12f * cos(t / 19f), 0.09f * sin(t / 13f), -8f * sin(t / 31f), if (light) 0.12f else 0.22f)
    }
}

private val SmokeShade by lazy { androidx.compose.ui.graphics.ColorFilter.tint(Color(0xFF1D1D1F)) }

/** The picture of smoke: noise folded into itself, white with the smoke in its transparency. */
internal object SmokeTexture {
    const val WIDTH = 480
    const val HEIGHT = 300

    @Volatile var ready: ImageBitmap? = null
        private set

    fun get(): ImageBitmap = ready ?: synchronized(this) {
        ready ?: draw().asImageBitmap().also { ready = it }
    }

    private fun draw(): Bitmap {
        val pixels = IntArray(WIDTH * HEIGHT) { i ->
            val a = (density(i % WIDTH / 110f, i / WIDTH / 110f) * 255).toInt().coerceIn(0, 255)
            (a shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }

    /** 0..1, how thick the smoke is there: noise whose own coordinates are bent by noise, twice. */
    internal fun density(x: Float, y: Float): Float {
        val qx = fbm(x, y)
        val qy = fbm(x + 5.2f, y + 1.3f)
        val rx = fbm(x + 3.2f * qx + 1.7f, y + 3.2f * qy + 9.2f)
        val ry = fbm(x + 3.2f * qx + 8.3f, y + 3.2f * qy + 2.8f)
        val v = fbm(x + 3.4f * rx, y + 3.4f * ry)
        val s = ((v - 0.28f) / 0.5f).coerceIn(0f, 1f)
        return s * s * (3 - 2 * s)
    }

    private fun fbm(x: Float, y: Float): Float {
        var sum = 0f
        var amp = 0.5f
        var px = x
        var py = y
        repeat(4) {
            sum += amp * noise(px, py)
            px = px * 2.03f + 17.1f
            py = py * 2.01f + 4.7f
            amp *= 0.5f
        }
        return sum / 0.9375f
    }

    private fun noise(x: Float, y: Float): Float {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3 - 2 * fx)
        val uy = fy * fy * (3 - 2 * fy)
        val a = hash(ix, iy)
        val b = hash(ix + 1, iy)
        val c = hash(ix, iy + 1)
        val d = hash(ix + 1, iy + 1)
        return (a + (b - a) * ux) * (1 - uy) + (c + (d - c) * ux) * uy
    }

    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFF) / 65535f
    }
}
