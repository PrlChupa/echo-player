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
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.extractor.utils.JsonUtils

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
    private const val VISITOR_TTL_MS = 6 * 60 * 60 * 1000L

    /** One audio-only stream YouTube offers for a video; [url] still needs [Formats.finish]. */
    internal data class AudioFormat(val itag: Int, val bitrate: Int, val url: String)

    /** Every audio stream of one video, and how its links are finished. */
    private class Formats(val list: List<AudioFormat>, val expiresAt: Long, val finish: (String) -> String)

    /** The stream picked for playback: its link, and which one it is ([itag]). */
    data class AudioChoice(val url: String, val itag: Int)

    private val formats = ConcurrentHashMap<String, Formats>()
    /** Lookups in progress: a second ask for the same video waits for the first instead of repeating it. */
    private val lookups = ConcurrentHashMap<String, CompletableFuture<Formats>>()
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
    /** Told when [musicUnavailable] gets set, so the app can remember it across launches. */
    var onMusicUnavailable: (() -> Unit)? = null

    /** Tells the search what an earlier launch learned: YouTube Music isn't available here. */
    fun skipMusic() {
        musicUnavailable = true
    }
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
                onMusicUnavailable?.invoke()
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
        runCatching { visitorData() }
    }

    private fun searchWith(query: String, filter: String): SearchPage {
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        val page = extractor.initialPage
        return filled(extractor, page.items.mapNotNull(::toTrack), page.nextPage)
    }

    /**
     * A page with long videos left out can come back nearly empty ("lofi" is mostly hour-long
     * streams): a few more pages are fetched at once so there is something to show.
     */
    private fun filled(extractor: SearchExtractor, first: List<Track>, firstNext: Page?): SearchPage {
        var tracks = first
        var next = firstNext
        var extra = 0
        while (tracks.size < FILL_TRACKS && Page.isValid(next) && extra < FILL_PAGES) {
            val more = try {
                extractor.getPage(next)
            } catch (_: SearchExtractor.NothingFoundException) {
                return SearchPage(tracks, extractor, null)
            } catch (e: Exception) {
                // What was found already is worth showing on a bad connection; scrolling asks again.
                if (tracks.isEmpty()) throw e
                return SearchPage(tracks, extractor, next)
            }
            tracks = tracks + more.items.mapNotNull(::toTrack)
            next = more.nextPage
            extra++
        }
        return SearchPage(tracks, extractor, next)
    }

    /** At least this many results per page, fetching up to [FILL_PAGES] pages more for them. */
    private const val FILL_TRACKS = 8
    private const val FILL_PAGES = 3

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
        return filled(previous.extractor, page.items.mapNotNull(::toTrack), page.nextPage)
    }

    /** Tracks YouTube considers similar to [id] (its "radio" mix), the seed first. */
    fun mix(id: String): List<Track> {
        val info = PlaylistInfo.getInfo(service, "https://www.youtube.com/watch?v=$id&list=RDAMVM$id")
        return info.relatedItems.mapNotNull(::toTrack)
    }

    /** Link of the best audio stream, for callers that don't care about the connection. */
    fun audioUrl(id: String): String = audio(id).url

    /**
     * The audio stream to play: the best one whose bitrate fits in [maxBitrate] (bits a second
     * the connection keeps up with), else the lightest. [keep] wins when YouTube still offers it:
     * the stream already partly saved for this video, since bytes of two streams don't mix.
     */
    fun audio(id: String, maxBitrate: Int = Int.MAX_VALUE, keep: Int? = null): AudioChoice {
        val f = formatsOf(id)
        val pick = choose(f.list, maxBitrate, keep)
        return AudioChoice(f.finish(pick.url), pick.itag)
    }

    /** Looks the video's streams up ahead of time, so pressing play doesn't wait for it. */
    fun prepare(id: String) {
        formatsOf(id)
    }

    /** [keep] = [BEST]: what was saved before streams were picked by speed, the best one. */
    const val BEST = -1

    internal fun choose(list: List<AudioFormat>, maxBitrate: Int, keep: Int?): AudioFormat {
        val byRate = list.sortedBy { it.bitrate }
        if (keep == BEST) return byRate.last()
        if (keep != null) list.firstOrNull { it.itag == keep }?.let { return it }
        return byRate.lastOrNull { it.bitrate <= maxBitrate } ?: byRate.first()
    }

    private fun formatsOf(id: String): Formats {
        formats[id]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it }
        val mine = CompletableFuture<Formats>()
        val running = lookups.putIfAbsent(id, mine)
        if (running != null) {
            return try {
                running.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        try {
            val found = runCatching { quickFormats(id) }.getOrNull() ?: fullFormats(id)
            formats[id] = found
            mine.complete(found)
            return found
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            lookups.remove(id, mine)
        }
    }

    /** When the links in [list] stop working, a little before YouTube's own `expire=`. */
    private fun expiry(list: List<AudioFormat>): Long {
        val expire = list.firstNotNullOfOrNull { Regex("[?&]expire=(\\d+)").find(it.url)?.groupValues?.get(1)?.toLongOrNull() }
        return (expire?.times(1000) ?: (System.currentTimeMillis() + FALLBACK_TTL_MS)) - EXPIRY_MARGIN_MS
    }

    /**
     * YouTube's visitor id, which the player request carries. NewPipe asks for a new one before
     * every request, a whole extra round trip; one is good for hours.
     */
    @Volatile
    private var visitor: Pair<String, Long>? = null

    private fun visitorData(): String {
        visitor?.takeIf { it.second > System.currentTimeMillis() }?.let { return it.first }
        val info = InnertubeClientRequestInfo.ofVisionOsClient()
        val data = YoutubeParsingHelper.getVisitorDataFromInnertube(
            info, NewPipe.getPreferredLocalization(), NewPipe.getPreferredContentCountry(),
            visionOsHeaders(), "https://www.youtube.com/youtubei/v1/", null, false,
        )
        visitor = data to System.currentTimeMillis() + VISITOR_TTL_MS
        return data
    }

    private fun visionOsHeaders(): Map<String, List<String>> = mapOf(
        "User-Agent" to listOf(YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization())),
        "X-Goog-Api-Format-Version" to listOf("2"),
    )

    /**
     * The audio streams from the one answer that carries them: the visionOS player request, as
     * NewPipe makes it, but with the visitor id kept and only the needed parts of the answer
     * asked for ($fields), a few KB instead of tens on a slow connection. A stale visitor id is
     * replaced once. Null when the answer isn't what's expected, and the full lookup takes over.
     */
    private fun quickFormats(id: String): Formats? {
        val cached = visitor != null
        quickFormats(id, visitorData())?.let { return it }
        if (!cached) return null
        visitor = null
        return quickFormats(id, visitorData())
    }

    private fun quickFormats(id: String, visitorData: String): Formats? {
        val localization = NewPipe.getPreferredLocalization()
        val info = InnertubeClientRequestInfo.ofVisionOsClient()
        info.clientInfo.visitorData = visitorData
        val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
        val body = YoutubeParsingHelper.prepareJsonBuilder(localization, NewPipe.getPreferredContentCountry(), info, null)
            .value("videoId", id)
            .value("cpn", cpn)
            .value("contentCheckOk", true)
            .value("racyCheckOk", true)
            .done()
        val url = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false" +
            "&t=${YoutubeParsingHelper.generateTParameter()}&id=$id" +
            "&\$fields=playabilityStatus.status,videoDetails.videoId,streamingData.adaptiveFormats"
        val response = JsonUtils.toJsonObject(YoutubeParsingHelper.getValidJsonResponseBody(
            NewPipe.getDownloader().postWithContentTypeJson(
                url, visionOsHeaders(), JsonWriter.string(body).toByteArray(), localization,
            )
        ))
        val status = response.getObject("playabilityStatus").getString("status")
        if (status != null && !status.equals("ok", ignoreCase = true)) return null
        if (response.getObject("videoDetails").getString("videoId") != id) return null
        val adaptive = response.getObject("streamingData").getArray("adaptiveFormats")
        val list = (0 until adaptive.size).map { adaptive.getObject(it) }
            .filter { it.getString("mimeType", "").startsWith("audio/") && it.has("url") }
            // Dubbed tracks of the same video: only the original voice, like the full lookup.
            .filter { !it.has("audioTrack") || it.getObject("audioTrack").getBoolean("audioIsDefault", false) }
            // The same stream with its loud and quiet parts evened out: the plain one sounds as made.
            .filter { !it.getBoolean("isDrc", false) }
            .map {
                val rate = if (it.getInt("averageBitrate") > 0) it.getInt("averageBitrate") else it.getInt("bitrate")
                AudioFormat(it.getInt("itag"), rate, it.getString("url"))
            }
        if (list.isEmpty()) return null
        return Formats(list, expiry(list)) { link ->
            YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(id, link) + "&cpn=$cpn"
        }
    }

    /** NewPipe's whole lookup of the video: slower, but it knows every way YouTube answers. */
    private fun fullFormats(id: String): Formats {
        val info = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id")
        val list = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .map { AudioFormat(it.itag, if (it.averageBitrate > 0) it.averageBitrate else it.bitrate, it.content) }
        if (list.isEmpty()) throw ExtractionException("У трека нет аудиопотока")
        return Formats(list, expiry(list)) { it }
    }

    fun invalidate(id: String) {
        formats.remove(id)
    }

    /** Longer than this isn't a song: it's left out of search, mixes and the wave. */
    const val MAX_TRACK_SEC = 9 * 60L

    private fun toTrack(item: InfoItem): Track? {
        if (item !is StreamInfoItem) return null
        if (item.duration <= 0) return null // live streams and premieres
        if (item.duration > MAX_TRACK_SEC) return null // films, streams recorded whole, hour-long mixes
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
