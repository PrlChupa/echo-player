package dev.echo.player.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The "smooth transition" setting: how long one track fades into the next; 0 is off. */
object TrackFade {
    /** The choices in settings, in seconds. Off by default: track endings stay as the artist made them. */
    val choices = listOf(0, 3, 6, 10)

    /** What was kept; nothing kept, or a length no longer offered, means off. */
    fun load(saved: Int?): Int = saved?.takeIf { it in choices } ?: 0
}

/**
 * The arithmetic of a crossfade, apart from the players that do it (see [Crossfader]): how loud
 * each track is, how long the fade lasts, and what to do at each moment of the track that's ending.
 */
object CrossfadeCurve {
    /** A fade shorter than this sounds like a cut, not a fade: then there's none. */
    const val MIN_MS = 1_000L

    /** How long before the fade the next track starts loading on the second player, paused. */
    const val PREPARE_AHEAD_MS = 15_000L

    /**
     * How loud the outgoing and the incoming track are at [progress] (0..1) into the fade.
     * Equal power: the two together sound as loud as one all the way through, where a
     * straight line would dip in the middle.
     */
    fun gains(progress: Float): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f) * (PI / 2).toFloat()
        return cos(p) to sin(p)
    }

    /**
     * How long the fade from a track of [outMs] into one of [inMs] lasts with [settingMs] set;
     * 0: none. Short tracks get a shorter fade, at most half of either, so neither is mostly
     * fading; an unknown length (0) of the next one doesn't limit it.
     */
    fun lengthMs(settingMs: Long, outMs: Long, inMs: Long): Long {
        if (settingMs <= 0 || outMs <= 0) return 0
        var ms = minOf(settingMs, outMs / 2)
        if (inMs > 0) ms = minOf(ms, inMs / 2)
        return if (ms < MIN_MS) 0 else ms
    }

    /** Where in a track of [outMs] a fade of [fadeMs] begins. */
    fun startAtMs(outMs: Long, fadeMs: Long): Long = (outMs - fadeMs).coerceAtLeast(0)

    /**
     * The fade this track ending gets, or 0 for a plain transition: none with repeat-one (the
     * same track again), at the end of the queue, or into the very same queue entry.
     */
    fun plan(settingMs: Long, repeatOne: Boolean, hasNext: Boolean, outMs: Long, inMs: Long): Long =
        if (repeatOne || !hasNext) 0 else lengthMs(settingMs, outMs, inMs)

    enum class Step { Wait, Prepare, Start, GiveUp }

    /**
     * What to do at [positionMs] into a track of [outMs] that fades for [fadeMs]: nothing yet,
     * load the next track, start the fade (once the next one is [nextReady]), or let this one end
     * the plain way because the next didn't open in time and too little is left to fade.
     */
    fun step(fadeMs: Long, outMs: Long, positionMs: Long, nextReady: Boolean): Step {
        if (fadeMs <= 0) return Step.Wait
        val startAt = startAtMs(outMs, fadeMs)
        return when {
            positionMs >= startAt && outMs - positionMs < MIN_MS -> Step.GiveUp
            positionMs >= startAt -> if (nextReady) Step.Start else Step.Prepare
            positionMs >= startAt - PREPARE_AHEAD_MS -> Step.Prepare
            else -> Step.Wait
        }
    }
}
