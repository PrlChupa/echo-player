package dev.echo.player.data

import dev.echo.player.ui.RuStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sqrt

/** The profile's rules, as on the desktop: the name, its letter, "your music", and a sharp avatar. */
class ProfileTest {

    @Test
    fun initialIsTheFirstLetterInCapitals() {
        assertEquals("А", initialOf("аня"))
        assertEquals("M", initialOf("  max"))
        assertEquals("J", initialOf("«jane»"))
        assertEquals("7", initialOf("7even"))
        assertNull(initialOf(""))
        assertNull(initialOf("   "))
        assertNull(initialOf("!!!"))
        // Letters outside the basic plane stay whole.
        assertEquals("𐐀", initialOf("𐐨bc"))
    }

    @Test
    fun nameKeepsOneShortLine() {
        assertEquals("Аня Петрова", nameInput("Аня\nПетрова"))
        assertEquals("Аня", nameInput("  Аня"))
        assertEquals(NAME_MAX, nameInput("x".repeat(100)).length)
    }

    private fun t(id: String, artist: String) = Track(id, "Song $id", artist, 200, null)

    @Test
    fun listeningSumsPlaysAndRanksArtists() {
        val stats = listOf(
            PlayStat(t("1", "Кино"), plays = 3),
            PlayStat(t("2", "Кино"), plays = 2),
            PlayStat(t("3", "M83"), plays = 4),
            PlayStat(t("4", "Daft Punk"), plays = 1),
            PlayStat(t("5", "Air"), plays = 1),
            PlayStat(t("6", "Skipped"), plays = 0, skips = 5),
        )
        val l = listening(stats)
        assertEquals(11, l.listens)
        assertEquals(listOf("Кино" to 5, "M83" to 4, "Air" to 1), l.topArtists)
        assertEquals(Listening(0, emptyList()), listening(emptyList()))
    }

    @Test
    fun pluralsInRussian() {
        assertEquals("прослушивание", RuStrings.profileListensWord(1))
        assertEquals("прослушивания", RuStrings.profileListensWord(3))
        assertEquals("прослушиваний", RuStrings.profileListensWord(12))
    }

    private fun argb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    private fun red(p: Int) = p shr 16 and 0xff
    private fun green(p: Int) = p shr 8 and 0xff
    private fun blue(p: Int) = p and 0xff

    /** Wide: red | green | blue, with green filling exactly the middle square. */
    private fun stripes(width: Int, height: Int): IntArray {
        val side = minOf(width, height)
        val start = (width - side) / 2
        return IntArray(width * height) { i ->
            val x = i % width
            when {
                x < start -> argb(255, 0, 0)
                x >= start + side -> argb(0, 0, 255)
                else -> argb(0, 255, 0)
            }
        }
    }

    @Test
    fun squareTakesTheMiddleAndScalesTo512() {
        val out = AvatarPixels.square(stripes(3000, 1000), 3000, 1000)
        assertEquals(512 * 512, out.size)
        for ((x, y) in listOf(0 to 0, 511 to 511, 0 to 511, 256 to 256, 511 to 0)) {
            val c = out[y * 512 + x]
            assertTrue("($x,$y)", green(c) > 200 && red(c) < 40 && blue(c) < 40)
        }
        // Tall works like wide.
        assertEquals(Triple(0, 400, 400), AvatarPixels.middle(400, 1200))
    }

    /** Fine detail everywhere: concentric rings that get ever finer, over a diagonal gradient. */
    private fun detailed(width: Int, height: Int): IntArray {
        val cx = width / 2.0
        val cy = height / 2.0
        return IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
            val ring = 0.5 + 0.5 * cos(d2 / (width * 0.9))
            val v = (ring * 200 + 55.0 * (x + y) / (width + height)).toInt().coerceIn(0, 255)
            argb(v, (v * 0.8).toInt(), 255 - v)
        }
    }

    private fun rms(a: IntArray, b: IntArray): Double {
        var sum = 0.0
        for (i in a.indices) for (shift in listOf(16, 8, 0)) {
            val d = (a[i] shr shift and 0xff) - (b[i] shr shift and 0xff)
            sum += d * d
        }
        return sqrt(sum / (a.size * 3))
    }

    @Test
    fun aBigDetailedPhotoIsAveragedSharpTo512() {
        // 3072×2048: the middle square is 2048 = 4 × 512, so the ideal result is the plain 4×4 mean.
        val w = 3072
        val photo = detailed(w, 2048)
        val out = AvatarPixels.square(photo, w, 2048)
        val ideal = IntArray(512 * 512)
        val nearest = IntArray(512 * 512)
        for (y in 0 until 512) for (x in 0 until 512) {
            var r = 0; var g = 0; var b = 0
            for (dy in 0 until 4) for (dx in 0 until 4) {
                val p = photo[(y * 4 + dy) * w + 512 + x * 4 + dx]
                r += red(p); g += green(p); b += blue(p)
            }
            ideal[y * 512 + x] = argb((r + 8) / 16, (g + 8) / 16, (b + 8) / 16)
            nearest[y * 512 + x] = photo[(y * 4 + 1) * w + 512 + x * 4 + 1]
        }
        val error = rms(out, ideal)
        // Point sampling, the blocky, aliased way, is far off; ours is the mean to rounding.
        val blocky = rms(nearest, ideal)
        assertTrue("error $error vs blocky $blocky", error < 1.0 && blocky > 20 * error)
    }

    @Test
    fun anUnevenRatioKeepsEveryPixelsShare() {
        // 1000 → 512 is no whole step: a flat colour must stay exactly that colour everywhere,
        // which only holds if every source pixel is shared out in full.
        val flat = IntArray(1000 * 1000) { argb(120, 60, 200) }
        val out = AvatarPixels.square(flat, 1000, 1000)
        assertTrue(out.all { it == argb(120, 60, 200) })
        // Half transparent stays half transparent, the colour unchanged by the alpha weighting.
        val glass = IntArray(700 * 700) { (0x80 shl 24) or (10 shl 16) or (20 shl 8) or 30 }
        val g = AvatarPixels.square(glass, 700, 700)
        assertTrue(g.all { it == glass[0] })
    }

    @Test
    fun aHugePhotoIsDecodedSmallerFirstButNeverBelowTwiceTheSize() {
        assertEquals(1, AvatarPixels.sampleSize(1500))
        assertEquals(2, AvatarPixels.sampleSize(3000))
        assertEquals(4, AvatarPixels.sampleSize(6000))
        assertEquals(1, AvatarPixels.sampleSize(300))
        for (side in listOf(1024, 2047, 2048, 4095, 4096, 9000)) {
            assertTrue(side / AvatarPixels.sampleSize(side) >= 1024)
        }
    }
}
