package dev.echo.player.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Passes the sound through untouched and lets [LevelAnalyzer] listen in: each decoded buffer
 * with its time in the track on the way in, and the time actually being heard whenever the
 * player asks the speaker where it is. No recording permission: it's our own sound.
 */
@UnstableApi
class LevelsAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val analyzer = LevelAnalyzer()

    /** Off for the track fading out under a crossfade: the bars follow only the one coming in. */
    @Volatile var publishing = true
    private var channels = 0
    private var pcm16 = false
    private var mono = FloatArray(4096)
    private var lastBufferTimeUs = Long.MIN_VALUE

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val format = config.format
        channels = format.channelCount
        pcm16 = format.pcmEncoding == C.ENCODING_PCM_16BIT
        if (pcm16 && format.sampleRate > 0) analyzer.configure(format.sampleRate)
        super.configure(config)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // A buffer the speaker couldn't take yet comes back again with the same time: read it once.
        if (publishing && pcm16 && channels > 0 && presentationTimeUs != lastBufferTimeUs && Levels.watchers.get() > 0) {
            lastBufferTimeUs = presentationTimeUs
            runCatching { listen(buffer, presentationTimeUs) }
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    private fun listen(buffer: ByteBuffer, timeUs: Long) {
        val shorts = buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val frames = shorts.remaining() / channels
        if (frames <= 0) return
        if (mono.size < frames) mono = FloatArray(frames * 2)
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) sum += shorts.get(f * channels + c)
            mono[f] = sum / (channels * 32768f)
        }
        analyzer.add(mono, frames, timeUs)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        if (publishing && position != AudioSink.CURRENT_POSITION_NOT_SET) analyzer.heard(position)
        return position
    }

    override fun flush() {
        lastBufferTimeUs = Long.MIN_VALUE
        analyzer.flush()
        super.flush()
    }
}
