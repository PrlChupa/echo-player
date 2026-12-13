package dev.echo.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LevelAnalyzerTest {
    private val rate = 48_000

    private fun tone(hz: Double, seconds: Double) =
        FloatArray((rate * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun bandOf(hz: Double): Int {
        val edges = LevelAnalyzer.bandEdges(rate, 2048)
        val bin = (hz / (rate / 2048.0)).toInt()
        return (0 until LevelAnalyzer.BANDS).first { bin < edges[it + 1] }
    }

    @Test
    fun aBassToneLightsTheBassAndNotTheTreble() {
        val a = LevelAnalyzer().apply { configure(rate) }
        // A quiet start, so the band has something to be loud against.
        a.add(FloatArray(rate) { 0.001f * sin(it.toFloat()) }, rate, 0)
        val bass = tone(80.0, 1.0)
        a.add(bass, bass.size, 1_000_000)
        a.heard(1_900_000)
        val levels = Levels.now()
        assertNotNull(levels)
        val low = bandOf(80.0)
        assertTrue("bass ${levels!![low]}", levels[low] > 0.5f)
        assertTrue("treble ${levels[LevelAnalyzer.BANDS - 1]}", levels[LevelAnalyzer.BANDS - 1] < 0.2f)
    }

    @Test
    fun nothingIsPublishedBeforeItIsHeard() {
        val a = LevelAnalyzer().apply { configure(rate) }
        val t = tone(1000.0, 0.5)
        Levels.publish(FloatArray(LevelAnalyzer.BANDS))
        Thread.sleep(450) // let the previous snapshot go stale
        a.add(t, t.size, 10_000_000)
        a.heard(9_000_000) // still before this sound
        assertNull(Levels.now())
        a.heard(10_400_000)
        assertNotNull(Levels.now())
    }

    @Test
    fun fftFindsTheRightBin() {
        val n = 1024
        val re = FloatArray(n) { sin(2 * PI * 32 * it / n).toFloat() }
        val im = FloatArray(n)
        LevelAnalyzer.fft(re, im, n)
        val peak = (0 until n / 2).maxBy { re[it] * re[it] + im[it] * im[it] }
        assertEquals(32, peak)
    }
}
