package dev.echo.player.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveQueueTest {

    private fun track(id: String) = Track(id, id, "artist", 200, null)

    @Test
    fun playbackAsksForMoreOnlyWhenRunningLow() {
        assertFalse(WaveQueue.runningLow(size = 20, index = 0))
        assertFalse(WaveQueue.runningLow(size = 20, index = 15)) // four left ahead
        assertTrue(WaveQueue.runningLow(size = 20, index = 16)) // three left ahead
        assertTrue(WaveQueue.runningLow(size = 20, index = 19))
    }

    @Test
    fun scrollingLoadsMoreUntilThreeHundredWaitAhead() {
        assertTrue(WaveQueue.mayLoadMore(size = 20, index = 0))
        assertTrue(WaveQueue.mayLoadMore(size = 300, index = 0)) // 299 ahead
        assertFalse(WaveQueue.mayLoadMore(size = 301, index = 0)) // 300 ahead
        assertTrue(WaveQueue.mayLoadMore(size = 301, index = 1)) // listening moves the limit along
        assertTrue(WaveQueue.mayLoadMore(size = 0, index = -1))
    }

    @Test
    fun freshDropsTracksAlreadyQueuedOrRepeatedInTheBatch() {
        val batch = listOf(track("a"), track("b"), track("c"), track("b"))
        assertEquals(listOf("b", "c"), WaveQueue.fresh(batch, listOf("a", "x")).map { it.id })
        assertTrue(WaveQueue.fresh(batch, listOf("a", "b", "c")).isEmpty())
    }

    @Test
    fun onlyOneFetchRunsAtATime() = runBlocking {
        val gate = OneAtATime()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.run { release.await(); "first" } }
        yield()
        assertTrue(gate.running.value)
        // A second ask while the first is still fetching is turned away, not queued behind it.
        assertNull(gate.run { "second" })
        release.complete(Unit)
        assertEquals("first", first.await())
        assertFalse(gate.running.value)
        assertEquals("third", gate.run { "third" })
    }

    @Test
    fun aFailedFetchFreesTheGateForARetry() = runBlocking {
        val gate = OneAtATime()
        val failed = runCatching { gate.run { error("network down") } }
        assertTrue(failed.isFailure)
        assertFalse(gate.running.value)
        assertEquals("retry", gate.run { "retry" })
    }
}
