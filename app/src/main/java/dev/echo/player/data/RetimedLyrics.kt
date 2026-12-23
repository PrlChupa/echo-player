package dev.echo.player.data

import org.schabi.newpipe.extractor.search.SearchExtractor
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Words for a song played faster or slower ("sped up", "slowed"). Such uploads are often cut, too:
 * no intro, one verse, a chorus twice. So the words of the original aren't just stretched to the
 * length: the original is found, the two are compared by sound ([SongFit]), and every line goes
 * where it is really sung. What was cut out has no line.
 */
class RetimedLyrics(
    private val search: (String) -> List<Track>,
    /** Words of an ordinary track; throws [IOException] when the servers can't be reached. */
    private val lyrics: (Track) -> Lyrics,
    /** What a track sounds like; null if it couldn't be read. */
    private val print: (Track, () -> Unit) -> SongPrint?,
) {
    /**
     * The words of [track] by its original, or [found] (what its own title gave, without times
     * that are only stretched) when there is nothing to compare with. Blocks for some seconds; throws [IOException] when it couldn't be
     * settled now but may be later. [check] is called along the way and may throw to stop it.
     */
    fun of(track: Track, found: Lyrics, check: () -> Unit = {}): Lyrics {
        var failed: IOException? = null
        var here: SongPrint? = null
        var compared = 0
        var asked = 0
        for (original in originals(track, check)) {
            check()
            if (asked >= MAX_ASKED || compared >= MAX_COMPARED) break
            asked++
            val words = try {
                lyrics(original) as? Lyrics.Synced
            } catch (e: IOException) {
                failed = e
                null
            }
            if (words == null || words.stretched) continue
            if (here == null) here = print(track, check) ?: throw IOException("The track couldn't be read")
            val other = print(original, check)
            if (other == null) {
                failed = IOException("The original couldn't be read")
                continue
            }
            compared++
            val lines = SongFit.of(here, other, check)?.lines(words.lines).orEmpty()
            if (lines.count { it.text.isNotEmpty() } >= 3) return Lyrics.Synced(lines)
        }
        if (failed != null) throw failed
        // Stretched times that the sound didn't bear out, or that couldn't be checked, may light the
        // wrong lines: a cut intro is enough. The words alone are never wrong.
        return if (found is Lyrics.Synced && found.stretched) found.untimed() else found
    }

    /** Uploads that may be the original of [track], the likeliest first; looked up as they're needed. */
    private fun originals(track: Track, check: () -> Unit): Sequence<Track> = sequence {
        val title = LyricsNames.withoutSpeed(track.title).ifBlank { LyricsNames.withoutSpeed(track.artist) }
        val artist = LyricsNames.primary(LyricsNames.cleanArtist(track.artist))
        val known = LyricsNames.words("$title ${track.artist}")
        val otherRecording = OTHER.findAll(track.title.lowercase()).map { it.value }.toSet()
        val seen = HashSet<String>()
        var failed: IOException? = null
        for (query in listOf("$artist $title", title).distinct()) {
            check()
            val tracks = try {
                search(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchExtractor.NothingFoundException) {
                continue // an answer, too
            } catch (e: Exception) {
                failed = e as? IOException ?: IOException(e)
                continue
            }
            for (t in tracks.take(8)) {
                if (t.id == track.id || !seen.add(t.id) || t.durationSec !in 45..600 || LyricsNames.isRetimed(t.title)) continue
                if (OTHER.findAll(t.title.lowercase()).any { it.value !in otherRecording }) continue
                val words = LyricsNames.words(LyricsQuery.of(t).title)
                if (words.isEmpty() || words.count { it in known } < words.size * 0.7) continue
                yield(t)
            }
        }
        // The original may have been in the list that didn't come: not settled, so nothing to remember.
        failed?.let { throw it }
    }

    private companion object {
        const val MAX_ASKED = 4
        const val MAX_COMPARED = 2
        /** Recordings whose words or timing are their own. */
        val OTHER = Regex("""(?<!\p{L})(live|cover|remix|karaoke|instrumental|acoustic|8d|кавер|ремикс|караоке|минус|концерт)(?!\p{L})""")
    }
}
