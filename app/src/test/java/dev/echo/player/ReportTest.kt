package dev.echo.player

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
        assertTrue(issueUrl("t", "b").startsWith("https://github.com/PrlChupa/echo-player/issues/new?title=t&body=b"))
    }
}
