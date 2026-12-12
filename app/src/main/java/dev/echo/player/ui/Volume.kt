package dev.echo.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Media volume in steps 0..[max], as the phone counts it. Muting remembers the level it came
 * from, so the speaker button brings the sound back where it was.
 */
class VolumeLevels(val max: Int, level: Int) {
    var level: Int = level.coerceIn(0, max)
        private set
    private var beforeMute: Int = if (this.level > 0) this.level else (max / 2).coerceAtLeast(1)

    val fraction: Float get() = if (max == 0) 0f else level.toFloat() / max
    val muted: Boolean get() = level == 0

    /** Sets the level from a position along the bar, 0..1. */
    fun setFraction(f: Float): Int = set((f.coerceIn(0f, 1f) * max).roundToInt())

    fun set(value: Int): Int {
        level = value.coerceIn(0, max)
        if (level > 0) beforeMute = level
        return level
    }

    fun toggleMute(): Int = if (muted) set(beforeMute) else { level = 0; 0 }

    /** The volume changed outside the app, e.g. with the phone's buttons. */
    fun sync(value: Int) {
        set(value)
    }
}

/**
 * The phone's own media volume, the same one its buttons change: the bar follows the buttons
 * and the buttons follow the bar.
 */
@Composable
fun VolumeRow(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(AudioManager::class.java) } ?: return
    if (audio.isVolumeFixed) return
    val levels = remember {
        VolumeLevels(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
    // Bumped whenever the level changes, so the bar redraws.
    var version by remember { mutableIntStateOf(0) }

    DisposableEffect(audio) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (now != levels.level) {
                    levels.sync(now)
                    version++
                }
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun apply(level: Int) {
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) }
        version++
    }

    // Read through version, so the row redraws whenever the level changes.
    val fraction = version.let { levels.fraction }
    val muted = version.let { levels.muted }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .tappable(pressed = 0.85f) { apply(levels.toggleMute()) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (muted) AppIcons.VolumeOff else AppIcons.VolumeDown,
                if (muted) "Вернуть звук" else "Выключить звук",
                Modifier.size(20.dp),
                tint = Ink.TextSecondary,
            )
        }
        VolumeBar(
            fraction = fraction,
            onChange = { f ->
                val before = levels.level
                if (levels.setFraction(f) != before) apply(levels.level)
            },
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            Icon(AppIcons.VolumeUp, null, Modifier.size(20.dp), tint = Ink.TextSecondary)
        }
    }
}

/** Thin bar like the time scrubber; the volume changes while you drag, not after. */
@Composable
private fun VolumeBar(fraction: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val current by rememberUpdatedState(fraction)
    val change by rememberUpdatedState(onChange)
    val thickness by animateDpAsState(if (drag != null) 8.dp else 4.dp, Motion.quick(), label = "volume")
    val shown = drag ?: fraction

    BoxWithConstraints(
        modifier
            .height(36.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = current },
                    onDragEnd = { drag = null },
                    onDragCancel = { drag = null },
                ) { c, dx ->
                    c.consume()
                    val next = ((drag ?: current) + dx / size.width).coerceIn(0f, 1f)
                    drag = next
                    change(next)
                }
            }
            .pointerInput(Unit) { detectTapGestures { change((it.x / size.width).coerceIn(0f, 1f)) } },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(thickness)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Color.White.copy(alpha = 0.16f), cornerRadius = r)
            drawRoundRect(
                Color.White.copy(alpha = if (drag != null) 1f else 0.7f),
                topLeft = Offset.Zero,
                size = Size(size.width * shown, size.height),
                cornerRadius = r,
            )
        }
    }
}
