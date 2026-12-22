package dev.echo.player.playback

import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.echo.player.EchoApp
import dev.echo.player.data.LyricsStore
import dev.echo.player.data.YouTube
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Song words in the app, and when those of sped up and slowed tracks are compared by sound. */
@UnstableApi
object LyricsBySound {

    fun store(app: EchoApp): LyricsStore {
        val reader = SoundReader(app)
        // One thread, so one comparison at a time, and a quiet one: it gets what the player and the
        // screen leave. It's gone when there is nothing to compare.
        val quiet = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                work.run()
            }, "echo-compare")
        }.apply { allowCoreThreadTimeOut(true) }
        return LyricsStore.create(
            File(app.cacheDir, "lyrics"), app.http,
            search = { YouTube.search(it).tracks },
            ready = reader::ready,
            print = reader::print,
            comparing = quiet.asCoroutineDispatcher(),
        )
    }

    /**
     * Has the words of the track being listened to compared, if it's a sped up or slowed one;
     * another track cancels that. Starts once the player has enough of the track, so the two don't
     * share a slow connection, and while it plays or its words are open ([shown]).
     */
    suspend fun follow(app: EchoApp, current: Flow<MediaItem?>, player: () -> Player?, shown: () -> Boolean) {
        current.distinctUntilChangedBy { it?.mediaId }.collectLatest { item ->
            val track = item?.let(Media::track) ?: return@collectLatest
            if (!app.lyrics.comparable(track)) return@collectLatest
            while (true) {
                val p = player()
                if (p != null && buffered(p) && (p.isPlaying || shown())) break
                delay(CHECK_MS)
            }
            app.lyrics.compare(track)
        }
    }

    private fun buffered(p: Player): Boolean {
        if (p.playbackState != Player.STATE_READY) return false
        val duration = p.duration
        if (duration != C.TIME_UNSET && p.bufferedPosition >= duration) return true
        return !p.isLoading || p.totalBufferedDuration >= BUFFERED_ENOUGH_MS
    }

    private const val CHECK_MS = 1000L
    private const val BUFFERED_ENOUGH_MS = 30_000L
}
