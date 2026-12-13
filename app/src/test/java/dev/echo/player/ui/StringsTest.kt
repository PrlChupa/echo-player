package dev.echo.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StringsTest {
    @Test
    fun everyLanguageHasEveryText() {
        for (language in Language.entries) {
            val s = language.strings
            val texts = Strings::class.java.methods
                .filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == String::class.java }
                .map { it.name to it.invoke(s) as String }
            assertTrue(texts.size > 100)
            texts.forEach { (name, text) -> assertTrue("${language.code}.$name is empty", text.isNotBlank()) }
            assertTrue(s.tracks(5).contains("5"))
            assertTrue(s.duration(75).contains("15"))
            assertTrue(s.addedTo("Ночь").contains("Ночь"))
            assertTrue(s.downloadingN(3).contains("3"))
        }
    }

    @Test
    fun russianPluralsAndThePhonesLanguage() {
        assertEquals("1 трек", RuStrings.tracks(1))
        assertEquals("3 трека", RuStrings.tracks(3))
        assertEquals("11 треков", RuStrings.tracks(11))
        assertEquals("1 ч 15 мин", RuStrings.duration(75))
        assertEquals(Language.De, Language.ofSystem(Locale.GERMANY))
        assertEquals(Language.Ru, Language.ofSystem(Locale("kk")))
        assertEquals(Language.En, Language.ofSystem(Locale("sw")))
    }
}
