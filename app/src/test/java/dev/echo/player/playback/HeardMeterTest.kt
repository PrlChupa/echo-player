package dev.echo.player.playback

import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.echo.player.data.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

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

    /** What feeds the meter: a report a minute and on a pause, none on a stall. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reportsGoOutEveryMinuteAndOnAPause() = runTest {
        var sounding = true
        var wanted = true
        val item = MediaItem.Builder().setMediaId("a").build()
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "isPlaying" -> sounding
                "getPlayWhenReady" -> wanted
                "getPlaybackState" -> if (sounding || !wanted) Player.STATE_READY else Player.STATE_BUFFERING
                "getCurrentMediaItem" -> item
                else -> error("not expected: ${method.name}")
            }
        } as Player
        val listener = HeardListener(this, { player }, HeardMeter({ testScheduler.currentTime }) { t, ms -> reports += t.id to ms })
        fun event() = listener.onEvents(player, Player.Events(FlagSet.Builder().build()))

        event()
        advanceTimeBy(130_000)
        assertEquals(listOf("a" to 60_000L, "a" to 60_000L), reports)
        sounding = false // a stall
        event()
        advanceTimeBy(5_000)
        sounding = true
        event()
        advanceTimeBy(5_000)
        assertEquals(2, reports.size)
        sounding = false
        wanted = false
        event()
        assertEquals("a" to 15_000L, reports.last())
        advanceTimeBy(600_000)
        assertEquals(3, reports.size)
    }
}
