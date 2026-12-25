package dev.echo.player

import androidx.compose.ui.graphics.toArgb
import dev.echo.player.ui.Ink
import dev.echo.player.ui.ThemeMode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchScreenTest {
    /** The launch screen is drawn from resources, the app from the palette: a difference would flash. */
    @Test
    fun theLaunchScreenHasTheGroundOfTheTheme() {
        val xml = File("src/main/res/values/splash.xml").readText()
        for (theme in ThemeMode.Coloured + ThemeMode.Light) {
            val kept = Regex("splash_${theme.name.lowercase()}\">#([0-9A-F]{8})<").find(xml)?.groupValues?.get(1)
            assertEquals(theme.name, "%08X".format(Ink.paletteOf(theme).background.toArgb()), kept)
        }
    }
}
