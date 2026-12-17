package dev.echo.player.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.echo.player.data.Track

/** Converts tracks to queue items. Queue URIs are resolved to real stream URLs only at load time. */
object Media {
    const val SCHEME = "echo"

    fun item(track: Track): MediaItem = MediaItem.Builder()
        .setMediaId(track.id)
        .setUri(uriFor(track.id))
        .setCustomCacheKey(track.id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setArtworkUri(track.thumbnail?.let(Uri::parse))
                .setDurationMs(track.durationSec * 1000)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build()
        )
        .build()

    fun track(item: MediaItem): Track = Track(
        id = item.mediaId,
        title = item.mediaMetadata.title?.toString().orEmpty(),
        artist = item.mediaMetadata.artist?.toString().orEmpty(),
        durationSec = (item.mediaMetadata.durationMs ?: 0) / 1000,
        thumbnail = item.mediaMetadata.artworkUri?.toString(),
    )

    /** Controllers strip the URI when sending items to the service, so put it back. */
    fun restore(item: MediaItem): MediaItem = item.buildUpon()
        .setUri(uriFor(item.mediaId))
        .setCustomCacheKey(item.mediaId)
        .build()

    fun videoId(uri: Uri): String? =
        if (uri.scheme == SCHEME) uri.lastPathSegment else null

    /** [best]: for downloads, kept for good, so the best stream whatever the connection. */
    fun uriFor(id: String, best: Boolean = false): Uri =
        Uri.parse("$SCHEME://yt/$id" + if (best) "?${AudioQuality.BEST_PARAM}=1" else "")
}
