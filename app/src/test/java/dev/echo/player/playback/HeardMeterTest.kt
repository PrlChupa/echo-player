package dev.echo.player.playback

import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class HeardMeterTest {
    private val a = Track("a", "A", "Артист", 200, null)
    private val b = Track("b", "B", "Артист", 200, null)
    private var now = 1_000L
    private val reports = mutableListOf<Pair<String, Long>>()
    private val meter = HeardMeter({ now }) { track, ms -> reports += track.id to ms }

    @Test
    fun onlySoundCounts() {
        meter.update(a, sounding = false) // loading
        now += 5_000
        meter.update(a, sounding = true)
        now += 10_000
        meter.update(a, sounding = false) // a seek or a stall: nothing to write yet
        now += 3_000
        meter.update(a, sounding = true)
        now += 7_000
        assertEquals(emptyList<Pair<String, Long>>(), reports)
        meter.update(a, sounding = false) // a pause
        meter.flush()
        now += 60_000
        meter.flush()
        assertEquals(listOf("a" to 17_000L), reports)
    }

    /** From track to track, a crossfade included, the time adds up to what passed, no more. */
    @Test
    fun eachTrackGetsItsOwnTime() {
        meter.update(a, sounding = true)
        now += 60_000
        meter.flush()
        now += 20_000
        meter.update(b, sounding = true)
        now += 4_000
        meter.update(null, sounding = false)
        assertEquals(listOf("a" to 60_000L, "a" to 20_000L, "b" to 4_000L), reports)
    }
}
