package dev.echo.player.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatChoiceTest {

    @Test
    fun cyclesOffAllOne() {
        assertEquals(Player.REPEAT_MODE_ALL, RepeatChoice.next(Player.REPEAT_MODE_OFF))
        assertEquals(Player.REPEAT_MODE_ONE, RepeatChoice.next(Player.REPEAT_MODE_ALL))
        assertEquals(Player.REPEAT_MODE_OFF, RepeatChoice.next(Player.REPEAT_MODE_ONE))
    }

    /** A list plays in the picked mode, "off" included; the wave never repeats. */
    @Test
    fun aListFollowsThePickAndTheWaveNeverRepeats() {
        for (picked in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)) {
            assertEquals(picked, RepeatChoice.forQueue(picked, wave = false))
            assertEquals(Player.REPEAT_MODE_OFF, RepeatChoice.forQueue(picked, wave = true))
        }
    }

    /** The mode survives a restart; until picked (or unreadable), the whole list repeats. */
    @Test
    fun repeatIsRemembered() {
        assertEquals(Player.REPEAT_MODE_ALL, RepeatChoice.load(null))
        for (mode in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)) {
            assertEquals(mode, RepeatChoice.load(RepeatChoice.save(mode)))
        }
        assertEquals(Player.REPEAT_MODE_ALL, RepeatChoice.load("Sometimes"))
        // The words themselves are already in people's settings, so they can't change.
        assertEquals(Player.REPEAT_MODE_OFF, RepeatChoice.load("Off"))
        assertEquals(Player.REPEAT_MODE_ONE, RepeatChoice.load("One"))
        assertEquals(Player.REPEAT_MODE_ALL, RepeatChoice.load("All"))
    }
}
