package dev.echo.player.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylTest {
    @Test
    fun theLabelStandsOutInEveryTheme() {
        fun contrast(a: Color, b: Color): Float {
            val (dark, bright) = listOf(a.luminance(), b.luminance()).sorted()
            return (bright + 0.05f) / (dark + 0.05f)
        }
        for (m in ThemeMode.entries) {
            val c = RecordColors(Ink.paletteOf(m))
            assertTrue("$m: label on the disc", contrast(c.label, c.disc) > 4.5f)
            assertTrue("$m: sign on the label", contrast(c.mark, c.label) > 4.5f)
        }
    }

    @Test
    fun theRecordIsTheLookUntilAnotherOneIsPicked() {
        assertEquals(PlayerLook.Vinyl, PlayerLook.of(null))
        assertEquals(PlayerLook.Vinyl, PlayerLook.of("Poster"))
        assertEquals(PlayerLook.Classic, PlayerLook.of(PlayerLook.Classic.name))
    }

    @Test
    fun theArcsAngleAndProgressUndoEachOther() {
        for (half in listOf(ARC_HALF_DEG, PORTRAIT_ARC_HALF_DEG)) {
            for (p in listOf(0f, 0.25f, 0.5f, 1f)) assertEquals(p, arcProgress(arcDegrees(p, half), half), 0.001f)
        }
    }

    @Test
    fun besideTheRecordTimeGoesUpUnderItFromLeftToRight() {
        val beside = ArcPlace(0.dp, 0.dp, 100.dp, middle = 0f, half = ARC_HALF_DEG)
        assertTrue(arcProgress(beside.degrees(80f, 50f)) < arcProgress(beside.degrees(80f, -50f)))
        val under = ArcPlace(0.dp, 0.dp, 100.dp, middle = 90f, half = PORTRAIT_ARC_HALF_DEG)
        val half = PORTRAIT_ARC_HALF_DEG
        assertEquals(0.5f, arcProgress(under.degrees(0f, 100f), half), 0.001f)
        // Dragged far past the ends, even above the centre, it stays at that end.
        assertEquals(0f, arcProgress(under.degrees(-100f, -20f), half), 0.001f)
        assertEquals(1f, arcProgress(under.degrees(100f, -20f), half), 0.001f)
    }

    @Test
    fun aPullAcrossTheArcIsLeftToThePlayer() {
        val bottom = Offset(0f, 100f)
        assertTrue(alongArc(bottom, Offset(20f, 5f)))
        assertFalse(alongArc(bottom, Offset(5f, 20f)))
        assertTrue(alongArc(Offset(100f, 0f), Offset(0f, -20f)))
    }

    @Test
    fun theRecordLeavesRoomForTheWordsAndTheButtonsOnAnyPhone() {
        // Width, height, status bar, navigation bar.
        val phones = listOf(
            listOf(320, 568, 24, 48), listOf(360, 640, 24, 48), listOf(360, 640, 24, 24), listOf(360, 800, 32, 24),
            listOf(393, 852, 40, 24), listOf(412, 915, 40, 48), listOf(800, 1280, 24, 48),
        )
        for ((w, h, top, nav) in phones) {
            val r = UprightRecord(w.dp, h.dp, top.dp, nav.dp)
            val name = "${w}x$h"
            // 212: the title and the two rows of buttons.
            assertTrue(name, h.dp - nav.dp - 212.dp - r.bottom(r.restY) >= 120.dp - 0.01.dp)
            assertTrue(name, r.radius * 2 <= w.dp)
            // Most of the disc is on the screen, and the words opened up do get more room.
            assertTrue(name, r.restY > 0.dp)
            assertTrue(name, r.liftedY < r.restY)
            assertTrue(name, r.bottom(r.liftedY) > (top + 48).dp)
        }
        // On a tall phone the whole disc shows.
        val tall = UprightRecord(412.dp, 915.dp, 40.dp, 24.dp)
        assertTrue(tall.restY - tall.radius >= 40.dp)
    }

    @Test
    fun fastScreensDrawTheRecordEvenlyAndAtMost72TimesASecond() {
        fun drawn(hz: Int): Int {
            var last = 0L
            var n = 0
            for (i in 1..hz) {
                val now = i * 1_000_000_000L / hz
                if (frameDue(last, now)) { last = now; n++ }
            }
            return n
        }
        assertEquals(60, drawn(60))
        assertEquals(45, drawn(90))
        assertEquals(60, drawn(120))
        assertEquals(72, drawn(144))
    }

    @Test
    fun theRecordSpeedsUpCoastsAfterPauseAndStops() {
        val spin = Spin()
        repeat(180) { spin.step(1 / 60f, turning = true) }
        assertEquals(24f, spin.speed, 0.5f)
        val angle = spin.angle
        spin.step(1 / 60f, turning = false)
        assertTrue(spin.angle > angle)
        repeat(600) { spin.step(1 / 60f, turning = false) }
        assertEquals(0f, spin.speed, 0f)
    }
}
