package dev.echo.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The launch moment: the Echo mark sends one pulse of sound out through its three arcs, then
 * steps towards you and dissolves into the app. Drawn at the size and place of Android's own
 * launch icon (288dp for a 108-unit icon without its own background), so it continues what is already on screen.
 * About 0.9 s; it doesn't block touches longer than that.
 */
@Composable
fun LaunchIntro(onDone: () -> Unit) {
    val pulse = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        pulse.animateTo(1f, tween(560, easing = LinearEasing))
        launch { exit.animateTo(1f, Motion.smooth()) }
        // Hand the screen back as soon as the fade is mostly done.
        kotlinx.coroutines.delay(260)
        onDone()
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - exit.value }
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier
                .size(288.dp)
                .graphicsLayer {
                    val s = 1f + 0.12f * exit.value
                    scaleX = s
                    scaleY = s
                },
        ) {
            val u = size.width / 108f // icon units → pixels
            val p = pulse.value
            // The dot gives the pulse first.
            val dotPop = bump(p, at = 0.08f, width = 0.18f)
            drawCircle(Color.White, radius = 6f * u * (1f + 0.25f * dotPop), center = Offset(41f * u, 54f * u))
            // Then the arcs light up one after another, outwards.
            ARCS.forEachIndexed { i, (radius, base) ->
                val flash = bump(p, at = 0.3f + i * 0.2f, width = 0.28f)
                val alpha = (base + (1f - base) * flash).coerceIn(0f, 1f)
                val r = radius * u
                drawArc(
                    color = Color.White.copy(alpha = alpha),
                    startAngle = -50f,
                    sweepAngle = 100f,
                    useCenter = false,
                    topLeft = Offset(41f * u - r, 54f * u - r),
                    size = Size(r * 2, r * 2),
                    style = Stroke(width = 5f * u, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/** Radius in icon units and resting brightness of each arc, as in the launcher icon. */
private val ARCS = listOf(14f to 1f, 24f to 0.6f, 34f to 0.3f)

/** 0 away from [at], rising to 1 at [at]: a soft triangle [width] wide. */
private fun bump(p: Float, at: Float, width: Float): Float {
    val d = abs(p - at) / (width / 2)
    return if (d >= 1f) 0f else (1f - d).let { it * it * (3 - 2 * it) }
}
