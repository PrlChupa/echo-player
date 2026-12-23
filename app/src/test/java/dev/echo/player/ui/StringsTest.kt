package dev.echo.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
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
        }
    }

    /** Every text made of parts (a name, a count, a time) shows each part, once, in every language. */
    @Test
    fun everyTextWithAPlaceholderFillsIt() {
        val made = Strings::class.java.methods.filter { it.parameterCount > 0 && it.returnType == String::class.java && Modifier.isAbstract(it.modifiers) }
        assertTrue(made.size > 20)
        for (language in Language.entries) for (method in made) {
            val name = "${language.code}.${method.name}"
            // Numbers that don't contain one another, in the order of the parameters.
            val args = method.parameterTypes.mapIndexed<Class<*>, Any> { i, type ->
                when (type) {
                    Int::class.java -> 17 + 25 * i
                    Long::class.java -> 17L + 25 * i
                    else -> "Ночь$i"
                }
            }
            val text = method.invoke(language.strings, *args.toTypedArray()) as String
            assertTrue("$name is empty", text.isNotBlank())
            // Only the word that goes under a number of its own.
            if (method.name == "profileListensWord") continue
            for (arg in args) assertEquals("$name: «$text», $arg", 1, Regex(Regex.escape("$arg")).findAll(text).count())
        }
    }

    /** Whole hours and minutes, and no "0 h" before a short time. */
    @Test
    fun timesAreSplitIntoHoursAndMinutes() {
        fun numbers(text: String) = Regex("\\d+").findAll(text).map { it.value.toInt() }.toList()
        for (language in Language.entries) {
            val s = language.strings
            assertEquals(language.code, listOf(59), numbers(s.duration(59)))
            assertEquals(language.code, listOf(1, 0), numbers(s.duration(60)))
            assertEquals(language.code, listOf(12, 34), numbers(s.duration(754)))
            assertEquals(language.code, listOf(12, 34), numbers(s.hoursMinutes(12, 34)))
            assertEquals(language.code, listOf(5), numbers(s.hoursMinutes(0, 5)))
        }
        assertEquals(listOf("0:00", "0:00", "1:05", "59:59", "1:00:00"), listOf(-5L, 999, 65_000, 3_599_999, 3_600_000).map(::formatTime))
    }

    /** A line pasted from the neighbouring file gives itself away by its letters. */
    @Test
    fun noTextIsLeftInAnotherLanguage() {
        val foreign = Language.entries.associateWith { Regex("[а-яёіїєґ]", RegexOption.IGNORE_CASE) } +
            mapOf(Language.Ru to Regex("[іїєґ]", RegexOption.IGNORE_CASE), Language.Uk to Regex("[ыэъё]", RegexOption.IGNORE_CASE))
        val getters = Strings::class.java.methods.filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == String::class.java }
        for (language in Language.entries) {
            val texts = getters.associate { it.name to it.invoke(language.strings) as String }
            texts.forEach { (name, text) -> assertFalse("${language.code}.$name: $text", foreign.getValue(language).containsMatchIn(text)) }
            if (language == Language.En) continue
            // A short phrase may be the same ("Problem in" is German too); a sentence never is.
            val english = getters.filter { texts[it.name] == it.invoke(EnStrings) && texts.getValue(it.name).count { c -> c == ' ' } >= 2 }.map { it.name }
            assertEquals(language.code, emptyList<String>(), english)
        }
    }

    @Test
    fun russianPluralsAndThePhonesLanguage() {
        assertEquals("1 трек", RuStrings.tracks(1))
        assertEquals("3 трека", RuStrings.tracks(3))
        assertEquals("11 треков", RuStrings.tracks(11))
        assertEquals("21 трек", RuStrings.tracks(21))
        assertEquals("112 треков", RuStrings.tracks(112))
        assertEquals("прослушивания", RuStrings.profileListensWord(22))
        assertEquals("1 ч 15 мин", RuStrings.duration(75))
        assertEquals(Language.De, Language.ofSystem(Locale.GERMANY))
        assertEquals(Language.Ru, Language.ofSystem(Locale("kk")))
        assertEquals(Language.En, Language.ofSystem(Locale("sw")))
    }

    @Test
    fun otherLanguagesCountInTheirOwnWay() {
        assertEquals(listOf("1 трек", "2 треки", "5 треків", "12 треків", "21 трек"), listOf(1, 2, 5, 12, 21).map(UkStrings::tracks))
        // Polish: 21 is "many", unlike in Russian.
        assertEquals(listOf("1 utwór", "2 utwory", "5 utworów", "12 utworów", "21 utworów", "22 utwory"), listOf(1, 2, 5, 12, 21, 22).map(PlStrings::tracks))
        assertEquals(listOf("0 tracks", "1 track", "2 tracks"), listOf(0, 1, 2).map(EnStrings::tracks))
        for (s in listOf(FrStrings, EsStrings, PtStrings, ItStrings)) {
            assertNotEquals(s.tracks(1).substringAfter(' '), s.tracks(2).substringAfter(' '))
        }
    }
}
