package dev.echo.player.ui

import android.app.Application
import android.content.ComponentName
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.echo.player.EchoApp
import dev.echo.player.Settings
import dev.echo.player.data.LyricsState
import dev.echo.player.data.Track
import dev.echo.player.data.WaveQueue
import dev.echo.player.playback.LyricsBySound
import dev.echo.player.playback.Media
import dev.echo.player.playback.PlaybackService
import dev.echo.player.playback.RepeatChoice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val queue: List<MediaItem> = emptyList(),
    val index: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = RepeatChoice.DEFAULT,
    val error: String? = null,
    val waveActive: Boolean = false,
    /** The track the wave was started from ("Start a wave from this"); null for "My wave". */
    val waveFrom: Track? = null,
    val waveLoading: Boolean = false,
    /** The wave is fetching its next stretch; the queue shows a spinner at its end. */
    val waveGrowing: Boolean = false,
) {
    val current: MediaItem? get() = queue.getOrNull(index)
}

/** The UI's handle on the playback service. */
@UnstableApi
class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    private val echo = app as EchoApp

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    /** The words of the tracks played this session, by track id; filled in the background. */
    val lyrics: StateFlow<Map<String, LyricsState>> get() = echo.lyrics.states

    /** Looks [track]'s words up (disk, then the network) unless they're known or on their way. */
    fun requestLyrics(track: Track) = echo.lyrics.request(track)

    /** Grows with every queue put on: who adds to one later can tell that it was replaced. */
    var queueNumber = 0
        private set

    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh(clearError = events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || player.isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update { it.copy(error = S.cantPlay) }
        }
    }

    init {
        // The words of a track are looked up as it starts (and the next one's too), so they are
        // ready by the time the player is turned to them. The store works off the main thread.
        viewModelScope.launch {
            _state.map { it.current to it.queue.getOrNull(it.index + 1) }
                .distinctUntilChanged { a, b -> a.first?.mediaId == b.first?.mediaId && a.second?.mediaId == b.second?.mediaId }
                .collect { (now, next) ->
                    now?.let { echo.lyrics.request(Media.track(it)) }
                    next?.let { echo.lyrics.request(Media.track(it)) }
                }
        }
        // Words of a sped up or slowed track are then compared with the original by sound.
        viewModelScope.launch {
            LyricsBySound.follow(echo, _state.map { it.current }, { controller }, { LyricsView.shown })
        }
        viewModelScope.launch {
            echo.wave.active.collect { active -> _state.update { it.copy(waveActive = active) } }
        }
        viewModelScope.launch {
            echo.wave.from.collect { from -> _state.update { it.copy(waveFrom = from) } }
        }
        viewModelScope.launch {
            echo.wave.growing.collect { growing -> _state.update { it.copy(waveGrowing = growing) } }
        }
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            controller = c
            c.addListener(listener)
            refresh(clearError = false)
            pending.forEach { it(c) }
            pending.clear()
            while (isActive) {
                delay(500)
                if (c.isPlaying) {
                    _state.update { it.copy(positionMs = c.currentPosition, durationMs = duration(c)) }
                }
            }
        }
    }

    private fun refresh(clearError: Boolean) {
        val c = controller ?: return
        val queue = List(c.mediaItemCount) { c.getMediaItemAt(it) }
        _state.update {
            it.copy(
                queue = queue,
                index = if (queue.isEmpty()) -1 else c.currentMediaItemIndex,
                isPlaying = c.isPlaying,
                isBuffering = c.playbackState == Player.STATE_BUFFERING,
                positionMs = c.currentPosition,
                durationMs = duration(c),
                shuffle = c.shuffleModeEnabled,
                repeatMode = c.repeatMode,
                error = if (clearError) null else it.error,
            )
        }
    }

    private fun duration(c: Player): Long {
        val d = c.duration
        if (d > 0) return d
        return c.currentMediaItem?.mediaMetadata?.durationMs ?: 0
    }

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    fun playAll(tracks: List<Track>, startIndex: Int, shuffle: Boolean = false) {
        queueNumber++
        echo.wave.stop()
        startQueue(tracks, startIndex, shuffle)
        // A list (favorites, a playlist, search results) plays in the mode picked last, kept between
        // launches: round and round until the button says otherwise. The wave may have left it off.
        val picked = Settings.repeat(getApplication())
        withController { it.repeatMode = RepeatChoice.forQueue(picked, wave = false) }
    }

    private fun startQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) = withController {
        if (tracks.isEmpty()) return@withController
        it.shuffleModeEnabled = shuffle
        val start = if (shuffle) tracks.indices.random() else startIndex
        it.setMediaItems(tracks.map(Media::item), start, 0)
        it.prepare()
        it.play()
    }

    /** Starts "My wave"; [onEmpty] is called when there is nothing to build it from yet. */
    fun startWave(onEmpty: (String) -> Unit) {
        if (_state.value.waveLoading) return
        if (!echo.wave.hasSeeds()) {
            onEmpty(S.waveNeedsHistory)
            return
        }
        queueNumber++
        _state.update { it.copy(waveLoading = true) }
        viewModelScope.launch {
            val number = echo.wave.start()
            val batch = runCatching { echo.wave.nextBatch() }.getOrDefault(emptyList())
            _state.update { it.copy(waveLoading = false) }
            // Something else was put on while this was being picked: it stays.
            if (!echo.wave.isCurrent(number)) return@launch
            if (batch.isEmpty()) {
                echo.wave.stop()
                onEmpty(S.waveFailed)
            } else {
                startQueue(batch, 0, shuffle = false)
                // The wave grows at its end, so it never goes round; the picked mode isn't touched
                // and comes back with the next list.
                withController { it.repeatMode = RepeatChoice.forQueue(Settings.repeat(getApplication()), wave = true) }
            }
        }
    }

    /**
     * "Start a wave from this": [track] plays now, then an endless run of music like it. [onEmpty] is
     * called when nothing like it could be found; the track itself goes on playing.
     */
    fun startWaveFrom(track: Track, onEmpty: (String) -> Unit) {
        queueNumber++
        val number = echo.wave.start(from = track)
        // What comes next is asked for at once, before the player notices it runs low and asks too.
        viewModelScope.launch {
            repeat(WAVE_TRIES) {
                val batch = echo.wave.grow()
                if (!echo.wave.isCurrent(number)) return@launch
                if (batch != null) {
                    withController { c -> append(c, batch) }
                    return@launch
                }
                // Nothing: it failed, or an earlier fetch held the wave's only slot. Let it finish,
                // and see whether the player has filled its queue meanwhile.
                echo.wave.growing.first { !it }
                delay(300)
                if (!echo.wave.isCurrent(number) || (controller?.mediaItemCount ?: 0) > 1) return@launch
            }
            onEmpty(S.waveFailed)
        }
        withController { c ->
            if (c.currentMediaItem?.mediaId == track.id) {
                // Already playing: it goes on from where it is, only the queue around it changes.
                c.shuffleModeEnabled = false
                val at = c.currentMediaItemIndex
                c.removeMediaItems(at + 1, c.mediaItemCount)
                c.removeMediaItems(0, at)
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
                c.play()
            } else {
                startQueue(listOf(track), 0, shuffle = false)
            }
            c.repeatMode = RepeatChoice.forQueue(Settings.repeat(getApplication()), wave = true)
        }
    }

    /** Adds the part of a wave's [batch] that isn't queued yet. */
    private fun append(c: MediaController, batch: List<Track>) {
        val queued = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }
        val fresh = WaveQueue.fresh(batch, queued)
        if (fresh.isEmpty()) return
        // Playback may have run out while this fetch held the wave's only slot; carry on into the new tracks.
        val ended = c.playbackState == Player.STATE_ENDED
        c.addMediaItems(fresh.map(Media::item))
        if (ended) {
            c.seekTo(c.currentMediaItemIndex + 1, 0)
            c.prepare()
            c.play()
        }
    }

    /**
     * The queue was scrolled near its end while "My wave" plays: fetch the next stretch now rather
     * than waiting for playback to run low, up to [WaveQueue.MAX_AHEAD] ahead. A failed fetch just
     * adds nothing; the next scroll to the end tries again.
     */
    fun loadMoreWave() = withController { c ->
        if (!echo.wave.active.value || echo.wave.growing.value) return@withController
        if (!WaveQueue.mayLoadMore(c.mediaItemCount, c.currentMediaItemIndex)) return@withController
        viewModelScope.launch {
            append(c, echo.wave.grow() ?: return@launch)
        }
    }

    /**
     * Puts [track], number [index] of a list whose songs ([order], ids) are still being found, in
     * its place in the queue. False once queue [number] is gone and there is nowhere to put it.
     */
    fun insertFound(track: Track, order: List<String?>, index: Int, number: Int): Boolean {
        if (number != queueNumber) return false
        val c = controller ?: return false
        val queued = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }
        val at = QueuePlace.of(order, index, queued) ?: return false
        if (track.id in queued) return true
        // Playback may have run out before this one was found; carry on into it.
        val resume = c.playbackState == Player.STATE_ENDED && at == c.currentMediaItemIndex + 1
        c.addMediaItem(at, Media.item(track))
        if (resume) {
            c.seekTo(at, 0)
            c.prepare()
            c.play()
        }
        return true
    }

    fun playNext(track: Track) = withController {
        if (it.mediaItemCount == 0) {
            startQueue(listOf(track), 0, shuffle = false)
        } else {
            it.addMediaItem(it.currentMediaItemIndex + 1, Media.item(track))
        }
    }

    fun addToQueue(track: Track) = withController {
        if (it.mediaItemCount == 0) startQueue(listOf(track), 0, shuffle = false) else it.addMediaItem(Media.item(track))
    }

    fun togglePlay() = withController {
        if (it.isPlaying) {
            it.pause()
        } else {
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
            it.play()
        }
    }

    fun next() = withController { it.seekToNext() }

    fun previous() = withController { it.seekToPrevious() }

    fun seekTo(positionMs: Long) = withController {
        it.seekTo(positionMs)
        _state.update { s -> s.copy(positionMs = positionMs) }
    }

    fun skipTo(index: Int) = withController {
        it.seekToDefaultPosition(index)
        if (it.playbackState == Player.STATE_IDLE) it.prepare()
        it.play()
    }

    fun remove(index: Int) = withController { it.removeMediaItem(index) }

    fun clearQueue() = withController {
        queueNumber++
        echo.wave.stop()
        it.stop()
        it.clearMediaItems()
    }

    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    /** Only a press of the button is remembered, never the mode the wave forces on the player. */
    fun cycleRepeat() = withController {
        val mode = RepeatChoice.next(it.repeatMode)
        it.repeatMode = mode
        Settings.setRepeat(getApplication(), mode)
    }

    override fun onCleared() {
        dev.echo.player.Journal.log("экран: модель плеера закрыта, отключаюсь от сервиса")
        controller?.run {
            removeListener(listener)
            release()
        }
        controller = null
    }

    private companion object {
        /** Fetches tried for the first stretch of a track's wave before saying it didn't work. */
        const val WAVE_TRIES = 3
    }
}
