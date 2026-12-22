package dev.echo.player.playback

import androidx.media3.common.Player
import dev.echo.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How long each track really sounded: the time that passed while there was sound, so pauses,
 * loading and jumps through the track add nothing. One track counts at a time: from the moment a
 * crossfade begins it's the new one, so the overlap isn't counted twice.
 */
class HeardMeter(
    private val clock: () -> Long,
    /** What has added up since the last report, for the track that sounded. */
    private val report: (Track, Long) -> Unit,
) {
    private var track: Track? = null
    private var ms = 0L
    /** Up to when the sound is counted; null while there's none. */
    private var countedTo: Long? = null

    /** What plays now and whether it's heard; called on every change of either. */
    fun update(now: Track?, sounding: Boolean) {
        count()
        if (now?.id != track?.id) {
            flush()
            track = now
        }
        countedTo = if (sounding && now != null) clock() else null
    }

    /** Reports what hasn't been yet. */
    fun flush() {
        count()
        val heard = ms
        ms = 0
        if (heard > 0) track?.let { report(it, heard) }
    }

    private fun count() {
        val from = countedTo ?: return
        val now = clock()
        ms += (now - from).coerceAtLeast(0)
        countedTo = now
    }
}

/**
 * Feeds [meter] from the session's player. Reports go out in batches, since each has the library
 * written to disk: every minute of music, on a pause and on another track, not on every stall or seek.
 */
class HeardListener(
    private val scope: CoroutineScope,
    private val active: () -> Player,
    private val meter: HeardMeter,
) : Player.Listener {
    private var reporting: Job? = null

    override fun onEvents(player: Player, events: Player.Events) {
        // Not [player]: one that has just handed over to the next may still have a word to say.
        val now = active()
        meter.update(now.currentMediaItem?.let(Media::track), now.isPlaying)
        if (!now.playWhenReady || now.playbackState == Player.STATE_ENDED) meter.flush()
        if (now.isPlaying && reporting?.isActive != true) {
            reporting = scope.launch {
                while (active().isPlaying) {
                    delay(REPORT_MS)
                    meter.flush()
                }
            }
        }
    }

    private companion object {
        /** A long mix counts even if the system kills Echo: at most this much is lost. */
        const val REPORT_MS = 60_000L
    }
}
