package dev.echo.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.echo.player.EchoApp
import dev.echo.player.Journal
import dev.echo.player.MainActivity
import dev.echo.player.Settings
import dev.echo.player.data.WaveQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Owns the player. Runs in the foreground while music plays, so it keeps going with the screen off. */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var crossfader: Crossfader
    private lateinit var prefetch: Prefetch
    private lateinit var heard: HeardMeter
    // Each player's levels tap, so only the track the session shows drives the wave card's bars.
    private val sinks = HashMap<ExoPlayer, LevelsAudioSink>()

    /** The player the session shows; another one only between crossfades (see [Crossfader]). */
    private val active: ExoPlayer get() = crossfader.active

    override fun onCreate() {
        super.onCreate()
        val app = application as EchoApp

        // Downloaded tracks first (read-only), then recently played, then the network.
        val recent = CacheDataSource.Factory()
            .setCache(app.audioCache)
            .setUpstreamDataSourceFactory(app.streamSource)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val offlineFirst = CacheDataSource.Factory()
            .setCache(app.downloads.cache)
            .setUpstreamDataSourceFactory(recent)
            .setCacheWriteDataSinkFactory(null)

        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // Built the same way for the session's player and the crossfade's spare; only the session's
        // takes audio focus, or the two would take it from each other and pause.
        fun build(main: Boolean): ExoPlayer {
            var levels: LevelsAudioSink? = null
            // The sound goes through LevelsAudioSink, which tells the wave card how loud each band is.
            val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
                override fun buildAudioSink(
                    context: android.content.Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): androidx.media3.exoplayer.audio.AudioSink? =
                    super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
                        ?.let(::LevelsAudioSink)
                        ?.also { levels = it }
            }
            val built = ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(DefaultMediaSourceFactory(offlineFirst))
                // Sound starts after 1 s is loaded, not 2.5 s, and after a stall after 2.5 s, not 5:
                // on a slow connection those are whole seconds of silence. Up to 4 minutes is
                // kept ahead (time, not bytes, decides), so a bad patch of signal is ridden out.
                .setLoadControl(
                    androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(60_000, 240_000, 1_000, 2_500)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build()
                )
                .setAudioAttributes(music, /* handleAudioFocus = */ main)
                .setHandleAudioBecomingNoisy(main)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
            levels?.let {
                it.publishing = main
                sinks[built] = it
            }
            return built
        }

        val player = build(main = true)
        // The repeat mode picked last time is there from the start, so the button shows it after a restart.
        player.repeatMode = Settings.repeat(this)
        Journal.log("сервис: создан")
        val taste = TasteListener(app)
        val wave = WaveExtender(app)
        prefetch = Prefetch(app, scope) { active }
        heard = HeardMeter(SystemClock::elapsedRealtime) { track, ms -> app.library.recordHeard(track, ms) }
        val listeners = listOf(JournalListener, RecoveryListener { active }, taste, wave, prefetch, SleepListener(app, taste), HeardListener(scope, { active }, heard))
        listeners.forEach(player::addListener)

        crossfader = Crossfader(
            scope = scope,
            first = player,
            makeSpare = { build(main = false) },
            // Stopping at the end of this track, there's no next one to fade into.
            settingMs = { if (app.sleep.state.value == SleepState.EndOfTrack) 0 else Settings.crossfade(this) * 1000L },
            handOver = { from, to ->
                listeners.forEach { from.removeListener(it); to.addListener(it) }
                // Focus moves before the new one plays: let go first, so it isn't taken from ourselves.
                from.setAudioAttributes(music, false)
                from.setHandleAudioBecomingNoisy(false)
                to.setAudioAttributes(music, true)
                to.setHandleAudioBecomingNoisy(true)
                sinks[from]?.publishing = false
                sinks[to]?.publishing = true
                session?.player = to
                // The wave's queue moved with the new player; top it up as a track change would.
                wave.maybeExtend()
                prefetch.update()
            },
            heardToEnd = { item -> taste.count(Media.track(item), completed = true, skipped = false) },
        )

        app.sleep.music = object : SleepTimer.Music {
            override val playing: Boolean
                get() = active.playWhenReady && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED

            override fun level(level: Float) {
                crossfader.level = level
            }

            override fun pause() {
                Journal.log("таймер сна: пауза")
                active.pause()
            }
        }
        // The player itself stops exactly where the track ends, whatever comes next or repeats.
        // No fade starts meanwhile (see settingMs), so the player this is set on stays the active one.
        scope.launch {
            app.sleep.state.map { it == SleepState.EndOfTrack }.distinctUntilChanged()
                .collect { active.pauseAtEndOfMediaItems = it }
        }

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(SessionCallback)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        Journal.log("сервис: уведомление, нужен передний план=$startInForegroundRequired")
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        Journal.log("сервис: задача убрана из недавних, играет=${player?.playWhenReady}")
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        Journal.log("сервис: уничтожен")
        heard.flush()
        // Listens recorded in the last moments are still waiting for the debounced save.
        (application as EchoApp).library.flush()
        // No player, nothing to stop.
        (application as EchoApp).sleep.run {
            cancel()
            music = null
        }
        prefetch.release()
        scope.cancel()
        session?.run {
            crossfader.release()
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /** Why playback started or stopped, for the journal. */
    private object JournalListener : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val why = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "команда"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "звук забрало другое приложение"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "отключили наушники"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "трек кончился"
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "удалённо"
                else -> "код $reason"
            }
            Journal.log("плеер: ${if (playWhenReady) "играть" else "пауза"} ($why)")
        }

        override fun onPlaybackStateChanged(state: Int) {
            val name = when (state) {
                Player.STATE_IDLE -> "остановлен"
                Player.STATE_BUFFERING -> "загрузка"
                Player.STATE_READY -> "готов"
                Player.STATE_ENDED -> "очередь кончилась"
                else -> "$state"
            }
            Journal.log("плеер: $name")
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Journal.log("плеер: ошибка ${error.errorCodeName}: ${error.message}")
        }
    }

    private object SessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map(Media::restore).toMutableList())
    }

    /**
     * A stream URL can expire or get rejected mid-queue. Retry each track once with a fresh URL,
     * then skip to the next one instead of stopping the whole queue.
     */
    private class RecoveryListener(private val active: () -> ExoPlayer) : Player.Listener {
        private val player get() = active()
        private var retriedId: String? = null

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId != retriedId) retriedId = null
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = player.currentMediaItem?.mediaId ?: return
            if (retriedId != id) {
                retriedId = id
                dev.echo.player.data.YouTube.invalidate(id)
                player.prepare()
            } else if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
    }

    /** Learns taste: a track heard to the end counts for it, one skipped in the first seconds against it. */
    private class TasteListener(private val app: EchoApp) : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val autoNext = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            val userJump = reason == Player.DISCONTINUITY_REASON_SEEK &&
                oldPosition.mediaItemIndex != newPosition.mediaItemIndex
            if (!autoNext && !userJump) return

            val item = oldPosition.mediaItem ?: return
            val track = Media.track(item)
            val heard = oldPosition.positionMs
            val length = track.durationSec * 1000
            val completed = autoNext || (length > 0 && heard >= length * 6 / 10)
            val skipped = !completed && heard < SKIP_MS

            count(track, completed, skipped)
        }

        fun count(track: dev.echo.player.data.Track, completed: Boolean, skipped: Boolean) {
            app.library.recordListen(track, completed, skipped)
            if (app.wave.active.value) app.wave.onListened(track, completed, skipped)
        }

        companion object {
            const val SKIP_MS = 30_000L
        }
    }

    /** "At the end of the track": the player has just paused there; back to its start, as a track that stopped. */
    private inner class SleepListener(private val app: EchoApp, private val taste: TasteListener) : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
            if (!app.sleep.stopsHere()) return
            Journal.log("таймер сна: трек кончился, стоп")
            // Heard to the end, though no next track came to say so.
            active.currentMediaItem?.let { taste.count(Media.track(it), completed = true, skipped = false) }
            // Also takes the player out of "queue ended", which would have the wave add more and play on.
            active.seekTo(0)
        }
    }

    /** While "My wave" plays, keeps a few tracks queued ahead. */
    private inner class WaveExtender(private val app: EchoApp) : Player.Listener {
        private val player get() = active

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = maybeExtend()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) maybeExtend()
        }

        fun maybeExtend() {
            if (!app.wave.active.value || app.wave.growing.value) return
            if (!WaveQueue.runningLow(player.mediaItemCount, player.currentMediaItemIndex)) return
            scope.launch {
                // The wave lets one fetch run at a time, shared with the queue list scrolling to its end.
                val batch = app.wave.grow() ?: return@launch
                val queued = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
                val fresh = WaveQueue.fresh(batch, queued)
                if (fresh.isEmpty()) return@launch
                val ended = player.playbackState == Player.STATE_ENDED
                player.addMediaItems(fresh.map(Media::item))
                if (ended) {
                    player.seekTo(player.currentMediaItemIndex + 1, 0)
                    player.prepare()
                    player.play()
                }
            }
        }
    }
}
