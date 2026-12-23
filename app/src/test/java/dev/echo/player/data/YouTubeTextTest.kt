package dev.echo.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** What Echo makes of YouTube's titles and answers, without asking YouTube. */
class YouTubeTextTest {

    @Test
    fun cleansVideoNoiseFromTitles() {
        assertEquals("Happy", YouTube.cleanTitle("Happy (Official Video)"))
        assertEquals("Я свободен", YouTube.cleanTitle("Я свободен (Official video)"))
        assertEquals("Чародейка", YouTube.cleanTitle("Чародейка ( официальный видеоклип)"))
        assertEquals("порезы на руках (slowed)", YouTube.cleanTitle("порезы на руках (slowed)"))
        assertEquals("Get Lucky (feat. Pharrell)", YouTube.cleanTitle("Get Lucky (feat. Pharrell) [Official Audio]"))
    }

    @Test
    fun readsYouTubeMusicSuggestions() {
        val json = """{"contents":[{"searchSuggestionsSectionRenderer":{"contents":[
            {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"the weeknd "},{"text":"blinding lights","bold":true}]}}},
            {"historySuggestionRenderer":{}},
            {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"blinding lights slowed"}]}}}
        ]}}]}"""
        assertEquals(listOf("the weeknd blinding lights", "blinding lights slowed"), YouTube.parseMusicSuggestions(json))
        assertEquals(emptyList<String>(), YouTube.parseMusicSuggestions("""{"responseContext":{}}"""))
    }
}
