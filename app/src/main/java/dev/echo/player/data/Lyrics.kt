package dev.echo.player.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import java.util.Locale
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------------------------
// What a song's words are
// ---------------------------------------------------------------------------------------------

/**
 * One line of timed lyrics: shown from [timeMs] on. An empty [text] is a pause in the singing.
 * [words]: when each of its words ([LyricWords.of]) starts, where the source knows it.
 */
data class LyricLine(val timeMs: Long, val text: String, val words: List<Long>? = null)

/** The words of a line, sung one after another. */
object LyricWords {
    /** Where the words of [text] are: between spaces, or every sign by itself in a script without them. */
    fun of(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        for (i in text.indices) {
            val c = text[i]
            if (c.isWhitespace()) {
                if (start >= 0) out += start until i
                start = -1
            } else if (isSign(c)) {
                if (start >= 0) out += start until i
                start = i
            } else if (start < 0) {
                start = i
            }
        }
        if (start >= 0) out += start until text.length
        return out
    }

    /** Chinese signs and Japanese kana: written without spaces. */
    private fun isSign(c: Char) = c in '\u3041'..'\u30FA' || c in '\u3400'..'\u9FFF'

    /**
     * When each word of [line] starts. Known times are taken as they are. Otherwise they are a guess:
     * the line is sung at an ordinary pace, or faster if the next one ([nextMs]) comes sooner, and a
     * longer word takes longer.
     */
    fun starts(line: LyricLine, nextMs: Long?): List<Long> {
        val text = line.text.ifEmpty { PAUSE }
        val words = of(text)
        line.words?.let { if (it.size == words.size) return it }
        val room = nextMs?.let { (it - line.timeMs).coerceAtLeast(0) }
        val weights = words.map { it.last - it.first + 1 + GAP_WEIGHT }
        val natural = (weights.sum() * LETTER_MS).toLong()
        // The dots of a pause fill the whole of it, however long.
        val length = if (line.text.isEmpty() && room != null) room else minOf(natural, room?.let { it * 9 / 10 } ?: natural)
        var before = 0.0
        val all = weights.sum().coerceAtLeast(1.0)
        return weights.map { w -> (line.timeMs + length * before / all).toLong().also { before += w } }
    }

    /** What is shown in place of a line while nothing is sung. */
    const val PAUSE = "• • •"
    /** A letter at an ordinary pace of singing. */
    private const val LETTER_MS = 82.0
    /** The breath between two words, in letters. */
    private const val GAP_WEIGHT = 1.5
}

/** The words of a track, as far as they are known. */
sealed interface Lyrics {
    /** Timed lines, in order: the current one can be lit. */
    data class Synced(
        val lines: List<LyricLine>,
        /** The times are the original's, stretched to the length of a faster or slower version: a guess. */
        val stretched: Boolean = false,
    ) : Lyrics {
        /** The same words without the times. */
        fun untimed() = Plain(lines.map { it.text })
    }
    /** Words without times: shown as they are, nothing lit. */
    data class Plain(val lines: List<String>) : Lyrics
    data object Instrumental : Lyrics
    data object None : Lyrics
}

/** Where the words of one track are at. */
sealed interface LyricsState {
    data object Loading : LyricsState
    data class Ready(
        val lyrics: Lyrics,
        /** What was found for a faster or slower version, until it's compared with the original. */
        val uncompared: Lyrics? = null,
    ) : LyricsState
    /** The server couldn't be reached; asked again later, not remembered on disk. */
    data class Failed(val at: Long) : LyricsState
}

// ---------------------------------------------------------------------------------------------
// LRC
// ---------------------------------------------------------------------------------------------

object Lrc {
    private val timeTag = Regex("""^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetTag = Regex("""^\s*\[offset:\s*([+-]?\d+)\s*]\s*$""", RegexOption.IGNORE_CASE)
    /** Word-by-word timing of "enhanced" LRC: `<00:12.34>` before each word. */
    private val wordTag = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")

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
                times += millis(m)
                rest = rest.substring(m.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue
            val words = rest.replace(wordTag, "").replace(Regex("\\s+"), " ").trim()
            // The tags stand for one singing of the line: a chorus written once has only its own times.
            val starts = if (times.size == 1) wordTimes(rest, words, offset) else null
            for (t in times) lines += LyricLine((t - offset).coerceAtLeast(0), words, starts)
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

    private fun millis(m: MatchResult): Long {
        val (min, sec, frac) = m.destructured
        val fracMs = when (frac.length) {
            0 -> 0L
            1 -> frac.toLong() * 100
            2 -> frac.toLong() * 10
            else -> frac.toLong()
        }
        return min.toLong() * 60_000 + sec.toLong() * 1000 + fracMs
    }

    /** When each word of [words] starts by the tags in [tagged]; null unless every word has one, in order. */
    private fun wordTimes(tagged: String, words: String, offset: Long): List<Long>? {
        val tags = wordTag.findAll(tagged).toList()
        if (tags.isEmpty() || tagged.substring(0, tags[0].range.first).isNotBlank()) return null
        val out = ArrayList<Long>()
        for ((i, tag) in tags.withIndex()) {
            val sung = tagged.substring(tag.range.last + 1, tags.getOrNull(i + 1)?.range?.first ?: tagged.length)
            // A tag may stand before several words, or before none (the end of the line).
            repeat(LyricWords.of(sung).size) { out += (millis(tag) - offset).coerceAtLeast(0) }
        }
        return out.takeIf { it.size == LyricWords.of(words).size && it.zipWithNext().all { (a, b) -> a <= b } }
    }

    fun write(lines: List<LyricLine>): String = lines.joinToString("\n") { line ->
        val starts = line.words
        val words = LyricWords.of(line.text)
        val text = if (starts == null || starts.size != words.size) line.text else buildString {
            append(line.text)
            for (i in words.indices.reversed()) insert(words[i].first, "<${stamp(starts[i])}>")
        }
        "[${stamp(line.timeMs)}]$text"
    }

    private fun stamp(ms: Long) = "%02d:%02d.%03d".format(Locale.ROOT, ms / 60_000, ms / 1000 % 60, ms % 1000)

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
            val parts = t.split(LyricsNames.dash, limit = 2).map { it.trim() }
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

        private val by = Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)

        /**
         * Everything a YouTube title may mean, the likeliest first. Someone else's upload names the
         * artist in the title, in any order and around a bar: "Cyberpunk: Edgerunners | I Really
         * Want to Stay At Your House by Rosa Walton", "порезы на руках - FORTUNA 812".
         */
        fun readings(title: String, artist: String): List<LyricsQuery> {
            val first = of(title, artist)
            val channel = LyricsNames.cleanArtist(artist)
            val out = mutableListOf(first)
            for (part in title.split("|", "//").map { LyricsNames.cleanTitle(it) }.filter { it.isNotBlank() }.take(3)) {
                val sides = part.split(LyricsNames.dash, limit = 2).map { it.trim() }
                if (sides.size == 2 && sides.all { it.isNotEmpty() }) {
                    out += LyricsQuery(LyricsNames.cleanTitle(sides[1]), LyricsNames.cleanArtist(sides[0]))
                    out += LyricsQuery(LyricsNames.cleanTitle(sides[0]), LyricsNames.cleanArtist(sides[1]))
                }
                by.matchEntire(part)?.let { out += LyricsQuery(it.groupValues[1].trim(), LyricsNames.cleanArtist(it.groupValues[2])) }
                out += LyricsQuery(part, channel)
            }
            return out.distinctBy { LyricsNames.normalize(it.title) to LyricsNames.normalize(it.artist) }.take(6)
        }
    }
}

internal object LyricsNames {
    /** Between the artist and the title, as people type it: "-", "--", "–", "—". */
    val dash = Regex("""\s(?:-{1,3}|–|—)\s""")
    private const val NOISE = "official|video|audio|lyric|lyrics|visuali[sz]er|\\bmv\\b|m/v|\\bhd\\b|\\bhq\\b|\\b4k\\b|" +
        "remaster|sp(?:e|ee)d[ -]?up|slowed|спид[ -]?ап|слоу?ед|ускоренн|замедленн|reverb|nightcore|bass ?boosted|explicit|clean version|color coded|клип|текст|видео|премьера|\\bprod\\b|\\bfeat\\b|\\bft\\b|\\bwith\\b"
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
    /** "… slowed", "… (sped up)" without its brackets, at the end: the same words at another speed. */
    private val retimedTail = Regex("""\s+[-–—]?\s*(super\s+|ultra\s+)?(sp(e|ee)d[ -]?up|slowed(\s*(\+|and|n|&)?\s*reverb)?|nightcore|спид[ -]?ап|слоу?ед)(\s+ver(sion|\.)?)?[^\p{L}\p{N})\]]*$""", RegexOption.IGNORE_CASE)
    private val retimed = Regex("""(?<!\p{L})(sp(e|ee)d[ -]?up|slowed|nightcore|спид[ -]?ап|слоу?ед|ускоренн\p{L}+|замедленн\p{L}+)(?!\p{L})""", RegexOption.IGNORE_CASE)

    /** Whether the title says it is the song played faster or slower. */
    fun isRetimed(title: String): Boolean = retimed.containsMatchIn(title)
    private val speedWords = Regex(
        """(?<!\p{L})(super|ultra)?\s*(sp(e|ee)d[ -]?up|slowed(\s+(down|to perfection))?|nightcore|спид[ -]?ап|слоу?ед|ускоренн\p{L}+|замедленн\p{L}+)(\s*(\+|and|n|&|/|x)?\s*(reverb|reverbed))?(\s+(version|ver|версия)\b\.?)?""",
        RegexOption.IGNORE_CASE,
    )

    private val effects = Regex("""[(\[]\s*[+&/,][^)\]]*[)\]]""")

    /** The title of the song itself, whatever way an upload says that it is faster or slower. */
    fun withoutSpeed(title: String): String {
        val bare = title.replace(speedWords, " ")
        // What is left of "(sped up)" is an empty pair of brackets, of "(slowed + rain)" one that
        // starts with the plus; a song named in brackets stays.
        val whole = bare.replace(effects, " ").replace(Regex("""[(\[【{][^\p{L}\p{N}]*[)\]】}]"""), " ").trim()
        val unwrapped = Regex("""^[(\[【{](.+)[)\]】}]$""").matchEntire(whole)?.groupValues?.get(1) ?: whole
        return if (unwrapped.none { it.isLetterOrDigit() }) "" else cleanTitle(unwrapped).trim { !it.isLetterOrDigit() && it !in ")]!?" }
    }

    private val hashtags = Regex("""\s*#\S+""")
    private val quoted = Regex("""^["«“'](.+)["»”']$""")
    private val spaces = Regex("""\s+""")

    fun cleanTitle(title: String): String {
        var t = title.replace(afterBar, "").replace(noisyBrackets, "").replace(hashtags, "")
        t = t.replace(trailingCredits, "").replace(dashVersion, "").replace(retimedTail, "")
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
        // "Фортуна 812" and "FORTUNA 812": the same name in another alphabet.
        val latin = TrackMatch.normalize(primary(ours)).split(' ').filter { it.isNotEmpty() }.toSet()
        val theirLatin = TrackMatch.normalize(theirs).split(' ').toSet()
        val spelled = if (latin.isNotEmpty() && theirLatin.containsAll(latin)) 0.85 else 0.0
        val reverse = words(primary(theirs)).let { if (it.isNotEmpty() && words(ours).containsAll(it)) 0.9 else 0.0 }
        return maxOf(whole, contained, maxOf(reverse, spelled))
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
    /** [syncedLyrics] were stretched to a track of another speed. */
    val stretched: Boolean = false,
) {
    val hasWords: Boolean get() = !syncedLyrics.isNullOrBlank() || !plainLyrics.isNullOrBlank()

    fun toLyrics(): Lyrics {
        if (!syncedLyrics.isNullOrBlank()) Lrc.parse(syncedLyrics).takeIf { l -> l.any { it.text.isNotEmpty() } }?.let { return Lyrics.Synced(it, stretched) }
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
    fun best(candidates: List<LrcRecord>, query: LyricsQuery, durationSec: Long, retimed: Boolean = false): LrcRecord? {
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
        // Unless the title says it is played faster or slower: then the times stretch with it.
        val timed = if (retimed) stretched(close.record, durationSec) else null
        if (timed != null) return close.record.copy(syncedLyrics = timed, stretched = true)
        val plain = close.record.plainLyrics ?: close.record.syncedLyrics?.let { t -> Lrc.parse(t).joinToString("\n") { it.text } }
        return close.record.copy(syncedLyrics = null, plainLyrics = plain).takeIf { it.hasWords }
    }

    private fun stretched(record: LrcRecord, durationSec: Long): String? {
        val synced = record.syncedLyrics?.takeIf { it.isNotBlank() } ?: return null
        val ratio = if (record.durationSec > 0) durationSec / record.durationSec else return null
        if (ratio !in 0.6..1.7) return null
        return Lrc.write(Lrc.parse(synced).map { l -> l.copy(timeMs = (l.timeMs * ratio).toLong(), words = l.words?.map { (it * ratio).toLong() }) })
    }

    /**
     * When no artist can be told from the upload: the same long title and the same length to
     * within two seconds is the same song.
     */
    fun byLength(candidates: List<LrcRecord>, titles: List<String>, durationSec: Long): LrcRecord? =
        if (durationSec <= 0) null else candidates.filter { c ->
            c.hasWords && kotlin.math.abs(c.durationSec - durationSec) <= 2 && titles.any { t ->
                LyricsNames.words(t).size >= 3 && LyricsNames.normalize(t) == LyricsNames.normalize(ownTitle(c))
            }
        }.maxByOrNull { if (it.syncedLyrics.isNullOrBlank()) 0 else 1 }

    /** "Кино - Кукушка" by Кино is "Кукушка": some entries repeat the artist in the title. */
    private fun ownTitle(c: LrcRecord): String {
        val parts = c.trackName.split(LyricsNames.dash, limit = 2)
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
        val readings = LyricsQuery.readings(track.title, track.artist)
        val retimed = LyricsNames.isRetimed(track.title)
        val searches = LinkedHashSet<String>()
        searches += "${query.artist} ${query.title}".trim()
        searches += "${query.primaryArtist} ${query.title}".trim()
        // The other readings, then the titles alone: the artist may be spelled in another alphabet.
        readings.drop(1).filter { it.artist != query.artist }.forEach { searches += "${it.primaryArtist} ${it.title}" }
        readings.forEach { searches += it.title }
        var untimed: Lyrics? = null
        for (q in searches.distinctBy { LyricsNames.normalize(it) }.take(MAX_SEARCHES)) {
            val found = search(q)
            val match = readings.firstNotNullOfOrNull { LyricsMatch.best(found, it, track.durationSec, retimed) }
                ?: LyricsMatch.byLength(found, readings.map { it.title }, track.durationSec) ?: continue
            val lyrics = match.toLyrics()
            if (lyrics !is Lyrics.Plain) return lyrics
            // Words without times: another search may still know the times.
            if (untimed != null) return untimed
            untimed = lyrics
        }
        return untimed ?: Lyrics.None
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
        const val USER_AGENT = "Echo/1.0 (+https://github.com/TomiRoba/echo-player)"

        /** Searches for one track, at most: each is a request to a free server. */
        private const val MAX_SEARCHES = 6

        fun over(http: OkHttpClient) = LrcLib({ url -> fetchLyrics(http, url, "LRCLIB") })
    }
}

/** Fetches [url], null for 404; a server that is busy or asks to slow down is asked again shortly. */
private fun fetchLyrics(http: OkHttpClient, url: HttpUrl, name: String, referer: String? = null): String? {
    val request = Request.Builder().url(url).header("User-Agent", LrcLib.USER_AGENT)
        .apply { if (referer != null) header("Referer", referer) }.build()
    var attempt = 0
    while (true) {
        val wait = http.newCall(request).execute().use { response ->
            when {
                response.code == 404 -> return null
                response.isSuccessful -> return response.body.string()
                attempt < 2 && (response.code == 429 || response.code >= 500) ->
                    response.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 8)?.times(1000) ?: (1500L * (attempt + 1))
                else -> throw IOException("$name: HTTP ${response.code}")
            }
        }
        attempt++
        Thread.sleep(wait)
    }
}

/**
 * NetEase Cloud Music's open search, asked when LRCLIB has no timed words: it knows many newer
 * artists LRCLIB doesn't. Only the artist and the title are sent.
 */
class NetEase(private val getJson: (HttpUrl) -> String?, private val base: String = "https://music.163.com") {
    fun lyrics(track: Track): Lyrics {
        val readings = LyricsQuery.readings(track.title, track.artist)
        val retimed = LyricsNames.isRetimed(track.title)
        for (reading in readings.filter { it.artist.isNotBlank() }.take(3)) {
            val songs = search("${reading.primaryArtist} ${reading.title}")
            // The search gives no words yet, so any will do for picking the song.
            val match = LyricsMatch.best(songs.map { it.second }, reading, track.durationSec, retimed) ?: continue
            val (id, song) = songs.first { (_, s) -> s.trackName == match.trackName && s.artistName == match.artistName && s.durationSec == match.durationSec }
            val text = words(id) ?: continue
            val record = song.copy(syncedLyrics = text.takeIf { Lrc.parse(it).size > 2 }, plainLyrics = if (Lrc.parse(text).size > 2) null else text)
            return LyricsMatch.best(listOf(record), reading, track.durationSec, retimed)?.toLyrics() ?: continue
        }
        return Lyrics.None
    }

    private fun search(q: String): List<Pair<Long, LrcRecord>> {
        val url = "$base/api/search/get".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1").addQueryParameter("limit", "10").addQueryParameter("s", q).build()
        val root = getJson(url)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyList()
        val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).mapNotNull { i ->
            val o = songs.optJSONObject(i) ?: return@mapNotNull null
            val artists = o.optJSONArray("artists") ?: JSONArray()
            o.optLong("id") to LrcRecord(
                trackName = o.optString("name"),
                artistName = (0 until artists.length()).joinToString(", ") { artists.optJSONObject(it)?.optString("name").orEmpty() },
                durationSec = o.optLong("duration") / 1000.0,
                instrumental = false, plainLyrics = "?", syncedLyrics = null,
            )
        }
    }

    /** The song's LRC text without the credits NetEase puts in the first lines; null when it has none. */
    private fun words(id: Long): String? {
        val url = "$base/api/song/lyric".toHttpUrl().newBuilder().addQueryParameter("id", "$id").addQueryParameter("lv", "1").build()
        val root = getJson(url)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val lrc = root.optJSONObject("lrc")?.takeUnless { it.isNull("lyric") } ?: return null
        val text = lrc.optString("lyric")
        return text.lines().filterNot { credit.containsMatchIn(it) }.joinToString("\n").trim().ifEmpty { null }
    }

    companion object {
        /** "作词 : …", "Produced by：…", and the note that a track is purely instrumental. */
        private val credit = Regex(
            """^(\[[^\]]*])*\s*(纯音乐|(作词|作曲|编曲|制作人|混音|母带|录音|监制|出品|词|曲|lyrics by|composed by|produced by|arranged by|mixed by)[^：:]{0,12}[：:])""",
            RegexOption.IGNORE_CASE,
        )

        fun over(http: OkHttpClient) = NetEase({ url -> fetchLyrics(http, url, "NetEase", referer = "https://music.163.com") })
    }
}

/** Asks [first], and [second] when the first has no timed words. Fails only when nobody could answer. */
internal fun lyricsFrom(first: (Track) -> Lyrics, second: (Track) -> Lyrics): (Track) -> Lyrics = { track ->
    val a = runCatching { first(track) }
    val found = a.getOrNull()
    if (found is Lyrics.Synced || found is Lyrics.Instrumental) found
    else {
        val b = runCatching { second(track) }.getOrNull()
        when {
            b is Lyrics.Synced -> b
            found != null && found != Lyrics.None -> found
            b != null && b != Lyrics.None -> b
            else -> a.getOrThrow()
        }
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
    /** The remembered words of [id], or null if not known (or "none" that has expired, or older than version [since]). */
    fun read(id: String, since: Int = 0): Lyrics? {
        val f = file(id)
        if (!f.isFile) return null
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
        if (o.optInt("v") < since) return null
        val text = o.optString("text")
        return when (o.optString("kind")) {
            "synced" -> Lyrics.Synced(Lrc.parse(text))
            "plain" -> Lyrics.Plain(text.lines())
            "instrumental" -> Lyrics.Instrumental
            "none" -> if (o.optInt("v") >= ASKED_VERSION && clock() - o.optLong("at") < missingTtlMs) Lyrics.None else null
            else -> null
        }
    }

    fun write(id: String, lyrics: Lyrics) {
        val (kind, text) = when (lyrics) {
            is Lyrics.Synced -> "synced" to Lrc.write(lyrics.lines)
            is Lyrics.Plain -> "plain" to lyrics.lines.joinToString("\n")
            Lyrics.Instrumental -> "instrumental" to ""
            Lyrics.None -> "none" to ""
        }
        dir.mkdirs()
        val tmp = File(dir, "${safe(id)}.tmp")
        tmp.writeText(JSONObject().put("v", VERSION).put("at", clock()).put("kind", kind).put("text", text).toString())
        Files.move(tmp.toPath(), file(id).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun file(id: String) = File(dir, "${safe(id)}.json")
    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    companion object {
        const val VERSION = 3
        /** Raised when Echo learns to find more: an older "none" is then asked again. */
        const val ASKED_VERSION = 2
        /** From here on faster and slower versions are compared with their originals. */
        const val FITTED_VERSION = 3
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
 * [retryMs]. Faster and slower versions are found the same way, but their words stay without
 * times until [compare] has listened to them.
 */
class LyricsStore(
    private val cache: LyricsCache,
    private val fetch: (Track) -> Lyrics,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryMs: Long = 60_000,
    /** After a failure, asked again by itself after each of these pauses. */
    private val again: List<Long> = emptyList(),
    /**
     * Words for a faster or slower version by its original (see [RetimedLyrics.of]); null: as
     * found. The last argument is to be called now and then: it throws once the answer isn't needed.
     */
    private val retimed: ((Track, Lyrics, () -> Unit) -> Lyrics)? = null,
    /** Where [retimed] works: a thread of its own keeps it to one comparison at a time. */
    private val comparing: CoroutineDispatcher = Dispatchers.IO,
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
            var state = load(track)
            for (pause in again) {
                if (state !is LyricsState.Failed) break
                delay(pause)
                state = load(track)
            }
            put(track, state)
        }
    }

    /** Whether the words of [track] have to be compared with an original by sound. */
    fun comparable(track: Track): Boolean = retimed != null && LyricsNames.isRetimed(track.title)

    /**
     * Puts the words of a faster or slower version where they are sung. Not a part of [request],
     * which also asks for the track that comes next: this takes seconds of work and may download
     * two recordings, so it's only for the track being listened to. Cancelling stops it soon; what
     * isn't settled (no network, a cancelled one) isn't remembered and is worked out another time.
     */
    suspend fun compare(track: Track) {
        val fit = retimed ?: return
        if (!comparable(track)) return
        request(track)
        val state = states.first { it[track.id] !is LyricsState.Loading }[track.id]
        val found = (state as? LyricsState.Ready)?.uncompared ?: return
        // No words yet, but the original may have them: not "there are none" until that's known.
        put(track, if (found == Lyrics.None) LyricsState.Loading else LyricsState.Ready(found.withoutTimes(), found))
        // Not settled: shown as well as is known. Times made by stretching are only a guess.
        var after = LyricsState.Ready(if (found is Lyrics.Synced && found.stretched) found.untimed() else found, found)
        try {
            val lyrics = withContext(comparing) {
                val scope = this
                fit(track, found) { scope.ensureActive() }.also { remember(track, it) }
            }
            after = LyricsState.Ready(lyrics)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
        } finally {
            put(track, after)
        }
    }

    /** Disk, else the network (remembered on disk, unless it's still to be compared). Blocks. */
    internal fun load(track: Track): LyricsState {
        val compared = comparable(track)
        val since = if (compared) LyricsCache.FITTED_VERSION else 0
        runCatching { cache.read(track.id, since) }.getOrNull()?.let { return LyricsState.Ready(it) }
        val lyrics = try {
            fetch(track)
        } catch (e: IOException) {
            return LyricsState.Failed(clock())
        } catch (e: RuntimeException) {
            return LyricsState.Failed(clock())
        }
        if (compared) return LyricsState.Ready(lyrics.withoutTimes(), uncompared = lyrics)
        remember(track, lyrics)
        return LyricsState.Ready(lyrics)
    }

    private fun Lyrics.withoutTimes(): Lyrics = if (this is Lyrics.Synced) untimed() else this

    private fun put(track: Track, state: LyricsState) = _states.update { it + (track.id to state) }

    /** A full or read-only disk only costs asking again next time. */
    private fun remember(track: Track, lyrics: Lyrics) {
        try {
            cache.write(track.id, lyrics)
        } catch (e: IOException) {
        } catch (e: RuntimeException) {
        }
    }

    /** A long session plays many tracks: only the latest are kept in memory (all stay on disk). */
    private fun trimmed(map: Map<String, LyricsState>): Map<String, LyricsState> =
        if (map.size <= MAX_IN_MEMORY) map else map.entries.drop(map.size - MAX_IN_MEMORY).associate { it.key to it.value }

    companion object {
        private const val MAX_IN_MEMORY = 64

        /** The app's store: LRCLIB, then NetEase; [print] tells what a track sounds like (see [RetimedLyrics]). */
        fun create(
            dir: File,
            http: OkHttpClient,
            search: (String) -> List<Track>,
            /** Throws [IOException] when a track can't be compared now, before anything is asked for it. */
            ready: (Track) -> Unit,
            print: (Track, () -> Unit) -> SongPrint?,
            comparing: CoroutineDispatcher,
        ): LyricsStore {
            val find = finder(http)
            val retimed = RetimedLyrics(search, find, print)
            return LyricsStore(
                LyricsCache(dir), find,
                again = listOf(4_000, 15_000),
                retimed = { track, found, check -> ready(track); retimed.of(track, found, check) },
                comparing = comparing,
            )
        }

        internal fun finder(http: OkHttpClient): (Track) -> Lyrics {
            // Words that take longer than this come too late to sing along.
            val quick = http.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
            return lyricsFrom(LrcLib.over(quick)::lyrics, NetEase.over(quick)::lyrics)
        }
    }
}
