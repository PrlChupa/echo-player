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
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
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
import androidx.compose.ui.unit.lerp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Degrees a second at full speed: slow enough to read the cover, clearly turning. */
private const val SPIN_SPEED = 24f
/** How quickly the record gains and loses speed (1/s): it coasts to a stop on pause. */
private const val SPIN_EASE = 2.2f
/** The time arc reaches this far above and below the record's right-hand point. */
internal const val ARC_HALF_DEG = 38f
/** Upright, the arc hangs under the record and reaches this far to each side of its lowest point. */
internal const val PORTRAIT_ARC_HALF_DEG = 48f

/** How the full player looks: the cover as a record that spins, or as a plain square. */
enum class PlayerLook {
    Vinyl, Classic;

    companion object {
        /** The look saved under [name]; the record until one was picked. */
        fun of(name: String?): PlayerLook = entries.find { it.name == name } ?: Vinyl
    }
}

/** The look picked for the full player, saved by [dev.echo.player.Settings]. */
object PlayerStyle {
    var look by mutableStateOf(PlayerLook.Vinyl)
}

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
        Scene(SceneLayer.Player, Modifier.fillMaxSize())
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
            TimeArc(s, preview, onPreview, onSeek, ArcPlace(centerX, centerY, arcRadius, middle = 0f, half = ARC_HALF_DEG)) { shownMs ->
                val end = ARC_HALF_DEG * PI.toFloat() / 180f
                val x = centerX + arcRadius * cos(end) - 10.dp
                ArcTime(shownMs, Modifier.absoluteOffset(x, centerY + arcRadius * sin(end) + 10.dp))
                ArcTime(s.durationMs, Modifier.absoluteOffset(x, centerY - arcRadius * sin(end) - 26.dp))
            }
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

/**
 * Where the record hangs on an upright screen. It is centred, partly off the top edge when the
 * screen is short, with the time arc under it; everything else goes below [bottom]. With the words
 * opened up it rises until only its lower edge and the arc are left.
 */
internal class UprightRecord(width: Dp, height: Dp, topInset: Dp, bottomInset: Dp) {
    val radius = minOf(width * 0.45f, height * 0.25f, 240.dp)
    val arcRadius = radius + 18.dp

    /** The record's centre with the words opened up: the arc's ends come right under the buttons. */
    val liftedY = topInset + PlayerTopBarHeight + 12.dp - arcRadius * cos(PORTRAIT_ARC_HALF_DEG * PI.toFloat() / 180f)

    /** Its centre otherwise: the whole disc if a few lines of words still fit under it, else as much as leaves them room. */
    val restY = run {
        val words = maxOf(120.dp, height * 0.2f)
        val roomy = height - bottomInset - UprightControls - words - ArcFoot - arcRadius
        minOf(topInset + 8.dp + radius, roomy).coerceAtLeast(liftedY)
    }

    /** The end of the arc's room, for a record centred at [centerY]. */
    fun bottom(centerY: Dp): Dp = centerY + arcRadius + ArcFoot
}

/** The row of small buttons at the top of the upright player. */
internal val PlayerTopBarHeight = 48.dp
/** Under the arc: the knob at its largest and a little air. */
private val ArcFoot = 14.dp
/** What the title and the two rows of buttons take under the record; the words get the rest. */
private val UprightControls = 212.dp

/**
 * The full player as a record on an upright phone: the disc on top with the track's time as an arc
 * under it, then [title], the [words] and the [controls]. [wordsOpen] lifts the record off the
 * screen to give the words its place.
 */
@Composable
internal fun VinylUpright(
    s: PlayerUiState,
    preview: Float?,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    wordsOpen: Boolean,
    readout: @Composable (shown: Boolean) -> Unit,
    topBar: @Composable () -> Unit,
    title: @Composable () -> Unit,
    words: @Composable (Modifier) -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
) {
    val item = s.current ?: return
    val spin = rememberSpin(turning = s.isPlaying && !s.isBuffering)
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val lift by animateFloatAsState(if (wordsOpen) 1f else 0f, Motion.smooth(), label = "lift")
    // While the time is dragged the record, or the words in its place, step back for the big figures.
    val away by animateFloatAsState(if (preview != null) 0.35f else 1f, Motion.smooth(), label = "away")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val place = remember(maxWidth, maxHeight, topInset, bottomInset) {
            UprightRecord(maxWidth, maxHeight, topInset, bottomInset)
        }
        val centerX = width / 2
        val centerY = lerp(place.restY, place.liftedY, lift)
        val bottom = place.bottom(centerY)

        Smoke(item.mediaId, spin::smoke, Modifier.fillMaxSize())
        Scene(SceneLayer.Player, Modifier.fillMaxSize())
        Record(
            item.mediaMetadata.artworkUri,
            angle = spin::angle,
            modifier = Modifier
                .absoluteOffset(centerX - place.radius, centerY - place.radius)
                .oversized(place.radius * 2)
                .graphicsLayer { alpha = away },
        )
        // The clock and the icons of the status bar stay readable over the disc in any theme.
        Box(
            Modifier
                .fillMaxWidth()
                .height(topInset + 20.dp)
                .drawBehind { drawRect(Brush.verticalGradient(listOf(Ink.Background.copy(alpha = 0.85f), Ink.Background.copy(alpha = 0f)))) },
        )
        Box(
            Modifier.fillMaxWidth().height(bottom - ArcFoot).padding(top = topInset),
            contentAlignment = Alignment.Center,
        ) { readout(!wordsOpen) }

        val arc = ArcPlace(centerX, centerY, place.arcRadius, middle = 90f, half = PORTRAIT_ARC_HALF_DEG)
        TimeArc(s, preview, onPreview, onSeek, arc) { shownMs ->
            // In the corners the arc leaves as it curves away, just under its ends.
            val side = (centerX - place.arcRadius * sin(PORTRAIT_ARC_HALF_DEG * PI.toFloat() / 180f) - 14.dp).coerceAtLeast(12.dp)
            val inner = (centerX - side - 44.dp).coerceAtLeast(0.dp) / (place.arcRadius + 12.dp)
            val y = centerY + (place.arcRadius + 12.dp) * sqrt((1f - inner * inner).coerceAtLeast(0f)) + 2.dp
            ArcTime(shownMs, Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(side, y))
            ArcTime(s.durationMs, Modifier.align(AbsoluteAlignment.TopRight).absoluteOffset(-side, y))
        }

        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxHeight()
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(top = bottom, bottom = bottomInset + 8.dp)
                .padding(horizontal = 28.dp),
        ) {
            title()
            Spacer(Modifier.height(4.dp))
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                words(Modifier.fillMaxSize().graphicsLayer { alpha = if (wordsOpen) away else 1f })
                readout(wordsOpen)
            }
            Spacer(Modifier.height(4.dp))
            controls()
        }
        Box(Modifier.padding(top = topInset)) { topBar() }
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

/** The shortest time between two pictures of the record: no more than about 72 of them a second. */
private const val MIN_FRAME_NANOS = 13_300_000L

/**
 * Whether the record is redrawn at the frame that starts at [now], [last] being its previous one. A slow turn
 * gains nothing from a 90 or 120 Hz screen, so there it takes every second frame: evenly, not in bursts.
 */
internal fun frameDue(last: Long, now: Long): Boolean = last == 0L || now - last >= MIN_FRAME_NANOS

/**
 * The clock of the record: runs only while something moves. The frames stop by themselves in the
 * background and with the screen off, and a closed player isn't composed at all. With animations
 * removed in the phone's settings the record stands still, as Compose's own endless animations do.
 */
@Composable
private fun rememberSpin(turning: Boolean): Spin {
    val spin = remember { Spin() }
    LaunchedEffect(turning) {
        val motion = currentCoroutineContext()[MotionDurationScale]
        var last = 0L
        while (turning || spin.speed > 0f) {
            if (motion?.scaleFactor == 0f) {
                spin.speed = 0f
                snapshotFlow { motion.scaleFactor }.first { it > 0f }
                last = 0L
            }
            val now = withFrameNanos { it }
            if (!frameDue(last, now)) continue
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
                // The cover is drawn once into a layer of its own, and only that layer is turned.
                .graphicsLayer {
                    rotationZ = angle()
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .padding(RecordRim)
                .clip(CircleShape)
                .background(Color(0xFF1C1C1E)),
        )
        // What doesn't turn: the grooves look the same all around, and light stays where the lamp is.
        Box(
            // Kept as a picture too: a dozen circles needn't be drawn anew for every frame under them.
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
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

/**
 * 0..1 along the arc for an angle in degrees from its middle (positive: clockwise). The track runs
 * counter-clockwise: from the bottom up beside the record, from left to right under it.
 */
internal fun arcProgress(degrees: Float, half: Float = ARC_HALF_DEG): Float = ((half - degrees) / (2 * half)).coerceIn(0f, 1f)

/** The angle of [progress] along the arc: [arcProgress] the other way. */
internal fun arcDegrees(progress: Float, half: Float = ARC_HALF_DEG): Float = half - progress.coerceIn(0f, 1f) * 2 * half

/** Where the time arc lies: around a centre, [half] degrees each way from [middle] (0: straight right, 90: down). */
internal data class ArcPlace(val centerX: Dp, val centerY: Dp, val radius: Dp, val middle: Float, val half: Float) {
    /** The angle of ([dx], [dy]) from the centre, counted from the arc's middle, in −180..180. */
    fun degrees(dx: Float, dy: Float): Float {
        val d = atan2(dy, dx) * 180f / PI.toFloat() - middle
        return if (d < -180f) d + 360f else if (d > 180f) d - 360f else d
    }
}

/** Whether a finger that moved by [move] from [at] (counted from the centre) goes along the arc, not across it. */
internal fun alongArc(at: Offset, move: Offset): Boolean =
    abs(at.x * move.y - at.y * move.x) >= abs(at.x * move.x + at.y * move.y)

/** The colour of the time already played and of the knob. */
private val ArcInk get() = Ink.Accent

/**
 * The track's time around the record, with a knob that is dragged along it. The player itself is
 * closed by pulling it down, so away from the knob the arc takes only a tap or a finger that
 * moves along it; one that moves across it is left to the player.
 */
@Composable
private fun TimeArc(
    s: PlayerUiState,
    preview: Float?,
    onPreview: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    place: ArcPlace,
    times: @Composable BoxScope.(shownMs: Long) -> Unit,
) {
    var held by remember { mutableStateOf(false) }
    val show by rememberUpdatedState(onPreview)
    val seek by rememberUpdatedState(onSeek)
    val ready by rememberUpdatedState(s.durationMs > 0)
    val knob by animateFloatAsState(if (held) 10f else 6f, Motion.quick(), label = "knob")
    val thickness by animateFloatAsState(if (held) 5f else 3.5f, Motion.quick(), label = "arc")
    val shown = preview ?: (s.positionMs.toFloat() / s.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    val played by rememberUpdatedState(shown)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(place) {
                val center = Offset(place.centerX.toPx(), place.centerY.toPx())
                val radius = place.radius.toPx()
                fun degrees(p: Offset) = place.degrees(p.x - center.x, p.y - center.y)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val off = abs(hypot(down.position.x - center.x, down.position.y - center.y) - radius)
                    if (!ready || off > 26.dp.toPx() || abs(degrees(down.position)) > place.half + 5f) return@awaitEachGesture
                    val a = (place.middle + arcDegrees(played, place.half)) * PI.toFloat() / 180f
                    val knobAt = Offset(center.x + radius * cos(a), center.y + radius * sin(a))
                    var start = down
                    if ((down.position - knobAt).getDistance() > 26.dp.toPx()) {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed) return@awaitEachGesture
                            if (!change.pressed) {
                                change.consume()
                                seek(arcProgress(degrees(change.position), place.half))
                                return@awaitEachGesture
                            }
                            val move = change.position - down.position
                            if (move.getDistance() < viewConfiguration.touchSlop) continue
                            if (!alongArc(down.position - center, move)) return@awaitEachGesture
                            start = change
                            break
                        }
                    }
                    start.consume()
                    held = true
                    try {
                        var at = arcProgress(degrees(start.position), place.half)
                        show(at)
                        val finished = drag(down.id) { change ->
                            change.consume()
                            at = arcProgress(degrees(change.position), place.half)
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
            val r = place.radius.toPx()
            val center = Offset(place.centerX.toPx(), place.centerY.toPx())
            val from = place.middle + place.half
            val topLeft = Offset(center.x - r, center.y - r)
            val box = Size(r * 2, r * 2)
            val stroke = Stroke(thickness.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Ink.Text.copy(alpha = 0.2f), from, -2 * place.half, false, topLeft, box, style = stroke)
            drawArc(ArcInk, from, -shown * 2 * place.half, false, topLeft, box, style = stroke)
            val a = (place.middle + arcDegrees(shown, place.half)) * PI.toFloat() / 180f
            drawCircle(ArcInk, knob.dp.toPx(), Offset(center.x + r * cos(a), center.y + r * sin(a)))
        }
        times((shown * s.durationMs).toLong())
    }
}

/** A small time at an end of the arc. */
@Composable
private fun ArcTime(ms: Long, modifier: Modifier) {
    Text(formatTime(ms), style = MaterialTheme.typography.labelSmall.merge(Figures), color = Ink.TextSecondary, modifier = modifier)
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
    // Thinner when a living scene shares the place: stars shouldn't drown in it.
    val thick by animateFloatAsState(if (Scenery.shows()) 0.5f else 1f, Motion.smooth(), label = "smokeOverScene")
    val start = remember(seed) { abs(seed.hashCode() % 1000).toFloat() }
    val light = Ink.palette.light
    // A layer of its own: the smoke's every frame redraws the smoke, not the texts and buttons over it.
    Canvas(modifier.graphicsLayer()) {
        drawRect(Ink.Background)
        if (image == null) return@Canvas
        val t = seconds() + start
        fun layer(scale: Float, mirrored: Boolean, dx: Float, dy: Float, turn: Float, alpha: Float) {
            // Always bigger than the window, whatever its shape, with room to drift. The picture is
            // wide, so on an upright screen it lies on its side: less of it is stretched away.
            val upright = size.height > size.width
            val across = if (upright) image.height else image.width
            val down = if (upright) image.width else image.height
            val fit = maxOf(size.width / across, size.height / down) * scale
            withTransform({
                translate(size.width / 2 + dx * size.width, size.height / 2 + dy * size.height)
                rotate(if (upright) turn + 90f else turn, Offset.Zero)
                scale(if (mirrored) -fit else fit, fit, Offset.Zero)
                translate(-image.width / 2f, -image.height / 2f)
            }) {
                drawImage(
                    image,
                    dstSize = IntSize(image.width, image.height),
                    alpha = alpha * appear * thick,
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
