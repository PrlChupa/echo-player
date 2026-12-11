package dev.echo.player.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.pow

/** One neutral ramp, true black at the bottom for OLED. The only "accent" is white. */
object Ink {
    val Black = Color(0xFF000000)
    val Raised = Color(0xFF0C0C0D)
    val Surface = Color(0xFF151516)
    val SurfaceHigh = Color(0xFF1F1F21)
    val SurfaceHighest = Color(0xFF2A2A2C)
    val Hairline = Color(0x17FFFFFF)

    val Text = Color(0xFFF5F5F7)
    val TextSecondary = Color(0xFFA1A1A6)
    val TextMuted = Color(0xFF6C6C70)

    val Error = Color(0xFFE5706A)
}

private val Colors = darkColorScheme(
    primary = Ink.Text,
    onPrimary = Ink.Black,
    primaryContainer = Ink.SurfaceHigh,
    onPrimaryContainer = Ink.Text,
    secondary = Ink.TextSecondary,
    onSecondary = Ink.Black,
    secondaryContainer = Ink.SurfaceHigh,
    onSecondaryContainer = Ink.Text,
    tertiary = Ink.TextSecondary,
    background = Ink.Black,
    onBackground = Ink.Text,
    surface = Ink.Black,
    onSurface = Ink.Text,
    surfaceVariant = Ink.Surface,
    onSurfaceVariant = Ink.TextSecondary,
    surfaceContainerLowest = Ink.Black,
    surfaceContainerLow = Ink.Raised,
    surfaceContainer = Ink.Surface,
    surfaceContainerHigh = Ink.SurfaceHigh,
    surfaceContainerHighest = Ink.SurfaceHighest,
    surfaceTint = Color.Transparent,
    outline = Ink.SurfaceHighest,
    outlineVariant = Ink.Hairline,
    error = Ink.Error,
    onError = Ink.Black,
    scrim = Color(0xCC000000),
)

private val Type = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp),
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.6).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
        bodyLarge = t.bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = t.bodyMedium.copy(letterSpacing = 0.1.sp),
        bodySmall = t.bodySmall.copy(letterSpacing = 0.2.sp),
        labelMedium = t.labelMedium.copy(letterSpacing = 0.3.sp),
        labelSmall = t.labelSmall.copy(fontSize = 11.sp, letterSpacing = 0.3.sp),
    )
}

/** Tabular figures, so times don't jitter while they count. */
val Figures = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun EchoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type, content = content)
}

/**
 * Springs in Apple's terms: damping ratio (1 = no overshoot) and response in seconds.
 * Bounce is kept for things that follow momentum or answer a deliberate action.
 */
object Motion {
    private fun stiffness(response: Float) = (2 * PI / response).pow(2).toFloat()

    fun <T> smooth(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = stiffness(0.38f))
    fun <T> quick(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = stiffness(0.22f))
    fun <T> sheet(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.86f, stiffness = stiffness(0.32f))
    fun <T> lively(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.72f, stiffness = stiffness(0.4f))
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = stiffness(0.1f))
}

/** Shrinks a little the moment a finger lands, springs back on release. */
@Composable
fun Modifier.pressScale(source: MutableInteractionSource, pressed: Float = 0.96f): Modifier {
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        if (isPressed) Motion.press() else Motion.lively(),
        label = "press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** A tap target without Android's ripple: it answers with scale instead. */
@Composable
fun Modifier.tappable(
    pressed: Float = 0.96f,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return pressScale(source, pressed).then(
        if (onLongClick != null) {
            Modifier.combinedClickable(source, indication = null, onLongClick = onLongClick, onClick = onClick)
        } else {
            Modifier.clickable(source, indication = null, onClick = onClick)
        }
    )
}

/** Covers are shown in black and white, like everything else. */
val Grayscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** Height of the floating glass chrome, so lists can scroll under it and still end above it. */
val LocalBottomInset = compositionLocalOf { 0.dp }

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatTotal(seconds: Long): String {
    val minutes = seconds / 60
    return if (minutes >= 60) "${minutes / 60} ч ${minutes % 60} мин" else "$minutes мин"
}

fun tracksCount(n: Int): String {
    val word = when {
        n % 100 in 11..14 -> "треков"
        n % 10 == 1 -> "трек"
        n % 10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "$n $word"
}

val ScreenPadding: Dp = 20.dp
