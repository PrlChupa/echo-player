package dev.echo.player.ui

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Window
import androidx.activity.compose.LocalActivity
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
import androidx.compose.ui.preferredFrameRate
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlin.math.abs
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

    /** Whether the scenes are drawn as often as the screen can show; off while the battery is low. */
    internal var fast by mutableStateOf(false)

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

    /** At a fifth of the battery and less, unless it is being charged, the scenes move thriftily. */
    internal fun lowBattery(level: Int, scale: Int, charging: Boolean): Boolean =
        !charging && level >= 0 && scale > 0 && level * 100 <= LOW_PERCENT * scale

    /**
     * The refresh rate to ask the screen for: its fastest up to 120, among [rates] of its present
     * resolution. 0 (the phone decides) if it has nothing above 60.
     */
    internal fun wantedRate(rates: List<Float>): Float =
        rates.filter { it < 121f }.maxOrNull()?.takeIf { it > 61f } ?: 0f

    private const val LOW_PERCENT = 20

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
 * Which of the screen's frames the scenes are drawn on. All of them, as long as they come evenly. On a
 * phone that can't keep up some come late, and that is what looks jerky, not a lower rate: then every
 * second frame is taken, or every third, but evenly. After a while it tries all of them again.
 */
internal class FramePace {
    /** 1: every frame; 2: every second one. */
    var every = 1
        private set
    private val gaps = LongArray(WINDOW)
    private var count = 0
    private var unevenRuns = 0
    private var last = 0L
    /** From one frame of the screen to the next. */
    private var beat = 0L
    private var retryAt = 0L
    private var patience = RETRY_NANOS

    /** Whether to draw on the frame that starts at [now]. */
    fun due(now: Long): Boolean {
        if (last == 0L) {
            last = now
            return true
        }
        if (every > 1 && now >= retryAt) {
            every = 1
            count = 0
            unevenRuns = 0
        }
        val gap = now - last
        if (every > 1 && gap < every * beat - beat / 2) return false
        last = now
        // The app stood still for a moment: that says nothing about drawing.
        if (gap > PAUSE_NANOS) count = 0 else gaps[count++] = gap
        if (count == WINDOW) judge(now)
        return true
    }

    private fun judge(now: Long) {
        count = 0
        gaps.sort()
        val typical = gaps[WINDOW / 2]
        val uneven = gaps.count { abs(it - typical) > typical * 3 / 10 }
        if (uneven * 4 < WINDOW) {
            unevenRuns = 0
            return
        }
        // Once may be a page being opened; twice in a row is the phone.
        if (++unevenRuns < 2) return
        unevenRuns = 0
        if (every == 1) beat = gaps[WINDOW / 10]
        if ((every + 1) * beat > LONGEST_NANOS) return
        if (every == 1) {
            retryAt = now + patience
            patience = (patience * 2).coerceAtMost(RETRY_NANOS * 16)
        }
        every++
    }

    private companion object {
        const val WINDOW = 60
        const val PAUSE_NANOS = 200_000_000L
        /** Never fewer than about 30 a second. */
        const val LONGEST_NANOS = 35_000_000L
        const val RETRY_NANOS = 30_000_000_000L
    }
}

/**
 * Moves the scenes: on every frame of the screen, up to 120 a second, and about 30 a second while the
 * battery is low. One for the whole app. [dialog]: a dialog is open and the app behind it is blurred,
 * anew for every picture.
 */
@Composable
internal fun SceneClock(dialog: Boolean) {
    // Without a scene there is nothing to watch either.
    if (!Scenery.shows()) return
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // Follows "remove animations" in the phone's settings, as Compose's own animations do.
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    val power by batteryPower()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    val animations = motion?.scaleFactor != 0f
    val thrifty = power.low
    val run = Scenery.moves(shown = true, resumed = resumed, animations = animations, saving = power.saving, dialog = dialog)
    // Not given back for a dialog: the screen would change its rate twice for nothing.
    FastScreen(Scenery.moves(shown = true, resumed = resumed, animations = animations, saving = power.saving, dialog = false) && !thrifty)
    LaunchedEffect(run, thrifty) {
        if (!run) return@LaunchedEffect
        val pace = FramePace()
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (!thrifty && !pace.due(now)) continue
            if (last != 0L) Scenery.seconds += ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            // Not asking for frames in between lets the screen rest too. Counted from the start of this
            // frame, however late it got here: otherwise a busy moment would skip one more.
            if (thrifty) delay(SCENE_GAP_MS - ((System.nanoTime() - now) / 1_000_000).coerceIn(0, SCENE_GAP_MS))
        }
    }
}

/** With the wait for the next frame it comes to 33 ms at 60, 90 and 120 Hz alike. */
private const val SCENE_GAP_MS = 28L

/** Asks the screen for its fastest rate while [on]: many phones keep an app at 60 until it asks. */
@Composable
private fun FastScreen(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, on) {
        if (on) {
            @Suppress("DEPRECATION") // Its replacement needs Android 11.
            val display = window.windowManager.defaultDisplay
            val mode = display.mode
            val rates = display.supportedModes
                .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
                .map { it.refreshRate }
            window.ask(Scenery.wantedRate(rates))
            Scenery.fast = true
        }
        onDispose {
            if (on) {
                Scenery.fast = false
                window.ask(0f)
            }
        }
    }
}

private fun Window.ask(rate: Float) {
    if (attributes.preferredRefreshRate != rate) attributes = attributes.apply { preferredRefreshRate = rate }
}

/** [saving]: the phone's battery saver is on. [low]: a fifth of the battery or less, and not charging. */
private data class Power(val saving: Boolean, val low: Boolean)

@Composable
private fun batteryPower(): State<Power> {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.getSystemService(PowerManager::class.java) }
    return produceState(Power(manager?.isPowerSaveMode == true, low = false), manager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                value = Power(
                    saving = manager?.isPowerSaveMode == true,
                    low = if (intent.action == Intent.ACTION_BATTERY_CHANGED) intent.batteryLow() else value.low,
                )
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply { addAction(Intent.ACTION_BATTERY_CHANGED) }
        // The battery's last news is kept by the system and comes at once.
        val battery = ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        value = Power(manager?.isPowerSaveMode == true, battery?.batteryLow() ?: value.low)
        awaitDispose { context.unregisterReceiver(receiver) }
    }
}

private fun Intent.batteryLow(): Boolean = Scenery.lowBattery(
    level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
    scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1),
    charging = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
)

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
                // Newer screens set their rate by what is drawn (Android 15); this one is asked in FastScreen too.
                .then(if (Scenery.fast) Modifier.preferredFrameRate(120f) else Modifier)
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
