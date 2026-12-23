package dev.echo.player.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest {

    private class FakeMusic(override var playing: Boolean = true) : SleepTimer.Music {
        var pauses = 0
        val levels = mutableListOf<Float>()
        override fun level(level: Float) { levels += level }
        override fun pause() { pauses++; playing = false }
    }

    /** The clock can also jump ahead of the coroutines, as when the phone sleeps. */
    private var slept = 0L

    private fun TestScope.timer(music: FakeMusic) =
        SleepTimer(this, clock = { testScheduler.currentTime + slept }).also { it.music = music }

    @Test
    fun goesQuietThenPausesAndTheVolumeComesBack() = runTest {
        val music = FakeMusic()
        val timer = timer(music)
        timer.start(15)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(SleepState.In(14 * 60_000L), timer.state.value)
        advanceTimeBy(14 * 60_000L - SleepTimer.FADE_MS - 1)
        assertTrue("тише раньше времени", music.levels.isEmpty())
        advanceTimeBy(SleepTimer.FADE_MS / 2)
        assertEquals(0.5f, music.levels.last(), 0.02f)
        assertEquals(0, music.pauses)
        advanceTimeBy(SleepTimer.FADE_MS)
        assertEquals(1, music.pauses)
        assertEquals(music.levels.dropLast(1), music.levels.dropLast(1).sortedDescending())
        assertTrue(music.levels[music.levels.size - 2] < 0.02f)
        assertEquals(1f, music.levels.last(), 0f)
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun alreadyPausedItJustTurnsOff() = runTest {
        val music = FakeMusic(playing = false)
        val timer = timer(music)
        timer.start(15)
        advanceTimeBy(16 * 60_000L)
        assertEquals(0, music.pauses)
        assertTrue(music.levels.all { it == 1f })
        assertEquals(SleepState.Off, timer.state.value)
    }

    /** Paused, the phone slept past the time; music started in the morning must not be stopped. */
    @Test
    fun overdueTimerLeavesNewMusicAlone() = runTest {
        val music = FakeMusic(playing = false)
        val timer = timer(music)
        timer.start(30)
        advanceTimeBy(60_000)
        slept = 8 * 3_600_000L
        music.playing = true
        advanceTimeBy(5_000)
        assertEquals(0, music.pauses)
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun turnedOffOrRestartedMidFadeTheVolumeComesBack() = runTest {
        val music = FakeMusic()
        val timer = timer(music)
        timer.start(15)
        advanceTimeBy(15 * 60_000L - 2_000)
        assertTrue(music.levels.last() < 0.5f)
        timer.cancel()
        advanceTimeBy(10_000)
        assertEquals(1f, music.levels.last(), 0f)

        timer.start(15)
        advanceTimeBy(15 * 60_000L - 2_000)
        timer.start(30)
        runCurrent()
        assertEquals(1f, music.levels.last(), 0f)
        advanceTimeBy(20 * 60_000L)
        assertEquals(0, music.pauses)
        advanceTimeBy(11 * 60_000L)
        assertEquals(1, music.pauses)
    }

    @Test
    fun endOfTrackStopsOnce() = runTest {
        val timer = timer(FakeMusic())
        assertFalse(timer.stopsHere())
        timer.start(15)
        timer.atEndOfTrack()
        advanceTimeBy(20 * 60_000L)
        assertEquals("время больше не считается", SleepState.EndOfTrack, timer.state.value)
        assertTrue(timer.stopsHere())
        assertFalse(timer.stopsHere())
        assertEquals(SleepState.Off, timer.state.value)
    }

    /** Paused by hand while going quiet: it isn't paused again, and plays at full volume next time. */
    @Test
    fun pausedByHandMidFadeTheVolumeComesBackAtOnce() = runTest {
        val music = FakeMusic()
        val timer = timer(music)
        timer.start(15)
        advanceTimeBy(15 * 60_000L - 3_000)
        assertTrue(music.levels.last() < 1f)
        music.playing = false
        advanceTimeBy(100)
        assertEquals(1f, music.levels.last(), 0f)
        advanceTimeBy(10_000)
        assertEquals(0, music.pauses)
        assertEquals(1f, music.levels.last(), 0f)
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun thePlayerGoneMidFadeTheTimerStillEnds() = runTest {
        val timer = timer(FakeMusic())
        timer.start(15)
        advanceTimeBy(15 * 60_000L - 3_000)
        timer.music = null
        advanceTimeBy(10_000)
        assertEquals(SleepState.Off, timer.state.value)
    }

    /** "At the end of the track" picked while already going quiet: loud again until it ends. */
    @Test
    fun endOfTrackPickedMidFadeGivesTheVolumeBack() = runTest {
        val music = FakeMusic()
        val timer = timer(music)
        timer.start(15)
        advanceTimeBy(15 * 60_000L - 2_000)
        timer.atEndOfTrack()
        advanceTimeBy(60_000)
        assertEquals(1f, music.levels.last(), 0f)
        assertEquals(0, music.pauses)
        timer.cancel()
        assertFalse("выключен: трек кончается как обычно", timer.stopsHere())
    }
}
