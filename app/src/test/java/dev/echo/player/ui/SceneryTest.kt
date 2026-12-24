package dev.echo.player.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from the desktop's SceneryTest: the rules (the pictures themselves need a screen). */
class SceneryTest {
    @After
    fun tearDown() {
        Ink.mode = ThemeMode.Dark
        Scenery.on = false
        BackdropImage.path = null
    }

    @Test
    fun onlyColourThemesHaveOne() {
        Scenery.on = true
        for (mode in listOf(ThemeMode.Dark, ThemeMode.Light, ThemeMode.System)) assertFalse("$mode", Scenery.shows(mode))
        for (mode in ThemeMode.Coloured) assertTrue("$mode", Scenery.shows(mode))
        Ink.mode = ThemeMode.Night
        assertTrue(Scenery.shows())
        Scenery.on = false
        assertFalse(Scenery.shows())
    }

    @Test
    fun yourOwnPictureWins() {
        Scenery.on = true
        BackdropImage.path = "backdrop.jpg"
        assertFalse(ThemeMode.Coloured.any { Scenery.shows(it) })
        BackdropImage.path = null
        assertTrue(ThemeMode.Coloured.all { Scenery.shows(it) })
    }

    /** One reason to rest is enough. */
    @Test
    fun theClockRunsOnlyWhenEverythingAllows() {
        assertTrue(Scenery.moves(shown = true, resumed = true, animations = true, saving = false, dialog = false))
        assertFalse(Scenery.moves(shown = false, resumed = true, animations = true, saving = false, dialog = false))
        assertFalse(Scenery.moves(shown = true, resumed = false, animations = true, saving = false, dialog = false))
        assertFalse(Scenery.moves(shown = true, resumed = true, animations = false, saving = false, dialog = false))
        assertFalse(Scenery.moves(shown = true, resumed = true, animations = true, saving = true, dialog = false))
        assertFalse(Scenery.moves(shown = true, resumed = true, animations = true, saving = false, dialog = true))
    }

    @Test
    fun aFifthOfTheBatteryIsLowUnlessCharging() {
        assertFalse(Scenery.lowBattery(21, 100, charging = false))
        assertTrue(Scenery.lowBattery(20, 100, charging = false))
        assertFalse(Scenery.lowBattery(5, 100, charging = true))
        // Some phones count to another number, and some don't tell.
        assertTrue(Scenery.lowBattery(40, 200, charging = false))
        assertFalse(Scenery.lowBattery(41, 200, charging = false))
        assertFalse(Scenery.lowBattery(-1, -1, charging = false))
    }

    @Test
    fun asksForTheFastestRateUpTo120() {
        assertEquals(120f, Scenery.wantedRate(listOf(60f, 90f, 120f)), 0f)
        assertEquals(120.00001f, Scenery.wantedRate(listOf(60f, 120.00001f, 144f)), 0f)
        assertEquals(90f, Scenery.wantedRate(listOf(90f, 60f)), 0f)
        assertEquals(0f, Scenery.wantedRate(listOf(60.000004f)), 0f)
        assertEquals(0f, Scenery.wantedRate(emptyList()), 0f)
    }

    /** Runs [pace] over frames that come [gaps] apart, for [seconds]; the gaps between those it draws. */
    private fun drawn(pace: FramePace, seconds: Int, from: Long = 1L, gaps: (Int) -> Double): List<Double> {
        val out = mutableListOf<Double>()
        var now = from
        var last = from
        var i = 0
        while (now < from + seconds * 1_000_000_000L) {
            if (pace.due(now)) {
                if (now != last) out += (now - last) / 1e6
                last = now
            }
            now += (gaps(i++) * 1e6).toLong()
        }
        return out
    }

    @Test
    fun everyEvenFrameIsDrawnWhateverTheRate() {
        for (gap in listOf(1000 / 120.0, 1000 / 90.0, 1000 / 60.0, 1000 / 30.0)) {
            val pace = FramePace()
            val all = drawn(pace, 10) { gap }
            assertEquals(1, pace.every)
            assertEquals(10_000 / gap, all.size.toDouble(), 2.0)
        }
    }

    /** One late frame in ten, and a page that opens slowly, are no reason to slow down. */
    @Test
    fun aFewLateFramesChangeNothing() {
        val pace = FramePace()
        drawn(pace, 20) { i -> if (i % 10 == 0 || i in 600..640) 25.0 else 1000 / 120.0 }
        assertEquals(1, pace.every)
    }

    @Test
    fun aPhoneThatCannotKeepUpGetsFewerButEvenFrames() {
        val beat = 1000 / 120.0
        val pace = FramePace()
        // Drawing every frame is too much: every other one is late. Every second one is fine.
        val late = drawn(pace, 10) { i -> if (pace.every == 1 && i % 2 == 0) 2 * beat else beat }
        assertEquals(2, pace.every)
        assertTrue(late.takeLast(300).all { it > 1.9 * beat && it < 2.1 * beat })
        // Later it looks whether the phone has got its breath back.
        drawn(pace, 40, from = 10_000_000_001L) { beat }
        assertEquals(1, pace.every)
    }

    @Test
    fun neverFewerThanThirtyASecond() {
        val pace = FramePace()
        drawn(pace, 20) { i -> if (i % 2 == 0) 1000 / 30.0 else 1000 / 60.0 }
        assertTrue(pace.every <= 2)
    }

    @Test
    fun onlyTheTopmostLayerDraws() {
        fun drawn() = SceneLayer.entries.filter { !Scenery.hidden(it) }
        assertEquals(SceneLayer.entries.toList(), drawn())
        Scenery.cover(SceneLayer.Artist)
        assertTrue(Scenery.hidden(SceneLayer.Tabs))
        assertFalse(Scenery.hidden(SceneLayer.Artist))
        Scenery.cover(SceneLayer.Player)
        assertEquals(listOf(SceneLayer.Player, SceneLayer.Page), drawn())
        // Two artist pages one over the other for a moment: the one that leaves doesn't uncover for both.
        Scenery.cover(SceneLayer.Artist)
        Scenery.uncover(SceneLayer.Artist)
        Scenery.uncover(SceneLayer.Player)
        assertTrue(Scenery.hidden(SceneLayer.Tabs))
        Scenery.uncover(SceneLayer.Artist)
        assertEquals(SceneLayer.entries.toList(), drawn())
    }

    @Test
    fun weakPhonesStartWithoutIt() {
        val gb = 1024L * 1024 * 1024
        assertTrue(Scenery.weakMemory(2 * gb))
        // Sold as 3 GB, a little of it kept by the system.
        assertFalse(Scenery.weakMemory(gb * 27 / 10))
        assertFalse(Scenery.weakMemory(8 * gb))
    }

    @Test
    fun nothingAppearsOrGoesWithAJump() {
        assertEquals(0f, breath(0f), 1e-4f)
        assertEquals(1f, breath(0.5f), 1e-4f)
        assertEquals(0f, breath(1f), 1e-4f)
        assertTrue(breath(0.01f) < 0.02f)
        assertEquals(0.25f, wrap(3.25f), 1e-4f)
        assertEquals(0.75f, wrap(-0.25f), 1e-4f)
    }

    @Test
    fun motesStayInRangeAndTheSame() {
        val all = motes(200, 31)
        assertEquals(200, all.size)
        for (m in all) for (v in listOf(m.x, m.y, m.size, m.pace, m.phase)) assertTrue(v >= 0f && v < 1f)
        assertEquals(all.map { it.x }, motes(200, 31).map { it.x })
    }

    /** All of them on a desktop window, fewer on a phone, the same number either way up. */
    @Test
    fun aPhoneHasFewerOfEverything() {
        assertEquals(38, crowd(38, 1280f, 800f))
        assertEquals(38, crowd(38, 2560f, 1600f))
        assertTrue(crowd(38, 360f, 800f) in 14..22)
        assertEquals(crowd(38, 800f, 360f), crowd(38, 360f, 800f))
        assertEquals(1, crowd(38, 0f, 0f))
    }

    /** Every triangle is made of points of its own sheet, and the alpha never spills into the colour. */
    @Test
    fun clothIsSewnRight() {
        val cloth = Cloth(sheets = 3, cols = 5, rows = 4)
        assertEquals(3 * 4 * 3 * 6, cloth.indices.size)
        cloth.indices.toList().chunked(3).forEachIndexed { i, corners ->
            val sheet = i / (4 * 3 * 2)
            assertTrue(corners.all { it / 20 == sheet })
            assertEquals(3, corners.toSet().size)
        }
        cloth.set(1, 2, 3, 7f, 9f, 0x123456, 0.5f)
        val at = 20 + 3 * 5 + 2
        assertEquals(7f, cloth.points[at * 2], 0f)
        assertEquals(9f, cloth.points[at * 2 + 1], 0f)
        assertEquals(0x80123456.toInt(), cloth.colors[at])
        cloth.set(0, 0, 0, 0f, 0f, 0xFFFFFF, 3f)
        assertEquals(-1, cloth.colors[0])
        cloth.set(0, 0, 0, 0f, 0f, 0xFFFFFF, -1f)
        assertEquals(0xFFFFFF, cloth.colors[0])
    }

    /** The hint is about the phone: its battery saver, not the desktop's window. */
    @Test
    fun everyLanguageHasItsOwnHint() {
        val hints = Language.entries.map { it.strings.liveBackgroundHint }
        assertEquals(Language.entries.size, hints.toSet().size)
        for (word in listOf("window", "окно", "Fenster", "ventana", "fenêtre", "finestra", "ウィンドウ", "窗口")) {
            assertFalse(word, hints.any { word in it })
        }
        for (language in Language.entries) {
            val s = language.strings
            assertTrue(language.code, s.liveBackground.isNotBlank())
            assertTrue(language.code, s.switchOn != s.crossfadeOff)
        }
    }
}
