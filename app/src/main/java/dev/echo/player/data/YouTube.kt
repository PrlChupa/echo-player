package dev.echo.player.data

import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnail: String?,
)

class SearchPage internal constructor(
    val tracks: List<Track>,
    internal val extractor: SearchExtractor,
    internal val next: Page?,
) {
    val hasMore: Boolean get() = Page.isValid(next)
}

/**
 * Everything that talks to YouTube Music: song search and audio stream lookup.
 * All calls block on the network, so run them off the main thread.
 */
object YouTube {
    private const val FALLBACK_TTL_MS = 3 * 60 * 60 * 1000L
    private const val EXPIRY_MARGIN_MS = 10 * 60 * 1000L

    private data class CachedUrl(val url: String, val expiresAt: Long)

    private val audioUrls = ConcurrentHashMap<String, CachedUrl>()
    private val service get() = ServiceList.YouTube

    fun init(downloader: Downloader, locale: Locale = Locale.getDefault()) {
        val country = locale.country.ifBlank { "US" }
        NewPipe.init(downloader, Localization.fromLocale(locale), ContentCountry(country))
    }

    /**
     * Searches YouTube Music songs first. Where YouTube Music is unavailable it answers
     * "no results", so plain YouTube video search is the fallback.
     */
    fun search(query: String): SearchPage {
        val songs = runCatching { searchWith(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }
            .getOrNull()
        if (songs != null && songs.tracks.isNotEmpty()) return songs
        return try {
            searchWith(query, YoutubeSearchQueryHandlerFactory.VIDEOS)
        } catch (e: SearchExtractor.NothingFoundException) {
            // For some queries YouTube shows signed-out users only "Confirm your age: these
            // results may be inappropriate" instead of results, and NewPipe reports that as
            // nothing found. The same query with "music" added is not gated.
            if (query.contains(" music", ignoreCase = true)) throw e
            searchWith("$query music", YoutubeSearchQueryHandlerFactory.VIDEOS)
        }
    }

    private fun searchWith(query: String, filter: String): SearchPage {
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        val page = extractor.initialPage
        return SearchPage(page.items.mapNotNull(::toTrack), extractor, page.nextPage)
    }

    fun more(previous: SearchPage): SearchPage {
        val page = try {
            previous.extractor.getPage(previous.next)
        } catch (_: SearchExtractor.NothingFoundException) {
            // The same banner on a later page: treat it as the end of the results.
            return SearchPage(emptyList(), previous.extractor, null)
        }
        return SearchPage(page.items.mapNotNull(::toTrack), previous.extractor, page.nextPage)
    }

    /** Tracks YouTube considers similar to [id] (its "radio" mix), the seed first. */
    fun mix(id: String): List<Track> {
        val info = PlaylistInfo.getInfo(service, "https://www.youtube.com/watch?v=$id&list=RDAMVM$id")
        return info.relatedItems.mapNotNull(::toTrack)
    }

    /** Direct URL of the best audio-only stream. Cached until shortly before it expires. */
    fun audioUrl(id: String): String {
        val now = System.currentTimeMillis()
        audioUrls[id]?.takeIf { it.expiresAt > now }?.let { return it.url }

        val info = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id")
        val stream = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .maxByOrNull { if (it.averageBitrate > 0) it.averageBitrate else it.bitrate }
            ?: throw ExtractionException("У трека нет аудиопотока")

        val url = stream.content
        val expire = Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
        val expiresAt = (expire?.times(1000) ?: (now + FALLBACK_TTL_MS)) - EXPIRY_MARGIN_MS
        audioUrls[id] = CachedUrl(url, expiresAt)
        return url
    }

    fun invalidate(id: String) {
        audioUrls.remove(id)
    }

    private fun toTrack(item: InfoItem): Track? {
        if (item !is StreamInfoItem) return null
        if (item.duration <= 0) return null // live streams and premieres
        val id = runCatching { service.streamLHFactory.getId(item.url) }.getOrNull() ?: return null

        val uploader = item.uploaderName.orEmpty()
        var title = item.name
        var artist = uploader.removeSuffix(" - Topic")
        // Regular videos are usually titled "Artist - Title"; "Artist - Topic" channels are already clean.
        if (!uploader.endsWith(" - Topic")) {
            val parts = title.split(" - ", " – ", " — ", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                artist = parts[0].trim()
                title = parts[1].trim()
            }
        }

        return Track(
            id = id,
            title = cleanTitle(title),
            artist = artist,
            durationSec = item.duration,
            thumbnail = bestThumbnail(item.thumbnails),
        )
    }

    private val videoNoise = Regex(
        "\\s*[(\\[][^)\\]]*(official|video|audio|lyric|visuali[sz]er|клип|текст|видео|\\bhd\\b|\\b4k\\b)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )

    /** "Happy (Official Video)" → "Happy". Keeps things like "(slowed)" or "(feat. …)". */
    internal fun cleanTitle(title: String): String =
        title.replace(videoNoise, "").trim().ifEmpty { title }

    private fun bestThumbnail(images: List<Image>): String? {
        val url = images.maxByOrNull { it.width * it.height }?.url ?: return null
        // YouTube Music hands out 60px covers; its image server can serve any size.
        return if ("googleusercontent.com" in url || "ggpht.com" in url) {
            url.replace(Regex("=w\\d+-h\\d+.*$"), "=w544-h544-l90-rj")
        } else {
            url
        }
    }
}
