package dev.echo.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** The languages of the interface, each named in itself. */
enum class Language(val code: String, val nativeName: String, val strings: Strings) {
    Ru("ru", "Русский", RuStrings),
    En("en", "English", EnStrings),
    Uk("uk", "Українська", UkStrings),
    De("de", "Deutsch", DeStrings),
    Fr("fr", "Français", FrStrings),
    Es("es", "Español", EsStrings),
    Pt("pt", "Português", PtStrings),
    It("it", "Italiano", ItStrings),
    Pl("pl", "Polski", PlStrings),
    Tr("tr", "Türkçe", TrStrings),
    Ja("ja", "日本語", JaStrings),
    Ko("ko", "한국어", KoStrings),
    Zh("zh", "简体中文", ZhStrings);

    companion object {
        fun of(code: String?): Language? = entries.find { it.code == code }

        /**
         * The phone's language if Echo speaks it; Russian for the neighbours who read it
         * (Belarusian, Kazakh, Uzbek…); English for everyone else.
         */
        fun ofSystem(locale: Locale = Locale.getDefault()): Language =
            of(locale.language)
                ?: if (locale.language in setOf("be", "kk", "ky", "uz", "tg", "hy", "az")) Ru else En
    }
}

/** The language of the moment; switching it redraws every text that reads [S]. */
object Lang {
    var current by mutableStateOf(Language.Ru)
}

/** The texts of the current language: `Text(S.settings)`. */
val S: Strings get() = Lang.current.strings
