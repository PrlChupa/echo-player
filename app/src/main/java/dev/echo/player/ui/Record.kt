package dev.echo.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The colours of the record: black in the plain themes, in a colour theme a deep shade of it; the label stands out on both. */
internal class RecordColors(palette: Palette) {
    val disc = when {
        !palette.colored -> VinylBlack
        palette.light -> lerp(palette.text, Color.Black, 0.15f)
        else -> lerp(palette.background, palette.accent, 0.16f)
    }
    val label = when {
        palette.light && !palette.colored -> palette.background
        palette.light -> lerp(palette.accent, Color.White, 0.55f)
        else -> palette.accent
    }
    val mark = if (palette.colored) lerp(disc, Color.Black, 0.3f) else VinylBlack
}

/**
 * The disc: grooves with light resting on them, and a label with Echo's sign, whose dot is the
 * spindle. No cover: YouTube's are too small to be shown this big.
 */
@Composable
internal fun Record(angle: () -> Float, modifier: Modifier) {
    val palette = Ink.palette
    val colors = remember(palette) { RecordColors(palette) }
    Box(
        modifier.shadow(24.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black).clip(CircleShape).background(colors.disc),
        contentAlignment = Alignment.Center,
    ) {
        // What doesn't turn: the grooves look the same all around, and light stays where the lamp is.
        Box(
            // Kept as a picture: it needn't be drawn anew for every frame of the label over it.
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
                val r = size.minDimension / 2
                val middle = Offset(size.width / 2, size.height / 2)
                val label = r * LABEL
                val line = 1.dp.toPx()
                val groove = Brush.radialGradient(
                    0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.30f), 0.9f to Color.Transparent, 1f to Color.Transparent,
                    center = middle, radius = 3.dp.toPx(), tileMode = TileMode.Repeated,
                )
                fun light(alpha: Float) = Color.White.copy(alpha = alpha)
                val sheen = Brush.sweepGradient(
                    0f to light(0.10f), 0.05f to light(0.03f), 0.13f to light(0.02f), 0.40f to light(0.02f), 0.47f to light(0.10f),
                    0.53f to light(0.10f), 0.60f to light(0.02f), 0.80f to light(0.02f), 0.90f to light(0.17f), 1f to light(0.10f),
                    center = middle,
                )
                onDrawBehind {
                    drawCircle(sheen)
                    drawCircle(groove, radius = (r + label) / 2, style = Stroke(r - label - 6.dp.toPx()))
                    // Wider gaps, as between songs.
                    for (at in SongGaps) drawCircle(Color.Black.copy(alpha = 0.35f), radius = label + (r - label) * at, style = Stroke(2 * line))
                    drawCircle(light(0.14f), radius = r - line / 2, style = Stroke(line))
                }
            },
        )
        Box(
            Modifier
                .fillMaxSize(LABEL)
                // The label is drawn once into a layer of its own, and only that layer is turned.
                .graphicsLayer {
                    rotationZ = angle()
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithCache {
                    val label = size.minDimension / 2
                    val stroke = Stroke(label * 0.085f, cap = StrokeCap.Round)
                    onDrawBehind {
                        drawCircle(colors.label, label)
                        drawCircle(colors.mark.copy(alpha = 0.18f), label * 0.93f, style = Stroke(1.dp.toPx()))
                        // Echo's sign, as on the icon: a dot and three rings going out from it.
                        drawCircle(colors.mark, label * 0.115f)
                        for ((k, alpha) in SignRings.withIndex()) {
                            val ring = label * (0.28f + 0.2f * k)
                            drawArc(
                                colors.mark.copy(alpha = alpha), -50f, 100f, false,
                                Offset(center.x - ring, center.y - ring), Size(ring * 2, ring * 2), style = stroke,
                            )
                        }
                        drawCircle(Color(0xFFD8D8DC), label * 0.05f)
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

/** The label's part of the record. */
private const val LABEL = 0.32f
private val SongGaps = floatArrayOf(0.17f, 0.38f, 0.56f, 0.79f)
private val SignRings = floatArrayOf(1f, 0.6f, 0.3f)
private val VinylBlack = Color(0xFF111113)
