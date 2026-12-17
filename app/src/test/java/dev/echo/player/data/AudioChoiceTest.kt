package dev.echo.player.data

import dev.echo.player.ui.sizedCover
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioChoiceTest {

    private val offered = listOf(
        YouTube.AudioFormat(251, 135_000, "a"),
        YouTube.AudioFormat(249, 52_000, "b"),
        YouTube.AudioFormat(250, 70_000, "c"),
        YouTube.AudioFormat(140, 129_000, "d"),
    )

    @Test
    fun fastConnectionGetsTheBestStream() {
        assertEquals(251, YouTube.choose(offered, 5_000_000, null).itag)
    }

    @Test
    fun slowConnectionGetsWhatItKeepsUpWith() {
        assertEquals(250, YouTube.choose(offered, 100_000, null).itag)
        assertEquals(249, YouTube.choose(offered, 60_000, null).itag)
    }

    @Test
    fun hopelessConnectionStillGetsTheLightest() {
        assertEquals(249, YouTube.choose(offered, 0, null).itag)
    }

    @Test
    fun savedStreamIsKeptWhateverTheSpeed() {
        assertEquals(249, YouTube.choose(offered, 5_000_000, 249).itag)
        assertEquals(251, YouTube.choose(offered, 0, YouTube.BEST).itag)
        // Gone from YouTube's list: picked by speed again.
        assertEquals(250, YouTube.choose(offered, 100_000, 171).itag)
    }

    @Test
    fun listCoversAreSmall() {
        val yt = "https://i.ytimg.com/vi/xKpzH5bxYsk/hqdefault.jpg?sqp=-oay&rs=AOn4"
        assertEquals("https://i.ytimg.com/vi/xKpzH5bxYsk/mqdefault.jpg", sizedCover(yt, 144))
        assertEquals("https://i.ytimg.com/vi/xKpzH5bxYsk/hqdefault.jpg", sizedCover(yt, 300))
        assertEquals(yt, sizedCover(yt, 900))
        val ytm = "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/abc=w180-h180-l90-rj", sizedCover(ytm, 132))
    }
}
