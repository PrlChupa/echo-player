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
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

/** Dark (true black, for OLED), light, or whatever the phone uses. */
enum class ThemeMode { Dark, Light, System }

/** One neutral ramp. The only "accent" is its far end: white on dark, black on light. */
class Palette(
    val light: Boolean,
    val background: Color,
    val raised: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val surfaceHighest: Color,
    val hairline: Color,
    val text: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val error: Color,
    /** The very end of the ramp: pure white on dark, pure black on light. */
    val bright: Color,
    /** What glass is tinted with, and its dense stand-in where nothing blurs. */
    val glassTint: Color,
    val glassSolid: Color,
) {
    companion object {
        val Dark = Palette(
            light = false,
            background = Color(0xFF000000),
            raised = Color(0xFF0C0C0D),
            surface = Color(0xFF151516),
            surfaceHigh = Color(0xFF1F1F21),
            surfaceHighest = Color(0xFF2A2A2C),
            hairline = Color(0x17FFFFFF),
            text = Color(0xFFF5F5F7),
            textSecondary = Color(0xFFA1A1A6),
            textMuted = Color(0xFF6C6C70),
            error = Color(0xFFE5706A),
            bright = Color.White,
            glassTint = Color(0xFF141416).copy(alpha = 0.58f),
            glassSolid = Color(0xEB121214),
        )

        /** Apple's light grey ramp: white paper, slightly grey cards, near-black ink. */
        val Light = Palette(
            light = true,
            background = Color(0xFFFFFFFF),
            raised = Color(0xFFF5F5F7),
            surface = Color(0xFFF0F0F2),
            surfaceHigh = Color(0xFFE8E8ED),
            surfaceHighest = Color(0xFFDCDCE1),
            // As clear on white as the dark theme's white line is on black.
            hairline = Color(0x21000000),
            text = Color(0xFF1D1D1F),
            textSecondary = Color(0xFF6E6E73),
            textMuted = Color(0xFFA1A1A6),
            error = Color(0xFFD13B30),
            bright = Color.Black,
            glassTint = Color(0xFFF5F5F8).copy(alpha = 0.5f),
            glassSolid = Color(0xF2F0F0F4),
        )
    }
}

/**
 * The colors of the moment. Every value is read from state, so switching the theme redraws
 * whatever uses them: callers just write `Ink.Text`.
 */
object Ink {
    /** Chosen in settings. */
    var mode by mutableStateOf(ThemeMode.Dark)
    /** Whether the phone itself is in light mode; matters for [ThemeMode.System]. */
    var systemLight by mutableStateOf(false)

    val palette: Palette
        get() = when (mode) {
            ThemeMode.Dark -> Palette.Dark
            ThemeMode.Light -> Palette.Light
            ThemeMode.System -> if (systemLight) Palette.Light else Palette.Dark
        }

    val Background get() = palette.background
    val Raised get() = palette.raised
    val Surface get() = palette.surface
    val SurfaceHigh get() = palette.surfaceHigh
    val SurfaceHighest get() = palette.surfaceHighest
    val Hairline get() = palette.hairline

    val Text get() = palette.text
    val TextSecondary get() = palette.textSecondary
    val TextMuted get() = palette.textMuted
    val Bright get() = palette.bright

    val Error get() = palette.error
}

private fun colorsOf(p: Palette) = (if (p.light) lightColorScheme() else darkColorScheme()).copy(
    primary = p.text,
    onPrimary = p.background,
    primaryContainer = p.surfaceHigh,
    onPrimaryContainer = p.text,
    secondary = p.textSecondary,
    onSecondary = p.background,
    secondaryContainer = p.surfaceHigh,
    onSecondaryContainer = p.text,
    tertiary = p.textSecondary,
    background = p.background,
    onBackground = p.text,
    surface = p.background,
    onSurface = p.text,
    surfaceVariant = p.surface,
    onSurfaceVariant = p.textSecondary,
    surfaceContainerLowest = p.background,
    surfaceContainerLow = p.raised,
    surfaceContainer = p.surface,
    surfaceContainerHigh = p.surfaceHigh,
    surfaceContainerHighest = p.surfaceHighest,
    surfaceTint = Color.Transparent,
    outline = p.surfaceHighest,
    outlineVariant = p.hairline,
    error = p.error,
    onError = p.background,
    scrim = if (p.light) Color(0x66000000) else Color(0xCC000000),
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
    // Follows the phone switching between light and dark while Echo is open.
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    androidx.compose.runtime.SideEffect { Ink.systemLight = !systemDark }
    val palette = Ink.palette
    val colors = remember(palette) { colorsOf(palette) }
    MaterialTheme(colorScheme = colors, typography = Type, content = content)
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

fun formatTotal(seconds: Long): String = S.duration(seconds / 60)

fun tracksCount(n: Int): String = S.tracks(n)

val ScreenPadding: Dp = 20.dp
