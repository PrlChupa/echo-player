package dev.echo.player

import dev.echo.player.ui.ThemeMode
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LauncherIconTest {
    @Test
    fun followsTheThemeUntilOneIsPicked() {
        assertEquals(ThemeMode.Sakura, LauncherIcon.of(null, ThemeMode.Sakura, systemLight = false))
        assertEquals(ThemeMode.Light, LauncherIcon.of(null, ThemeMode.System, systemLight = true))
        assertEquals(ThemeMode.Dark, LauncherIcon.of(null, ThemeMode.System, systemLight = false))
        assertEquals(ThemeMode.Ocean, LauncherIcon.of(ThemeMode.Ocean, ThemeMode.Sakura, systemLight = true))
    }

    @Test
    fun theChoiceIsKept() {
        for (choice in LauncherIcon.all + null) assertEquals(choice, LauncherIcon.load(LauncherIcon.save(choice)))
        assertNull(LauncherIcon.load("Auto"))
        assertEquals(ThemeMode.Dark, LauncherIcon.load(null))
        assertEquals(ThemeMode.Dark, LauncherIcon.load("a theme from later"))
        assertEquals(ThemeMode.Dark, LauncherIcon.load("System"))
    }

    /** A name missing in the manifest would leave the phone without Echo's icon. */
    @Test
    fun everyIconIsInTheManifestAndOnlyTheBlackOneIsOn() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        fun elements(tag: String) = xml.getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }
        val icons = elements("activity-alias").associateBy { "dev.echo.player" + it.getAttribute("android:name") }
        assertEquals(LauncherIcon.all.map { LauncherIcon.alias(it) }.toSet(), icons.keys)
        for ((name, icon) in icons) {
            assertEquals(name == LauncherIcon.alias(ThemeMode.Dark), icon.getAttribute("android:enabled").toBoolean())
            assertEquals(".EchoActivity", icon.getAttribute("android:targetActivity"))
            assertTrue(icon.getElementsByTagName("category").length == 1)
        }
        assertEquals(icons.size, icons.values.map { it.getAttribute("android:icon") }.toSet().size)
        // The screen itself has no icon of its own, or there would be two.
        assertEquals(icons.size, elements("category").count { it.getAttribute("android:name").endsWith(".LAUNCHER") })
    }
}
