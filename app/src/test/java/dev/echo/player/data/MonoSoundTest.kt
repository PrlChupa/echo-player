package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** What a phone's decoder gives out, turned into mono at one rate: [MonoSound]. */
class MonoSoundTest {

    private fun tone(hz: Double, rate: Int, seconds: Int = 1) = FloatArray(rate * seconds) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    /** [channels] as a decoder would give them, in pieces, each with room around its samples. */
    private fun convert(rate: Int, float: Boolean, vararg channels: FloatArray): FloatArray {
        var out = FloatArray(0)
        val sound = MonoSound(rate, channels.size, float) { samples, n -> out += samples.copyOf(n); true }
        val size = (if (float) 4 else 2) * channels.size
        for (piece in channels[0].indices.chunked(1_024)) {
            val buffer = ByteBuffer.allocateDirect(piece.size * size + 32).order(ByteOrder.nativeOrder())
            buffer.position(16)
            for (i in piece) for (c in channels) if (float) buffer.putFloat(c[i]) else buffer.putShort((c[i] * 32767).toInt().toShort())
            buffer.flip()
            buffer.position(16)
            sound.take(buffer)
        }
        return out
    }

    private fun assertTone(hz: Double, got: FloatArray) {
        assertEquals(SongPrint.RATE.toDouble(), got.size.toDouble(), 20.0)
        val expected = tone(hz, SongPrint.RATE)
        for (i in 50 until got.size - 50) assertEquals("sample $i", expected[i], got[i], 0.01f)
    }

    @Test
    fun everyRateAndKindOfSamplesSoundsTheSame() {
        for (rate in listOf(16_000, 22_050, 44_100, 48_000, 96_000)) for (float in listOf(false, true)) {
            val tone = tone(1_000.0, rate)
            assertTone(1_000.0, convert(rate, float, tone))
            assertTone(1_000.0, convert(rate, float, tone, tone))
        }
    }

    @Test
    fun channelsAreAveraged() {
        val tone = tone(440.0, 48_000)
        val opposite = FloatArray(tone.size) { -tone[it] }
        assertTrue(convert(48_000, false, tone, opposite).all { abs(it) < 0.001f })
    }

    @Test
    fun whatIsTooHighIsGoneInsteadOfComingBackLower() {
        // 18 kHz at 48 kHz would turn into 4050 Hz at 22050.
        assertTrue(convert(48_000, true, tone(18_000.0, 48_000)).drop(100).dropLast(100).all { abs(it) < 0.01f })
    }

    @Test
    fun stopsWhenThereIsEnough() {
        val sound = MonoSound(22_050, 1, true) { _, _ -> false }
        assertEquals(false, sound.take(ByteBuffer.allocate(4 * 50_000).order(ByteOrder.nativeOrder())))
    }
}
