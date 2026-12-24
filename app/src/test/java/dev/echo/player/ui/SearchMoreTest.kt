package dev.echo.player.ui

import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMoreTest {
    private fun song(id: String) = Track(id, "Song $id", "Artist", 200, null)
    private val shown = SearchUiState(results = listOf(song("a"), song("b")), canLoadMore = true, loadingMore = true)

    @Test
    fun aLostConnectionKeepsTheSongsAndTheNextPageCanStillCome() {
        val lost = shown.moreFailed("No connection", offline = true)
        assertEquals(shown.results, lost.results)
        assertTrue(lost.canLoadMore && lost.moreOffline)
        assertFalse(lost.loadingMore)
        assertEquals("No connection", lost.moreError)

        val back = lost.copy(loadingMore = true).withMore(listOf(song("b"), song("c")), hasMore = true)
        assertEquals(listOf("a", "b", "c"), back.results.map { it.id })
        assertTrue(back.canLoadMore)
        assertNull(back.moreError)
        assertFalse(back.moreOffline || back.loadingMore)
    }

    @Test
    fun theListEndsWhenThereIsNothingMore() {
        assertFalse(shown.withMore(listOf(song("c")), hasMore = false).canLoadMore)
        assertFalse(shown.withMore(emptyList(), hasMore = true).canLoadMore)
    }
}
