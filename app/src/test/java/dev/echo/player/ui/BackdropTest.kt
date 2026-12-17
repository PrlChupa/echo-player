package dev.echo.player.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Ported from the desktop's BackdropTest: the file handling and the sizes (decoding needs a phone). */
class BackdropTest {
    private val dir = File.createTempFile("echo-backdrop", "").apply { delete(); mkdirs() }
    private val data = File(dir, "backdrop")

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun backdrops() = data.listFiles().orEmpty().map { it.name }.sorted()

    @Test
    fun installWritesBackdropAndReplacesThePrevious() {
        val first = BackdropFiles.install(data, "png") { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(File(data, "backdrop.png"), first)
        assertEquals(listOf("backdrop.png"), backdrops())

        val second = BackdropFiles.install(data) { it.write(byteArrayOf(4, 5)) }
        assertEquals("backdrop.jpg", second.name)
        assertEquals(listOf("backdrop.jpg"), backdrops())
        assertEquals(listOf<Byte>(4, 5), second.readBytes().toList())
    }

    @Test
    fun aFailedWriteKeepsTheCurrentBackdrop() {
        val current = BackdropFiles.install(data) { it.write(byteArrayOf(7)) }
        val failed = runCatching { BackdropFiles.install(data) { throw java.io.IOException("disk full") } }
        assertTrue(failed.isFailure)
        assertEquals(listOf("backdrop.jpg"), backdrops())
        assertEquals(listOf<Byte>(7), current.readBytes().toList())
    }

    @Test
    fun clearRemovesOnlyTheBackdrop() {
        BackdropFiles.install(data) { it.write(byteArrayOf(1)) }
        File(data, "settings.json").writeText("{}")
        BackdropFiles.clear(data)
        assertEquals(listOf("settings.json"), backdrops())
    }

    @Test
    fun bigPicturesAreScaledDownToTheLongSide() {
        assertEquals(BackdropSize.MAX_SIDE to 640, BackdropSize.fit(4000, 1000))
        assertEquals(300 to 1500, BackdropSize.fit(600, 3000, maxSide = 1500))
    }

    @Test
    fun smallPicturesKeepTheirSize() {
        assertEquals(320 to 200, BackdropSize.fit(320, 200))
    }

    @Test
    fun samplingNeverGoesBelowTheLongSide() {
        assertEquals(1, BackdropSize.sampleSize(320, 200))
        assertEquals(1, BackdropSize.sampleSize(4000, 3000)) // halving would give 2000 < 2560
        assertEquals(2, BackdropSize.sampleSize(8000, 6000))
        assertEquals(4, BackdropSize.sampleSize(12000, 9000, maxSide = 2000))
        for (w in listOf(2560, 5120, 9000, 12000)) {
            assertTrue(w / BackdropSize.sampleSize(w, 100) >= BackdropSize.MAX_SIDE)
        }
    }
}
