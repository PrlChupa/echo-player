package dev.echo.player.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {

    private fun contrast(a: Color, b: Color): Float {
        val (x, y) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (x + 0.05f) / (y + 0.05f)
    }

    private fun reads(what: String, ink: Color, on: Color, least: Float = 4.5f) {
        val c = contrast(ink, on)
        assertTrue("$what: $c, нужно $least", c >= least)
    }

    /** Text, the quieter text and the main button read in every theme, the neutral ones included. */
    @Test
    fun everyThemeReads() {
        for (mode in ThemeMode.entries) {
            val p = Ink.paletteOf(mode)
            reads("$mode: текст", p.text, p.background, 7f)
            reads("$mode: текст на карточке", p.text, p.raised, 7f)
            reads("$mode: подписи", p.textSecondary, p.background)
            reads("$mode: подписи на карточке", p.textSecondary, p.raised)
            reads("$mode: главная кнопка", p.background, p.accent)
            reads("$mode: вторая кнопка", p.text, p.surfaceHigh)
        }
    }

    /** The colour themes are ours to tune, so there the small print, errors, glass and pictures are held to it too. */
    @Test
    fun colourThemesReadEverywhere() {
        for (mode in ThemeMode.Coloured) {
            val p = Ink.paletteOf(mode)
            assertTrue("$mode", p.colored)
            for (ground in listOf(p.background, p.raised)) {
                reads("$mode: мелкий текст", p.textMuted, ground)
                reads("$mode: акцент", p.accent, ground)
                reads("$mode: ошибка", p.error, ground)
            }
            reads("$mode: подписи на переключателе", p.textSecondary, p.surface)
            reads("$mode: красная кнопка", p.onDanger, p.error)
            // The hardest thing to lie under glass or the veil of the playing cover: a cover all of the text's shade.
            reads("$mode: стекло", p.text, p.glassTint.compositeOver(p.text))
            reads("$mode: играет", p.onCover, p.coverVeil.compositeOver(p.text), 3f)
            // Your own picture keeps its colours: at worst pure white, or black under a light theme.
            reads("$mode: свой фон", p.text, p.pictureVeil.compositeOver(if (p.light) Color.Black else Color.White))
        }
    }

    /** Without a colour of its own a theme looks as it always did. */
    @Test
    fun neutralThemesHaveNoAccent() {
        for (p in listOf(Palette.Dark, Palette.Light)) {
            assertFalse(p.colored)
            assertEquals(p.text, p.accent)
            assertEquals(Color.Black.copy(alpha = 0.55f), p.coverVeil)
            assertEquals(Color.White, p.onCover)
        }
        assertEquals(Color.Black.copy(alpha = 0.6f), Palette.Dark.pictureVeil)
        assertEquals(Color.White.copy(alpha = 0.62f), Palette.Light.pictureVeil)
    }

    @Test
    fun everyLanguageNamesAllSeven() {
        assertEquals(7, ThemeMode.Coloured.size)
        for (language in Language.entries) {
            val names = themeNames(language.code)
            assertEquals(language.code, 7, names.size)
            assertEquals(language.code, 7, names.filter { it.isNotBlank() }.toSet().size)
            // Its own names, not the English ones standing in for a missing language.
            if (language != Language.En) assertTrue(language.code, names != themeNames("en"))
            ThemeMode.Coloured.forEachIndexed { i, mode -> assertEquals(names[i], themeName(mode, language.code)) }
        }
        assertEquals("Лес", themeName(ThemeMode.Forest, "ru"))
        assertEquals("Sakura", themeName(ThemeMode.Sakura, "en"))
    }

    /** What earlier versions wrote still loads; anything unknown is the dark theme. */
    @Test
    fun storedThemesLoad() {
        assertEquals(ThemeMode.Dark, ThemeMode.of("Dark"))
        assertEquals(ThemeMode.Light, ThemeMode.of("Light"))
        assertEquals(ThemeMode.System, ThemeMode.of("System"))
        for (mode in ThemeMode.entries) assertEquals(mode, ThemeMode.of(mode.name))
        assertEquals(ThemeMode.Dark, ThemeMode.of(null))
        assertEquals(ThemeMode.Dark, ThemeMode.of("Poster"))
    }
}
