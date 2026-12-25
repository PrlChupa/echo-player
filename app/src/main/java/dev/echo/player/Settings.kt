package dev.echo.player

import android.content.Context
import dev.echo.player.playback.RepeatChoice
import dev.echo.player.playback.TrackFade
import dev.echo.player.ui.BackdropImage
import dev.echo.player.ui.Ink
import dev.echo.player.ui.Lang
import dev.echo.player.ui.Language
import dev.echo.player.ui.Me
import dev.echo.player.ui.PlayerLook
import dev.echo.player.ui.PlayerStyle
import dev.echo.player.ui.Scenery
import dev.echo.player.ui.ThemeMode

/**
 * The look, the language and your profile, remembered between launches. [init] puts them in place before
 * anything is drawn; the setters switch them at once and keep the choice.
 */
object Settings {
    private const val PREFS = "echo"

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        Ink.mode = ThemeMode.of(prefs.getString("theme", null))
        LauncherIcon.choice = LauncherIcon.load(prefs.getString("icon", null))
        Lang.current = Language.of(prefs.getString("language", null)) ?: Language.ofSystem()
        BackdropImage.path = prefs.getString("backdrop", null)
        // Until picked, on except on weak phones.
        Scenery.on = if (prefs.contains("liveBackground")) prefs.getBoolean("liveBackground", true) else !Scenery.weakPhone(context)
        PlayerStyle.look = PlayerLook.of(prefs.getString("playerStyle", null))
        Me.name = prefs.getString("profileName", null).orEmpty()
        Me.avatar = prefs.getString("avatar", null)
        Me.avatarId = prefs.getString("avatarId", null)
        Me.changedAt = prefs.getLong("profileChangedAt", 0L)
        // Every change to the profile, here or taken from the account, is written at once.
        Me.persist = {
            prefs.edit()
                .putString("profileName", Me.name)
                .putString("avatar", Me.avatar)
                .putString("avatarId", Me.avatarId)
                .putLong("profileChangedAt", Me.changedAt)
                .apply()
        }
    }

    /** Whether a language was picked by hand; until then Echo follows the phone. */
    fun languageChosen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("language")

    fun setTheme(context: Context, mode: ThemeMode) {
        Ink.mode = mode
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("theme", mode.name).apply()
    }

    /** The icon on the home screen, null to follow the theme. The phone gets it when Echo leaves the screen. */
    fun setIcon(context: Context, icon: ThemeMode?) {
        LauncherIcon.choice = icon
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("icon", LauncherIcon.save(icon)).apply()
    }

    /** The moving scenes of the colour themes (see ui/Scenery.kt). */
    fun setLiveBackground(context: Context, on: Boolean) {
        Scenery.on = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("liveBackground", on).apply()
    }

    /** The look of the full-screen player: a record, until the plain cover is picked. */
    fun setPlayerLook(context: Context, look: PlayerLook) {
        PlayerStyle.look = look
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("playerStyle", look.name).apply()
    }

    fun setLanguage(context: Context, language: Language) {
        Lang.current = language
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("language", language.code).apply()
    }

    /** The repeat mode picked with the repeat button, as Media3 counts it; until picked, the whole list. */
    /** YouTube Music answered "nothing" here lately; asked again after a week, in case that changed. */
    fun musicUnavailable(context: Context): Boolean {
        val at = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("musicUnavailableAt", 0L)
        return System.currentTimeMillis() - at < 7L * 24 * 60 * 60 * 1000
    }

    fun setMusicUnavailable(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("musicUnavailableAt", System.currentTimeMillis()).apply()
    }

    fun repeat(context: Context): Int =
        RepeatChoice.load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("repeat", null))

    fun setRepeat(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("repeat", RepeatChoice.save(mode)).apply()
    }

    /** The smooth transition between tracks, in seconds (see playback/Crossfade.kt); off (0) until picked. */
    fun crossfade(context: Context): Int =
        TrackFade.load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("crossfade", 0))

    fun setCrossfade(context: Context, seconds: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("crossfade", seconds).apply()
    }

    /** Echo looks for a new version on GitHub by itself (see Updates.kt); on until turned off. */
    fun autoUpdates(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("autoUpdates", true)

    fun setAutoUpdates(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("autoUpdates", on).apply()
    }

    /** "Later" on the update notice: which version, and until when it stays quiet. */
    fun updateSnooze(context: Context): UpdateSnooze {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UpdateSnooze(prefs.getString("updateLaterVersion", null), prefs.getLong("updateLaterUntil", 0L))
    }

    fun setUpdateSnooze(context: Context, snooze: UpdateSnooze) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("updateLaterVersion", snooze.version)
            .putLong("updateLaterUntil", snooze.until)
            .apply()
    }

    /** Your own picture behind the app (a file Echo keeps), or null for plain. */
    fun setBackdrop(context: Context, path: String?) {
        BackdropImage.path = path
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("backdrop", path).apply()
    }
}
