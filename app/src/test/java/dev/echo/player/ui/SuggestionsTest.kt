package dev.echo.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionsTest {

    private val history = listOf("billie eilish bad guy", "кино", "Billie Jean", "bi", "bicep glue", "bill withers")

    @Test
    fun pastSearchesThatFitNewestFirst() {
        // Case does not matter, the typed text itself is not suggested back, at most three.
        assertEquals(listOf("billie eilish bad guy", "Billie Jean", "bicep glue"), Suggestions.mine(history, "bi"))
        assertEquals(listOf("кино"), Suggestions.mine(history, "КИ"))
        assertTrue(Suggestions.mine(history, "zz").isEmpty())
    }

    @Test
    fun pastSearchesComeFirstWithoutRepeats() {
        val mine = listOf("billie eilish bad guy")
        val merged = Suggestions.merge(mine, listOf("Billie Eilish Bad Guy", "billie eilish", "bil"), "bil")
        assertEquals(
            listOf(Suggestion("billie eilish bad guy", mine = true), Suggestion("billie eilish", mine = false)),
            merged,
        )
    }

    @Test
    fun keepsTheListShort() {
        val theirs = (1..20).map { "b$it" }
        assertEquals(Suggestions.MAX, Suggestions.merge(emptyList(), theirs, "b").size)
    }

    @Test
    fun whatNoLongerFitsDisappearsAtOnce() {
        val previous = listOf(
            Suggestion("blinding lights", mine = false),
            Suggestion("billie eilish", mine = false),
            Suggestion("bloom", mine = true),
        )
        val shown = Suggestions.instant(listOf("blinding"), previous, "bli")
        assertEquals(listOf(Suggestion("blinding", mine = true), Suggestion("blinding lights", mine = false)), shown)
    }

    @Test
    fun suggestsOnlyWhileTheTextDiffersFromTheSearch() {
        assertFalse(SearchUiState(query = "").suggesting)
        assertFalse(SearchUiState(query = "  ").suggesting)
        assertTrue(SearchUiState(query = "bl").suggesting)
        assertFalse(SearchUiState(query = "blinding lights", searched = "blinding lights").suggesting)
        assertTrue(SearchUiState(query = "blinding light", searched = "blinding lights").suggesting)
    }

    @Test
    fun aPastSearchIsNotRepeatedInAnotherCase() {
        val shown = Suggestions.instant(listOf("Billie Jean"), listOf(Suggestion("billie jean", mine = false)), "bil")
        assertEquals(listOf(Suggestion("Billie Jean", mine = true)), shown)
    }
}
