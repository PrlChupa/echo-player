package dev.echo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    private val diagnostics = Diagnostics(
        version = "1.0.16",
        device = "Phone X",
        android = "Android 16 (API 36)",
        language = "ru",
        theme = "Dark",
        playerError = null,
        log = (1..400).map { "12.12 10:00:00  строка журнала номер $it, довольно длинная" },
        crash = "Сбой в Echo:\njava.lang.IllegalStateException",
    )

    @Test
    fun longReportsKeepTheWordsAndTheNewestLines() {
        val text = telegramText("Музыка остановилась", diagnostics)
        assertTrue(text.length <= 3_500)
        assertTrue(text.contains("Музыка остановилась"))
        assertTrue(text.contains("номер 400"))
        assertTrue(!text.contains("номер 1,"))
        val body = reportBody("Музыка остановилась", diagnostics, withScreenshot = true, maxLength = 5_000)
        assertTrue(body.length <= 5_000)
        assertTrue(body.contains(diagnostics.code))
    }

    @Test
    fun linksAreEncoded() {
        val url = telegramUrl("а б&c")
        assertTrue(url.startsWith("https://t.me/TomiRoba?text="))
        assertTrue(!url.contains(" ") && !url.contains("&c"))
        assertTrue(issueUrl("t", "b").startsWith("https://github.com/TomiRoba/echo-player/issues/new?title=t&body=b"))
    }

    /** Words alone longer than the limit are cut, with a mark that they were; the log and the crash go first. */
    @Test
    fun evenAVeryLongDescriptionFits() {
        val text = telegramText("Ы".repeat(10_000), diagnostics)
        assertEquals(3_500, text.length)
        assertTrue(text.endsWith("Ы…"))
        // Room for the words but not for everything: the crash outlives the log.
        val body = reportBody("Музыка остановилась", diagnostics, withScreenshot = false, maxLength = 450)
        assertTrue(body.length <= 450)
        assertTrue(body.contains("IllegalStateException"))
        assertFalse(body.contains("строка журнала номер 1,"))
    }

    @Test
    fun theTitleIsTheFirstLineShortened() {
        assertEquals("Не играет", reportTitle("  Не играет\nсовсем", "1.0.16"))
        assertTrue(reportTitle(" \n ", "1.0.16").contains("Echo 1.0.16"))
        assertEquals("я".repeat(70), reportTitle("я".repeat(70), "1"))
        assertEquals("я".repeat(67) + "…", reportTitle("я".repeat(71), "1"))
    }

    /** The code groups reports: the same trouble gives the same one, whatever the phone and the log. */
    @Test
    fun theCodeDependsOnTheTroubleOnly() {
        assertTrue(diagnostics.code.matches(Regex("E-[0-9A-F]{6}")))
        assertEquals(diagnostics.code, diagnostics.copy(device = "Phone Y", log = emptyList()).code)
        assertNotEquals(diagnostics.code, diagnostics.copy(playerError = "403").code)
        assertNotEquals(diagnostics.code, diagnostics.copy(version = "1.0.17").code)
    }
}
