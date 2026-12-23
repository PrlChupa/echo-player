package dev.echo.player.ui

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposePaint
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlin.math.ceil

/** What may lie over what in the app, from the bottom up. A scene is drawn only on the topmost of them. */
enum class SceneLayer { Tabs, Artist, Player, Page }

/**
 * The living backgrounds of the colour themes: fireflies in the forest, stars at night, petals for
 * sakura (the drawing is in Scenes.kt). All of them share one clock, so the pages and the player show
 * the same moment, and a page sliding over another one brings the same sky.
 */
object Scenery {
    /** Chosen in settings, kept by [dev.echo.player.Settings]. */
    var on by mutableStateOf(false)

    /** Seconds the scenes have lived. Read only while drawing: a frame redraws and nothing recomposes. */
    internal var seconds by mutableFloatStateOf(START)

    /** The opaque layers that have come in all the way and hide everything under them. */
    private val covers = mutableStateListOf<SceneLayer>()

    /** Whether [mode] has a scene to show now. Your own picture wins over it. */
    fun shows(mode: ThemeMode = Ink.mode): Boolean = on && mode >= ThemeMode.Forest && BackdropImage.path == null

    /** Whether something opaque lies over all of [layer]: drawing there would be for nothing. */
    internal fun hidden(layer: SceneLayer): Boolean = covers.any { it > layer }

    internal fun cover(layer: SceneLayer) {
        covers += layer
    }

    internal fun uncover(layer: SceneLayer) {
        covers -= layer
    }

    /**
     * Whether the scenes may move: only where someone sees it, and never against the phone's own wish
     * to rest. Otherwise the scene stands still, as a picture.
     */
    internal fun moves(shown: Boolean, resumed: Boolean, animations: Boolean, saving: Boolean, dialog: Boolean): Boolean =
        shown && resumed && animations && !saving && !dialog

    /** A phone that has enough to do already: there the scenes are off until asked for. */
    fun weakPhone(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        if (manager.isLowRamDevice) return true
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return weakMemory(memory.totalMem)
    }

    /** Less than 3 GB. The system keeps some for itself, so a phone sold with 3 GB tells about 2.7. */
    internal fun weakMemory(bytes: Long): Boolean = bytes < 2_600L * 1024 * 1024

    /** Far enough in that nothing is just being born on the first frame. */
    private const val START = 40f
}

/**
 * Moves the scenes, about 30 pictures a second on any screen: everything in them is slow. One for the
 * whole app. [dialog]: a dialog is open and the app behind it is blurred, anew for every picture.
 */
@Composable
internal fun SceneClock(dialog: Boolean) {
    // Without a scene there is nothing to watch either.
    if (!Scenery.shows()) return
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // Follows "remove animations" in the phone's settings, as Compose's own animations do.
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    val saving by batterySaver()
    val run = Scenery.moves(
        shown = true,
        resumed = state.isAtLeast(Lifecycle.State.RESUMED),
        animations = motion?.scaleFactor != 0f,
        saving = saving,
        dialog = dialog,
    )
    LaunchedEffect(run) {
        if (!run) return@LaunchedEffect
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (last != 0L) Scenery.seconds += ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            // Not asking for frames in between lets the screen rest too.
            delay(SCENE_GAP_MS)
        }
    }
}

/** With the wait for the next frame it comes to 33 ms at 60, 90 and 120 Hz alike. */
private const val SCENE_GAP_MS = 28L

/** Whether the phone is saving its battery now. */
@Composable
private fun batterySaver(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    return produceState(power?.isPowerSaveMode == true, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                value = power?.isPowerSaveMode == true
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // It may have changed between the first look and now.
        value = power?.isPowerSaveMode == true
        awaitDispose { context.unregisterReceiver(receiver) }
    }
}

/** The scene of the current theme, filling its place on [layer]; nothing for the plain themes or when turned off. */
@Composable
internal fun Scene(layer: SceneLayer, modifier: Modifier = Modifier) {
    val seen by remember(layer) { derivedStateOf { !Scenery.hidden(layer) } }
    if (!seen) return
    Crossfade(Ink.mode.takeIf { Scenery.shows(it) }, modifier, tween(600), label = "scene") { mode ->
        if (mode == null) return@Crossfade
        val art = remember(mode) { sceneOf(mode, Ink.paletteOf(mode), PhoneKit()) } ?: return@Crossfade
        // A layer of its own: a frame redraws the scene, not the lists and texts over it.
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer { clip = true }
                .drawBehind { with(art) { paint(Scenery.seconds) } },
        )
    }
}

/** While [settled], the opaque [layer] this is called from hides the scenes under it. */
@Composable
internal fun CoversScenes(layer: SceneLayer, settled: Boolean) {
    DisposableEffect(layer, settled) {
        if (settled) Scenery.cover(layer)
        onDispose { if (settled) Scenery.uncover(layer) }
    }
}

/** The same for a page that slides in and out: settled from the end of the one to the start of the other. */
@Composable
internal fun AnimatedVisibilityScope.CoversScenes(layer: SceneLayer) = CoversScenes(
    layer,
    settled = transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible,
)

/** The same for the player: it covers the pages once its sheet is all the way up. */
@Composable
internal fun PlayerCoversScenes(sheet: PlayerSheetState) {
    val up by remember(sheet) { derivedStateOf { sheet.offset.value <= 0f } }
    CoversScenes(SceneLayer.Player, up)
}

private class PhoneKit : SceneKit {
    override fun paint(): Paint =
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG).asComposePaint()

    private val cloth = android.graphics.Paint().apply {
        isDither = true
        color = android.graphics.Color.WHITE
    }

    override fun draw(canvas: Canvas, cloth: Cloth, size: Size) {
        val native = canvas.nativeCanvas
        // Before Android 10 the graphics chip isn't given triangles: they simply wouldn't show.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || !native.isHardwareAccelerated) triangles(native, cloth)
        else small(native, cloth, size)
    }

    private fun triangles(canvas: android.graphics.Canvas, c: Cloth) = canvas.drawVertices(
        android.graphics.Canvas.VertexMode.TRIANGLES,
        c.points.size, c.points, 0,
        null, 0,
        c.colors, 0,
        c.indices, 0, c.indices.size,
        cloth,
    )

    private var picture: Bitmap? = null
    private var brush: android.graphics.Canvas? = null
    private val place = RectF()
    private val stretch = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

    /** The triangles drawn by the processor into a small picture, then stretched: they are soft anyway. */
    private fun small(canvas: android.graphics.Canvas, c: Cloth, size: Size) {
        val w = ceil(size.width / SMALLER).toInt()
        val h = ceil(size.height / SMALLER).toInt()
        if (w <= 0 || h <= 0) return
        val bitmap = picture?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                picture = it
                brush = android.graphics.Canvas(it).apply { scale(1f / SMALLER, 1f / SMALLER) }
            }
        bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
        brush?.let { triangles(it, c) }
        place.set(0f, 0f, w * SMALLER, h * SMALLER)
        canvas.drawBitmap(bitmap, null, place, stretch)
    }

    private companion object {
        const val SMALLER = 8f
    }
}
