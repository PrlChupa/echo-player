package dev.echo.player

import android.app.Activity
import android.os.Build
import dev.echo.player.ui.ThemeMode

/**
 * What is on screen from the tap on the icon until Echo draws by itself. Android draws it before any of
 * our code runs, so it is told now how the next launch should look. Only since Android 12: before that it
 * is always black, for a moment.
 */
object LaunchScreen {
    fun follow(activity: Activity, theme: ThemeMode) {
        if (Build.VERSION.SDK_INT < 31) return
        runCatching { activity.splashScreen.setSplashScreenTheme(styleOf(theme)) }
            .onFailure { Journal.log("экран запуска: не сменился, ${it.javaClass.simpleName}") }
    }

    private fun styleOf(theme: ThemeMode): Int = when (theme) {
        ThemeMode.Dark -> R.style.Theme_Echo
        ThemeMode.System -> R.style.Theme_Echo_System
        ThemeMode.Light -> R.style.Theme_Echo_Light
        ThemeMode.Forest -> R.style.Theme_Echo_Forest
        ThemeMode.Night -> R.style.Theme_Echo_Night
        ThemeMode.Aurora -> R.style.Theme_Echo_Aurora
        ThemeMode.Ember -> R.style.Theme_Echo_Ember
        ThemeMode.Ocean -> R.style.Theme_Echo_Ocean
        ThemeMode.Latte -> R.style.Theme_Echo_Latte
        ThemeMode.Sakura -> R.style.Theme_Echo_Sakura
    }
}
