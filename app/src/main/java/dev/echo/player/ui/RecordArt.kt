package dev.echo.player.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// The pictures on the records, one for each theme. Like Scenes.kt this file has no Android in it, so
// the same drawing can be looked at on a computer. Everything is in the record's own measure: the
// middle is (0, 0) and the picture reaches 1 to every side.

/** Draws the picture of [mode] as a disc of [radius] pixels in the middle. */
internal fun DrawScope.recordArt(mode: ThemeMode, radius: Float) = withTransform({
    translate(center.x, center.y)
    scale(radius, radius, Offset.Zero)
}) {
    when (mode) {
        ThemeMode.Light -> stoneGarden()
        ThemeMode.Forest -> pines()
        ThemeMode.Night -> starTrails()
        ThemeMode.Aurora -> northernLights()
        ThemeMode.Ember -> dunes()
        ThemeMode.Ocean -> waves()
        ThemeMode.Latte -> latte()
        ThemeMode.Sakura -> blossom()
        ThemeMode.Dark, ThemeMode.System -> moonlitSea()
    }
}

/** Whose record is on: "as the phone" has none of its own. */
internal fun recordOf(mode: ThemeMode, systemLight: Boolean): ThemeMode =
    if (mode != ThemeMode.System) mode else if (systemLight) ThemeMode.Light else ThemeMode.Dark

// ---- What the pictures are made of ----

private const val TURN = (2 * PI).toFloat()

private fun DrawScope.ground(top: Color, bottom: Color = top, between: Color = lerp(top, bottom, 0.5f), to: Float = 1f) =
    drawCircle(Brush.verticalGradient(listOf(top, between, bottom), -1f, to), 1f, Offset.Zero)

private fun DrawScope.disc(x: Float, y: Float, r: Float, color: Color) = drawCircle(color, r, Offset(x, y))

/** A soft light around a point. */
private fun DrawScope.glow(x: Float, y: Float, r: Float, color: Color) =
    drawCircle(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), Offset(x, y), r), r, Offset(x, y))

/** Everything under the line [top], which gives a height for every x. */
private fun under(step: Float = 0.01f, top: (Float) -> Float) = Path().apply {
    moveTo(-1.02f, 1.02f)
    var x = -1.02f
    while (x <= 1.03f) {
        lineTo(x, top(x))
        x += step
    }
    lineTo(1.03f, 1.02f)
    close()
}

private fun along(from: Float = -1.02f, to: Float = 1.02f, step: Float = 0.01f, y: (Float) -> Float) = Path().apply {
    moveTo(from, y(from))
    var x = from + step
    while (x <= to) {
        lineTo(x, y(x))
        x += step
    }
}

private fun line(width: Float) = Stroke(width, cap = StrokeCap.Round)

/** Soft hills, no two rows alike. */
private fun hill(x: Float, k: Int, height: Float) =
    height * (sin(x * (3.4f - 0.35f * k) + k * 1.9f) + 0.36f * sin(x * 8.6f + k))

// ---- The records ----

/** Dark: the moon over still water. */
private fun DrawScope.moonlitSea() {
    ground(Color(0xFF060607), Color(0xFF3B3B40), to = 0.2f)
    glow(0f, -0.36f, 0.75f, Color.White.copy(alpha = 0.22f))
    disc(0f, -0.36f, 0.36f, Color(0xFFF4F4F6))
    drawPath(under { 0.16f }, Brush.verticalGradient(listOf(Color(0xFF1D1D20), Color(0xFF040405)), 0.16f, 1f))
    val rows = motes(16, 5)
    rows.forEachIndexed { k, m ->
        val y = 0.215f + k * 0.046f
        val half = 0.44f * (1f - k / 21f) * (0.6f + 0.6f * m.size)
        val x = (m.x - 0.5f) * 0.12f
        drawLine(Color(0xFFF4F4F6).copy(alpha = 0.92f - k * 0.05f), Offset(x - half, y), Offset(x + half, y), 0.014f, StrokeCap.Round)
    }
}

/** Light: a garden of raked sand around three stones. */
private fun DrawScope.stoneGarden() {
    val sand = Color(0xFFF1F1F3)
    val rake = line(0.009f)
    val groove = Color(0xFFBDBDC3)
    ground(sand)
    for (k in -24..24) drawPath(along { x -> k * 0.042f + 0.012f * sin(x * 5f + 1f) }, groove, style = rake)
    for ((x, y, r) in listOf(Triple(-0.36f, -0.34f, 0.17f), Triple(0.44f, 0.10f, 0.11f), Triple(-0.20f, 0.50f, 0.075f))) {
        disc(x, y, r + 0.19f, sand)
        for (k in 0..4) drawCircle(groove, r + 0.022f + k * 0.042f, Offset(x, y), style = rake)
        glow(x + 0.02f, y + 0.035f, r * 1.35f, Color.Black.copy(alpha = 0.5f))
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFF5C5C62), Color(0xFF17171A)), Offset(x - r * 0.35f, y - r * 0.4f), r * 1.4f),
            r, Offset(x, y),
        )
    }
}

/** Forest: rows of pines going down into the mist. */
private fun DrawScope.pines() {
    ground(Color(0xFFDDEFCB), Color(0xFF8FBF7C), to = 0.5f)
    disc(0.36f, -0.48f, 0.19f, Color(0xFFF8FCEB))
    val far = Color(0xFF7FB26C)
    val near = Color(0xFF0B1A0E)
    for (k in 0..4) {
        val color = lerp(far, near, (k / 4f).pow(0.8f))
        val base = -0.22f + k * 0.27f
        fun ground(x: Float) = base + hill(x, k, 0.09f)
        drawPath(under { ground(it) }, color)
        val tall = 0.17f + 0.055f * k
        val gap = tall * 0.44f
        motes((2.2f / gap).toInt(), 40 + k).forEachIndexed { i, m ->
            val x = -1.1f + (i + 0.7f * m.x) * gap
            pine(x, ground(x) + 0.05f, tall * (0.55f + 0.65f * m.size), color)
        }
        // Mist lies between the rows.
        if (k < 4) drawPath(
            under { ground(it) + 0.02f },
            Brush.verticalGradient(listOf(Color(0x00E4F3D6), Color(0xFFE4F3D6).copy(alpha = 0.34f - 0.05f * k)), base + 0.10f, base + 0.40f),
        )
    }
}

private fun DrawScope.pine(x: Float, foot: Float, height: Float, color: Color) {
    val tree = Path()
    for (k in 0..3) {
        val top = foot - height * (1f - k * 0.2f)
        val low = foot - height * (0.62f - k * 0.2f)
        val half = height * (0.085f + 0.045f * k)
        tree.moveTo(x, top)
        tree.lineTo(x + half, low)
        tree.lineTo(x - half, low)
        tree.close()
    }
    drawPath(tree, color)
}

/** Night: the stars as a long exposure sees them, turning around the spindle. */
private fun DrawScope.starTrails() {
    drawCircle(Brush.radialGradient(listOf(Color(0xFF3B4A9C), Color(0xFF1A2257), Color(0xFF0B1030)), Offset.Zero, 1f), 1f, Offset.Zero)
    val tints = listOf(Color.White, Color(0xFFAFC0FF), Color(0xFFD9C8FF), Color(0xFFFFE9C4))
    motes(120, 12).forEachIndexed { k, m ->
        val r = 0.09f + 0.90f * sqrt((k + m.x) / 120f)
        val sweep = 16f + 44f * m.pace
        val from = 360f * m.y
        val color = tints[k % tints.size].copy(alpha = 0.30f + 0.6f * m.phase * m.phase)
        val at = Offset(-r, -r)
        val box = Size(2 * r, 2 * r)
        drawArc(color, from, sweep, false, at, box, style = line(0.004f + 0.007f * m.size))
        val end = (from + sweep) / 360f * TURN
        disc(r * cos(end), r * sin(end), 0.005f + 0.008f * m.size, color.copy(alpha = 1f))
    }
    val peaks = { x: Float, k: Int -> 0.56f + 0.16f * k + 0.17f * abs(sin(x * (3.1f - k) + 0.9f + k)) - 0.05f * abs(sin(x * 9.7f + 2f * k)) }
    drawPath(under { peaks(it, 0) }, Color(0xFF141A45))
    drawPath(under { peaks(it, 1) }, Color(0xFF060920))
}

/** Aurora: curtains of light over snowy peaks. */
private fun DrawScope.northernLights() {
    ground(Color(0xFF03101A), Color(0xFF0B3B48), to = 0.6f)
    for (m in motes(60, 3)) disc(m.x * 2 - 1, m.y * 1.3f - 1, 0.003f + 0.006f * m.size, Color.White.copy(alpha = 0.3f + 0.6f * m.phase))
    curtain(Color(0xFF7C6BF0), 0.55f) { x -> -0.34f + 0.16f * sin(x * 2.6f + 2.4f) to 0.52f + 0.10f * sin(x * 7f) }
    curtain(Color(0xFF38D6C8), 0.70f) { x -> -0.10f + 0.17f * sin(x * 3.1f + 0.3f) to 0.58f + 0.12f * sin(x * 6f + 1f) }
    curtain(Color(0xFF5CF2B0), 0.95f) { x -> 0.16f + 0.13f * sin(x * 3.7f + 4.2f) to 0.52f + 0.14f * sin(x * 8f + 2f) }
    ridge(listOf(-1.1f to 0.52f, -0.74f to 0.30f, -0.46f to 0.54f, -0.16f to 0.22f, 0.20f to 0.56f, 0.52f to 0.27f, 0.84f to 0.50f, 1.1f to 0.36f), Color(0xFF12414B), Color(0xFFBDF5E2))
    ridge(listOf(-1.1f to 0.66f, -0.52f to 0.76f, -0.30f to 0.58f, 0.06f to 0.80f, 0.36f to 0.60f, 0.70f to 0.78f, 1.1f to 0.62f), Color(0xFF04171E), null)
}

/** One curtain: [shape] gives the lower edge and the height of the light standing on it. */
private fun DrawScope.curtain(color: Color, alpha: Float, shape: (Float) -> Pair<Float, Float>) {
    val step = 0.016f
    var x = -1f
    while (x <= 1f) {
        val (foot, tall) = shape(x)
        val a = alpha * (0.62f + 0.38f * sin(x * 31f + 3f * sin(x * 5f)))
        drawRect(
            Brush.verticalGradient(0f to color.copy(alpha = 0f), 0.8f to color.copy(alpha = a * 0.75f), 0.94f to color.copy(alpha = a), 1f to color.copy(alpha = 0f), startY = foot - tall, endY = foot + 0.04f),
            Offset(x, foot - tall), Size(step, tall + 0.04f),
        )
        x += step
    }
}

/** Sharp peaks through [points] (every other one is a top); [snow] lies on the tops. */
private fun DrawScope.ridge(points: List<Pair<Float, Float>>, color: Color, snow: Color?) {
    val body = Path().apply {
        moveTo(-1.1f, 1.1f)
        for ((x, y) in points) lineTo(x, y)
        lineTo(1.1f, 1.1f)
        close()
    }
    drawPath(body, color)
    if (snow == null) return
    for (i in 1 until points.size - 1 step 2) {
        val (x, y) = points[i]
        val (lx, ly) = points[i - 1]
        val (rx, ry) = points[i + 1]
        fun left(f: Float) = Offset(x + (lx - x) * f, y + (ly - y) * f)
        fun right(f: Float) = Offset(x + (rx - x) * f, y + (ry - y) * f)
        val cap = Path().apply {
            moveTo(x, y)
            val from = left(0.52f)
            val to = right(0.48f)
            lineTo(from.x, from.y)
            // The lower edge goes in teeth, down and up again.
            for ((f, down) in listOf(0.20f to -0.035f, 0.36f to 0.045f, 0.50f to -0.02f, 0.66f to 0.06f, 0.82f to -0.03f)) {
                lineTo(from.x + (to.x - from.x) * f, from.y + (to.y - from.y) * f + down)
            }
            lineTo(to.x, to.y)
            close()
        }
        drawPath(cap, snow)
    }
}

/** Ember: the sun going down behind the dunes. */
private fun DrawScope.dunes() {
    ground(Color(0xFF3A1409), Color(0xFFF2A04A), between = Color(0xFFA63F17), to = 0.35f)
    glow(0.12f, -0.12f, 0.95f, Color(0xFFFFC46B).copy(alpha = 0.6f))
    disc(0.12f, -0.12f, 0.40f, Color(0xFFFFE2A6))
    val far = Color(0xFFD9702B)
    val near = Color(0xFF1E0B05)
    for (k in 0..4) {
        val color = lerp(far, near, k / 4f)
        val top = { x: Float -> 0.10f + k * 0.18f + hill(x, k + 1, 0.10f) }
        drawPath(under(top = top), Brush.verticalGradient(listOf(lerp(color, Color(0xFFFFB45E), 0.28f), color), 0f + k * 0.18f, 0.40f + k * 0.18f))
        drawPath(along(y = top), Color(0xFFFFD79A).copy(alpha = 0.55f - 0.09f * k), style = line(0.008f))
    }
    for (m in motes(34, 21)) {
        val y = -0.9f + 1.5f * m.y
        disc(m.x * 1.8f - 0.9f, y, 0.005f + 0.011f * m.size * m.size, Color(0xFFFFDC9C).copy(alpha = 0.35f + 0.6f * m.phase))
    }
}

/** Ocean: rows of waves with foam on their crests, and one small sail. */
private fun DrawScope.waves() {
    ground(Color(0xFFF4F9FF), Color(0xFFB4D8F6), to = 0.1f)
    disc(-0.38f, -0.46f, 0.17f, Color.White)
    val far = Color(0xFF86BEEC)
    val near = Color(0xFF0A2A50)
    for (k in 0..5) {
        val color = lerp(far, near, k / 5f)
        val long = 0.30f + 0.07f * k
        // Round below and pointed on top, as water stands in the wind.
        val top = { x: Float ->
            val swell = abs(sin((x + 0.37f * k) * PI.toFloat() / long + 0.35f * sin(x * 2f + k)))
            -0.13f + k * 0.19f + 0.05f * sin(x * 2.3f + k * 1.4f) + (0.055f + 0.012f * k) * (swell.pow(0.8f) - 0.5f) * 2f
        }
        if (k == 1) sail(0.38f, -0.03f)
        drawPath(under(0.005f, top), Brush.verticalGradient(listOf(lerp(color, Color.White, 0.18f), color), -0.2f + k * 0.19f, 0.15f + k * 0.19f))
        drawPath(along(step = 0.005f, y = top), Color.White.copy(alpha = 0.92f - 0.07f * k), style = line(0.013f))
        drawPath(along(step = 0.005f) { top(it) + 0.045f }, Color.White.copy(alpha = 0.20f), style = line(0.007f))
    }
}

private fun DrawScope.sail(x: Float, y: Float) = translate(x, y) {
    val sails = Path().apply {
        moveTo(0f, -0.36f); quadraticTo(0.16f, -0.18f, 0.17f, -0.07f); lineTo(0f, -0.07f); close()
        moveTo(-0.022f, -0.30f); quadraticTo(-0.05f, -0.16f, -0.12f, -0.07f); lineTo(-0.022f, -0.07f); close()
    }
    drawPath(sails, Color(0xFF1760B8))
    val hull = Path().apply { moveTo(-0.15f, -0.045f); lineTo(0.19f, -0.045f); lineTo(0.12f, 0.03f); lineTo(-0.09f, 0.03f); close() }
    drawPath(hull, Color(0xFF0C2F55))
}

/** Latte: a cup seen from above, with a leaf poured in milk. */
private fun DrawScope.latte() {
    drawCircle(Brush.radialGradient(0f to Color(0xFFB9783F), 0.7f to Color(0xFFA4622F), 0.93f to Color(0xFF7A431D), 1f to Color(0xFF542B11), center = Offset.Zero, radius = 1f), 1f, Offset.Zero)
    val milk = Color(0xFFFBF0DF)
    val coffee = Color(0xFFA9672F)
    // The leaves lie one on another from the top down; each is a heart with coffee along its edge.
    for (k in 0..6) {
        val f = k / 6f
        val wide = 0.30f + 0.46f * sin((0.16f + 0.72f * f) * PI.toFloat())
        val y = -0.62f + 1.02f * f
        drawPath(petals(y - 0.035f, wide + 0.035f, 0.40f), coffee)
        drawPath(petals(y, wide, 0.35f), milk)
    }
    // The last pour goes back through all of them.
    drawPath(Path().apply { moveTo(-0.016f, -0.62f); lineTo(0.016f, -0.62f); lineTo(0.028f, 0.62f); lineTo(0f, 0.80f); lineTo(-0.028f, 0.62f); close() }, milk)
    for (m in motes(26, 8)) {
        val a = m.x * TURN
        drawCircle(Color(0xFFE9C08F).copy(alpha = 0.55f), 0.007f + 0.012f * m.size, Offset(0.92f * cos(a), 0.92f * sin(a)), style = line(0.005f))
    }
}

/** A pair of leaves that meet in the middle, [y] being where they part. */
private fun petals(y: Float, wide: Float, tall: Float) = Path().apply {
    moveTo(0f, y)
    cubicTo(wide * 0.35f, y - tall * 0.55f, wide * 1.15f, y - tall * 0.45f, wide, y - tall * 0.02f)
    cubicTo(wide * 0.85f, y + tall * 0.45f, wide * 0.25f, y + tall * 0.55f, 0f, y + tall)
    cubicTo(-wide * 0.25f, y + tall * 0.55f, -wide * 0.85f, y + tall * 0.45f, -wide, y - tall * 0.02f)
    cubicTo(-wide * 1.15f, y - tall * 0.45f, -wide * 0.35f, y - tall * 0.55f, 0f, y)
    close()
}

/** Sakura: hills in rose and wine, the sun, and a branch in bloom. */
private fun DrawScope.blossom() {
    ground(Color(0xFFFFF3F6), Color(0xFFF3C3D1), to = 0.4f)
    disc(0.42f, -0.36f, 0.19f, Color.White)
    for (k in 0..4) drawPath(under { x -> -0.12f + k * 0.23f + hill(x, k, 0.12f) }, lerp(Color(0xFFDE97AE), Color(0xFF4A1A2E), k / 4f))
    val wood = Color(0xFF5B2439)
    val branch = Path().apply { moveTo(-1f, -0.36f); cubicTo(-0.72f, -0.62f, -0.42f, -0.50f, -0.02f, -0.72f) }
    drawPath(branch, wood, style = line(0.034f))
    drawPath(Path().apply { moveTo(-0.60f, -0.545f); quadraticTo(-0.44f, -0.36f, -0.26f, -0.34f) }, wood, style = line(0.022f))
    drawPath(Path().apply { moveTo(-0.46f, -0.555f); quadraticTo(-0.42f, -0.72f, -0.30f, -0.82f) }, wood, style = line(0.018f))
    flower(-0.72f, -0.50f, 0.135f, 10f)
    flower(-0.44f, -0.60f, 0.115f, 40f)
    flower(-0.25f, -0.33f, 0.125f, 62f)
    flower(-0.02f, -0.71f, 0.12f, 25f)
    flower(-0.29f, -0.82f, 0.085f, 0f)
    for (m in motes(13, 17)) translate(-0.75f + 1.6f * m.x, -0.25f + 1.0f * m.y) {
        rotate(360f * m.phase, Offset.Zero) { petal(0.05f + 0.035f * m.size, Color(0xFFFFC4D5)) }
    }
}

private fun DrawScope.flower(x: Float, y: Float, r: Float, turn: Float) = translate(x, y) {
    for (k in 0..4) rotate(turn + 72f * k, Offset.Zero) { petal(r, if (k % 2 == 0) Color(0xFFFFB3C9) else Color(0xFFF79AB8)) }
    for (k in 0..4) {
        val a = (turn + 72f * k + 36f) / 360f * TURN
        drawLine(Color(0xFFB02E58), Offset.Zero, Offset(r * 0.36f * cos(a), r * 0.36f * sin(a)), r * 0.05f, StrokeCap.Round)
    }
    disc(0f, 0f, r * 0.13f, Color(0xFFB02E58))
}

/** One petal with the notch at its end, from the middle upwards. */
private fun DrawScope.petal(r: Float, color: Color) = drawPath(
    Path().apply {
        moveTo(0f, 0f)
        cubicTo(-r * 0.62f, -r * 0.35f, -r * 0.45f, -r * 0.98f, -r * 0.13f, -r)
        lineTo(0f, -r * 0.84f)
        lineTo(r * 0.13f, -r)
        cubicTo(r * 0.45f, -r * 0.98f, r * 0.62f, -r * 0.35f, 0f, 0f)
        close()
    },
    color,
)
