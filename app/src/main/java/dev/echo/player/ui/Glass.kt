package dev.echo.player.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/** The content layer that glass surfaces blur. */
val LocalHaze = staticCompositionLocalOf<HazeState?> { null }

/**
 * On light the blur is smaller and the tint thinner: frosted white over a white page is just
 * white, so the covers underneath have to keep their shapes to show there is glass at all.
 */
private fun glassStyle(p: Palette) = HazeBlurStyle {
    blurRadius(if (p.light) 16.dp else 30.dp)
    backgroundColor(p.background)
    colorEffects(listOf(HazeColorEffect.tint(p.glassTint)))
    noiseFactor(if (p.light) 0.03f else 0.05f)
}

/**
 * The edge of the material. On dark it's light catching the top edge and fading down; on light
 * the same edge in ink, so white glass on a white page still has an outline.
 */
private fun rimOf(p: Palette) = if (p.light) {
    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.08f)))
} else {
    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.04f)))
}

/** On light: light pooled along the top and a faint shade below, so it reads as thick glass. */
private val LightSheen = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.6f),
    0.45f to Color.Transparent,
    1f to Color.Black.copy(alpha = 0.04f),
)

/**
 * Frosted glass over whatever scrolls underneath (Android 12+ blurs for real;
 * older versions get a dense tint). The rim reads as the edge of the material.
 */
@Composable
fun Modifier.glass(shape: Shape): Modifier {
    val haze = LocalHaze.current
    val palette = Ink.palette
    val style = remember(palette) { glassStyle(palette) }
    val rim = remember(palette) { rimOf(palette) }
    val clipped = clip(shape)
    val material = if (haze != null) {
        clipped.hazeBlur(input = HazeInput.Sources(haze), style = style)
    } else {
        clipped.background(palette.glassSolid)
    }
    return material.finish(palette, rim, shape)
}

/**
 * Glass over a backdrop that is already blurred: the app behind a dialog. The blur is done, so
 * only the tint is left to lay on; before Android 12 nothing blurs and the dense tint stands in.
 */
@Composable
fun Modifier.glassOverBlur(shape: Shape): Modifier {
    val palette = Ink.palette
    val rim = remember(palette) { rimOf(palette) }
    val tint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) palette.glassTint else palette.glassSolid
    return clip(shape).background(tint).finish(palette, rim, shape)
}

/** The sheen (on light) and the rim: what makes a tinted shape read as a thick pane. */
private fun Modifier.finish(palette: Palette, rim: Brush, shape: Shape): Modifier {
    val lit = if (palette.light) background(LightSheen) else this
    return lit.border(if (palette.light) 1.dp else 0.75.dp, rim, shape)
}
