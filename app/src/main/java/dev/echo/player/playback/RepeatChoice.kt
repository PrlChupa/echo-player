package dev.echo.player.playback

import androidx.media3.common.Player

/**
 * The repeat mode the listener picked with the repeat button, as Media3 counts it. A finite list
 * (favorites, a playlist, search results) goes round until told otherwise; "My wave" never repeats
 * whatever was picked, since its end is where the next stretch gets added.
 */
object RepeatChoice {
    /** Until a mode is picked, the whole list repeats. */
    const val DEFAULT = Player.REPEAT_MODE_ALL

    /** Off, then the whole list, then one track, then off again. */
    fun next(mode: Int): Int = when (mode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }

    /** The mode a queue plays in: the picked one for a list, always off for the endless wave. */
    fun forQueue(picked: Int, wave: Boolean): Int = if (wave) Player.REPEAT_MODE_OFF else picked

    /** Kept by name rather than Media3's number, the same words the desktop keeps. */
    fun save(mode: Int): String = when (mode) {
        Player.REPEAT_MODE_OFF -> "Off"
        Player.REPEAT_MODE_ONE -> "One"
        else -> "All"
    }

    /** What was kept; nothing kept, or something unreadable, means the default. */
    fun load(saved: String?): Int = when (saved) {
        "Off" -> Player.REPEAT_MODE_OFF
        "One" -> Player.REPEAT_MODE_ONE
        "All" -> Player.REPEAT_MODE_ALL
        else -> DEFAULT
    }
}
