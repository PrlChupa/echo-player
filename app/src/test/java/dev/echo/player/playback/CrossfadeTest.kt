package dev.echo.player.playback

import dev.echo.player.playback.CrossfadeCurve.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The arithmetic of the smooth transition, and the setting that turns it on. */
class CrossfadeTest {

    @Test
    fun equalPowerKeepsTheLoudnessEven() {
        assertEquals(1f to 0f, CrossfadeCurve.gains(0f))
        val (endOut, endIn) = CrossfadeCurve.gains(1f)
        assertEquals(0f, endOut, 1e-6f)
        assertEquals(1f, endIn, 1e-6f)
        for (i in 0..20) {
            val (out, into) = CrossfadeCurve.gains(i / 20f)
            // Power, not amplitude, adds up to one: no dip in the middle, unlike a straight line.
            assertEquals(1f, out * out + into * into, 1e-5f)
        }
        val (midOut, midIn) = CrossfadeCurve.gains(0.5f)
        assertEquals(0.7071f, midOut, 1e-3f)
        assertEquals(midOut, midIn, 1e-6f)
        // Out of range is held at the ends.
        assertEquals(CrossfadeCurve.gains(0f), CrossfadeCurve.gains(-1f))
        assertEquals(CrossfadeCurve.gains(1f), CrossfadeCurve.gains(2f))
    }

    @Test
    fun theCurveRisesAndFallsSteadily() {
        var last = CrossfadeCurve.gains(0f)
        for (i in 1..50) {
            val now = CrossfadeCurve.gains(i / 50f)
            assertTrue(now.first < last.first)
            assertTrue(now.second > last.second)
            last = now
        }
    }

    @Test
    fun shortTracksGetAShorterFadeOrNone() {
        // Long tracks: the setting as it is.
        assertEquals(6_000L, CrossfadeCurve.lengthMs(6_000, 200_000, 180_000))
        // Off is off.
        assertEquals(0L, CrossfadeCurve.lengthMs(0, 200_000, 180_000))
        // Shorter than twice the fade: half of the shorter track.
        assertEquals(5_000L, CrossfadeCurve.lengthMs(10_000, 10_000, 180_000))
        assertEquals(4_000L, CrossfadeCurve.lengthMs(10_000, 180_000, 8_000))
        // So short a fade would sound like a cut: none.
        assertEquals(0L, CrossfadeCurve.lengthMs(3_000, 1_500, 180_000))
        assertEquals(0L, CrossfadeCurve.lengthMs(3_000, 1_998, 180_000))
        assertEquals(CrossfadeCurve.MIN_MS, CrossfadeCurve.lengthMs(3_000, 2_000, 180_000))
        // The next track's length unknown: it doesn't limit; the current one's unknown: no fade.
        assertEquals(3_000L, CrossfadeCurve.lengthMs(3_000, 200_000, 0))
        assertEquals(0L, CrossfadeCurve.lengthMs(3_000, 0, 200_000))
    }

    @Test
    fun theFadeBeginsItsLengthBeforeTheEnd() {
        assertEquals(194_000L, CrossfadeCurve.startAtMs(200_000, 6_000))
        assertEquals(0L, CrossfadeCurve.startAtMs(2_000, 6_000))
        assertEquals(3_000L, CrossfadeCurve.startAtMs(6_000, 3_000))
    }

    @Test
    fun repeatOneAndTheEndOfTheQueueGoThePlainWay() {
        assertEquals(6_000L, CrossfadeCurve.plan(6_000, repeatOne = false, hasNext = true, outMs = 200_000, inMs = 180_000))
        assertEquals(0L, CrossfadeCurve.plan(6_000, repeatOne = true, hasNext = true, outMs = 200_000, inMs = 180_000))
        assertEquals(0L, CrossfadeCurve.plan(6_000, repeatOne = false, hasNext = false, outMs = 200_000, inMs = 180_000))
        assertEquals(0L, CrossfadeCurve.plan(0, repeatOne = false, hasNext = true, outMs = 200_000, inMs = 180_000))
    }

    @Test
    fun eachMomentOfTheEndingTrackHasItsStep() {
        val out = 200_000L
        val fade = 6_000L
        // Off: nothing ever happens.
        assertEquals(Step.Wait, CrossfadeCurve.step(0, out, 199_000, nextReady = true))
        // Long before the end: nothing yet.
        assertEquals(Step.Wait, CrossfadeCurve.step(fade, out, 100_000, nextReady = false))
        // Shortly before the fade the next track opens, paused.
        assertEquals(Step.Prepare, CrossfadeCurve.step(fade, out, 194_000 - CrossfadeCurve.PREPARE_AHEAD_MS, nextReady = false))
        assertEquals(Step.Prepare, CrossfadeCurve.step(fade, out, 190_000, nextReady = true))
        // At the start of the fade it starts, once open.
        assertEquals(Step.Start, CrossfadeCurve.step(fade, out, 194_000, nextReady = true))
        // Not open yet: still worth waiting while a fade fits in what's left.
        assertEquals(Step.Prepare, CrossfadeCurve.step(fade, out, 196_000, nextReady = false))
        assertEquals(Step.Start, CrossfadeCurve.step(fade, out, 197_000, nextReady = true))
        // Too little left: the plain way.
        assertEquals(Step.GiveUp, CrossfadeCurve.step(fade, out, 199_500, nextReady = false))
        assertEquals(Step.GiveUp, CrossfadeCurve.step(fade, out, 199_500, nextReady = true))
        // The last moment a fade is still worth it, and one past the end (the length was a little off).
        assertEquals(Step.Start, CrossfadeCurve.step(fade, out, 199_000, nextReady = true))
        assertEquals(Step.GiveUp, CrossfadeCurve.step(fade, out, 200_300, nextReady = true))
    }

    @Test
    fun theSettingTakesOnlyTheOfferedLengths() {
        assertEquals(listOf(0, 3, 6, 10), TrackFade.choices)
        assertEquals(0, TrackFade.load(null))
        assertEquals(6, TrackFade.load(6))
        assertEquals(10, TrackFade.load(10))
        assertEquals(0, TrackFade.load(7))
        assertEquals(0, TrackFade.load(-3))
    }
}
