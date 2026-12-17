package dev.echo.player.data

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A track as another service lists it: what we look for on YouTube Music. */
data class SourceTrack(val title: String, val artists: List<String>, val durationSec: Long) {
    /** "Artist, Other — Title", for the list of what was not found. */
    val label: String get() = if (artists.isEmpty()) title else "${artists.joinToString(", ")} — $title"
}

/**
 * Picks, among YouTube Music's answers, the one that is the same recording as a track from
 * another service: alike in title, sung by the same artist and about as long. Another take
 * (karaoke, a cover, "slowed") is never taken for the original. No network here: pure scoring.
 */
object TrackMatch {
    /** How many of the search results are worth weighing: past these it is rarely the song. */
    const val CANDIDATES = 8

    /** What to type into the search: the first artist and the title, without "(feat. …)" and "- Remastered". */
    fun query(source: SourceTrack): String {
        val title = source.title
            .replace(brackets) { m -> if (variantsOf(m.value).isEmpty()) " " else " ${m.value.trim().trim('(', ')', '[', ']')} " }
            .let { t ->
                val dash = dashSuffix.find(t)
                if (dash != null && dashNoise.containsMatchIn(dash.value) && variantsOf(dash.value).isEmpty()) t.substring(0, dash.range.first) else t
            }
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifEmpty { source.title }
        return listOfNotNull(source.artists.firstOrNull(), title).joinToString(" ").trim()
    }

    /** The best of [candidates] for [source], or null when none of them is it. */
    fun best(source: SourceTrack, candidates: List<Track>): Track? =
        candidates.take(CANDIDATES)
            .mapIndexedNotNull { i, track -> score(source, track)?.let { track to it - i * 0.01 } }
            .maxByOrNull { it.second }
            ?.first

    /** How sure we are that [candidate] is [source], from 0 to 1; null when it plainly is not. */
    fun score(source: SourceTrack, candidate: Track): Double? {
        val titleSim = titleSimilarity(source.title, candidate.title)
        if (titleSim < 0.55) return null

        val diff = if (source.durationSec > 0 && candidate.durationSec > 0) abs(source.durationSec - candidate.durationSec) else null
        if (diff != null && diff > max(30L, source.durationSec * 15 / 100)) return null

        val artistSim = artistSimilarity(source.artists, candidate)
        // A name spelled in another alphabet or a channel called something else: the title and the length vouch for it.
        if (artistSim < 0.4 && !(titleSim >= 0.85 && diff != null && diff <= 3)) return null

        val sourceVariants = variantsOf(source.title)
        val candidateVariants = variantsOf(candidate.title)
        if ((candidateVariants - sourceVariants).any { it in otherRecording }) return null
        val variantFactor = if (sourceVariants == candidateVariants) 1.0 else 0.75

        val durationScore = when (diff) {
            null -> 0.5
            else -> 1.0 - ((diff - 2).coerceIn(0L, 28L) / 28.0)
        }
        val total = (0.5 * titleSim + 0.3 * artistSim + 0.2 * durationScore) * variantFactor
        return total.takeIf { it >= 0.6 }
    }

    internal fun titleSimilarity(a: String, b: String): Double {
        val full = similarity(normalize(stripFeat(a)), normalize(stripFeat(b)))
        val core = similarity(normalize(core(a)), normalize(core(b)))
        return max(full, core)
    }

    internal fun artistSimilarity(artists: List<String>, candidate: Track): Double {
        if (artists.isEmpty()) return 0.5
        val whole = normalize(candidate.artist)
        val compact = whole.replace(" ", "")
        val parts = candidate.artist.split(artistSeparators).map(::normalize).filter { it.isNotEmpty() }
        // A featured artist is often in YouTube's title rather than its artist line.
        val inTitle = normalize(candidate.title)
        fun one(name: String): Double {
            val n = normalize(name)
            if (n.isEmpty()) return 0.0
            val c = n.replace(" ", "")
            if (c.length >= 3 && compact.contains(c)) return 1.0
            if (Regex("(^| )${Regex.escape(n)}( |$)").containsMatchIn(inTitle)) return 0.9
            return (parts + whole).maxOf { similarity(n, it) }
        }
        val first = one(artists.first())
        val others = artists.drop(1).maxOfOrNull(::one) ?: 0.0
        return max(first, others * 0.8)
    }

    /** Lowercase Latin letters and digits in single-spaced words: Cyrillic is spelled out, accents dropped. */
    internal fun normalize(text: String): String {
        val lower = Normalizer.normalize(text.lowercase().replace('ё', 'е').replace('й', 'и'), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        val out = StringBuilder(lower.length)
        for (ch in lower) {
            val latin = translit[ch]
            when {
                latin != null -> out.append(latin)
                ch == '&' -> out.append(" and ")
                ch.isLetterOrDigit() -> out.append(ch)
                ch == '\'' || ch == '’' -> Unit // "don't" = "dont"
                else -> out.append(' ')
            }
        }
        return out.toString().split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** 1 for the same words, 0 for nothing in common: the better of letter edits and shared words. */
    internal fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val edits = 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
        val wa = a.split(' ').toSet()
        val wb = b.split(' ').toSet()
        val words = 2.0 * wa.intersect(wb).size / (wa.size + wb.size)
        return max(edits, words)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private val brackets = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val dashSuffix = Regex("\\s+[-–—]\\s+.*$")
    /** What follows " - " in a title that is about the release, not the song: "- 2004 Remaster", "- Radio Edit". */
    private val dashNoise = Regex("remaster|version|edit|mono|stereo|bonus|single|deluxe|anniversary|from |recorded|mix", RegexOption.IGNORE_CASE)
    private val feat = Regex("\\s*[(\\[]?\\b(feat|ft|featuring|при уч)\\.?\\s[^)\\]]*[)\\]]?", RegexOption.IGNORE_CASE)
    private val artistSeparators = Regex("\\s*(,|&|\\bx\\b|\\bfeat\\.?|\\bft\\.?|\\band\\b|\\bи\\b)\\s*", RegexOption.IGNORE_CASE)

    private fun stripFeat(title: String) = title.replace(feat, " ")

    /** The title without anything in brackets or after " - ": "Dreams - 2004 Remaster" → "Dreams". */
    private fun core(title: String): String {
        val noBrackets = title.replace(brackets, " ")
        val dash = dashSuffix.find(noBrackets)
        return (if (dash != null) noBrackets.substring(0, dash.range.first) else noBrackets).trim().ifEmpty { title }
    }

    /** Words that make a recording another one: a remix is not the song, karaoke even less so. */
    private val variantWords = mapOf(
        "live" to "live", "concert" to "live", "concerte" to "live", "zhivoe" to "live",
        "acoustic" to "acoustic", "akustika" to "acoustic", "unplugged" to "acoustic",
        "remix" to "remix", "remiks" to "remix", "rmx" to "remix",
        "cover" to "cover", "kaver" to "cover",
        "karaoke" to "karaoke", "minus" to "karaoke", "backing" to "karaoke",
        "instrumental" to "instrumental",
        "slowed" to "slowed", "reverb" to "slowed", "sped" to "sped", "speed" to "sped", "nightcore" to "sped",
        "8d" to "8d",
    )

    /** Kinds that are never the original, whatever the score. */
    private val otherRecording = setOf("cover", "karaoke", "instrumental", "slowed", "sped", "8d")

    internal fun variantsOf(title: String): Set<String> =
        normalize(title).split(' ').mapNotNull { variantWords[it] }.toSet()

    private val translit: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
        'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh",
        'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        'і' to "i", 'ї' to "i", 'є' to "e", 'ґ' to "g", 'ў' to "u",
    )
}
