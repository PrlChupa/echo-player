package dev.echo.player.ui

import dev.echo.player.data.Library
import dev.echo.player.data.MonthStats
import dev.echo.player.data.MonthTrack
import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.TimeZone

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

    @Test
    fun aSongPassedByDoesNotCountAndAnUnknownArtistIsNotRanked() {
        val recap = recapOf(
            MonthStats(
                YearMonth.of(2026, 12),
                tracks = listOf(t("a", "Кино", 30_000, 0), t("b", "Мимо", 29_999, 0), t("c", " ", 90_000, 1)).associateBy { it.track.id },
            ),
        )
        assertEquals(listOf("c", "a"), recap.topSongs.map { it.id })
        assertEquals(listOf("Кино"), recap.topArtists.map { it.name })
        assertEquals(1, recap.artists)
        val empty = recapOf(MonthStats(YearMonth.of(2026, 12)))
        assertEquals(0, empty.songs + empty.artists + empty.topSongs.size + empty.topArtists.size)
    }

    /** New Year's night: the month turns at the listener's own midnight, not at Greenwich's. */
    @Test
    fun theMonthTurnsAtTheListenersMidnight() {
        val zone = TimeZone.getDefault()
        val file = File.createTempFile("recap", ".json").apply { delete() }
        try {
            fun monthAt(time: String, zoneId: String): MonthStats {
                TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
                file.delete()
                val library = Library(file, clock = { Instant.parse(time).toEpochMilli() })
                library.recordHeard(Track("a", "A", "X", 200, null), 60_000)
                library.flush()
                return library.months.value.single()
            }
            val late = "2026-12-31T21:30:00Z"
            assertEquals(YearMonth.of(2027, 1), monthAt(late, "Europe/Moscow").month)
            assertEquals(LocalDate.of(2027, 1, 1), monthAt(late, "Europe/Moscow").since)
            assertEquals(YearMonth.of(2026, 12), monthAt(late, "UTC").month)
            assertEquals(LocalDate.of(2026, 12, 31), monthAt("2027-01-01T07:59:00Z", "America/Los_Angeles").since)
        } finally {
            TimeZone.setDefault(zone)
            file.delete()
        }
    }
}
