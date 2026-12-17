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
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.json.JSONObject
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
     * Set once YouTube Music answered "no results" twice in a row to searches plain YouTube had
     * results for: that is how it says it isn't available in this country (Russia, for one).
     * From then on searches go straight to YouTube, without first waiting for that empty answer.
     */
    @Volatile
    internal var musicUnavailable = false
    private val musicMisses = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Searches YouTube Music songs first. Where YouTube Music is unavailable it answers
     * "no results", so plain YouTube video search is the fallback.
     */
    fun search(query: String): SearchPage {
        if (!musicUnavailable) {
            val songs = runCatching { searchWith(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }
            val found = songs.getOrNull()
            if (found != null && found.tracks.isNotEmpty()) {
                musicMisses.set(0)
                return found
            }
            val videos = searchVideos(query)
            if (found != null && videos.tracks.isNotEmpty() && musicMisses.incrementAndGet() >= 2) {
                musicUnavailable = true
            }
            return videos
        }
        return searchVideos(query)
    }

    private fun searchVideos(query: String): SearchPage = try {
        searchWith(query, YoutubeSearchQueryHandlerFactory.VIDEOS)
    } catch (e: SearchExtractor.NothingFoundException) {
        // For some queries YouTube shows signed-out users only "Confirm your age: these
        // results may be inappropriate" instead of results, and NewPipe reports that as
        // nothing found. The same query with "music" added is not gated.
        if (query.contains(" music", ignoreCase = true)) throw e
        searchWith("$query music", YoutubeSearchQueryHandlerFactory.VIDEOS)
    }

    /**
     * Asks YouTube once, in the background, for what every later call needs first (its current
     * client versions), so the first search or track after launch doesn't wait for it.
     */
    fun warmUp() {
        runCatching { YoutubeParsingHelper.getClientVersion() }
        if (!musicUnavailable) runCatching { YoutubeParsingHelper.getYoutubeMusicClientVersion() }
    }

    private fun searchWith(query: String, filter: String): SearchPage {
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        val page = extractor.initialPage
        return SearchPage(page.items.mapNotNull(::toTrack), extractor, page.nextPage)
    }

    /**
     * What people search for that starts like [query], letter by letter ("blinding" → "the weeknd
     * blinding lights", "blinding lights slowed"…). YouTube Music's list comes first: it knows
     * songs and artists. Where it has nothing (rare words), YouTube's general list fills in.
     * Light and quick, fine to ask on every keystroke.
     */
    fun suggestions(query: String): List<String> {
        if (query.isBlank()) return emptyList()
        val music = runCatching { musicSuggestions(query) }.getOrDefault(emptyList())
        val all = music.ifEmpty { service.suggestionExtractor.suggestionList(query) }
        return all.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    }

    private const val MUSIC_SUGGEST_URL =
        "https://music.youtube.com/youtubei/v1/music/get_search_suggestions?prettyPrint=false"
    private const val MUSIC_CLIENT_VERSION = "1.20251208.03.00"

    private fun musicSuggestions(query: String): List<String> {
        val localization = NewPipe.getPreferredLocalization()
        val country = NewPipe.getPreferredContentCountry()
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB_REMIX")
                .put("clientVersion", MUSIC_CLIENT_VERSION)
                .put("hl", localization.languageCode)
                .put("gl", country.countryCode)))
            .put("input", query)
        val headers = mapOf(
            "Content-Type" to listOf("application/json"),
            "Origin" to listOf("https://music.youtube.com"),
            "Referer" to listOf("https://music.youtube.com/"),
        )
        val response = NewPipe.getDownloader().post(MUSIC_SUGGEST_URL, headers, body.toString().toByteArray(), localization)
        if (response.responseCode() != 200) return emptyList()
        return parseMusicSuggestions(response.responseBody())
    }

    /** The text of every plain suggestion in YouTube Music's answer, in its order. */
    internal fun parseMusicSuggestions(json: String): List<String> {
        val sections = JSONObject(json).optJSONArray("contents") ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until sections.length()) {
            val items = sections.optJSONObject(i)?.optJSONObject("searchSuggestionsSectionRenderer")
                ?.optJSONArray("contents") ?: continue
            for (j in 0 until items.length()) {
                val runs = items.optJSONObject(j)?.optJSONObject("searchSuggestionRenderer")
                    ?.optJSONObject("suggestion")?.optJSONArray("runs") ?: continue
                out += (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
            }
        }
        return out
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

        val url = runCatching { quickAudioUrl(id) }.getOrNull() ?: fullAudioUrl(id)
        val expire = Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
        val expiresAt = (expire?.times(1000) ?: (now + FALLBACK_TTL_MS)) - EXPIRY_MARGIN_MS
        audioUrls[id] = CachedUrl(url, expiresAt)
        return url
    }

    /**
     * The audio link from the one answer that carries it. NewPipe's full lookup ([fullAudioUrl])
     * asks YouTube five times in a row, for the page's details and comments too; this asks twice,
     * which on a slow mobile connection is seconds sooner. Null when the answer isn't what's
     * expected, and the full lookup takes over.
     */
    internal fun quickAudioUrl(id: String): String? {
        val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
        val response = YoutubeStreamHelper.getVisionOsPlayerResponse(
            NewPipe.getPreferredContentCountry(), NewPipe.getPreferredLocalization(), id, cpn,
        )
        val status = response.getObject("playabilityStatus").getString("status")
        if (status != null && !status.equals("ok", ignoreCase = true)) return null
        if (response.getObject("videoDetails").getString("videoId") != id) return null
        val formats = response.getObject("streamingData").getArray("adaptiveFormats")
        val best = (0 until formats.size).map { formats.getObject(it) }
            .filter { it.getString("mimeType", "").startsWith("audio/") && it.has("url") }
            // Dubbed tracks of the same video: only the original voice, like the full lookup.
            .filter { !it.has("audioTrack") || it.getObject("audioTrack").getBoolean("audioIsDefault", false) }
            // The same stream with its loud and quiet parts evened out: the plain one sounds as made.
            .filter { !it.getBoolean("isDrc", false) }
            .maxByOrNull { if (it.getInt("averageBitrate") > 0) it.getInt("averageBitrate") else it.getInt("bitrate") }
            ?: return null
        val url = YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(id, best.getString("url"))
        return "$url&cpn=$cpn"
    }

    /** NewPipe's whole lookup of the video: slower, but it knows every way YouTube answers. */
    private fun fullAudioUrl(id: String): String {
        val info = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id")
        val stream = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .maxByOrNull { if (it.averageBitrate > 0) it.averageBitrate else it.bitrate }
            ?: throw ExtractionException("У трека нет аудиопотока")
        return stream.content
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
