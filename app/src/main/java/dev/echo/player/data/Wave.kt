package dev.echo.player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * "My wave": an endless queue built from YouTube's similar-track mixes, seeded by
 * favorites, tracks heard to the end, and what goes down well during this session.
 * Tracks skipped early stop being suggested.
 *
 * Started [from] one track, it's that track's wave instead: seeded by its mix, then by what
 * from there was heard to the end, so it drifts but stays close. Your history stays out of it.
 */
class Wave(
    private val library: Library,
    private val random: Random = Random.Default,
    /** YouTube's mix of tracks like the given one; replaceable in tests. */
    private val mix: (String) -> List<Track> = YouTube::mix,
) {

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _from = MutableStateFlow<Track?>(null)
    /** The track this wave was started from; null for "My wave". */
    val from: StateFlow<Track?> = _from.asStateFlow()

    private val lock = Any()
    private val gate = OneAtATime()
    /** Bumped by every [start], so a batch fetched for an earlier wave isn't added to a new one. */
    private val generation = AtomicInteger()

    /** The next stretch is being fetched right now (by playback running low or by the queue being scrolled). */
    val growing: StateFlow<Boolean> get() = gate.running
    private val served = HashSet<String>()
    private val servedTitles = HashSet<String>()
    private val sessionLiked = ArrayDeque<Track>()
    private val sessionSkipped = HashSet<String>()
    /** A track's wave only: what it served, and what of that was let play rather than skipped. */
    private val servedTracks = ArrayList<Track>()
    private val heard = ArrayDeque<Track>()

    fun hasSeeds(): Boolean =
        library.favorites.value.isNotEmpty() || library.stats.value.values.any { it.plays > it.skips }

    /**
     * Starts "My wave", or with [from] the wave of that one track (which plays first, so it counts
     * as served). Returns this wave's number, for [isCurrent].
     */
    fun start(from: Track? = null): Int {
        val number = generation.incrementAndGet()
        synchronized(lock) {
            served.clear()
            servedTitles.clear()
            sessionLiked.clear()
            sessionSkipped.clear()
            servedTracks.clear()
            heard.clear()
            if (from != null) {
                served += from.id
                servedTitles += titleKey(from)
            }
        }
        _from.value = from
        _active.value = true
        return number
    }

    /** Whether the wave [start] numbered so is still the one playing: not stopped, not replaced by another. */
    fun isCurrent(number: Int): Boolean = _active.value && generation.get() == number

    fun stop() {
        _active.value = false
        _from.value = null
    }

    fun onListened(track: Track, completed: Boolean, skipped: Boolean) {
        synchronized(lock) {
            if (completed) {
                sessionLiked.addLast(track)
                while (sessionLiked.size > 5) sessionLiked.removeFirst()
            }
            if (skipped) {
                sessionSkipped += track.id
            } else if (_from.value != null) {
                heard.removeAll { it.id == track.id }
                heard.addLast(track)
                while (heard.size > 10) heard.removeFirst()
            }
        }
    }

    /**
     * The next stretch for a wave that is already playing. Both the player (running low) and the
     * queue list (scrolled to its end) ask through here, so only one fetch runs at a time and the
     * two never append the same stretch twice. Null when there is nothing to add: another fetch is
     * underway, the fetch failed or found nothing, or the wave was stopped or restarted meanwhile.
     */
    suspend fun grow(): List<Track>? {
        val started = generation.get()
        val batch = gate.run { runCatching { nextBatch() }.getOrDefault(emptyList()) } ?: return null
        if (batch.isEmpty() || !_active.value || generation.get() != started) return null
        return batch
    }

    /** Builds the next stretch of the wave. Network-bound: several mixes are fetched in parallel. */
    suspend fun nextBatch(size: Int = 20): List<Track> {
        val started = generation.get()
        val from = _from.value
        val seeds = if (from != null) pickSeedsNear(from, SEEDS_PER_BATCH) else pickSeeds(SEEDS_PER_BATCH)
        if (seeds.isEmpty()) return emptyList()

        val mixes = coroutineScope {
            seeds.map { seed ->
                async(Dispatchers.IO) {
                    runCatching { mix(seed.id) }.getOrDefault(emptyList())
                        .filter { it.id != seed.id }
                        // A track's own mix is the heart of its wave: all of it, not just the top.
                        .take(if (seed.id == from?.id) Int.MAX_VALUE else MIX_DEPTH)
                        .shuffled(random)
                }
            }.awaitAll()
        }

        val disliked = dislikedIds()
        val batch = mutableListOf<Track>()
        synchronized(lock) {
            if (generation.get() != started) return emptyList()
            val iterators = mixes.map { it.iterator() }
            while (batch.size < size && iterators.any { it.hasNext() }) {
                for (it in iterators) {
                    if (batch.size >= size) break
                    if (!it.hasNext()) continue
                    val track = it.next()
                    val key = titleKey(track)
                    if (track.id in served || track.id in disliked || key in servedTitles) continue
                    if (track.durationSec !in MIN_DURATION..MAX_DURATION) continue
                    served += track.id
                    servedTitles += key
                    batch += track
                    if (from != null) servedTracks += track
                }
            }

            // Like a radio, now and then bring back something already loved. Not in a track's wave: it'd wander off.
            val favorites = if (from != null) emptyList() else library.favorites.value.filter { it.id !in served && it.id !in disliked }
            repeat(minOf(FAVORITES_PER_BATCH, favorites.size, batch.size / 6)) {
                val favorite = favorites.random(random)
                if (favorite.id !in served) {
                    served += favorite.id
                    servedTitles += titleKey(favorite)
                    batch.add(random.nextInt(1, batch.size + 1), favorite)
                }
            }
        }
        return batch
    }

    /**
     * Seeds of a track's wave: always the track itself, so it stays close, then what from its
     * wave was heard to the end (most of all) or at least not skipped.
     */
    private fun pickSeedsNear(from: Track, count: Int): List<Track> {
        val disliked = dislikedIds()
        val pool = synchronized(lock) {
            val weights = LinkedHashMap<String, Pair<Track, Double>>()
            sessionLiked.forEach { weights[it.id] = it to 6.0 }
            heard.forEach { if (it.id !in weights) weights[it.id] = it to 3.0 }
            // Nothing let play yet (say, the queue was scrolled ahead): what it served will do.
            if (weights.keys.all { it == from.id }) servedTracks.forEach { weights[it.id] = it to 1.0 }
            weights.values.filter { it.first.id != from.id && it.first.id !in disliked }
        }
        return listOf(from) + draw(pool, count - 1)
    }

    private fun pickSeeds(count: Int): List<Track> {
        val weights = LinkedHashMap<String, Pair<Track, Double>>()
        fun add(track: Track, weight: Double) {
            val old = weights[track.id]
            weights[track.id] = track to (old?.second ?: 0.0) + weight
        }
        val now = System.currentTimeMillis()
        library.favorites.value.forEach { add(it, 3.0) }
        library.stats.value.values.filter { it.plays > it.skips }.forEach {
            val recent = now - it.lastPlayed < RECENT_MS
            add(it.track, (1.0 + it.plays - it.skips).coerceAtMost(6.0) * if (recent) 1.0 else 0.5)
        }
        synchronized(lock) { sessionLiked.forEach { add(it, 6.0) } }

        val disliked = dislikedIds()
        return draw(weights.values.filter { it.first.id !in disliked }, count)
    }

    /** [count] of [weighted] at random, the heavier the likelier, none twice. */
    private fun draw(weighted: List<Pair<Track, Double>>, count: Int): List<Track> {
        val pool = weighted.toMutableList()
        val seeds = mutableListOf<Track>()
        while (seeds.size < count && pool.isNotEmpty()) {
            var roll = random.nextDouble() * pool.sumOf { it.second }
            val index = pool.indexOfFirst { roll -= it.second; roll <= 0 }.takeIf { it >= 0 } ?: pool.lastIndex
            seeds += pool.removeAt(index).first
        }
        return seeds
    }

    private fun dislikedIds(): Set<String> {
        val fromStats = library.stats.value.values
            .filter { it.skips >= 2 && it.skips > it.plays * 2 }
            .map { it.track.id }
        return synchronized(lock) { sessionSkipped + fromStats }
    }

    private companion object {
        const val SEEDS_PER_BATCH = 4
        const val MIX_DEPTH = 20
        const val FAVORITES_PER_BATCH = 2
        const val MIN_DURATION = 60L
        const val MAX_DURATION = 600L
        const val RECENT_MS = 14L * 24 * 60 * 60 * 1000

        private val brackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
        private val noise = Regex(
            "\\b(official|video|audio|lyrics?|music video|hd|4k|клип|текст песни|премьера)\\b",
            RegexOption.IGNORE_CASE,
        )

        /** "Перемен (Official Video)" and "Перемен [HD]" are the same song. */
        fun titleKey(track: Track): String =
            track.title.lowercase()
                .replace(brackets, " ")
                .replace(noise, " ")
                .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                .trim()
    }
}

/** How far ahead "My wave" keeps its queue filled. Pure, so it is checked without a player. */
object WaveQueue {
    /** While playing, the next stretch is asked for once this few tracks are left ahead. */
    const val PREFETCH_AHEAD = 3

    /** Scrolling the queue to its end fetches more until this many tracks wait ahead. */
    const val MAX_AHEAD = 300

    private fun ahead(size: Int, index: Int) = size - 1 - index.coerceAtLeast(0)

    /** Playback is about to run out of the wave. */
    fun runningLow(size: Int, index: Int): Boolean = ahead(size, index) <= PREFETCH_AHEAD

    /** The listener scrolled to the end and wants to see what comes next; capped so a long scroll doesn't fetch forever. */
    fun mayLoadMore(size: Int, index: Int): Boolean = ahead(size, index) < MAX_AHEAD

    /** The part of [batch] not already queued, so a track never shows up twice. */
    fun fresh(batch: List<Track>, queuedIds: Collection<String>): List<Track> {
        val seen = queuedIds.toHashSet()
        return batch.filter { seen.add(it.id) }
    }
}

/** Lets one job run at a time; a call made while one is running is turned away instead of queued. */
class OneAtATime {
    private val busy = AtomicBoolean(false)
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** The result of [block], or null when another job was already running. */
    suspend fun <T> run(block: suspend () -> T): T? {
        if (!busy.compareAndSet(false, true)) return null
        _running.value = true
        try {
            return block()
        } finally {
            busy.set(false)
            _running.value = false
        }
    }
}
