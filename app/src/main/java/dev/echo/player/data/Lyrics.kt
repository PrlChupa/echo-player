package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer

// ---------------------------------------------------------------------------------------------
// What a song's words are
// ---------------------------------------------------------------------------------------------

/** One line of timed lyrics: shown from [timeMs] on. An empty [text] is a pause in the singing. */
data class LyricLine(val timeMs: Long, val text: String)

/** The words of a track, as far as they are known. */
sealed interface Lyrics {
    /** Timed lines, in order: the current one can be lit. */
    data class Synced(val lines: List<LyricLine>) : Lyrics
    /** Words without times: shown as they are, nothing lit. */
    data class Plain(val lines: List<String>) : Lyrics
    data object Instrumental : Lyrics
    data object None : Lyrics
}

/** Where the words of one track are at. */
sealed interface LyricsState {
    data object Loading : LyricsState
    data class Ready(val lyrics: Lyrics) : LyricsState
    /** The server couldn't be reached; asked again later, not remembered on disk. */
    data class Failed(val at: Long) : LyricsState
}

// ---------------------------------------------------------------------------------------------
// LRC
// ---------------------------------------------------------------------------------------------

object Lrc {
    private val timeTag = Regex("""^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetTag = Regex("""^\s*\[offset:\s*([+-]?\d+)\s*]\s*$""", RegexOption.IGNORE_CASE)
    /** Word-by-word timing of "enhanced" LRC: `<00:12.34>`. Not used, only removed. */
    private val wordTag = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    /**
     * Timed lines of an LRC text, sorted by time. A line may carry several times (a chorus
     * written once); `[offset:+500]` shows every line half a second sooner; tags without a time
     * (`[ar:…]`) are skipped; an empty line is kept as a pause, but never two in a row.
     */
    fun parse(text: String): List<LyricLine> {
        var offset = 0L
        val lines = ArrayList<LyricLine>()
        for (raw in text.lineSequence()) {
            offsetTag.find(raw)?.let { offset = it.groupValues[1].toLong(); continue }
            var rest = raw.trimStart()
            val times = ArrayList<Long>()
            while (true) {
                val m = timeTag.find(rest) ?: break
                val (min, sec, frac) = m.destructured
                val fracMs = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.toLong()
                }
                times += min.toLong() * 60_000 + sec.toLong() * 1000 + fracMs
                rest = rest.substring(m.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue
            val words = rest.replace(wordTag, "").replace(Regex("\\s+"), " ").trim()
            for (t in times) lines += LyricLine((t - offset).coerceAtLeast(0), words)
        }
        lines.sortBy { it.timeMs } // stable: lines of one moment keep their order
        // Pauses: none twice in a row, none at the very end.
        val out = ArrayList<LyricLine>(lines.size)
        for (line in lines) {
            if (line.text.isEmpty() && (out.isEmpty() || out.last().text.isEmpty())) {
                if (out.isEmpty()) out += line
                continue
            }
            out += line
        }
        while (out.isNotEmpty() && out.last().text.isEmpty()) out.removeAt(out.lastIndex)
        return out
    }

    /** The line sung at [positionMs]: the last one that has started, -1 before the first. */
    fun currentLine(lines: List<LyricLine>, positionMs: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }
}

// ---------------------------------------------------------------------------------------------
// Names as LRCLIB knows them
// ---------------------------------------------------------------------------------------------

/** A title and an artist cleaned of what YouTube adds to them, ready to look up. */
data class LyricsQuery(val title: String, val artist: String) {
    /** The first of several artists ("A & B", "A, B", "A x B"), for a looser search. */
    val primaryArtist: String get() = LyricsNames.primary(artist)

    companion object {
        fun of(track: Track): LyricsQuery = of(track.title, track.artist)

        fun of(title: String, artist: String): LyricsQuery {
            var a = LyricsNames.cleanArtist(artist)
            var t = LyricsNames.cleanTitle(title)
            // "Artist - Title" left in the title (a "Topic" channel, or an uploader's own naming).
            val parts = t.split(" - ", " – ", " — ", limit = 2).map { it.trim() }
            if (parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
                val left = LyricsNames.normalize(parts[0])
                val known = LyricsNames.normalize(a)
                if (a.isBlank() || left == known || (known.isNotEmpty() && (known in left || left in known))) {
                    if (a.isBlank()) a = LyricsNames.cleanArtist(parts[0])
                    t = LyricsNames.cleanTitle(parts[1])
                }
            }
            return LyricsQuery(t, a)
        }
    }
}

internal object LyricsNames {
    private const val NOISE = "official|video|audio|lyric|lyrics|visuali[sz]er|\\bmv\\b|m/v|\\bhd\\b|\\bhq\\b|\\b4k\\b|" +
        "remaster|explicit|clean version|color coded|клип|текст|видео|премьера|\\bprod\\b|\\bfeat\\b|\\bft\\b|\\bwith\\b"
    /** A bracketed part that is about the upload, not the song: "(Official Video)", "[Lyrics]". */
    private val noisyBrackets = Regex("""\s*[(\[【{][^)\]】}]*($NOISE)[^)\]】}]*[)\]】}]""", RegexOption.IGNORE_CASE)
    /** Unbracketed "feat. X", "ft. X", "prod. by X" to the end. */
    private val trailingCredits = Regex("""\s+(feat\.?|ft\.?|featuring|prod\.?(\s+by)?)\s+.*$""", RegexOption.IGNORE_CASE)
    /** "Title - Remastered 2011", "Title - Radio Edit", "Title - Live at …" after a dash. */
    private val dashVersion = Regex(
        """\s+[-–—]\s+(\d{4}\s+)?(remaster(ed)?|radio edit|single version|album version|mono|stereo|official).*$""",
        RegexOption.IGNORE_CASE,
    )
    /** Everything after "|" or "//": usually the channel, a hashtag line or a translation. */
    private val afterBar = Regex("""\s*(\||//).*$""")
    private val hashtags = Regex("""\s*#\S+""")
    private val quoted = Regex("""^["«“'](.+)["»”']$""")
    private val spaces = Regex("""\s+""")

    fun cleanTitle(title: String): String {
        var t = title.replace(afterBar, "").replace(noisyBrackets, "").replace(hashtags, "")
        t = t.replace(trailingCredits, "").replace(dashVersion, "")
        t = t.replace(spaces, " ").trim()
        quoted.matchEntire(t)?.let { t = it.groupValues[1].trim() }
        return t.ifEmpty { title.trim() }
    }

    fun cleanArtist(artist: String): String {
        var a = artist.trim().removeSuffix(" - Topic")
        // "TaylorSwiftVEVO" → "Taylor Swift".
        if (a.endsWith("VEVO") && a.length > 4) a = a.removeSuffix("VEVO").replace(Regex("""(?<=\p{Ll})(?=\p{Lu})"""), " ")
        a = a.replace(Regex("""(?i)\s+official(\s+(channel|music))?\s*$"""), "")
        a = a.replace(trailingCredits, "").replace(noisyBrackets, "")
        return a.replace(spaces, " ").trim().ifEmpty { artist.trim() }
    }

    private val artistSplit = Regex("""\s*(,|&|\bx\b|\band\b|\bи\b|\bfeat\.?|\bft\.?|\bvs\.?|/)\s*""", RegexOption.IGNORE_CASE)

    fun primary(artist: String): String = artist.split(artistSplit).firstOrNull { it.isNotBlank() }?.trim() ?: artist

    private val marks = Regex("""\p{Mn}+""")
    private val notWord = Regex("""[^\p{L}\p{N}]+""")
    private val brackets = Regex("""\s*[(\[][^)\]]*[)\]]""")
    private val apostrophes = Regex("""['’`]""")

    /** Lower case, no accents, no brackets, no punctuation: what two spellings of one name share. */
    fun normalize(s: String): String {
        val bare = s.replace(brackets, "").lowercase().replace('ё', 'е').replace(apostrophes, "")
        val plain = Normalizer.normalize(bare, Normalizer.Form.NFD)
            .replace(marks, "")
        return plain.replace(notWord, " ").trim()
    }

    fun words(s: String): Set<String> = normalize(s).split(' ').filter { it.isNotEmpty() }.toSet()

    /** 0..1: how much two names share (Dice coefficient over words), 1 when they're the same. */
    fun similarity(a: String, b: String): Double {
        val x = normalize(a)
        val y = normalize(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        val wx = words(a)
        val wy = words(b)
        return 2.0 * wx.intersect(wy).size / (wx.size + wy.size)
    }

    /** 0..1: whether one artist credit names the other ("Daft Punk" in "Daft Punk & Pharrell"). */
    fun artistSimilarity(ours: String, theirs: String): Double {
        val whole = similarity(ours, theirs)
        val mine = words(primary(ours))
        val other = words(theirs)
        val contained = if (mine.isNotEmpty() && other.containsAll(mine)) 0.9 else 0.0
        val reverse = words(primary(theirs)).let { if (it.isNotEmpty() && words(ours).containsAll(it)) 0.9 else 0.0 }
        return maxOf(whole, contained, reverse)
    }
}

// ---------------------------------------------------------------------------------------------
// LRCLIB
// ---------------------------------------------------------------------------------------------

/** One LRCLIB entry, as much of it as Echo uses. */
data class LrcRecord(
    val trackName: String,
    val artistName: String,
    val durationSec: Double,
    val instrumental: Boolean,
    val plainLyrics: String?,
    val syncedLyrics: String?,
) {
    val hasWords: Boolean get() = !syncedLyrics.isNullOrBlank() || !plainLyrics.isNullOrBlank()

    fun toLyrics(): Lyrics {
        if (!syncedLyrics.isNullOrBlank()) Lrc.parse(syncedLyrics).takeIf { l -> l.any { it.text.isNotEmpty() } }?.let { return Lyrics.Synced(it) }
        if (!plainLyrics.isNullOrBlank()) return Lyrics.Plain(plainLyrics.trim().lines().map { it.trim() })
        return if (instrumental) Lyrics.Instrumental else Lyrics.None
    }

    companion object {
        fun of(o: JSONObject) = LrcRecord(
            trackName = o.optString("trackName", o.optString("name")),
            artistName = o.optString("artistName"),
            durationSec = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it },
            instrumental = o.optBoolean("instrumental", false),
            plainLyrics = o.optString("plainLyrics").takeUnless { o.isNull("plainLyrics") || it.isEmpty() },
            syncedLyrics = o.optString("syncedLyrics").takeUnless { o.isNull("syncedLyrics") || it.isEmpty() },
        )
    }
}

object LyricsMatch {
    /** How far LRCLIB's length may be from the track's for its times to fit. */
    const val DURATION_SLACK_SEC = 3.0

    /**
     * The search result that is this track: the same title, the same artist and, if the length is
     * known, within [DURATION_SLACK_SEC] of it. Timed words are preferred. If only a recording of
     * a different length matches (a music video's long intro), its words are taken without times,
     * which would be wrong.
     */
    fun best(candidates: List<LrcRecord>, query: LyricsQuery, durationSec: Long): LrcRecord? {
        data class Scored(val record: LrcRecord, val score: Double, val fits: Boolean)
        val scored = candidates.mapNotNull { c ->
            if (!c.hasWords && !c.instrumental) return@mapNotNull null
            val name = ownTitle(c)
            val titleSim = LyricsNames.similarity(query.title, name)
            if (titleSim < 0.6) return@mapNotNull null
            val artistSim = if (query.artist.isBlank()) 0.5 else LyricsNames.artistSimilarity(query.artist, c.artistName)
            if (query.artist.isNotBlank() && artistSim < 0.5) return@mapNotNull null
            val drift = if (durationSec > 0 && c.durationSec > 0) kotlin.math.abs(c.durationSec - durationSec) else 0.0
            val fits = drift <= DURATION_SLACK_SEC
            val score = 2 * titleSim + artistSim +
                (if (!c.syncedLyrics.isNullOrBlank()) 0.5 else if (!c.plainLyrics.isNullOrBlank()) 0.2 else 0.0) -
                drift.coerceAtMost(30.0) / 10
            Scored(c, score, fits)
        }
        scored.filter { it.fits }.maxByOrNull { it.score }?.let { return it.record }
        // A different recording of the very same song: its words, but not its times.
        val close = scored.filter { LyricsNames.similarity(query.title, ownTitle(it.record)) >= 0.99 }.maxByOrNull { it.score }
            ?: return null
        return close.record.copy(syncedLyrics = null).takeIf { it.hasWords }
    }

    /** "Кино - Кукушка" by Кино is "Кукушка": some entries repeat the artist in the title. */
    private fun ownTitle(c: LrcRecord): String {
        val parts = c.trackName.split(" - ", " – ", " — ", limit = 2)
        return if (parts.size == 2 && LyricsNames.normalize(parts[0]) == LyricsNames.normalize(c.artistName)) parts[1] else c.trackName
    }
}

/**
 * The words of a track from LRCLIB (lrclib.net: free, open, no key). [getJson] fetches a URL and
 * gives its body, null for "404 not found", and throws [IOException] when the server can't be reached.
 */
class LrcLib(
    private val getJson: (HttpUrl) -> String?,
    private val base: String = "https://lrclib.net",
) {
    /** The words of [track], [Lyrics.None] if LRCLIB has none. Blocks; throws [IOException]. */
    fun lyrics(track: Track): Lyrics {
        val query = LyricsQuery.of(track)
        if (query.title.isBlank()) return Lyrics.None
        exact(query, track.durationSec)?.let { if (it.hasWords || it.instrumental) return it.toLyrics() }
        val searches = linkedSetOf("${query.artist} ${query.title}".trim(), "${query.primaryArtist} ${query.title}".trim(), query.title)
        for (q in searches) {
            val found = search(q)
            LyricsMatch.best(found, query, track.durationSec)?.let { return it.toLyrics() }
        }
        return Lyrics.None
    }

    private fun exact(query: LyricsQuery, durationSec: Long): LrcRecord? {
        if (query.artist.isBlank()) return null
        val url = "$base/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", query.title)
            .addQueryParameter("artist_name", query.artist)
            .apply { if (durationSec > 0) addQueryParameter("duration", durationSec.toString()) }
            .build()
        val body = getJson(url) ?: return null
        return runCatching { LrcRecord.of(JSONObject(body)) }.getOrNull()
    }

    private fun search(q: String): List<LrcRecord> {
        val url = "$base/api/search".toHttpUrl().newBuilder().addQueryParameter("q", q).build()
        val body = getJson(url) ?: return emptyList()
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(LrcRecord::of) }
    }

    companion object {
        /** LRCLIB asks clients to name themselves; no browser disguise here, unlike YouTube. */
        const val USER_AGENT = "Echo/1.0 (+https://github.com/PrlChupa/echo-player)"

        fun over(http: OkHttpClient) = LrcLib({ url ->
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            http.newCall(request).execute().use { response ->
                when {
                    response.code == 404 -> null
                    !response.isSuccessful -> throw IOException("LRCLIB: HTTP ${response.code}")
                    else -> response.body.string()
                }
            }
        })
    }
}

// ---------------------------------------------------------------------------------------------
// On disk
// ---------------------------------------------------------------------------------------------

/**
 * Words already looked up, one small JSON file per track in [dir]. Found words are kept for
 * good; "LRCLIB has none" only for [missingTtlMs], so a song that gets its words later shows them.
 */
class LyricsCache(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val missingTtlMs: Long = MISSING_TTL_MS,
) {
    /** The remembered words of [id], or null if not known (or "none" that has expired). */
    fun read(id: String): Lyrics? {
        val f = file(id)
        if (!f.isFile) return null
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
        val text = o.optString("text")
        return when (o.optString("kind")) {
            "synced" -> Lyrics.Synced(Lrc.parse(text))
            "plain" -> Lyrics.Plain(text.lines())
            "instrumental" -> Lyrics.Instrumental
            "none" -> if (clock() - o.optLong("at") < missingTtlMs) Lyrics.None else null
            else -> null
        }
    }

    fun write(id: String, lyrics: Lyrics) {
        val (kind, text) = when (lyrics) {
            is Lyrics.Synced -> "synced" to lyrics.lines.joinToString("\n") { "[${stamp(it.timeMs)}]${it.text}" }
            is Lyrics.Plain -> "plain" to lyrics.lines.joinToString("\n")
            Lyrics.Instrumental -> "instrumental" to ""
            Lyrics.None -> "none" to ""
        }
        dir.mkdirs()
        val tmp = File(dir, "${safe(id)}.tmp")
        tmp.writeText(JSONObject().put("v", 1).put("at", clock()).put("kind", kind).put("text", text).toString())
        Files.move(tmp.toPath(), file(id).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun file(id: String) = File(dir, "${safe(id)}.json")
    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    private fun stamp(ms: Long) = "%02d:%02d.%03d".format(ms / 60_000, ms / 1000 % 60, ms % 1000)

    companion object {
        /** "No words" is asked again after three days. */
        const val MISSING_TTL_MS = 3L * 24 * 60 * 60 * 1000
    }
}

// ---------------------------------------------------------------------------------------------
// In memory, for the screens
// ---------------------------------------------------------------------------------------------

/**
 * The words of the tracks played this session, by track id. [request] looks a track up in the
 * background (disk first, then [fetch]); screens read [states]. A failed lookup is retried after
 * [retryMs].
 */
class LyricsStore(
    private val cache: LyricsCache,
    private val fetch: (Track) -> Lyrics,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryMs: Long = 60_000,
) {
    private val _states = MutableStateFlow<Map<String, LyricsState>>(emptyMap())
    val states: StateFlow<Map<String, LyricsState>> = _states.asStateFlow()

    fun request(track: Track) {
        var start = false
        _states.update { map ->
            val now = map[track.id]
            start = now == null || (now is LyricsState.Failed && clock() - now.at >= retryMs)
            if (start) trimmed(map + (track.id to LyricsState.Loading)) else map
        }
        if (!start) return
        scope.launch {
            val state = load(track)
            _states.update { it + (track.id to state) }
        }
    }

    /** Disk, else the network (remembered on disk). Blocks. */
    internal fun load(track: Track): LyricsState {
        runCatching { cache.read(track.id) }.getOrNull()?.let { return LyricsState.Ready(it) }
        val lyrics = try {
            fetch(track)
        } catch (e: IOException) {
            return LyricsState.Failed(clock())
        } catch (e: RuntimeException) {
            return LyricsState.Failed(clock())
        }
        // A full or read-only disk only costs asking again next time.
        try {
            cache.write(track.id, lyrics)
        } catch (e: IOException) {
        } catch (e: RuntimeException) {
        }
        return LyricsState.Ready(lyrics)
    }

    /** A long session plays many tracks: only the latest are kept in memory (all stay on disk). */
    private fun trimmed(map: Map<String, LyricsState>): Map<String, LyricsState> =
        if (map.size <= MAX_IN_MEMORY) map else map.entries.drop(map.size - MAX_IN_MEMORY).associate { it.key to it.value }

    private companion object {
        const val MAX_IN_MEMORY = 64
    }
}
