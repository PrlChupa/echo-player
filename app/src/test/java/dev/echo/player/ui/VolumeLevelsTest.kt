package dev.echo.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeLevelsTest {
    @Test
    fun staysWithinThePhonesSteps() {
        val v = VolumeLevels(max = 15, level = 7)
        assertEquals(15, v.setFraction(1.4f))
        assertEquals(0, v.setFraction(-1f))
        assertEquals(8, v.setFraction(0.5f))
        assertEquals(15, v.set(99))
    }

    @Test
    fun unmuteReturnsToThePreviousLevel() {
        val v = VolumeLevels(max = 15, level = 11)
        assertEquals(0, v.toggleMute())
        assertTrue(v.muted)
        assertEquals(11, v.toggleMute())
    }

    @Test
    fun levelSetWithPhoneButtonsIsTheOneUnmuteReturnsTo() {
        val v = VolumeLevels(max = 15, level = 11)
        v.toggleMute()
        v.sync(4) // the phone's volume buttons
        assertEquals(4, v.level)
        assertEquals(0, v.toggleMute())
        assertEquals(4, v.toggleMute())
    }

    @Test
    fun unmuteFromSilentStartGivesAudibleLevel() {
        val v = VolumeLevels(max = 15, level = 0)
        assertTrue(v.toggleMute() > 0)
    }
}
