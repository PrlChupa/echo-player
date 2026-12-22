package dev.echo.player.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.echo.player.Journal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The smooth transition between tracks, with two players taking turns.
 *
 * The session's player ([active]) plays the queue as usual. Shortly before a track ends, a spare
 * player opens the next track, paused and silent. When the fade begins the two swap roles: the
 * spare gets the whole queue around that track and becomes the session's player — so the
 * notification, the lock screen and the app all move to the new track at once — while the old
 * one, left with only its ending track, plays its last seconds out quietly and stops. Neither
 * track is ever cut or re-opened mid-sound, which handing one track from player to player would do.
 *
 * Skip, seek or pause during the fade end it at once, keeping only the new track. With the fade
 * off there's no second player at all.
 */
@UnstableApi
class Crossfader(
    private val scope: CoroutineScope,
    first: ExoPlayer,
    /** A new player like the first, but not taking audio focus: the session's player keeps it. */
    private val makeSpare: () -> ExoPlayer,
    /** The fade length picked in settings, read every time, so a change applies right away. */
    private val settingMs: () -> Long,
    /** Moves the session, the listeners, the audio focus and the levels from one player to the other. */
    private val handOver: (from: ExoPlayer, to: ExoPlayer) -> Unit,
    /** The ending track counts as heard to the end, once, as the fade begins. */
    private val heardToEnd: (MediaItem) -> Unit,
) {
    /** The player the session shows. */
    var active: ExoPlayer = first
        private set

    private var spare: ExoPlayer? = null
    private var outgoing: ExoPlayer? = null
    private var watching: Job? = null
    private var fading: Job? = null
    /** The track whose next one didn't open in time: it ends the plain way. */
    private var gaveUpOn: String? = null

    val isFading: Boolean get() = outgoing != null

    /** How loud everything is, 0..1: the sleep timer turns it down, over whatever a fade is doing. */
    var level = 1f
        set(value) {
            field = value
            applyVolumes()
        }
    /** The fade's own share of each track's volume. */
    private var outGain = 1f
    private var inGain = 1f

    private fun applyVolumes() {
        outgoing?.volume = outGain * level
        active.volume = inGain * level
    }

    /** On the session's player only: starts watching when it plays, and ends a fade on any user action. */
    private val watcher = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) watch()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) finish()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) finish()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = finish()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) finish()
        }
    }

    init {
        first.addListener(watcher)
        if (first.isPlaying) watch()
    }

    /** Checks a few times a second while music plays; costs nothing while paused. */
    private fun watch() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            while (active.isPlaying || isFading) {
                runCatching { tick() }.onFailure { Journal.log("переход: ${it.message}") }
                delay(TICK_MS)
            }
        }
    }

    private fun tick() {
        if (isFading) return
        val setting = settingMs()
        if (setting <= 0) {
            // Off: the second player goes away entirely.
            spare?.release()
            spare = null
            return
        }
        val player = active
        val current = player.currentMediaItem ?: return
        val nextIndex = player.nextMediaItemIndex
        val hasNext = nextIndex != C.INDEX_UNSET && nextIndex != player.currentMediaItemIndex
        val next = if (hasNext) player.getMediaItemAt(nextIndex) else null
        val outMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val inMs = next?.mediaMetadata?.durationMs ?: 0L
        val fadeMs = CrossfadeCurve.plan(setting, player.repeatMode == Player.REPEAT_MODE_ONE, hasNext, outMs, inMs)
        if (next == null || fadeMs <= 0) return

        val position = player.currentPosition
        val ready = spare?.let {
            it.playbackState == Player.STATE_READY && it.currentMediaItem?.mediaId == next.mediaId
        } == true
        when (CrossfadeCurve.step(fadeMs, outMs, position, ready)) {
            CrossfadeCurve.Step.Wait -> gaveUpOn = null
            CrossfadeCurve.Step.Prepare -> if (gaveUpOn != current.mediaId) prepare(next)
            CrossfadeCurve.Step.Start -> if (gaveUpOn != current.mediaId) begin(nextIndex, outMs - position)
            CrossfadeCurve.Step.GiveUp -> if (gaveUpOn != current.mediaId) {
                gaveUpOn = current.mediaId
                Journal.log("переход: следующий трек не успел открыться, обычный переход")
                spare?.run { stop(); clearMediaItems() }
            }
        }
    }

    /** Opens [item] on the spare player, paused and silent, so it can start the moment the fade does. */
    private fun prepare(item: MediaItem) {
        val player = spare ?: makeSpare().also { spare = it }
        if (player.currentMediaItem?.mediaId == item.mediaId && player.playerError == null) return
        player.volume = 0f
        player.playWhenReady = false
        player.setMediaItem(item)
        player.prepare()
    }

    private fun begin(nextIndex: Int, fadeMs: Long) {
        val from = active
        val to = spare ?: return
        val ending = from.currentMediaItem ?: return
        spare = null
        Journal.log("переход: плавно, ${fadeMs} мс")
        heardToEnd(ending)

        // The new player gets the whole queue around its track, in the same order, so next and
        // previous, shuffle and repeat go on exactly as they would have.
        val items = List(from.mediaItemCount) { from.getMediaItemAt(it) }
        if (nextIndex > 0) to.addMediaItems(0, items.subList(0, nextIndex))
        if (nextIndex + 1 < items.size) to.addMediaItems(items.subList(nextIndex + 1, items.size))
        to.repeatMode = from.repeatMode
        to.shuffleModeEnabled = from.shuffleModeEnabled
        // The same shuffle too, not a fresh one: the queue ahead stays what it was.
        if (from.shuffleOrder.length == to.mediaItemCount) to.setShuffleOrder(from.shuffleOrder)
        to.playbackParameters = from.playbackParameters

        from.removeListener(watcher)
        active = to
        handOver(from, to)
        to.addListener(watcher)
        outgoing = from

        // Off the session now, the old one keeps only its ending track and stops when it's over.
        from.repeatMode = Player.REPEAT_MODE_OFF
        if (from.currentMediaItemIndex + 1 < from.mediaItemCount) {
            from.removeMediaItems(from.currentMediaItemIndex + 1, from.mediaItemCount)
        }
        outGain = 1f
        inGain = 0f
        applyVolumes()
        to.play()

        fading = scope.launch {
            val began = SystemClock.elapsedRealtime()
            while (true) {
                val progress = (SystemClock.elapsedRealtime() - began).toFloat() / fadeMs
                val (out, into) = CrossfadeCurve.gains(progress)
                outGain = out
                inGain = into
                applyVolumes()
                if (progress >= 1f) break
                delay(FRAME_MS)
            }
            finish()
        }
    }

    /** Ends a fade at once: the new track at full volume, the old one stopped and kept as the spare. */
    fun finish() {
        val from = outgoing ?: return
        outgoing = null
        fading?.cancel()
        fading = null
        inGain = 1f
        applyVolumes()
        from.stop()
        from.clearMediaItems()
        from.volume = 1f
        spare?.release()
        spare = from
    }

    fun release() {
        watching?.cancel()
        fading?.cancel()
        outgoing?.release()
        spare?.release()
        outgoing = null
        spare = null
    }

    private companion object {
        const val TICK_MS = 200L
        /** About 40 volume steps a second: smooth to the ear. */
        const val FRAME_MS = 25L
    }
}
