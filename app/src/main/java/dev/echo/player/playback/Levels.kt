package dev.echo.player.playback

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow

/**
 * How loud each band of the music is right now, for the equalizer on the wave card. Fed with the
 * decoded sound on its way to the speaker, stamped with its time in the track, and released only
 * when that moment is actually heard, so the bars land on the beat rather than ahead of it.
 * Band 0 is the bass.
 */
class LevelAnalyzer {
    private var rate = 0
    private var window = 2048
    private var hop = 800
    private var edges = IntArray(BANDS + 1)
    private var hann = FloatArray(0)
    private val re = FloatArray(MAX_WINDOW)
    private val im = FloatArray(MAX_WINDOW)

    // Mono samples waiting to be measured, and the time of the first of them.
    private var pending = FloatArray(MAX_WINDOW * 4)
    private var pendingCount = 0
    private var pendingStartUs = 0L

    // Each band against its own recent loud parts, so every bar gets to move.
    private val top = FloatArray(BANDS) { -60f }
    private val shown = FloatArray(BANDS)

    private val queue = ArrayDeque<Frame>()

    private class Frame(val timeUs: Long, val bands: FloatArray)

    @Synchronized
    fun configure(sampleRate: Int) {
        if (sampleRate == rate) return
        rate = sampleRate
        // About 45 ms of sound per measurement, 60 measurements a second, whatever the rate.
        window = Integer.highestOneBit((sampleRate * 0.045).toInt().coerceIn(256, MAX_WINDOW))
        hop = (sampleRate / FPS).coerceAtLeast(1)
        hann = FloatArray(window) { (0.5 - 0.5 * cos(2 * PI * it / (window - 1))).toFloat() }
        edges = bandEdges(sampleRate, window)
        flush()
    }

    @Synchronized
    fun flush() {
        pendingCount = 0
        queue.clear()
        shown.fill(0f)
    }

    /** Mono samples −1..1 starting at [timeUs] in the track. */
    @Synchronized
    fun add(samples: FloatArray, count: Int, timeUs: Long) {
        if (rate == 0) return
        val expected = pendingStartUs + pendingCount * 1_000_000L / rate
        // A jump (seek, a new track) starts the measurement over.
        if (pendingCount > 0 && kotlin.math.abs(timeUs - expected) > 50_000) pendingCount = 0
        if (pendingCount == 0) pendingStartUs = timeUs
        if (pendingCount + count > pending.size) pending = pending.copyOf((pendingCount + count) * 2)
        System.arraycopy(samples, 0, pending, pendingCount, count)
        pendingCount += count

        while (pendingCount >= window) {
            val bands = measure()
            // The middle of the window is what this measurement hears.
            queue.addLast(Frame(pendingStartUs + (window / 2) * 1_000_000L / rate, bands))
            if (queue.size > MAX_QUEUE) queue.removeFirst()
            System.arraycopy(pending, hop, pending, 0, pendingCount - hop)
            pendingCount -= hop
            pendingStartUs += hop * 1_000_000L / rate
        }
    }

    /** The sound at [positionUs] is being heard now: publish its levels. */
    @Synchronized
    fun heard(positionUs: Long) {
        var latest: Frame? = null
        while (queue.isNotEmpty() && queue.first().timeUs <= positionUs) latest = queue.removeFirst()
        latest?.let { Levels.publish(it.bands) }
    }

    private fun measure(): FloatArray {
        for (k in 0 until window) {
            re[k] = pending[k] * hann[k]
            im[k] = 0f
        }
        fft(re, im, window)
        val fall = 1f / (FALL_SECONDS * FPS)
        val out = FloatArray(BANDS)
        for (b in 0 until BANDS) {
            var power = 0.0
            for (bin in edges[b] until edges[b + 1]) power += re[bin] * re[bin] + im[bin] * im[bin]
            power /= (edges[b + 1] - edges[b]).coerceAtLeast(1)
            val db = (10 * log10(power + 1e-12)).toFloat()
            // The loud mark follows peaks at once and relaxes slowly, so a quiet intro still moves.
            top[b] = if (db > top[b]) db else top[b] - TOP_RELAX_DB_PER_FRAME
            val v = ((db - (top[b] - RANGE_DB)) / RANGE_DB).coerceIn(0f, 1f).pow(1.6f)
            shown[b] = if (v > shown[b]) v else (shown[b] - fall).coerceAtLeast(v)
            out[b] = shown[b]
        }
        return out
    }

    companion object {
        const val BANDS = 20
        private const val FPS = 60
        private const val MAX_WINDOW = 4096
        private const val MAX_QUEUE = 240 // 4 s ahead is far more than any audio buffer
        private const val LOW_HZ = 45.0
        private const val HIGH_HZ = 10_000.0
        private const val RANGE_DB = 30f
        private const val FALL_SECONDS = 0.28f
        private const val TOP_RELAX_DB_PER_FRAME = 0.06f // ~3.6 dB a second

        /** Log-spaced band edges in FFT bins, each band at least one bin wide. */
        fun bandEdges(rate: Int, window: Int): IntArray {
            val binHz = rate.toDouble() / window
            val edges = IntArray(BANDS + 1)
            for (i in 0..BANDS) {
                val hz = LOW_HZ * (HIGH_HZ / LOW_HZ).pow(i / BANDS.toDouble())
                edges[i] = (hz / binHz).toInt().coerceIn(1, window / 2)
            }
            for (i in 1..BANDS) if (edges[i] <= edges[i - 1]) edges[i] = edges[i - 1] + 1
            return edges
        }

        /** In-place radix-2 FFT of the first [n] values. */
        fun fft(re: FloatArray, im: FloatArray, n: Int) {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val angle = -2 * PI / len
                val wr = cos(angle).toFloat()
                val wi = kotlin.math.sin(angle).toFloat()
                var i = 0
                while (i < n) {
                    var cr = 1f
                    var ci = 0f
                    for (k in 0 until len / 2) {
                        val a = i + k
                        val b = a + len / 2
                        val xr = re[b] * cr - im[b] * ci
                        val xi = re[b] * ci + im[b] * cr
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                        val nr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}

/** The levels heard right now, read by the wave card every frame. */
object Levels {
    private class Snapshot(val bands: FloatArray, val atNanos: Long)

    private val latest = AtomicReference<Snapshot?>(null)

    /** How many screens show the bars; with none, the sound isn't analyzed at all. */
    val watchers = java.util.concurrent.atomic.AtomicInteger(0)

    fun publish(bands: FloatArray) = latest.set(Snapshot(bands, System.nanoTime()))

    /** Current levels, or null when nothing has been heard for a moment (paused, loading). */
    fun now(): FloatArray? {
        val s = latest.get() ?: return null
        return if (System.nanoTime() - s.atNanos > 400_000_000L) null else s.bands
    }
}
