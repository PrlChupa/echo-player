package dev.echo.player.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Whether the music stops by itself, and when. */
sealed interface SleepState {
    data object Off : SleepState
    /** After a while; [leftMs] counts down in whole seconds, rounded up. */
    data class In(val leftMs: Long) : SleepState
    /** When the track playing now ends. */
    data object EndOfTrack : SleepState
}

/**
 * The sleep timer: music goes quiet over the last seconds and pauses at the chosen time, or stops
 * where the track ends. Belongs to the process, not to a screen: [PlaybackService] lends it the
 * [music] while it lives, so it works with the screen off and Echo swiped away. Main thread only.
 *
 * [clock] must run on while the phone sleeps and ignore changes of the time of day. Playing music
 * keeps the processor awake, so the countdown is on time exactly when it matters.
 */
class SleepTimer(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    /** The player, as much of it as the timer needs. */
    interface Music {
        /** Meant to be sounding: loading, or interrupted by a call, counts too. */
        val playing: Boolean
        /** How loud, 0..1 of the usual. */
        fun level(level: Float)
        fun pause()
    }

    /** Null while there's no playback service, so nothing to stop. */
    var music: Music? = null

    private val _state = MutableStateFlow<SleepState>(SleepState.Off)
    val state: StateFlow<SleepState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(minutes: Int) {
        job?.cancel()
        val until = clock() + minutes * 60_000L
        _state.value = SleepState.In(minutes * 60_000L)
        job = scope.launch {
            var quieter = false
            try {
                while (true) {
                    val left = until - clock()
                    if (left <= 0) break
                    _state.value = SleepState.In((left + 999) / 1000 * 1000)
                    if (left > FADE_MS) {
                        delay((left - FADE_MS).coerceAtMost(1000))
                        continue
                    }
                    // Paused by hand meanwhile: the volume is back for whenever it plays again.
                    quieter = music?.playing == true
                    music?.level(if (quieter) left.toFloat() / FADE_MS else 1f)
                    delay(FRAME_MS)
                }
                // Only what was going quiet is paused. Music that stood still while the phone slept
                // past the time, and was started again just now, is not what the timer was for.
                if (quieter && music?.playing == true) {
                    music?.pause()
                    // The level goes back once the sound has stopped, or its return would be heard.
                    delay(SETTLE_MS)
                }
            } finally {
                if (quieter) music?.level(1f)
            }
            _state.value = SleepState.Off
        }
    }

    fun atEndOfTrack() {
        job?.cancel()
        _state.value = SleepState.EndOfTrack
    }

    fun cancel() {
        job?.cancel()
        _state.value = SleepState.Off
    }

    /** The track ended: true if the music stops here, and the timer has then done its work. */
    fun stopsHere(): Boolean = (_state.value == SleepState.EndOfTrack).also { if (it) _state.value = SleepState.Off }

    companion object {
        /** In minutes. */
        val choices = listOf(15, 30, 60)
        /** The music takes this long to go quiet. */
        const val FADE_MS = 6_000L
        private const val FRAME_MS = 40L
        private const val SETTLE_MS = 300L
    }
}
