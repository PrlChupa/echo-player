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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The launch moment: the Echo mark sends one pulse of sound out through its three arcs, then
 * steps towards you and dissolves into the app. Drawn at the size and place of Android's own
 * launch icon (288dp for a 108-unit icon without its own background), so it continues what is already on screen: the ground of the theme and the mark of its icon
 * (LaunchScreen.kt).
 * About 0.9 s; it doesn't block touches longer than that.
 */
@Composable
fun LaunchIntro(onDone: () -> Unit) {
    val pulse = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val theme = recordOf(Ink.mode, Ink.systemLight)
    val mark = painterResource(layersOf(theme).second)
    val rings = ringsOf(theme)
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
            .background(Ink.Background),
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
            // The point gives the pulse first: the whole mark takes a small breath around it.
            val breath = 1f + 0.05f * bump(p, at = 0.08f, width = 0.18f)
            scale(breath, Offset(41f * u, 54f * u)) {
                with(mark) { draw(size) }
                // Then the arcs light up one after another, outwards, over the ones in the picture.
                RADII.forEachIndexed { i, radius ->
                    val r = radius * u
                    drawArc(
                        color = rings.copy(alpha = bump(p, at = 0.3f + i * 0.2f, width = 0.28f)),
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
}

/** The radius of each arc in icon units, as in the launcher icons. */
private val RADII = listOf(14f, 24f, 34f)

/** The arcs of a theme's mark lit: their colour. The first is always at its brightest, so it stays. */
private fun ringsOf(theme: ThemeMode): Color = when (theme) {
    ThemeMode.Dark, ThemeMode.System -> Color.White
    ThemeMode.Light -> Color(0xFF1D1D1F)
    ThemeMode.Forest -> Color(0xFF9BE37A)
    ThemeMode.Night -> Color(0xFFC3D0FF)
    ThemeMode.Aurora -> Color(0xFF5CF2B0)
    ThemeMode.Ember -> Color(0xFFFFD9A0)
    ThemeMode.Ocean -> Color(0xFF1255A8)
    ThemeMode.Latte -> Color(0xFF6E4025)
    ThemeMode.Sakura -> Color(0xFFB02E58)
}

/** 0 away from [at], rising to 1 at [at]: a soft triangle [width] wide. */
private fun bump(p: Float, at: Float, width: Float): Float {
    val d = abs(p - at) / (width / 2)
    return if (d >= 1f) 0f else (1f - d).let { it * it * (3 - 2 * it) }
}
