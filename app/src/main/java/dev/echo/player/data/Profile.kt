package dev.echo.player.data

/**
 * The profile's rules that don't need a phone: what the name keeps, which letter stands for it,
 * what "your music" counts, and how a picture becomes a sharp avatar. The same as on the desktop.
 */

/** The longest name the field takes. */
const val NAME_MAX = 32

/** The letter that stands for [name] when there is no picture: its first letter or digit, in capitals. */
fun initialOf(name: String): String? {
    var i = 0
    while (i < name.length) {
        val cp = name.codePointAt(i)
        if (Character.isLetterOrDigit(cp)) return String(Character.toChars(cp)).uppercase()
        i += Character.charCount(cp)
    }
    return null
}

/** What the name field keeps of what was typed or pasted: one line, at most [NAME_MAX] characters. */
fun nameInput(text: String): String = oneLine(text).trimStart().take(NAME_MAX)

private fun oneLine(text: String): String =
    if (text.none { it == '\n' || it == '\r' || it == '\t' }) text
    else text.map { if (it == '\n' || it == '\r' || it == '\t') ' ' else it }.joinToString("")

/** How much and whom you listen to, from the library's own counts. */
data class Listening(val listens: Int, val topArtists: List<Pair<String, Int>>)

fun listening(stats: Collection<PlayStat>, top: Int = 3): Listening {
    val byArtist = HashMap<String, Int>()
    var total = 0
    for (s in stats) {
        if (s.plays <= 0) continue
        total += s.plays
        val artist = s.track.artist.trim()
        if (artist.isNotEmpty()) byArtist[artist] = (byArtist[artist] ?: 0) + s.plays
    }
    val artists = byArtist.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
        .take(top)
        .map { it.key to it.value }
    return Listening(total, artists)
}

/**
 * The avatar's pixels: any picture becomes its middle square at [SIZE] pixels.
 *
 * Sharpness: shrinking is done by area averaging (every source pixel counts, so fine detail turns
 * into the right shade instead of jagged steps), both when the file is made and again for the
 * exact pixel size it is shown at, so the screen draws it 1:1 and never samples it down.
 * Pure arithmetic on ARGB ints (not premultiplied, as Android's getPixels gives them), so it
 * can be checked without a phone.
 */
object AvatarPixels {
    /** Big enough for the profile's picture on a dense phone screen; the same as the desktop's. */
    const val SIZE = 512

    /** The middle square of a [width]×[height] picture: its left, top and side. */
    fun middle(width: Int, height: Int): Triple<Int, Int, Int> {
        val side = minOf(width, height)
        return Triple((width - side) / 2, (height - side) / 2, side)
    }

    /**
     * A [side]-pixel square averaged down to [size]×[size] (side ≥ size): each output pixel is the
     * mean of exactly the source area it covers (alpha-weighted). [row] fills its array with the
     * square's row `sy` (side pixels), so a big picture is read one row at a time.
     */
    fun shrink(side: Int, size: Int, row: (sy: Int, into: IntArray) -> Unit): IntArray {
        require(side >= size && size > 0)
        // Where each source column or row lands: its first output cell and how much of it falls there;
        // the rest (a source pixel is never wider than an output one) falls in the next cell.
        val cell = IntArray(side)
        val first = FloatArray(side)
        for (s in 0 until side) {
            val start = s.toDouble() * size / side
            val end = (s + 1).toDouble() * size / side
            val o = start.toInt().coerceAtMost(size - 1)
            cell[s] = o
            first[s] = ((minOf(end, o + 1.0) - start) * side / size).toFloat()
        }
        // a, r·a, g·a, b·a and the weight, per output pixel.
        val acc = FloatArray(size * size * 5)
        val line = IntArray(side)
        for (sy in 0 until side) {
            row(sy, line)
            val oy = cell[sy]
            val wy0 = first[sy]
            val wy1 = 1f - wy0
            for (sx in 0 until side) {
                val argb = line[sx]
                val a = (argb ushr 24) / 255f
                val r = (argb shr 16 and 0xff) * a
                val g = (argb shr 8 and 0xff) * a
                val b = (argb and 0xff) * a
                val ox = cell[sx]
                val wx0 = first[sx]
                val wx1 = 1f - wx0
                add(acc, (oy * size + ox) * 5, wx0 * wy0, a, r, g, b)
                if (wx1 > 1e-6f && ox + 1 < size) add(acc, (oy * size + ox + 1) * 5, wx1 * wy0, a, r, g, b)
                if (wy1 > 1e-6f && oy + 1 < size) {
                    add(acc, ((oy + 1) * size + ox) * 5, wx0 * wy1, a, r, g, b)
                    if (wx1 > 1e-6f && ox + 1 < size) add(acc, ((oy + 1) * size + ox + 1) * 5, wx1 * wy1, a, r, g, b)
                }
            }
        }
        val pixels = IntArray(size * size)
        for (i in pixels.indices) {
            val k = i * 5
            val w = acc[k + 4]
            val a = if (w > 0f) acc[k] / w else 0f
            pixels[i] = if (a <= 0f) 0 else {
                fun ch(v: Float) = (v / w / a + 0.5f).toInt().coerceIn(0, 255)
                ((a * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or (ch(acc[k + 1]) shl 16) or (ch(acc[k + 2]) shl 8) or ch(acc[k + 3])
            }
        }
        return pixels
    }

    /** The middle square of [pixels] ([width]×[height], row by row) averaged down to [size]. */
    fun square(pixels: IntArray, width: Int, height: Int, size: Int = SIZE): IntArray {
        val (x0, y0, side) = middle(width, height)
        return shrink(side, size) { sy, into -> System.arraycopy(pixels, (y0 + sy) * width + x0, into, 0, side) }
    }

    private fun add(acc: FloatArray, k: Int, w: Float, a: Float, r: Float, g: Float, b: Float) {
        acc[k] += w * a
        acc[k + 1] += w * r
        acc[k + 2] += w * g
        acc[k + 3] += w * b
        acc[k + 4] += w
    }

    /**
     * The largest power of two that a picture with a [shortSide]-pixel short side can be decoded
     * at and still be at least [SIZE] across: a cheap first step down for a 50 MP photo.
     */
    fun sampleSize(shortSide: Int, size: Int = SIZE): Int {
        var sample = 1
        // Kept at twice the size: the averaging after it does the fine work.
        while (shortSide / (sample * 2) >= size * 2) sample *= 2
        return sample
    }
}
