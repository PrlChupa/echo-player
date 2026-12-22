package dev.echo.player.ui

import dev.echo.player.data.MonthStats
import dev.echo.player.data.MonthTrack
import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

class RecapTest {
    private fun t(id: String, artist: String, ms: Long, plays: Int) = MonthTrack(Track(id, "Песня $id", artist, 200, null), ms, plays)

    @Test
    fun timeDecidesWhoIsFirst() {
        val stats = MonthStats(
            YearMonth.of(2026, 12), heardMs = 4_000_000,
            tracks = listOf(
                t("a", "Кино", 900_000, 3), t("b", "кино", 600_000, 2),
                t("c", "M83", 1_200_000, 9),
                t("d", "Мимо", 5_000, 0), // passed by on the way to the next one
            ).associateBy { it.track.id },
        )
        val recap = recapOf(stats)
        assertEquals(listOf("Кино", "M83"), recap.topArtists.map { it.name })
        assertEquals(1_500_000L, recap.topArtists.first().heardMs)
        assertEquals(listOf("c", "a", "b"), recap.topSongs.map { it.id })
        assertEquals(3, recap.songs)
    }

    /** Every language Echo speaks names the month in its own words, whatever Java it runs on. */
    @Test
    fun monthsAreNamedInEveryLanguage() {
        val december = YearMonth.of(2026, 12)
        assertEquals("Декабрь 2026", monthTitle(december, "ru"))
        assertEquals("2026年12月", monthTitle(december, "ja"))
        val titles = Language.entries.map { lang -> (1..12).map { monthTitle(YearMonth.of(2026, it), lang.code) } }
        titles.forEach { assertEquals(12, it.toSet().size) }
        val english = monthTitle(december, "en")
        assertEquals(1, Language.entries.count { monthTitle(december, it.code) == english })
    }
}
