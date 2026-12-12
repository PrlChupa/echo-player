package dev.echo.player.playback

import android.app.PendingIntent
import android.content.Intent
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
import dev.echo.player.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Owns the player. Runs in the foreground while music plays, so it keeps going with the screen off. */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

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

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(offlineFirst))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(RecoveryListener(player))
        player.addListener(TasteListener(app))
        player.addListener(WaveExtender(app, player))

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

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        // Listens recorded in the last moments are still waiting for the debounced save.
        (application as EchoApp).library.flush()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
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
    private class RecoveryListener(private val player: ExoPlayer) : Player.Listener {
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

            app.library.recordListen(track, completed, skipped)
            if (app.wave.active.value) app.wave.onListened(track, completed, skipped)
        }

        companion object {
            const val SKIP_MS = 30_000L
        }
    }

    /** While "My wave" plays, keeps a few tracks queued ahead. */
    private inner class WaveExtender(private val app: EchoApp, private val player: ExoPlayer) : Player.Listener {
        private var loading = false

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = maybeExtend()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) maybeExtend()
        }

        private fun maybeExtend() {
            if (!app.wave.active.value || loading) return
            val ahead = player.mediaItemCount - 1 - player.currentMediaItemIndex
            if (ahead > PREFETCH_AHEAD) return
            loading = true
            scope.launch {
                try {
                    val batch = runCatching { app.wave.nextBatch() }.getOrDefault(emptyList())
                    if (batch.isNotEmpty() && app.wave.active.value) {
                        val ended = player.playbackState == Player.STATE_ENDED
                        player.addMediaItems(batch.map(Media::item))
                        if (ended) {
                            player.seekTo(player.currentMediaItemIndex + 1, 0)
                            player.prepare()
                            player.play()
                        }
                    }
                } finally {
                    loading = false
                }
            }
        }
    }

    private companion object {
        const val PREFETCH_AHEAD = 3
    }
}
