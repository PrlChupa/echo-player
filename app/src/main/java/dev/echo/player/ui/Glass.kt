package dev.echo.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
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

private val GlassStyle = HazeBlurStyle {
    blurRadius(30.dp)
    backgroundColor(Ink.Black)
    colorEffects(listOf(HazeColorEffect.tint(Color(0xFF141416).copy(alpha = 0.58f))))
    noiseFactor(0.05f)
}

/** Light catching the top edge of the material, fading toward the bottom. */
private val Rim = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.04f)))

/**
 * Frosted glass over whatever scrolls underneath (Android 12+ blurs for real;
 * older versions get a dense tint). A bright rim reads as the edge of the material.
 */
@Composable
fun Modifier.glass(shape: Shape): Modifier {
    val haze = LocalHaze.current
    val clipped = clip(shape)
    val material = if (haze != null) {
        clipped.hazeBlur(input = HazeInput.Sources(haze), style = GlassStyle)
    } else {
        clipped.background(Color(0xEB121214))
    }
    return material.border(0.75.dp, Rim, shape)
}
