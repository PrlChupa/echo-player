package dev.echo.player

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.echo.player.ui.Ink
import dev.echo.player.ui.ThemeMode
import dev.echo.player.ui.recordOf

/**
 * The icon of Echo on the home screen: one for each theme. Android can't repaint an icon, so the manifest
 * lists Echo under several names (activity-alias), each with its own icon, and only one is switched on.
 */
object LauncherIcon {
    /** The themes that have an icon. */
    val all: List<ThemeMode> = ThemeMode.entries - ThemeMode.System

    /** The icon picked in settings; null when it follows the theme. */
    var choice: ThemeMode? by mutableStateOf(ThemeMode.Dark)

    val wanted: ThemeMode get() = of(choice, Ink.mode, Ink.systemLight)

    fun of(choice: ThemeMode?, theme: ThemeMode, systemLight: Boolean): ThemeMode = choice ?: recordOf(theme, systemLight)

    /** How the choice is kept: [AUTO] or the theme's name. Nothing kept is the black icon Echo always had. */
    fun save(choice: ThemeMode?): String = choice?.name ?: AUTO
    fun load(kept: String?): ThemeMode? = if (kept == AUTO) null else all.find { it.name == kept } ?: ThemeMode.Dark

    /**
     * The name in the manifest. The black one keeps the name Echo's screen had before there was a choice:
     * home screens remember an app by it, so the icon stays in its place after an update.
     */
    fun alias(icon: ThemeMode): String = "dev.echo.player." + if (icon == ThemeMode.Dark) "MainActivity" else "Icon${icon.name}"

    /** Switches the phone to [icon]; does nothing when it is already there. */
    @Synchronized
    fun show(context: Context, icon: ThemeMode) {
        runCatching {
            val phone = context.packageManager
            fun name(of: ThemeMode) = ComponentName(context.packageName, alias(of))
            fun isOn(of: ThemeMode) = when (phone.getComponentEnabledSetting(name(of))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> of == ThemeMode.Dark
                else -> false
            }
            // The new one first: there is never a moment without any icon.
            val changes = (listOf(icon) + (all - icon)).filter { isOn(it) != (it == icon) }
            if (changes.isEmpty()) return
            fun state(of: ThemeMode) =
                if (of == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (Build.VERSION.SDK_INT >= 33) {
                phone.setComponentEnabledSettings(
                    changes.map { PackageManager.ComponentEnabledSetting(name(it), state(it), PackageManager.DONT_KILL_APP) },
                )
            } else {
                changes.forEach { phone.setComponentEnabledSetting(name(it), state(it), PackageManager.DONT_KILL_APP) }
            }
            Journal.log("иконка: ${icon.name}")
        }.onFailure { Journal.log("иконка: не сменилась, ${it.javaClass.simpleName}") }
    }

    private const val AUTO = "Auto"
}
