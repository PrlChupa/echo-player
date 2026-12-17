package dev.echo.player.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import dev.echo.player.EchoApp
import dev.echo.player.Journal
import dev.echo.player.data.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The tracks after this one get ready while it plays: their links looked up, and the start of the
 * very next one written into the recent-audio cache once this one has buffered (so the two don't share a
 * slow connection), so pressing "next" or reaching the end starts it at once.
 *
 * Listens on the session's player; whenever the playing track or what follows it changes, the
 * previous preparation is dropped and a new one starts.
 */
@UnstableApi
class Prefetch(
    private val app: EchoApp,
    private val scope: CoroutineScope,
    private val player: () -> Player,
) : Player.Listener {

    private var job: Job? = null
    /** The playing track and the ones after it that [job] is preparing. */
    private var preparing: List<String> = emptyList()

    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = update()
    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = update()
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = update()
    override fun onRepeatModeChanged(repeatMode: Int) = update()

    /** Looks at what plays and what follows; restarts the preparation if that changed. */
    fun update() {
        val p = player()
        val now = p.currentMediaItem?.mediaId
        val ahead = if (now == null) emptyList() else upcoming(p).filter { it != now && !downloaded(it) }
        val key = listOfNotNull(now) + ahead
        if (key == preparing) return
        preparing = key
        job?.cancel()
        job = null
        if (now == null || ahead.isEmpty()) return
        job = scope.launch {
            withContext(Dispatchers.IO) { for (id in ahead) lookUp(id) }
            // The playing track's own download comes first: wait until the player has enough of it.
            while (!buffered(player())) delay(CHECK_MS)
            precache(ahead.first())
        }
    }

    /** Ids of up to [AHEAD] items after the current one, in play order (shuffle and repeat-all included). */
    private fun upcoming(p: Player): List<String> {
        val timeline = p.currentTimeline
        if (timeline.isEmpty) return emptyList()
        // Repeating one track: nothing new comes next, the same one is already here.
        val repeat = if (p.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else p.repeatMode
        val out = mutableListOf<String>()
        var index = p.currentMediaItemIndex
        repeat(AHEAD) {
            index = timeline.getNextWindowIndex(index, repeat, p.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) return out
            out += p.getMediaItemAt(index).mediaId
        }
        return out.distinct()
    }

    /** A link that isn't found now is looked up again when the track plays; nothing to report. */
    private fun lookUp(id: String) {
        try {
            YouTube.prepare(id)
        } catch (_: Exception) {
        }
    }

    private fun downloaded(id: String): Boolean = app.downloads.entries.value[id]?.completed == true

    /** The current track has loaded far enough ahead (or entirely) that the network is free. */
    private fun buffered(p: Player): Boolean {
        if (p.playbackState != Player.STATE_READY) return false
        val duration = p.duration
        if (duration != C.TIME_UNSET && p.bufferedPosition >= duration) return true
        return !p.isLoading || p.totalBufferedDuration >= BUFFERED_ENOUGH_MS
    }

    /** Reads the whole track [id] through the recent-audio cache, which keeps it; skips what's there already. */
    private suspend fun precache(id: String) {
        val source = CacheDataSource.Factory()
            .setCache(app.audioCache)
            .setUpstreamDataSourceFactory(app.streamSource)
            .createDataSource()
        // Only the start: enough for "next" to play at once, without taking a slow connection
        // away from the current track for minutes. The rest comes as it plays.
        val spec = DataSpec.Builder().setUri(Media.uriFor(id)).setKey(id).setLength(HEAD_BYTES).build()
        val writer = CacheWriter(source, spec, null, null)
        try {
            coroutineScope {
                // CacheWriter blocks; on cancellation it's told to stop and quits at its next read.
                val writing = launch(Dispatchers.IO) { writer.cache() }
                try {
                    writing.join()
                } finally {
                    writer.cancel()
                }
            }
            Journal.log("заранее: начало следующего трека загружено")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not ready ahead is no failure: the player just fetches it itself when it gets there.
            Journal.log("заранее: следующий трек не загрузился: ${e.javaClass.simpleName}")
        }
    }

    fun release() {
        job?.cancel()
        job = null
        preparing = emptyList()
    }

    private companion object {
        /** How many tracks after the current one get their links looked up. */
        const val AHEAD = 2
        const val CHECK_MS = 1000L
        /** Buffered this far ahead, the current track can spare the connection. */
        const val BUFFERED_ENOUGH_MS = 60_000L
        /** About a minute of the lightest stream, half a minute of the best. */
        const val HEAD_BYTES = 640L * 1024
    }
}
