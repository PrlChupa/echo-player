package dev.echo.player.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Turns what a decoder gives out (interleaved PCM of any rate and number of channels) into mono
 * samples at [SongPrint.RATE], piece by piece. [into] gets the samples and how many of them count,
 * and answers whether it wants more.
 */
class MonoSound(
    private val rate: Int,
    private val channels: Int,
    /** 32-bit floats; otherwise 16-bit integers. */
    private val float: Boolean,
    private val into: (FloatArray, Int) -> Boolean,
) {
    init {
        require(rate in 4_000..384_000 && channels in 1..16) { "$rate Hz, $channels channels" }
    }

    private val step = rate.toDouble() / SongPrint.RATE
    /**
     * A low-pass filter at [PHASES] places between two samples: what is above half of the new rate
     * would otherwise come back as notes that aren't there.
     */
    private val half = ceil(ZEROS * maxOf(step, 1.0)).toInt()
    private val taps = 2 * half
    private val filter: FloatArray = FloatArray((PHASES + 1) * taps).also { out ->
        val cutoff = 0.95 / maxOf(step, 1.0)
        for (p in 0..PHASES) {
            var sum = 0.0
            for (k in 0 until taps) {
                val x = k - half + 1 - p / PHASES.toDouble()
                val sinc = if (abs(x) < 1e-9) cutoff else sin(PI * x * cutoff) / (PI * x)
                val v = sinc * (0.5 + 0.5 * cos(PI * (x / half).coerceIn(-1.0, 1.0)))
                out[p * taps + k] = v.toFloat()
                sum += v
            }
            for (k in 0 until taps) out[p * taps + k] = (out[p * taps + k] / sum).toFloat()
        }
    }

    /** Mono samples at [rate] still needed; the first ones are silence before the start. */
    private var pending = FloatArray(16_384)
    private var count = half - 1
    /** Where in [pending] the next sample comes from. */
    private var at = (half - 1).toDouble()
    private val out = FloatArray(4_096)

    /** Takes all of [buffer], from its position to its limit; false when no more is wanted. */
    fun take(buffer: ByteBuffer): Boolean {
        buffer.order(ByteOrder.nativeOrder())
        if (float) {
            val samples = buffer.asFloatBuffer()
            mix(samples.remaining() / channels) { samples.get(it) }
        } else {
            val samples = buffer.asShortBuffer()
            mix(samples.remaining() / channels) { samples.get(it) / 32768f }
        }
        return resample()
    }

    private inline fun mix(frames: Int, sample: (Int) -> Float) {
        if (count + frames > pending.size) pending = pending.copyOf(maxOf(count + frames, pending.size * 2))
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += sample(f * channels + c)
            pending[count + f] = sum / channels
        }
        count += frames
    }

    private fun resample(): Boolean {
        var n = 0
        while (true) {
            val i = floor(at).toInt()
            if (i + half >= count) break
            val p = ((at - i) * PHASES + 0.5).toInt() * taps
            val from = i - half + 1
            var sum = 0f
            for (k in 0 until taps) sum += pending[from + k] * filter[p + k]
            out[n++] = sum
            at += step
            if (n == out.size) {
                if (!into(out, n)) return false
                n = 0
            }
        }
        val used = (floor(at).toInt() - half + 1).coerceIn(0, count)
        System.arraycopy(pending, used, pending, 0, count - used)
        count -= used
        at -= used
        return n == 0 || into(out, n)
    }

    private companion object {
        const val PHASES = 64
        /** Zero crossings of the filter on each side: plenty for telling notes apart. */
        const val ZEROS = 6
    }
}
