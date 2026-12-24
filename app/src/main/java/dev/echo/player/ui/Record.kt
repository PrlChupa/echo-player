package dev.echo.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The vinyl around the picture: black in the plain themes, in a colour theme a very deep shade of it. */
internal fun vinylOf(palette: Palette): Color = when {
    !palette.colored -> VinylBlack
    palette.light -> lerp(palette.text, Color.Black, 0.62f)
    else -> lerp(palette.background, palette.accent, 0.07f)
}

/**
 * The disc: the picture of the theme (RecordArt.kt) pressed into the vinyl, the grooves and the light
 * resting on them. No cover: YouTube's are too small to be shown this big.
 */
@Composable
internal fun Record(angle: () -> Float, modifier: Modifier) {
    val palette = Ink.palette
    val mode = recordOf(Ink.mode, Ink.systemLight)
    Box(modifier.shadow(24.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black).clip(CircleShape).background(vinylOf(palette))) {
        Box(
            Modifier
                .fillMaxSize()
                // The picture is drawn once into a layer of its own, and only that layer is turned.
                .graphicsLayer {
                    rotationZ = angle()
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithCache {
                    val radius = size.minDimension / 2 * PICTURE
                    val round = Path().apply { addOval(Rect(size.center, radius)) }
                    onDrawBehind { clipPath(round) { recordArt(mode, radius) } }
                },
        )
        // What doesn't turn: the grooves look the same all around, and light stays where the lamp is.
        Box(
            // Kept as a picture too: it needn't be drawn anew for every frame under it.
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
                val r = size.minDimension / 2
                val middle = size.center
                val line = 1.dp.toPx()
                val edge = r * PICTURE
                fun light(alpha: Float) = Color.White.copy(alpha = alpha)
                val sheen = Brush.sweepGradient(
                    0f to light(0.08f), 0.05f to light(0.03f), 0.13f to light(0f), 0.40f to light(0f), 0.47f to light(0.08f),
                    0.53f to light(0.08f), 0.60f to light(0f), 0.80f to light(0f), 0.90f to light(0.15f), 1f to light(0.08f),
                    center = middle,
                )
                onDrawBehind {
                    // Faint over the picture, clear on the bare vinyl.
                    var at = edge * 0.10f
                    while (at < edge) {
                        drawCircle(Color.Black.copy(alpha = 0.055f), at, style = Stroke(line))
                        at += 3 * line
                    }
                    while (at < r - 2 * line) {
                        drawCircle(Color.Black.copy(alpha = 0.45f), at, style = Stroke(line))
                        at += 2.5f * line
                    }
                    drawCircle(sheen)
                    drawCircle(Color.Black.copy(alpha = 0.45f), edge, style = Stroke(1.5f * line))
                    drawCircle(light(0.14f), r - line / 2, style = Stroke(line))
                    // The spindle.
                    drawCircle(VinylBlack, 6.dp.toPx())
                    drawCircle(Color(0xFFD8D8DC), 3.5.dp.toPx())
                }
            },
        )
    }
}

/**
 * Room around the record: the living scene fades out before the time arc, so its waves, branches
 * and rays don't run across that line. It is whole again [reach] further out.
 */
@Composable
internal fun Clearing(centerX: Dp, centerY: Dp, arcRadius: Dp, reach: Dp) {
    if (!Scenery.shows()) return
    val color = Ink.Background
    Box(
        Modifier.fillMaxSize().drawWithCache {
            val inner = (arcRadius + 12.dp).toPx()
            val outer = inner + reach.toPx()
            val stops = Array(7) { k ->
                val f = k / 6f
                (inner + (outer - inner) * f) / outer to color.copy(alpha = 1f - f * f * (3 - 2 * f))
            }
            val center = Offset(centerX.toPx(), centerY.toPx())
            val fade = Brush.radialGradient(0f to color, *stops, center = center, radius = outer)
            onDrawBehind { drawCircle(fade, outer, center) }
        },
    )
}

/** The picture's part of the record; the rest is the rim. */
private const val PICTURE = 0.87f
private val VinylBlack = Color(0xFF0B0B0D)
