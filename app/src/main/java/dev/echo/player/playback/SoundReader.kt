package dev.echo.player.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dev.echo.player.EchoApp
import dev.echo.player.Journal
import dev.echo.player.data.MonoSound
import dev.echo.player.data.OkHttpDownloader
import dev.echo.player.data.SongPrint
import dev.echo.player.data.Track
import dev.echo.player.data.YouTube
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Tells what a track sounds like without playing it: decodes it as fast as the phone can, apart
 * from the player. The audio is what the phone already has (a download, or a track played
 * whole); otherwise the lightest stream is fetched into a temporary file. Blocks.
 */
@UnstableApi
class SoundReader(private val app: EchoApp) {
    private val dir = File(app.cacheDir, "compare")

    /**
     * Throws when [track] can't be read now, before anything is asked from the network for it.
     *
     * On a metered network no extra recording is fetched: the listener pays for that traffic and
     * asked to hear a song, not to download it (and its original) again for the sake of lit lines.
     * It's an [IOException], "not now": the answer isn't remembered, and Wi-Fi settles it later.
     */
    fun ready(track: Track) {
        if (track.durationSec > SongPrint.MAX_SEC) throw IOException("Too long to compare")
        if (saved(track.id) == null && metered()) throw IOException("Metered network")
    }

    /** The print of [track], null if it can't be read. [check] may throw to stop it. */
    fun print(track: Track, check: () -> Unit): SongPrint? {
        val started = System.nanoTime()
        var file: File? = null
        var cached: CachedSound? = null
        try {
            cached = saved(track.id)
            val builder = SongPrint.Builder()
            val whole = if (cached != null) {
                val source = cached
                decode({ it.setDataSource(source) }, check, builder::add) && !source.failed
            } else {
                if (metered()) throw IOException("metered network")
                val fetched = fetch(track.id, check) { file = it }
                decode({ it.setDataSource(fetched.path) }, check, builder::add)
            }
            val from = if (cached != null) "с телефона" else "из сети"
            Journal.log("сверка: ${track.id} $from, ${(System.nanoTime() - started) / 1_000_000} мс" + if (whole) "" else ", не прочитан")
            return if (whole) builder.build() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Journal.log("сверка: ${track.id} не прочитан: ${e.javaClass.simpleName}: ${e.message}")
            return null
        } finally {
            runCatching { cached?.close() }
            file?.delete()
        }
    }

    private fun metered(): Boolean =
        (app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered ?: true

    /** The track as the phone has it, if it has all of it: a part would sound like a cut version. */
    private fun saved(id: String): CachedSound? {
        for (cache in listOf(app.downloads.cache, app.audioCache)) {
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(id))
            if (length > 0 && cache.isCached(id, 0, length)) return CachedSound(cache, id, length)
        }
        return null
    }

    /**
     * The lightest stream of [id] in a temporary file, which [made] hears of before the first
     * byte, so it can be deleted however this ends. Not through the player's cache: that keeps one
     * stream per track, the one picked for listening, and bytes of two streams don't mix.
     */
    private fun fetch(id: String, check: () -> Unit, made: (File) -> Unit): File {
        // Left over if the app was killed halfway; only one comparison runs at a time.
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        val file = File.createTempFile("sound", null, dir)
        made(file)
        try {
            download(YouTube.audio(id, maxBitrate = 0).url, file, check)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // An outdated link: a new one is tried once.
            YouTube.invalidate(id)
            check()
            download(YouTube.audio(id, maxBitrate = 0).url, file, check)
        }
        return file
    }

    private fun download(url: String, file: File, check: () -> Unit) {
        val http = OkHttpDataSource.Factory(app.http).setUserAgent(OkHttpDownloader.USER_AGENT)
        val source = ChunkedDataSource.Factory(http).createDataSource()
        try {
            val length = source.open(DataSpec(Uri.parse(url)))
            var total = 0L
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    check()
                    val n = source.read(buffer, 0, buffer.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    total += n
                    if (total > MAX_BYTES) throw IOException("more than $MAX_BYTES bytes")
                    out.write(buffer, 0, n)
                }
            }
            if (length != C.LENGTH_UNSET.toLong() && total < length) throw IOException("$total of $length bytes")
        } finally {
            source.close()
        }
    }

    /**
     * Decodes the audio [open] gives to the extractor and passes it to [into] as mono samples until
     * it ends or [into] has enough. False if it isn't audio this phone can decode.
     */
    private fun decode(open: (MediaExtractor) -> Unit, check: () -> Unit, into: (FloatArray, Int) -> Boolean): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            open(extractor)
            val index = (0 until extractor.trackCount).firstOrNull { mime(extractor.getTrackFormat(it))?.startsWith("audio/") == true }
                ?: return false
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            // Not in real time: the player's own decoder goes first.
            format.setInteger(MediaFormat.KEY_PRIORITY, 1)
            codec = MediaCodec.createDecoderByType(mime(format) ?: return false)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var sound: MonoSound? = null
            var heard = false
            var fed = false
            var silentSince = System.nanoTime()
            while (true) {
                check()
                while (!fed) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val buffer = codec.getInputBuffer(i) ?: return false
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Comes before the first samples, and may come again. The next buffer says what
                    // it holds: HE-AAC, for one, decodes to twice the rate the file states.
                    sound = null
                    continue
                }
                if (o < 0) {
                    // A decoder that went quiet for good must not hold this thread forever.
                    if (System.nanoTime() - silentSince > STUCK_NS) return false
                    continue
                }
                silentSince = System.nanoTime()
                var more = true
                try {
                    val buffer = codec.getOutputBuffer(o)
                    if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val mono = sound ?: (sound(codec.getOutputFormat(o), into) ?: return false).also { sound = it }
                        buffer.clear()
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        more = mono.take(buffer)
                        heard = true
                    }
                } finally {
                    codec.releaseOutputBuffer(o, false)
                }
                if (!more || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return heard
            }
        } finally {
            // Decoders are few on a phone, and the player needs one: given back whatever happened.
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun mime(format: MediaFormat): String? = format.getString(MediaFormat.KEY_MIME)

    /** For what the decoder says it gives out; null for a kind of samples not known here. */
    private fun sound(format: MediaFormat, into: (FloatArray, Int) -> Boolean): MonoSound? {
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        else AudioFormat.ENCODING_PCM_16BIT
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) return null
        return MonoSound(
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            float = encoding == AudioFormat.ENCODING_PCM_FLOAT,
            into,
        )
    }

    /** A track read right from a cache that has all of it, for the extractor (on threads of its own). */
    private class CachedSound(cache: Cache, private val key: String, private val length: Long) : MediaDataSource() {
        // No network behind it: should the cache drop a piece meanwhile, reading fails.
        private val source = CacheDataSource.Factory().setCache(cache).setCacheWriteDataSinkFactory(null).createDataSource()
        /** Where [source] is open at, -1 when it isn't. */
        private var at = -1L
        private var closed = false

        /** The extractor takes a failed read for the end of the track: this tells them apart. */
        @Volatile
        var failed = false
            private set

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (closed || position >= length) return -1
            if (size == 0) return 0
            return try {
                if (position != at) {
                    shut()
                    source.open(DataSpec.Builder().setUri(Media.uriFor(key)).setKey(key).setPosition(position).setLength(length - position).build())
                    at = position
                }
                val n = source.read(buffer, offset, size)
                if (n > 0) at += n else failed = true
                n
            } catch (e: Exception) {
                failed = true
                shut()
                -1
            }
        }

        override fun getSize(): Long = length

        private fun shut() {
            at = -1
            runCatching { source.close() }
        }

        @Synchronized
        override fun close() {
            closed = true
            shut()
        }
    }

    private companion object {
        const val WAIT_US = 10_000L
        const val STUCK_NS = 10_000_000_000L
        /** Nine minutes of the best stream there is take less. */
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}
