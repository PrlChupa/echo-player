package dev.echo.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

// The pure part is the same as on the desktop; only where the file lives and who calls [MixStore.ensure] differ.

/** One of the listener's mixes: who it's built around and its tracks. [cover] is the track its tile is drawn from. */
data class Mix(val artists: List<String>, val tracks: List<Track>, val cover: Track?)

/** Artists the listener keeps coming back to, and their tracks, best liked first: one mix's worth of their own music. */
data class MixCluster(val artists: List<String>, val tracks: List<Track>) {
    /** What the mix's discoveries grow from: a few of the best liked tracks, picked anew each time by [random]. */
    fun seeds(random: Random): List<Track> = tracks.take(MixMaker.SEED_POOL).shuffled(random).take(MixMaker.SEEDS)
}

/** The pure part of the mixes: grouping what is listened to, putting a mix together, the saved file. */
internal object MixMaker {
    const val MAX_MIXES = 5
    const val SEEDS = 3
    /** The seeds are drawn from this many of the best liked tracks, so each build discovers something else. */
    const val SEED_POOL = 8
    /** Fewer liked tracks than this and there is nothing to make mixes from yet. */
    const val MIN_TRACKS = 3
    /** An artist leads a mix from this much liking: two plays, or one favorite. */
    const val MIN_ARTIST_SCORE = 2.0
    /** Besides the lead, a mix takes in up to this many less-heard artists. */
    const val MAX_EXTRA_ARTISTS = 3
    const val FAVORITE_WEIGHT = 4.0
    const val SKIP_WEIGHT = 1.5
    const val RECENT_MS = 30L * 24 * 60 * 60 * 1000
    const val OLD_FACTOR = 0.6
    /** The listener's own tracks in a mix: the best liked, then a few others of the cluster. */
    const val OWN_TOP = 6
    const val OWN_MAX = 12
    const val TARGET_SIZE = 30
    const val MAX_SIZE = 40
    const val MIX_DEPTH = 25
    const val MIN_DURATION = 60L
    const val MAX_DURATION = 600L

    private val topic = Regex("\\s*-\\s*topic\\s*$", RegexOption.IGNORE_CASE)
    private val vevo = Regex("vevo\\s*$", RegexOption.IGNORE_CASE)
    private val separators = Regex("\\s*(?:,|;|\\bfeat\\.?(?=\\s)|\\bft\\.|\\bfeaturing\\b)\\s*", RegexOption.IGNORE_CASE)
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")

    /** "Кино, Земфира" → "Кино"; "Кино - Topic" → "Кино"; "KinoVEVO" → "Kino". */
    fun primaryArtist(artist: String): String {
        val first = artist.split(separators).firstOrNull { it.isNotBlank() } ?: artist
        return first.replace(topic, "").replace(vevo, "").trim().ifEmpty { artist.trim() }
    }

    fun artistKey(artist: String): String = primaryArtist(artist).lowercase().replace(nonWord, "")

    /** Tracks the listener mostly skips. They never come back in a mix (unless they're favorites). */
    fun disliked(stats: Collection<PlayStat>): Set<String> =
        stats.filter { it.skips >= 2 && it.skips > it.plays * 2 }.mapTo(HashSet()) { it.track.id }

    private fun trackScore(stat: PlayStat, now: Long): Double {
        val raw = stat.plays - SKIP_WEIGHT * stat.skips
        return raw * if (now - stat.lastPlayed < RECENT_MS) 1.0 else OLD_FACTOR
    }

    /**
     * Groups what the listener likes by artist into up to [MAX_MIXES] clusters. The artists
     * heard most (plays, favorites counting extra, skips counting against) each lead one;
     * those heard less join them in turn, so each mix still has a few names.
     * Empty while there is too little history to make a mix of.
     */
    fun clusters(stats: Collection<PlayStat>, favorites: List<Track>, now: Long): List<MixCluster> {
        val tracks = LinkedHashMap<String, Track>()
        val scores = HashMap<String, Double>()
        for (s in stats) {
            tracks[s.track.id] = s.track
            scores[s.track.id] = trackScore(s, now)
        }
        for (f in favorites) {
            tracks.putIfAbsent(f.id, f)
            scores[f.id] = (scores[f.id] ?: 0.0) + FAVORITE_WEIGHT
        }
        val favoriteIds = favorites.mapTo(HashSet()) { it.id }
        val bad = disliked(stats) - favoriteIds

        class Artist(val key: String) {
            var score = 0.0
            val liked = ArrayList<Pair<Track, Double>>()
        }
        val artists = LinkedHashMap<String, Artist>()
        for ((id, track) in tracks) {
            val key = artistKey(track.artist)
            if (key.isEmpty()) continue
            val score = scores[id] ?: 0.0
            val artist = artists.getOrPut(key) { Artist(key) }
            artist.score += score
            if (score > 0 && id !in bad) artist.liked += track to score
        }
        if (artists.values.sumOf { it.liked.size } < MIN_TRACKS) return emptyList()

        val ranked = artists.values
            .filter { it.liked.isNotEmpty() && it.score > 0 }
            .sortedWith(compareByDescending<Artist> { it.score }.thenBy { it.key })
        val leads = ranked.filter { it.score >= MIN_ARTIST_SCORE }.take(MAX_MIXES)
        if (leads.isEmpty()) return emptyList()

        val groups = leads.map { mutableListOf(it) }
        var turn = 0
        for (artist in ranked) {
            if (artist in leads) continue
            // Round the clusters, skipping full ones; stop when all are full.
            val open = groups.indices.map { (turn + it) % groups.size }.firstOrNull { groups[it].size <= MAX_EXTRA_ARTISTS } ?: break
            groups[open] += artist
            turn = open + 1
        }

        return groups.map { group ->
            val liked = group.flatMap { it.liked }.sortedWith(compareByDescending<Pair<Track, Double>> { it.second }.thenBy { it.first.id })
            MixCluster(
                artists = group.map { a -> primaryArtist(a.liked.maxBy { it.second }.first.artist) },
                tracks = liked.map { it.first }.distinctBy { it.id },
            )
        }
    }

    private val brackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val noise = Regex(
        "\\b(official|video|audio|lyrics?|music video|hd|4k|клип|текст песни|премьера)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** "Перемен (Official Video)" and "Перемен [HD]" are the same song. */
    fun titleKey(track: Track): String =
        track.title.lowercase().replace(brackets, " ").replace(noise, " ").replace(nonWord, " ").trim()

    /**
     * Spreads the listener's [own] tracks evenly through what was [found], starting with the
     * first own one (the familiar track the cover is drawn from). No track comes twice.
     */
    fun interleave(own: List<Track>, found: List<Track>): List<Track> {
        if (own.isEmpty()) return found.distinctBy { it.id }
        val total = own.size + found.size
        val step = total.toDouble() / own.size
        val out = ArrayList<Track>(total)
        var o = 0
        var f = 0
        for (pos in 0 until total) {
            val ownTurn = o < own.size && (pos >= (o * step).toInt() || f >= found.size)
            if (ownTurn) out += own[o++] else out += found[f++]
        }
        return out.distinctBy { it.id }
    }

    /**
     * One mix: the cluster's own tracks and discoveries from the [found] YouTube mixes of its
     * seeds, taken in turns so each seed is heard, without repeats, the disliked ([avoid]) or
     * tracks too short or too long to be songs. Without discoveries it is the listener's own tracks.
     */
    fun assemble(cluster: MixCluster, found: List<List<Track>>, avoid: Set<String>, random: Random): List<Track> {
        // The cluster's own tracks are already free of the disliked ([clusters] drops them).
        val ownAll = cluster.tracks
        val discoveries = found.map { list -> list.take(MIX_DEPTH).shuffled(random) }.filter { it.isNotEmpty() }
        if (discoveries.isEmpty()) return ownAll.take(MAX_SIZE)

        val rest = ownAll.drop(OWN_TOP).shuffled(random).take(OWN_MAX - OWN_TOP)
        val own = ownAll.take(OWN_TOP).let { top -> top.take(1) + (top.drop(1) + rest).shuffled(random) }
        val seenIds = HashSet<String>().apply { cluster.tracks.forEach { add(it.id) } }
        val seenTitles = HashSet<String>().apply { own.forEach { add(titleKey(it)) } }
        val wanted = (TARGET_SIZE - own.size).coerceAtLeast(TARGET_SIZE / 2)
        val picked = ArrayList<Track>()
        val iterators = discoveries.map { it.iterator() }
        while (picked.size < wanted && iterators.any { it.hasNext() }) {
            for (it in iterators) {
                if (picked.size >= wanted) break
                if (!it.hasNext()) continue
                val track = it.next()
                val key = titleKey(track)
                if (track.id in seenIds || track.id in avoid || key in seenTitles) continue
                if (track.durationSec !in MIN_DURATION..MAX_DURATION) continue
                seenIds += track.id
                seenTitles += key
                picked += track
            }
        }
        return interleave(own, picked).take(MAX_SIZE)
    }

    fun toJson(madeAt: Long, seed: Long, mixes: List<Mix>): JSONObject = JSONObject()
        .put("version", 2)
        .put("madeAt", madeAt)
        .put("seed", seed)
        .put("mixes", JSONArray(mixes.map { mix ->
            JSONObject()
                .put("artists", JSONArray(mix.artists))
                .put("cover", mix.cover?.toJson() ?: JSONObject.NULL)
                .put("tracks", JSONArray(mix.tracks.map { it.toJson() }))
        }))

    /** The saved mixes, however old (older daily files, with a "date", too), or null if they can't be read. */
    fun fromJson(json: JSONObject): List<Mix>? = runCatching {
        val mixes = json.getJSONArray("mixes")
        List(mixes.length()) { i ->
            val o = mixes.getJSONObject(i)
            val artists = o.getJSONArray("artists")
            val tracks = o.getJSONArray("tracks")
            Mix(
                artists = List(artists.length()) { artists.getString(it) },
                tracks = List(tracks.length()) { tracks.getJSONObject(it).toTrack() },
                cover = if (o.isNull("cover")) null else o.getJSONObject("cover").toTrack(),
            )
        }
    }.getOrNull()
}

/**
 * The listener's mixes for one library, kept in [file]. Each build is a new generation: other
 * seeds, another order, other discoveries. Mixes are made anew at every start (the saved ones
 * show meanwhile) and again once they are an hour old. Until the discoveries arrive a mix is the
 * listener's own tracks, but only if nothing was there before; if they can't be fetched the mixes
 * already shown stay, and making them is tried again a little later.
 */
class MixStore(
    private val file: File,
    internal val library: Library,
    private val clock: () -> Long = System::currentTimeMillis,
    private val fetch: suspend (seedId: String) -> List<Track> = { YouTube.mix(it) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _mixes = MutableStateFlow<List<Mix>?>(null)
    /** Null until first looked at; empty when there is too little history for a mix. */
    val mixes: StateFlow<List<Mix>?> = _mixes.asStateFlow()

    private val busy = AtomicBoolean(false)
    /** When the mixes shown were made in this run; null until then (the saved ones don't count). */
    @Volatile private var madeAt: Long? = null
    @Volatile private var lastFailure = 0L

    private fun fresh(now: Long): Boolean {
        val made = madeAt ?: return false
        return now - made < FRESH_MS && !_mixes.value.isNullOrEmpty()
    }

    /** Makes sure fresh mixes are there or on the way, off the main thread. Cheap to call often. */
    fun ensure() {
        if (fresh(clock())) return
        if (!busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                refresh()
            } catch (_: Exception) {
                // A broken build must not take the app down; the next check tries again.
            } finally {
                busy.set(false)
            }
        }
    }

    internal suspend fun refresh() {
        val now = clock()
        if (fresh(now)) return
        val stats = library.stats.value.values
        val favorites = library.favorites.value
        val clusters = MixMaker.clusters(stats, favorites, now)
        if (clusters.isEmpty()) {
            _mixes.value = emptyList()
            return
        }
        val avoid = MixMaker.disliked(stats) - favorites.mapTo(HashSet()) { it.id }
        if (_mixes.value.isNullOrEmpty()) {
            val cached = runCatching { MixMaker.fromJson(JSONObject(file.readText())) }.getOrNull()
            // Only if made from this library: each cover is one of the listener's own tracks.
            val known = stats.mapTo(HashSet()) { it.track.id } + favorites.map { it.id }
            _mixes.value = if (!cached.isNullOrEmpty() && cached.all { it.cover?.id in known }) cached
            // Nothing to show yet: the own tracks, at once.
            else clusters.map { c -> Mix(c.artists, MixMaker.assemble(c, emptyList(), avoid, Random(0)), c.tracks.firstOrNull()) }
        }
        // A failed try is not repeated for a few minutes.
        if (lastFailure != 0L && now - lastFailure < RETRY_MS) return

        val generation = Random.nextLong()
        val pick = Random(generation)
        val seeds = clusters.map { it.seeds(pick) }
        val found: List<List<List<Track>?>> = coroutineScope {
            seeds.map { clusterSeeds ->
                async {
                    clusterSeeds.map { seed ->
                        async(Dispatchers.IO) {
                            runCatching { fetch(seed.id) }.getOrNull()?.filter { it.id != seed.id }
                        }
                    }.awaitAll()
                }
            }.awaitAll()
        }
        if (found.none { lists -> lists.any { it != null } }) {
            // What is shown stays.
            lastFailure = clock()
            return
        }
        val mixes = clusters.mapIndexed { i, c ->
            Mix(c.artists, MixMaker.assemble(c, found[i].filterNotNull(), avoid, Random(generation * 31 + i)), c.tracks.firstOrNull())
        }
        _mixes.value = mixes
        lastFailure = 0L
        madeAt = now
        // Not saved: made again at the next start, nothing lost.
        try { save(MixMaker.toJson(now, generation, mixes)) } catch (_: java.io.IOException) {}
    }

    private fun save(json: JSONObject) {
        val dir = requireNotNull(file.absoluteFile.parentFile)
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(json.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    internal companion object {
        const val RETRY_MS = 5L * 60 * 1000
        /** Mixes older than this are made anew. */
        const val FRESH_MS = 60L * 60 * 1000
    }
}
