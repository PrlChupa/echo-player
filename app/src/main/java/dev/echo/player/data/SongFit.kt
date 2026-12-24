package dev.echo.player.data

import dev.echo.player.playback.LevelAnalyzer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a recording sounds like, [FPS] times a second, in semitone steps: the notes and their
 * loudness against the frame's own average, so volume and equalization matter little.
 */
class SongPrint(val frames: Int, internal val data: FloatArray) {
    companion object {
        const val FPS = 10
        const val BANDS = 60
        private const val LOW_HZ = 180.0
        private const val WINDOW = 2048

        /** Samples a second; the highest note looked at is far below half of it. */
        const val RATE = 22050
        /** Longer than any song Echo lists (see [YouTube.MAX_TRACK_SEC]): the rest isn't listened to. */
        const val MAX_SEC = 9 * 60
    }

    /**
     * Makes a print out of mono samples (-1..1) at [RATE] as they come. Only the window being
     * measured is kept: a whole song in samples would be tens of megabytes.
     */
    class Builder {
        private val hop = RATE / FPS
        private val hann = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1))).toFloat() }
        private val edges: IntArray
        private val re = FloatArray(WINDOW)
        private val im = FloatArray(WINDOW)
        private val window = FloatArray(WINDOW)
        /** Samples in [window]; negative while the gap before the next window is being skipped. */
        private var filled = 0
        private var frames = 0
        private var out = FloatArray(60 * FPS * BANDS)

        init {
            val binHz = RATE.toDouble() / WINDOW
            edges = IntArray(BANDS + 1) { (LOW_HZ * 2.0.pow((it - 0.5) / 12) / binHz).roundToInt() }
        }

        /** Takes [count] samples; false once [MAX_SEC] is reached and no more are needed. */
        fun add(samples: FloatArray, count: Int): Boolean {
            var at = 0
            while (at < count && frames < MAX_SEC * FPS) {
                if (filled < 0) {
                    val skipped = minOf(count - at, -filled)
                    at += skipped
                    filled += skipped
                    continue
                }
                val n = minOf(count - at, WINDOW - filled)
                System.arraycopy(samples, at, window, filled, n)
                at += n
                filled += n
                if (filled < WINDOW) break
                measure()
                // The windows don't overlap: one starts every hop, a little longer than a window.
                filled = WINDOW - hop
            }
            return frames < MAX_SEC * FPS
        }

        private fun measure() {
            for (k in 0 until WINDOW) {
                re[k] = window[k] * hann[k]
                im[k] = 0f
            }
            LevelAnalyzer.fft(re, im, WINDOW)
            if ((frames + 1) * BANDS > out.size) out = out.copyOf(out.size * 2)
            for (b in 0 until BANDS) {
                // Low semitones are narrower than a bin: at least the nearest one counts.
                val from = edges[b]
                val to = maxOf(edges[b + 1], from + 1)
                var power = 0.0
                for (bin in from until to) power += re[bin] * re[bin] + im[bin] * im[bin]
                out[frames * BANDS + b] = (10 * log10(power / (to - from) + 1e-7)).toFloat()
            }
            frames++
        }

        fun build(): SongPrint {
            // Against each band's own average: what changes in the song, not how it was mixed.
            for (b in 0 until BANDS) {
                var sum = 0.0
                for (f in 0 until frames) sum += out[f * BANDS + b]
                val mean = (sum / maxOf(frames, 1)).toFloat()
                for (f in 0 until frames) out[f * BANDS + b] -= mean
            }
            return SongPrint(frames, out.copyOf(frames * BANDS))
        }
    }

    /**
     * This print as it would be if played [ratio] times faster, [fps] frames a second and with
     * the notes moved by [semitones]; every frame has length 1, so a product of two is their likeness.
     * [into], if it's large enough, holds the result instead of a new array (the search for the
     * speed makes some two hundred of these).
     */
    internal fun played(ratio: Double, semitones: Double, fps: Int = FPS, into: FloatArray? = null): SongPrint {
        val step = ratio * FPS / fps
        val n = if (frames == 0) 0 else ((frames - 1) / step).toInt() + 1
        val out = into?.takeIf { it.size >= n * BANDS }?.also { it.fill(0f, 0, n * BANDS) } ?: FloatArray(n * BANDS)
        for (f in 0 until n) {
            val at = f * step
            val i = at.toInt().coerceAtMost(frames - 1)
            val j = (i + 1).coerceAtMost(frames - 1)
            val t = (at - i).toFloat()
            var sum = 0f
            var count = 0
            for (b in 0 until BANDS) {
                val from = b - semitones
                val lo = floor(from).toInt()
                if (lo < 0 || lo + 1 >= BANDS) continue
                val u = (from - lo).toFloat()
                val a = data[i * BANDS + lo] * (1 - u) + data[i * BANDS + lo + 1] * u
                val c = data[j * BANDS + lo] * (1 - u) + data[j * BANDS + lo + 1] * u
                val v = a * (1 - t) + c * t
                out[f * BANDS + b] = v
                sum += v
                count++
            }
            val mean = if (count > 0) sum / count else 0f
            var norm = 0f
            for (b in 0 until BANDS) {
                val from = floor(b - semitones).toInt()
                if (from < 0 || from + 1 >= BANDS) continue
                val v = out[f * BANDS + b] - mean
                out[f * BANDS + b] = v
                norm += v * v
            }
            norm = sqrt(norm)
            if (norm > 1e-3f) for (b in 0 until BANDS) out[f * BANDS + b] /= norm
        }
        return SongPrint(n, out)
    }
}

/**
 * How one recording was made of another: [speed] times faster, out of [pieces]. Between and
 * around them is something the original doesn't have. [covered] is the share of it that was found.
 */
data class SongFit(val speed: Double, val likeness: Double, val covered: Double, val pieces: List<Piece>) {
    /** From [startMs] to [endMs] this recording plays the original from [originalMs] on. */
    data class Piece(val startMs: Long, val endMs: Long, val originalMs: Long)

    /** The original's [lines] where they are sung here; the lines that were cut out are gone. */
    fun lines(lines: List<LyricLine>): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for ((n, piece) in pieces.withIndex()) {
            val from = piece.originalMs
            val to = from + ((piece.endMs - piece.startMs) * speed).toLong()
            for ((i, line) in lines.withIndex()) {
                val end = lines.getOrNull(i + 1)?.timeMs ?: Long.MAX_VALUE
                if (line.timeMs >= to) break
                // A line the cut goes through belongs here when most of it is still heard.
                val heardFrom = if (line.timeMs >= from) line.timeMs
                else if (end > from && from - line.timeMs < minOf(end - line.timeMs, 6_000L) * 0.4) from else continue
                // Too little of it is left before the next cut.
                if (to - heardFrom < 400 && end > to) continue
                fun here(ms: Long) = piece.startMs + ((ms - from) / speed).toLong()
                out += LyricLine(here(heardFrom), line.text, line.words?.takeIf { heardFrom == line.timeMs }?.map(::here))
            }
            // What follows isn't in the original: the last line doesn't stay lit through it.
            val next = pieces.getOrNull(n + 1)?.startMs
            if (next != null && next - piece.endMs > 3_000 && out.isNotEmpty()) out += LyricLine(piece.endMs, "")
        }
        // Tidied the way a text from the server is: no two pauses in a row, none at the end.
        return Lrc.parse(Lrc.write(out))
    }

    companion object {
        private const val B = SongPrint.BANDS
        private const val COARSE_FPS = 5
        /** What a second that isn't in the original scores: a piece has to do better than this. */
        private const val STRANGER = 0.32f
        /** What a jump to another place of the original costs, in seconds of perfect likeness. */
        private const val JUMP = 2.2f
        /** At least this alike, and this much of the recording, or it isn't the same song. */
        private const val MIN_LIKENESS = 0.38
        private const val MIN_COVERED = 0.5

        private const val STAY: Byte = 0
        private const val BACK: Byte = 1
        private const val AHEAD: Byte = 2
        private const val LEAP: Byte = 3

        /**
         * Works out how [here] was made of [original]; null when it doesn't seem to be. Takes seconds;
         * [check] is called along the way and may throw to stop it.
         */
        fun of(here: SongPrint, original: SongPrint, check: () -> Unit = {}): SongFit? =
            closest(here, original, check)?.takeIf { it.likeness >= MIN_LIKENESS && it.covered >= MIN_COVERED }

        /** The best that can be made of the two, however unlike they are. */
        internal fun closest(here: SongPrint, original: SongPrint, check: () -> Unit = {}): SongFit? {
            if (here.frames < 20 * SongPrint.FPS || original.frames < 20 * SongPrint.FPS) return null
            val (speed, pitch) = speed(here, original, check)
            return pieces(here, original, speed, pitch, check)
        }

        /** The speed and how the notes moved, in semitones: with the speed (a record spun faster), or not at all. */
        private fun speed(here: SongPrint, original: SongPrint, check: () -> Unit): Pair<Double, Double> {
            // Stretches of this recording, looked for all over the original at every speed.
            val coarse = here.played(1.0, 0.0, COARSE_FPS)
            val length = 12 * COARSE_FPS
            val starts = listOf(0.15, 0.3, 0.45, 0.6, 0.75).map { ((coarse.frames - length) * it).toInt() }
            var best = Triple(1.0, 0.0, -1f)
            // Room for the slowest version, the longest of them all.
            val room = FloatArray(((original.frames / (0.58 * SongPrint.FPS / COARSE_FPS)).toInt() + 2) * B)
            fun consider(ratio: Double, semitones: Double) {
                check()
                val o = original.played(ratio, semitones, COARSE_FPS, room)
                val found = starts.map { s -> bestAt(coarse, s, length, o) }.sortedDescending()
                // Some stretches may be cut through or not be there: the best three decide.
                val score = found.take(3).sum() / 3
                if (score > best.third) best = Triple(ratio, semitones, score)
            }
            var ratio = 0.6
            while (ratio < 1.75) {
                consider(ratio, 12 * log2(ratio))
                if (abs(ratio - 1) > 0.02) consider(ratio, 0.0)
                ratio *= 1.012
            }
            val (rough, moved) = best
            val withPitch = moved != 0.0 || abs(rough - 1) <= 0.02
            for (k in -6..6) {
                val r = rough * (1 + k * 0.002)
                consider(r, if (withPitch) 12 * log2(r) else 0.0)
            }
            return best.first to best.second
        }

        private fun bestAt(a: SongPrint, start: Int, length: Int, b: SongPrint): Float {
            var best = -1f
            for (o in 0..b.frames - length) {
                val sum = dot(a.data, start * B, b.data, o * B, length * B)
                if (sum > best) best = sum
            }
            return best / length
        }

        /** The product of [n] values (a multiple of 4), four at a time: nearly all the time goes here. */
        private fun dot(a: FloatArray, x: Int, b: FloatArray, y: Int, n: Int): Float {
            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            var s3 = 0f
            var i = 0
            while (i < n) {
                s0 += a[x + i] * b[y + i]
                s1 += a[x + i + 1] * b[y + i + 1]
                s2 += a[x + i + 2] * b[y + i + 2]
                s3 += a[x + i + 3] * b[y + i + 3]
                i += 4
            }
            return s0 + s1 + s2 + s3
        }

        /**
         * Which second of this recording is which place of the original: the most alike way through
         * that rarely jumps, so a chorus is taken for the one that follows, not for its twin.
         */
        private fun pieces(here: SongPrint, original: SongPrint, speed: Double, pitch: Double, check: () -> Unit): SongFit? {
            val a = here.played(1.0, 0.0)
            val o = original.played(speed, pitch)
            val fps = SongPrint.FPS
            val block = fps / 2
            val blocks = a.frames / block
            // State s: original frame = own frame + s - offset. The last state is "not in the original".
            val offset = a.frames
            val states = a.frames + o.frames
            fun like(n: Int, s: Int): Float {
                if (s == states) return STRANGER
                val at = n * block
                val there = at + s - offset
                if (there < 0 || there > o.frames - block) return -0.2f
                return dot(a.data, at * B, o.data, there * B, block * B) / block
            }
            val jump = JUMP * fps / block
            // How the best way got to each state: straight on, a hair of drift, or a jump from the
            // state that was best then. A byte each, or two long tracks would take 90 MB.
            val from = Array(blocks) { ByteArray(states + 1) }
            val tops = IntArray(blocks)
            var score = FloatArray(states + 1) { like(0, it) }
            var next = FloatArray(states + 1)
            for (n in 1 until blocks) {
                check()
                var top = 0
                for (s in 1..states) if (score[s] > score[top]) top = s
                tops[n] = top
                for (s in 0..states) {
                    var step = STAY
                    var v = score[s]
                    // A hair of drift is not a jump.
                    if (s < states) {
                        if (s > 0 && score[s - 1] - 0.15f > v) { v = score[s - 1] - 0.15f; step = BACK }
                        if (s + 1 < states && score[s + 1] - 0.15f > v) { v = score[s + 1] - 0.15f; step = AHEAD }
                    }
                    if (score[top] - jump > v) { v = score[top] - jump; step = LEAP }
                    from[n][s] = step
                    next[s] = v + like(n, s)
                }
                score = next.also { next = score }
            }
            val path = IntArray(blocks)
            path[blocks - 1] = score.indices.maxBy { score[it] }
            for (n in blocks - 1 downTo 1) {
                val s = path[n]
                path[n - 1] = when (from[n][s]) {
                    BACK -> s - 1
                    AHEAD -> s + 1
                    LEAP -> tops[n]
                    else -> s
                }
            }

            val pieces = ArrayList<Piece>()
            var alike = 0.0
            var covered = 0
            var start = 0
            for (n in 1..blocks) {
                if (n < blocks && ((path[n] == states) == (path[n - 1] == states)) && abs(path[n] - path[n - 1]) <= 1) continue
                if (path[start] != states) {
                    for (k in start until n) alike += like(k, path[k])
                    covered += n - start
                    val middle = path[(start + n) / 2]
                    val first = start * block
                    pieces += Piece(
                        startMs = first * 1000L / fps,
                        endMs = n * block * 1000L / fps,
                        originalMs = ((first + middle - offset) * speed * 1000 / fps).toLong().coerceAtLeast(0),
                    )
                }
                start = n
            }
            if (covered == 0) return null
            return SongFit(speed, alike / covered, covered / blocks.toDouble(), pieces)
        }
    }
}
