package dev.echo.player.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.search.SearchExtractor
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** An artist as the catalog knows them. Their songs and albums are the catalog's; what plays is found on YouTube. */
data class CatalogArtist(val id: Long, val name: String, val picture: String?, val fans: Int)

data class CatalogAlbum(val id: Long, val title: String, val year: String?, val cover: String?, val single: Boolean)

/** A song the catalog lists, with the cover shown until it is found on YouTube. */
data class CatalogSong(val song: SourceTrack, val cover: String? = null)

/**
 * Deezer's public catalog: who an artist is, their photo, popular songs and albums, without a key
 * or an account. Only the artist's name is sent. YouTube Music's own artist pages come without
 * songs and albums in the countries where it isn't available. Blocks on the network.
 */
class Catalog(private val get: (String) -> String) {
    constructor(client: OkHttpClient) : this({ url ->
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.string()
        }
    })

    // The encoder that takes a Charset instead of its name came only with Android 13.
    fun artist(name: String): CatalogArtist? =
        pickArtist(name, parseArtists(get("$API/search/artist?limit=10&q=${java.net.URLEncoder.encode(name, "UTF-8")}")))

    fun popular(artist: CatalogArtist): List<CatalogSong> = parseTracks(get("$API/artist/${artist.id}/top?limit=10"))

    fun albums(artist: CatalogArtist): List<CatalogAlbum> = parseAlbums(get("$API/artist/${artist.id}/albums?limit=100"))

    fun tracks(album: CatalogAlbum): List<CatalogSong> = parseTracks(get("$API/album/${album.id}/tracks?limit=100"))

    companion object {
        private const val API = "https://api.deezer.com"

        /** The answer's list; Deezer says what went wrong with 200 OK and an "error" in it. */
        private fun data(json: String): List<JSONObject> {
            val root = JSONObject(json)
            root.optJSONObject("error")?.let { throw IOException("Deezer: ${it.optString("message")}") }
            val list = root.optJSONArray("data") ?: JSONArray()
            return (0 until list.length()).mapNotNull(list::optJSONObject)
        }

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).trim().ifEmpty { null }

        internal fun parseArtists(json: String): List<CatalogArtist> = data(json).mapNotNull { o ->
            CatalogArtist(
                id = o.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null,
                name = o.text("name") ?: return@mapNotNull null,
                // Without a photo Deezer links a grey stand-in, whose address has no picture id in it.
                picture = o.text("picture_xl")?.takeIf { "/artist//" !in it },
                fans = o.optInt("nb_fan"),
            )
        }

        internal fun parseTracks(json: String): List<CatalogSong> = data(json).mapNotNull { o ->
            CatalogSong(
                SourceTrack(
                    title = o.text("title") ?: return@mapNotNull null,
                    artists = listOfNotNull(o.optJSONObject("artist")?.text("name")),
                    durationSec = o.optLong("duration"),
                ),
                cover = o.optJSONObject("album")?.text("cover_medium"),
            )
        }.distinctBy { it.song }

        /** Newest first; the same album listed again (another edition of the same name) once. */
        internal fun parseAlbums(json: String): List<CatalogAlbum> = data(json).mapNotNull { o ->
            CatalogAlbum(
                id = o.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null,
                title = o.text("title") ?: return@mapNotNull null,
                year = o.text("release_date")?.take(4)?.takeIf { it != "0000" },
                cover = o.text("cover_big") ?: o.text("cover_xl"),
                single = o.optString("record_type") == "single",
            )
        }.sortedByDescending { it.year.orEmpty() }.distinctBy { it.title.lowercase() to it.single }.distinctBy { it.id }

        /**
         * Who among [found] is [name]: written the same, else the same in another alphabet
         * ("Кино" and "Kino"), the best known of them; null when nobody is close.
         */
        internal fun pickArtist(name: String, found: List<CatalogArtist>): CatalogArtist? {
            val same = found.filter { it.name.equals(name, ignoreCase = true) }
            if (same.isNotEmpty()) return same.maxBy { it.fans }
            val wanted = TrackMatch.normalize(name)
            return found.map { it to TrackMatch.similarity(wanted, TrackMatch.normalize(it.name)) }
                .filter { it.second >= 0.8 }
                .maxWithOrNull(compareBy({ it.second }, { it.first.fans }))?.first
        }
    }
}

/** Why a page has nothing to show. */
enum class PageTrouble {
    /** Asked, and there is nothing. */
    NotFound,
    /** Couldn't ask: worth another try. */
    Offline,
}

/** An artist's page as it fills in. */
data class ArtistPage(
    val name: String,
    val picture: String? = null,
    val popular: List<CatalogSong> = emptyList(),
    val albums: List<CatalogAlbum> = emptyList(),
    /** The list of songs is still on its way. */
    val searching: Boolean = true,
    val trouble: PageTrouble? = null,
    /** Everything was answered; until then opening the page again asks again. */
    val complete: Boolean = false,
)

/** An album's songs as the catalog lists them. */
data class AlbumPage(
    val songs: List<CatalogSong> = emptyList(),
    val searching: Boolean = true,
    val trouble: PageTrouble? = null,
)

/** What the catalog's songs turned out to be on YouTube, kept on disk: an album opened again plays at once. */
class MatchCache(private val file: File?) {
    private val map: MutableMap<String, Track> by lazy {
        val out = LinkedHashMap<String, Track>()
        runCatching {
            val root = JSONObject(file!!.readText())
            for (k in root.keys()) root.getJSONObject(k).let { o ->
                out[k] = Track(o.getString("id"), o.getString("title"), o.getString("artist"), o.getLong("sec"), o.optString("thumb").ifEmpty { null })
            }
        }
        out
    }

    private fun key(t: SourceTrack) = "${t.artists.joinToString(",")}|${t.title}|${t.durationSec}".lowercase()

    @Synchronized operator fun get(t: SourceTrack): Track? = map[key(t)]

    @Synchronized operator fun set(t: SourceTrack, found: Track) {
        map[key(t)] = found
        while (map.size > MAX) map.remove(map.keys.first())
    }

    @Synchronized fun save() {
        val to = file ?: return
        val root = JSONObject()
        map.forEach { (k, t) ->
            root.put(k, JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("sec", t.durationSec).put("thumb", t.thumbnail.orEmpty()))
        }
        runCatching {
            to.parentFile?.mkdirs()
            val tmp = File(to.path + ".tmp")
            tmp.writeText(root.toString())
            java.nio.file.Files.move(tmp.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object { const val MAX = 3000 }
}

/**
 * Artists and albums opened since the app started. A page is the catalog's list; each song is
 * looked for on YouTube only when [look] asks for it (it's on screen, tapped or about to play),
 * since a search costs a phone data and battery. Everything suspends in the caller's scope:
 * leaving the page cancels what it was waiting for.
 */
class Artists(
    /** Outlives the pages: writes down what was found. */
    private val scope: CoroutineScope,
    private val catalog: Catalog,
    /** Blocks on the network. */
    private val search: (String) -> List<Track>,
    private val known: MatchCache = MatchCache(null),
) {
    private val _artistPages = MutableStateFlow<Map<String, ArtistPage>>(emptyMap())
    private val _albumPages = MutableStateFlow<Map<Long, AlbumPage>>(emptyMap())
    private val _matches = MutableStateFlow<Map<SourceTrack, Track?>>(emptyMap())

    /** By [key]. */
    val artistPages: StateFlow<Map<String, ArtistPage>> = _artistPages.asStateFlow()
    /** By the album's id. */
    val albumPages: StateFlow<Map<Long, AlbumPage>> = _albumPages.asStateFlow()
    /** What the songs are on YouTube; null for one that isn't there, no entry for one not looked for yet. */
    val matches: StateFlow<Map<SourceTrack, Track?>> = _matches.asStateFlow()

    private val gate = Semaphore(PARALLEL)
    /** One search per song: whoever asks for it meanwhile waits for that one. */
    private val locks = ConcurrentHashMap<SourceTrack, Mutex>()
    private val saving = AtomicBoolean()

    /** Fills the page of [name], unless it's there. One that failed or was left halfway is asked for again. */
    suspend fun loadArtist(name: String) {
        val key = key(name)
        val old = _artistPages.value[key]
        if (old?.complete == true) return
        fun set(change: ArtistPage.() -> ArtistPage) = _artistPages.update { it + (key to (it[key] ?: ArtistPage(name)).change()) }
        // What is already there stays while the rest is asked for again.
        set { if (trouble == null) this else ArtistPage(name) }

        val failed = AtomicBoolean()
        val artist = ask(failed) { catalog.artist(name) }
        if (artist == null) {
            // The catalog doesn't know them, or doesn't answer: at least their songs, straight from the search.
            val songs = byName(name, failed)
            set { copy(popular = songs.ifEmpty { popular }) }
        } else {
            set { copy(name = artist.name, picture = artist.picture) }
            coroutineScope {
                launch {
                    val albums = ask(failed) { catalog.albums(artist) } ?: return@launch
                    set { copy(albums = albums) }
                }
                launch {
                    val top = ask(failed) { catalog.popular(artist) }.orEmpty().also { recall(it) }
                    val songs = top.ifEmpty { byName(artist.name, failed) }
                    set { copy(popular = songs.ifEmpty { popular }, searching = false) }
                }
            }
        }
        set {
            copy(
                searching = false,
                complete = !failed.get() && (popular.isNotEmpty() || albums.isNotEmpty()),
                trouble = when {
                    popular.isNotEmpty() || albums.isNotEmpty() -> null
                    failed.get() -> PageTrouble.Offline
                    else -> PageTrouble.NotFound
                },
            )
        }
    }

    suspend fun loadAlbum(album: CatalogAlbum) {
        val old = _albumPages.value[album.id]
        if (old != null && !old.searching && old.trouble == null) return
        fun set(page: AlbumPage) = _albumPages.update { it + (album.id to page) }
        set(AlbumPage())
        val failed = AtomicBoolean()
        val songs = ask(failed) { catalog.tracks(album) }.orEmpty()
        recall(songs)
        set(
            AlbumPage(
                songs,
                searching = false,
                trouble = if (songs.isNotEmpty()) null else if (failed.get()) PageTrouble.Offline else PageTrouble.NotFound,
            ),
        )
    }

    /**
     * What [song] is on YouTube, null when it isn't there; throws when the search didn't answer.
     * [urgent] is for a tap: it doesn't queue behind the songs that are merely on screen.
     */
    suspend fun look(song: SourceTrack, urgent: Boolean = false): Track? {
        _matches.value.let { if (song in it) return it[song] }
        return if (urgent) find(song) else gate.withPermit { find(song) }
    }

    private suspend fun find(song: SourceTrack): Track? = locks.getOrPut(song) { Mutex() }.withLock {
        val seen = _matches.value
        if (song in seen) return@withLock seen[song]
        val found = matchTracks(listOf(song), search).first()
        if (found != null) {
            known[song] = found
            saveSoon()
        }
        _matches.update { it + (song to found) }
        found
    }

    /** Songs found before, another day too, are known without asking. */
    private suspend fun recall(songs: List<CatalogSong>) {
        val found = withContext(Dispatchers.IO) { songs.mapNotNull { s -> known[s.song]?.let { s.song to it } } }
        if (found.isNotEmpty()) _matches.update { it + found }
    }

    private suspend fun byName(name: String, failed: AtomicBoolean): List<CatalogSong> {
        val tracks = ask(failed) {
            try {
                search(name)
            } catch (_: SearchExtractor.NothingFoundException) {
                emptyList()
            }
        }.orEmpty()
            .filter { TrackMatch.artistSimilarity(listOf(name), it) >= 0.8 }
            .map { SourceTrack(it.title, listOf(it.artist), it.durationSec) to it }
            .distinctBy { it.first }
            .take(10)
        _matches.update { it + tracks }
        return tracks.map { (song, track) -> CatalogSong(song, track.thumbnail) }
    }

    /** [block]'s answer, or null with [failed] set; leaving the page interrupts it. */
    private suspend fun <T> ask(failed: AtomicBoolean, block: () -> T): T? = try {
        runInterruptible(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // An interrupted request fails like a broken one: that is leaving, not the connection.
        currentCoroutineContext().ensureActive()
        failed.set(true)
        null
    }

    /** Songs are found in bursts: written down once per burst. */
    private fun saveSoon() {
        if (!saving.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            delay(SAVE_AFTER_MS)
            saving.set(false)
            known.save()
        }
    }

    companion object {
        /** Searches at once: quick, but not so many that YouTube takes us for a robot. */
        private const val PARALLEL = 6
        private const val SAVE_AFTER_MS = 1500L

        fun key(name: String) = name.trim().lowercase()
    }
}

/** "AC/DC" is one name; "Баста / Гуф" is two. */
private val slashedName = Regex("""[^\s/,&]+/[^\s/,&]+""")

/** The first of the artists a track names: "Macklemore, Ryan Lewis" opens Macklemore. */
fun artistToOpen(track: Track): String =
    LyricsQuery.of(track).let { if (slashedName.matches(it.artist)) it.artist else it.primaryArtist }
