package dev.echo.player.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// The drawing of the living backgrounds, and nothing else: no Android here, so the same file also
// draws on a computer, where the pictures can be looked at and measured. The clock, the switch and
// the composable are in Scenery.kt.

/** What a phone and a computer do differently. One per scene: it may keep a picture between frames. */
internal interface SceneKit {
    /** A new paint that dithers: a wide faint light would show as rings otherwise. */
    fun paint(): Paint

    /** Draws [cloth] on a place of [size]. */
    fun draw(canvas: Canvas, cloth: Cloth, size: Size)
}

/** One scene. It keeps what it draws with, so a frame leaves next to nothing for the garbage collector. */
internal abstract class SceneArt(protected val p: Palette, protected val kit: SceneKit) {
    /** The moment [t], in seconds. The same moment is always the same picture. */
    abstract fun DrawScope.paint(t: Float)
}

/** The scene of [mode]; null for the plain themes. */
internal fun sceneOf(mode: ThemeMode, palette: Palette, kit: SceneKit): SceneArt? = when (mode) {
    ThemeMode.Forest -> ForestScene(palette, kit)
    ThemeMode.Night -> NightScene(palette, kit)
    ThemeMode.Aurora -> AuroraScene(palette, kit)
    ThemeMode.Ember -> EmberScene(palette, kit)
    ThemeMode.Ocean -> OceanScene(palette, kit)
    ThemeMode.Latte -> LatteScene(palette, kit)
    ThemeMode.Sakura -> SakuraScene(palette, kit)
    ThemeMode.Dark, ThemeMode.Light, ThemeMode.System -> null
}

// ---- What the scenes are made of ----

/** One of many: where it is and how it differs from the others, 0..1 each. */
internal class Mote(random: Random) {
    val x = random.nextFloat()
    val y = random.nextFloat()
    val size = random.nextFloat()
    val pace = random.nextFloat()
    val phase = random.nextFloat()
}

internal fun motes(count: Int, seed: Int): List<Mote> = Random(seed).let { r -> List(count) { Mote(r) } }

private const val TAU = (2 * PI).toFloat()

/** The fraction part, for something that starts over. */
internal fun wrap(v: Float): Float = v - floor(v)

/** 0 at both ends of a life, 1 in the middle of it: appears and goes without a jump. */
internal fun breath(life: Float, edge: Float = 0.2f): Float {
    val v = (minOf(life, 1f - life) / edge).coerceIn(0f, 1f)
    return v * v * (3 - 2 * v)
}

/**
 * How many of [all] there are on a screen of this many dp: [all] on a desktop window, about half on
 * a phone either way up. Fewer, but not by the whole difference in area: a phone is looked at closer.
 */
internal fun crowd(all: Int, widthDp: Float, heightDp: Float): Int =
    (all * (widthDp * heightDp / (1280f * 800f)).pow(0.6f)).roundToInt().coerceIn(1, all)

private fun DrawScope.crowd(all: Int): Int = crowd(all, size.width / density, size.height / density)

/**
 * The scenes were composed for a wide window. An upright phone shows an upright cut of one as tall as
 * itself: this is the width of the whole, so waves and curtains keep their proportions.
 */
private val DrawScope.whole: Float get() = maxOf(size.width, size.height * 1.6f)

/** What wide lights and wanderings are measured by: between the screen's width and the [whole]'s. */
private val DrawScope.reach: Float get() = sqrt(size.width * whole)

/** A soft light of one colour, made once and then only moved and stretched. */
private class Light(color: Color, kit: SceneKit) {
    val paint: Paint = kit.paint().apply {
        shader = RadialGradientShader(
            center = Offset.Zero,
            radius = UNIT,
            colors = listOf(color, color.copy(alpha = 0.42f), color.copy(alpha = 0.1f), color.copy(alpha = 0f)),
            colorStops = listOf(0f, 0.35f, 0.7f, 1f),
        )
    }

    companion object {
        const val UNIT = 100f
    }
}

private fun DrawScope.glow(light: Light, x: Float, y: Float, radius: Float, alpha: Float) {
    if (alpha <= 0.004f || radius <= 0f) return
    light.paint.alpha = alpha.coerceAtMost(1f)
    val k = radius / Light.UNIT
    drawIntoCanvas {
        it.save()
        it.translate(x, y)
        it.scale(k, k)
        it.drawCircle(Offset.Zero, Light.UNIT, light.paint)
        it.restore()
    }
}

/**
 * Pieces of cloth, [sheets] of them, each [cols] by [rows] points with a colour of their own, smooth in
 * between: light that bends can't be made of straight gradients. All in one set of triangles, the later
 * sheets over the earlier ones, in arrays that are filled anew for every frame.
 */
internal class Cloth(val sheets: Int, val cols: Int, val rows: Int) {
    /** x and y of every point. */
    val points = FloatArray(sheets * cols * rows * 2)
    val colors = IntArray(sheets * cols * rows)
    val indices = ShortArray(sheets * (cols - 1) * (rows - 1) * 6)

    init {
        // Indices are shorts.
        require(colors.size <= Short.MAX_VALUE)
        var i = 0
        for (s in 0 until sheets) for (r in 0 until rows - 1) for (c in 0 until cols - 1) {
            val a = s * cols * rows + r * cols + c
            indices[i++] = a.toShort()
            indices[i++] = (a + 1).toShort()
            indices[i++] = (a + cols).toShort()
            indices[i++] = (a + 1).toShort()
            indices[i++] = (a + cols + 1).toShort()
            indices[i++] = (a + cols).toShort()
        }
    }

    /** Places a point; [rgb] is the colour without its alpha. */
    fun set(sheet: Int, col: Int, row: Int, x: Float, y: Float, rgb: Int, alpha: Float) {
        val i = (sheet * rows + row) * cols + col
        points[2 * i] = x
        points[2 * i + 1] = y
        colors[i] = ((alpha * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or rgb
    }
}

private val Color.rgb: Int get() = toArgb() and 0xFFFFFF

// ---- The scenes ----

/** Two rows of pines in the dusk and fireflies wandering between them. */
private class ForestScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val glow = Light(p.accent, kit)
    private val far = motes(64, 21)
    private val near = motes(48, 22)
    private val flies = motes(34, 11)
    private val farTone = lerp(p.background, p.accent, 0.075f)
    private val nearTone = lerp(p.background, Color.Black, 0.35f)
    private val body = lerp(p.accent, Color.White, 0.45f)
    private val path = Path()

    override fun DrawScope.paint(t: Float) {
        glow(glow, size.width * 0.72f, size.height * 1.05f, reach * 0.62f, 0.13f)
        pines(far, 0.30f, 0.115f, farTone, t)
        pines(near, 0.19f, 0.2f, nearTone, t)
        for (i in 0 until crowd(flies.size)) {
            val f = flies[i]
            val a = t * (0.10f + 0.12f * f.pace) + f.phase * TAU
            val x = f.x * size.width + (0.055f * sin(a) + 0.03f * sin(a * 2.3f + f.y * 9f)) * reach
            val y = (0.12f + 0.84f * f.y.pow(0.7f) + 0.05f * cos(a * 1.3f) + 0.02f * sin(a * 3.1f)) * size.height
            // Lights up, holds, goes dark for a while.
            val on = ((sin(t * (0.55f + 0.5f * f.pace) + f.phase * 40f) + 0.35f) / 1.35f).coerceIn(0f, 1f)
            val lit = on * on * (3 - 2 * on)
            if (lit <= 0.004f) continue
            val r = (1.3f + 1.3f * f.size) * density
            glow(glow, x, y, r * 11f, 0.34f * lit)
            drawCircle(body, r, Offset(x, y), alpha = 0.85f * lit)
        }
    }

    /** [apart]: from one tree to the next, in heights of a tree, so the wood is as dense on any screen. */
    private fun DrawScope.pines(trees: List<Mote>, tall: Float, apart: Float, tone: Color, t: Float) {
        path.rewind()
        val floor = size.height
        val count = (size.width / (size.height * tall * apart)).roundToInt().coerceIn(4, trees.size)
        for (i in 0 until count) {
            val tree = trees[i]
            val x = (i + 0.5f + (tree.x - 0.5f) * 0.9f) / count * size.width
            val h = size.height * tall * (0.62f + 0.6f * tree.size)
            val w = h * 0.2f
            // The tops give way to the wind a little, the trunks don't.
            val lean = h * 0.012f * sin(t * 0.55f + tree.phase * 1.6f + x / whole * 5f)
            path.moveTo(x + lean, floor - h)
            for (step in 1..4) {
                val down = step / 4f
                path.lineTo(x + w * down + lean * (1 - down), floor - h * (1 - down))
                if (step < 4) path.lineTo(x + w * down * 0.55f + lean * (1 - down), floor - h * (1 - down) - h * 0.01f)
            }
            path.lineTo(x - w, floor)
            for (step in 3 downTo 1) {
                val down = step / 4f
                path.lineTo(x - w * down * 0.55f + lean * (1 - down), floor - h * (1 - down) - h * 0.01f)
                path.lineTo(x - w * down + lean * (1 - down), floor - h * (1 - down))
            }
            path.close()
        }
        drawPath(path, tone)
    }
}

/** Shared by the two skies. */
private val Stars by lazy { motes(190, 37) }

/** Stars that twinkle in place, and now and then one that falls. */
private class NightScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val glow = Light(p.accent, kit)
    private val violet = Light(Color(0xFF7A5CFF), kit)

    override fun DrawScope.paint(t: Float) {
        glow(glow, size.width * 0.82f, size.height * 0.16f, reach * 0.55f, 0.12f)
        glow(violet, size.width * 0.12f, size.height * 0.9f, reach * 0.5f, 0.09f)
        for (i in 0 until crowd(Stars.size)) {
            val s = Stars[i]
            // The whole sky moves, too slowly to notice.
            val at = Offset(wrap(s.x + t * 0.0006f) * size.width, s.y * size.height)
            val big = s.size.pow(6)
            val twinkle = 0.62f + 0.38f * sin(t * (0.5f + 1.5f * s.pace) + s.phase * TAU)
            val r = (0.55f + 0.5f * s.size + 0.8f * big) * density
            if (big > 0.45f) glow(glow, at.x, at.y, r * 8f, 0.32f * twinkle)
            drawCircle(p.text, r, at, alpha = (0.22f + 0.6f * s.size * s.size) * twinkle)
        }
        // A falling star every STAR_FALL seconds, each time from another place.
        val turn = floor(t / STAR_FALL)
        val since = t - turn * STAR_FALL
        if (since < STAR_FLIGHT) {
            val k = since / STAR_FLIGHT
            val start = Offset((0.08f + 0.55f * wrap(turn * 0.618f)) * size.width, (0.08f + 0.3f * wrap(turn * 0.381f + 0.2f)) * size.height)
            val way = Offset(reach * 0.26f, reach * 0.12f)
            val head = start + way * k
            val tail = start + way * (k - 0.32f).coerceAtLeast(0f)
            drawLine(
                Brush.linearGradient(listOf(p.text.copy(alpha = 0f), p.text.copy(alpha = breath(k, 0.35f) * 0.85f)), tail, head),
                tail, head, 1.6f * density, StrokeCap.Round,
            )
        }
    }

    private companion object {
        const val STAR_FALL = 11f
        const val STAR_FLIGHT = 1.1f
    }
}

/** Curtains of light over the upper half of the sky, folding and fading along their length. */
private class AuroraScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val cloth = Cloth(sheets = 3, cols = 84, rows = Heights.size)
    private val violet = Color(0xFF7C6BFF).rgb
    private val cyan = Color(0xFF37C9D8).rgb
    private val green = p.accent.rgb

    override fun DrawScope.paint(t: Float) {
        for (i in 0 until crowd(Stars.size)) {
            val s = Stars[i]
            if (s.pace > 0.45f) continue
            val a = (0.12f + 0.35f * s.size * s.size) * (0.7f + 0.3f * sin(t * (0.4f + s.pace) + s.phase * TAU))
            drawCircle(p.text, (0.5f + 0.5f * s.size) * density, Offset(s.x * size.width, s.y * size.height), alpha = a)
        }
        curtain(0, t, violet, base = 0.44f, height = 0.46f, seed = 4.1f, strength = 0.20f)
        curtain(1, t, cyan, base = 0.60f, height = 0.50f, seed = 1.7f, strength = 0.17f)
        curtain(2, t, green, base = 0.52f, height = 0.44f, seed = 0f, strength = 0.23f)
        drawIntoCanvas { kit.draw(it, cloth, size) }
    }

    private fun DrawScope.curtain(sheet: Int, t: Float, rgb: Int, base: Float, height: Float, seed: Float, strength: Float) {
        // Upright, about half of the curtain is seen, so its folds don't crowd.
        val seen = size.width / reach
        for (c in 0 until cloth.cols) {
            val along = c / (cloth.cols - 1f)
            val u = 0.5f + (along - 0.5f) * seen
            val fold = 0.055f * sin(u * 5.2f + t * 0.16f + seed) + 0.03f * sin(u * 11f - t * 0.23f + seed * 2) + 0.012f * sin(u * 27f + t * 0.4f)
            val tall = height * (0.8f + 0.2f * sin(u * 7f - t * 0.13f + seed))
            // Folds lean, so the rays aren't all upright.
            val lean = 0.02f * sin(u * 6f + t * 0.11f + seed) * reach
            val rays = 0.62f + 0.2f * sin(u * 43f + t * 0.5f + seed) + 0.18f * sin(u * 71f - t * 0.37f + seed)
            val patch = (0.55f + 0.45f * sin(u * 4.3f - t * 0.12f + seed * 3)).coerceAtLeast(0f)
            val x = (along * 1.08f - 0.04f) * size.width
            for (r in Heights.indices) {
                cloth.set(
                    sheet, c, r,
                    x + lean * Heights[r], (base + fold - tall * Heights[r]) * size.height,
                    rgb, strength * Brightness[r] * rays * patch,
                )
            }
        }
    }

    private companion object {
        /** Heights along the curtain, and how bright it is there: a quick edge below, a long fade above. */
        val Heights = floatArrayOf(0f, 0.05f, 0.12f, 0.3f, 0.6f, 1f)
        val Brightness = floatArrayOf(0f, 0.55f, 1f, 0.62f, 0.22f, 0f)
    }
}

/** The glow of a fire below the screen and the sparks it gives off. */
private class EmberScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val fire = Light(Color(0xFFFF7A2E), kit)
    private val glow = Light(p.accent, kit)
    private val halo = Light(Color(0xFFFF8A3C), kit)
    private val sparks = motes(54, 41)

    override fun DrawScope.paint(t: Float) {
        val heat = 0.9f + 0.06f * sin(t * 1.1f) + 0.04f * sin(t * 2.7f + 1f)
        glow(fire, size.width * 0.5f, size.height * 1.12f, reach * 0.66f, 0.26f * heat)
        glow(glow, size.width * 0.2f, size.height * 1.1f, reach * 0.4f, 0.12f * heat)
        for (i in 0 until crowd(sparks.size)) {
            val s = sparks[i]
            val turns = t * (0.045f + 0.06f * s.pace) + s.phase
            val life = wrap(turns)
            // A new place every time it's born.
            val x0 = wrap(s.x + floor(turns) * 0.381f)
            val x = x0 * size.width + 0.03f * sin(t * (0.5f + s.pace) + s.y * TAU) * (0.3f + life) * reach
            val y = (1.03f - life * (0.55f + 0.5f * s.y)) * size.height
            val a = breath(life, 0.25f) * (1f - 0.6f * life) * (0.75f + 0.25f * sin(t * 5f * (0.6f + s.pace) + s.phase * 30f))
            val r = (0.8f + 1.3f * s.size * s.size) * density * (1f - 0.45f * life)
            glow(halo, x, y, r * 8f, 0.34f * a)
            drawCircle(lerp(Young, Old, life), r, Offset(x, y), alpha = 0.95f * a)
        }
    }

    private companion object {
        val Young = Color(0xFFFFD9A0)
        val Old = Color(0xFFFF7A2E)
    }
}

/** Swells crossing each other at their own pace, paler the farther they are. */
private class OceanScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val sun = Light(Color.White, kit)
    // Solid tones, not veils over veils: those add up to stripes. None is dark enough to trouble the grey text.
    private val tones = List(5) { lerp(p.background, Color(0xFFC6E8FA), 0.34f + 0.165f * it) }
    private val path = Path()

    override fun DrawScope.paint(t: Float) {
        glow(sun, size.width * 0.75f, size.height * 0.1f, reach * 0.5f, 0.8f)
        val seen = size.width / reach
        for (i in tones.indices) {
            val top = 0.50f + 0.095f * i
            val dir = if (i % 2 == 0) 1f else -1f
            path.rewind()
            path.moveTo(0f, size.height)
            for (c in 0..STEPS) {
                val along = c / STEPS.toFloat()
                path.lineTo(along * size.width, (top + swell(along * seen, t * dir, i)) * size.height)
            }
            path.lineTo(size.width, size.height)
            path.close()
            drawPath(path, tones[i])
        }
    }

    private fun swell(u: Float, t: Float, i: Int): Float =
        0.021f * sin(u * (5f + i * 0.9f) + t * (0.34f + 0.05f * i) + i * 1.9f) + 0.009f * sin(u * (12f - i) - t * 0.52f + i)

    private companion object {
        const val STEPS = 72
    }
}

/** Steam rising from a cup somewhere below: ribbons that curl and thin out. */
private class LatteScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val coffee = Light(Color(0xFFD9A26B), kit)
    private val day = Light(Color.White, kit)
    private val steam = p.accent.rgb
    private val wisps = motes(7, 51)
    /** By how many ribbons are seen: made when the screen's shape first asks for it. */
    private var cloth = Cloth(sheets = 3, cols = Edge.size, rows = 36)

    override fun DrawScope.paint(t: Float) {
        glow(coffee, size.width * 0.5f, size.height * 1.1f, reach * 0.6f, 0.30f)
        glow(day, size.width * 0.3f, size.height * 0.14f, reach * 0.5f, 0.45f)
        val count = (wisps.size * size.width / reach).roundToInt().coerceIn(3, wisps.size)
        if (cloth.sheets != count) cloth = Cloth(count, Edge.size, 36)
        val rows = cloth.rows
        for (i in 0 until count) {
            val w = wisps[i]
            val x0 = (i + 0.5f + (w.x - 0.5f) * 0.6f) / count * size.width
            val tall = 0.75f + 0.35f * w.size
            val wide = 0.035f + 0.03f * w.pace
            for (r in 0 until rows) {
                val v = r / (rows - 1f)
                // The curl travels up with the steam and grows as it goes.
                val curl = (0.012f + 0.06f * v) * sin(v * 6.5f - t * (0.42f + 0.2f * w.pace) + w.phase * TAU) +
                    0.025f * v * sin(v * 13f - t * 0.6f + w.y * TAU)
                val half = wide * (0.35f + 1.2f * v) * (1f + 0.45f * sin(v * 8f - t * 0.5f + w.phase * 9f))
                val puff = 0.65f + 0.35f * sin(v * 9f - t * 0.7f + w.y * TAU)
                val thick = 0.155f * puff * breath(v, 0.4f)
                val y = (1.04f - v * tall) * size.height
                for (c in Edge.indices) {
                    cloth.set(i, c, r, x0 + (curl + (c / 4f - 0.5f) * 2 * half) * reach, y, steam, thick * Edge[c])
                }
            }
        }
        drawIntoCanvas { kit.draw(it, cloth, size) }
    }

    private companion object {
        /** How thick the steam is across a ribbon. */
        val Edge = floatArrayOf(0f, 0.55f, 1f, 0.55f, 0f)
    }
}

/** Petals coming down, swaying and turning over as they fall. */
private class SakuraScene(p: Palette, kit: SceneKit) : SceneArt(p, kit) {
    private val blossom = Light(Color(0xFFFF9DBB), kit)
    private val pale = Light(Color(0xFFFFC2D4), kit)
    private val petals = motes(38, 61)

    /** One petal of unit length, with the notch at its tip. */
    private val petal = Path().apply {
        moveTo(0f, 0.5f)
        cubicTo(-0.42f, 0.22f, -0.40f, -0.34f, -0.13f, -0.5f)
        lineTo(0f, -0.38f)
        lineTo(0.13f, -0.5f)
        cubicTo(0.40f, -0.34f, 0.42f, 0.22f, 0f, 0.5f)
        close()
    }

    override fun DrawScope.paint(t: Float) {
        glow(blossom, size.width * 0.88f, size.height * 0.16f, reach * 0.55f, 0.28f)
        glow(pale, size.width * 0.1f, size.height, reach * 0.5f, 0.30f)
        for (i in 0 until crowd(petals.size)) {
            val s = petals[i]
            val turns = t * (0.028f + 0.03f * s.pace) * (0.7f + 0.6f * s.size) + s.phase
            val life = wrap(turns)
            val x0 = wrap(s.x + floor(turns) * 0.381f)
            val sway = sin(t * (0.5f + 0.4f * s.pace) + s.y * TAU)
            // The wind carries them to the left; the near ones are bigger, faster and paler at the edge.
            val x = (x0 * 1.25f - 0.16f * life) * size.width + 0.022f * sway * reach
            val y = (life * 1.12f - 0.06f) * size.height
            val side = (11f + 17f * s.size * s.size) * density
            val over = cos(t * (0.7f + 0.7f * s.pace) + s.phase * TAU)
            withTransform({
                translate(x, y)
                rotate(s.y * 360f + t * (10f + 18f * s.pace) + 22f * sway, Offset.Zero)
                // Turning over: narrow, but never a line.
                scale(side * (0.28f + 0.72f * abs(over)), side, Offset.Zero)
            }) {
                drawPath(petal, lerp(Front, Back, (1 - over) / 2), alpha = 0.34f + 0.3f * s.size)
            }
        }
    }

    private companion object {
        val Front = Color(0xFFFF9FBC)
        val Back = Color(0xFFF27DA2)
    }
}
